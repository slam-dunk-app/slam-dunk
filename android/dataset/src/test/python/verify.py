"""Checks a dataset written by the Kotlin writer with the reference tools.

Runs check-dataset and reads the bag with the official MCAP reader (using the summary and
indexes, like seeking readers do). Prints one JSON object; exit code 1 if anything failed.
"""

import json
import sys
from pathlib import Path

from mcap.reader import make_reader
from slam_dunk_dataset.check import check_dataset

out = {}
path = Path(sys.argv[1])
report = check_dataset(path)
out["ok"] = report.ok
out["errors"] = report.errors
out["warnings"] = report.warnings
out["info"] = report.info

with open(path / "bag" / "bag.mcap", "rb") as f:
    reader = make_reader(f)
    summary = reader.get_summary()
    out["statistics"] = {
        "messages": summary.statistics.message_count,
        "chunks": summary.statistics.chunk_count,
        "channels": {summary.channels[c].topic: n for c, n in summary.statistics.channel_message_counts.items()},
    }
    out["schemas"] = {s.name: s.data.decode() for s in summary.schemas.values()}
    counts = {}
    last = {}
    in_order = True
    for schema, channel, message in reader.iter_messages(log_time_order=False):
        counts[channel.topic] = counts.get(channel.topic, 0) + 1
        if message.log_time < last.get("all", -1):
            in_order = False
        last["all"] = message.log_time
    out["read_counts"] = counts
    out["file_order"] = in_order
    out["metadata"] = [m.name for m in reader.iter_metadata()]

from rosbags.rosbag2 import Reader
from slam_dunk_dataset.writer import TYPESTORE

from slam_dunk_dataset.jpeg import decode_jpeg

with Reader(path / "bag") as bag:
    # Each type's hash as written into metadata.yaml, and as rosbags computes it.
    out["type_hashes"] = {
        c.msgtype: {"written": c.digest, "expected": TYPESTORE.hash_rihs01(c.msgtype)}
        for c in bag.connections
    }
    conns = [c for c in bag.connections if c.topic in ("/camera/image_raw", "/camera/image_raw/compressed")]
    for conn, t, raw in bag.messages(connections=conns):
        img = TYPESTORE.deserialize_cdr(raw, conn.msgtype)
        stamp = img.header.stamp.sec * 10**9 + img.header.stamp.nanosec
        if conn.topic == "/camera/image_raw":
            out["first_image"] = {
                "stamp": stamp, "width": img.width, "height": img.height, "step": img.step,
                "encoding": img.encoding, "sum": int(img.data.astype("uint64").sum()),
            }
        else:
            gray = decode_jpeg(bytes(img.data))
            out["first_image"] = {
                "stamp": stamp, "width": gray.shape[1], "height": gray.shape[0],
                "format": img.format, "sum": int(gray.astype("uint64").sum()),
            }
        break

print(json.dumps(out))
sys.exit(0 if report.ok else 1)
