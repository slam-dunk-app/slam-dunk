// Reads MCAP files with ROS 2 (CDR) messages: a recording's images, and what a
// backend published in a run. The live source (foxglove_bridge) will deliver
// the same decoded messages, so everything after this file doesn't care where
// the data came from.
//
// A file is read through its index: first the summary at its end, to check it
// has the right topics (so a wrong file fails at once), then only the
// messages of those topics.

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

/** What the viewer reads from a recording's file (hub/slam_dunk_hub/viewer_file.py). */
export const RECORDING_TOPICS = ["/recording/info", "/camera/image_raw/compressed", "/imu/data_raw"];
/** What the viewer reads from a run's output: the backend interface (docs/backend-interface.md). */
export const OUTPUT_TOPICS = ["/slam/pose", "/slam/features", "/slam/landmarks"];

const decompressHandlers = {
  zstd: (buf: Uint8Array, size: bigint) => zstd(buf, new Uint8Array(Number(size))),
};

/** A recording's camera images and details. */
export function readRecording(file: Blob, onProgress?: (fraction: number) => void): Promise<Decoded[]> {
  return read(file, RECORDING_TOPICS, (topics) => {
    if (!topics.has("/camera/image_raw/compressed")) throw new Error("It has no camera images.");
  }, onProgress);
}

/**
 * What a backend published. A run may have no poses (the backend never initialized): that is
 * shown, not refused.
 */
export function readOutput(file: Blob, onProgress?: (fraction: number) => void): Promise<Decoded[]> {
  return read(file, OUTPUT_TOPICS, (topics) => {
    if ([...topics].some((t) => t.startsWith("/ov_msckf/"))) {
      throw new Error("This is OpenVINS's own output, not a run with the backend interface's topics.");
    }
  }, onProgress);
}

async function read(
  file: Blob,
  wanted: string[],
  check: (topics: Set<string>) => void,
  onProgress?: (fraction: number) => void,
): Promise<Decoded[]> {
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
    return readUnindexed(new Uint8Array(await file.arrayBuffer()), wanted, check);
  }

  check(new Set([...reader.channelsById.values()].map((c) => c.topic)));

  const decoders = new Map<number, { topic: string; schema: string; reader: MessageReader }>();
  const text = new TextDecoder();
  for (const c of reader.channelsById.values()) {
    const s = reader.schemasById.get(c.schemaId);
    if (!wanted.includes(c.topic) || !s || s.encoding !== "ros2msg" || c.messageEncoding !== "cdr") continue;
    decoders.set(c.id, { topic: c.topic, schema: s.name, reader: new MessageReader(parse(text.decode(s.data), { ros2: true })) });
  }

  const total = Number(reader.statistics?.messageCount ?? 0n);
  const out: Decoded[] = [];
  for await (const m of reader.readMessages({ topics: wanted })) {
    const d = decoders.get(m.channelId);
    if (!d) continue;
    out.push({ topic: d.topic, schema: d.schema, logTime: m.logTime, msg: d.reader.readMessage(m.data) });
    if (onProgress && total && out.length % 200 === 0) onProgress(Math.min(1, out.length / total));
  }
  return out;
}

function readUnindexed(bytes: Uint8Array, wanted: string[], check: (topics: Set<string>) => void): Decoded[] {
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
      if (wanted.includes(r.topic) && s && s.encoding === "ros2msg" && r.messageEncoding === "cdr") {
        mr = new MessageReader(parse(text.decode(s.data), { ros2: true }));
      }
      channels.set(r.id, { topic: r.topic, schema: s?.name ?? "", reader: mr });
    } else if (r.type === "Message") {
      const c = channels.get(r.channelId);
      if (!c?.reader) continue;
      out.push({ topic: c.topic, schema: c.schema, logTime: r.logTime, msg: c.reader.readMessage(r.data) });
    }
  }
  check(new Set([...channels.values()].map((c) => c.topic)));
  return out;
}
