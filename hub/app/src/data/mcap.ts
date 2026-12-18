// Reads a run from an MCAP file with ROS 2 (CDR) messages. The live source
// (foxglove_bridge) will deliver the same decoded messages, so everything
// after this file doesn't care where the data came from.
//
// The file is read through its index: first the summary at its end, to check
// it has the topics of a run (so a wrong file fails at once), then only the
// messages of those topics. A dropped file is read in slices and never
// loaded whole.

import { parse } from "@foxglove/rosmsg";
import { MessageReader } from "@foxglove/rosmsg2-serialization";
import { McapIndexedReader, McapStreamReader } from "@mcap/core";
import { decompress as zstd } from "fzstd";

export interface Decoded {
  topic: string;
  schema: string;
  logTime: bigint;
  // Decoded ROS message; its shape depends on `schema`.
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  msg: any;
}

/** The topics the viewer reads. */
export const RUN_TOPICS = [
  "/recording/info",
  "/camera/image_raw/compressed",
  "/slam/pose",
  "/slam/features",
  "/slam/landmarks",
];
const REQUIRED = ["/camera/image_raw/compressed", "/slam/pose"];

const decompressHandlers = {
  zstd: (buf: Uint8Array, size: bigint) => zstd(buf, new Uint8Array(Number(size))),
};

/** Says in plain words why a file with these topics isn't a run. */
function notARun(topics: Set<string>): Error {
  const missing = REQUIRED.filter((t) => !topics.has(t));
  // A recording's images are lossless or JPEG; the latter on the same topic as a run's.
  const images = topics.has("/camera/image_raw") || topics.has("/camera/image_raw/compressed");
  if (images && topics.has("/imu/data_raw") && !topics.has("/slam/pose")) {
    return new Error(
      "This is a recording, not a run: it has the camera and IMU data, but nothing a SLAM backend estimated. Run a backend on it first.",
    );
  }
  if ([...topics].some((t) => t.startsWith("/ov_msckf/"))) {
    return new Error(
      "This is OpenVINS's own output, not a run with the backend interface's topics.",
    );
  }
  return new Error(`It isn't a run: it has no ${missing.join(" and no ")}.`);
}

export async function readRun(file: Blob, onProgress?: (fraction: number) => void): Promise<Decoded[]> {
  const readable = {
    size: async () => BigInt(file.size),
    read: async (offset: bigint, size: bigint) =>
      new Uint8Array(await file.slice(Number(offset), Number(offset + size)).arrayBuffer()),
  };
  let reader: McapIndexedReader;
  try {
    reader = await McapIndexedReader.Initialize({ readable, decompressHandlers });
  } catch {
    // No index (e.g. a file that was cut off): read it from start to end.
    return readUnindexed(new Uint8Array(await file.arrayBuffer()));
  }

  const topics = new Set([...reader.channelsById.values()].map((c) => c.topic));
  if (REQUIRED.some((t) => !topics.has(t))) throw notARun(topics);

  const decoders = new Map<number, { topic: string; schema: string; reader: MessageReader }>();
  const text = new TextDecoder();
  for (const c of reader.channelsById.values()) {
    const s = reader.schemasById.get(c.schemaId);
    if (!RUN_TOPICS.includes(c.topic) || !s || s.encoding !== "ros2msg" || c.messageEncoding !== "cdr") continue;
    decoders.set(c.id, { topic: c.topic, schema: s.name, reader: new MessageReader(parse(text.decode(s.data), { ros2: true })) });
  }

  const total = Number(reader.statistics?.messageCount ?? 0n);
  const out: Decoded[] = [];
  for await (const m of reader.readMessages({ topics: RUN_TOPICS })) {
    const d = decoders.get(m.channelId);
    if (!d) continue;
    out.push({ topic: d.topic, schema: d.schema, logTime: m.logTime, msg: d.reader.readMessage(m.data) });
    if (onProgress && total && out.length % 200 === 0) onProgress(Math.min(1, out.length / total));
  }
  return out;
}

function readUnindexed(bytes: Uint8Array): Decoded[] {
  const reader = new McapStreamReader({ decompressHandlers });
  reader.append(bytes);
  const schemas = new Map<number, { name: string; encoding: string; data: Uint8Array }>();
  const channels = new Map<number, { topic: string; schema: string; reader?: MessageReader }>();
  const out: Decoded[] = [];
  const text = new TextDecoder();
  for (let r; (r = reader.nextRecord()); ) {
    if (r.type === "Schema") {
      schemas.set(r.id, r);
    } else if (r.type === "Channel") {
      const s = schemas.get(r.schemaId);
      let mr: MessageReader | undefined;
      if (RUN_TOPICS.includes(r.topic) && s && s.encoding === "ros2msg" && r.messageEncoding === "cdr") {
        mr = new MessageReader(parse(text.decode(s.data), { ros2: true }));
      }
      channels.set(r.id, { topic: r.topic, schema: s?.name ?? "", reader: mr });
    } else if (r.type === "Message") {
      const c = channels.get(r.channelId);
      if (!c?.reader) continue;
      out.push({ topic: c.topic, schema: c.schema, logTime: r.logTime, msg: c.reader.readMessage(r.data) });
    }
  }
  const topics = new Set([...channels.values()].map((c) => c.topic));
  if (REQUIRED.some((t) => !topics.has(t))) throw notARun(topics);
  return out;
}
