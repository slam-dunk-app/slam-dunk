# vamr_dataset

Writes and checks datasets in the project's [dataset format](../docs/dataset-format.md):
a rosbag2 (zstd-compressed MCAP) plus `recording.yaml`.

Importers for specific recorder apps (under [`importers/`](../importers)) use
`DatasetWriter`. This package never depends on an importer.

```python
from vamr_dataset import DatasetWriter

recording = {  # recording.yaml without format/format_version; all optional
    "device": {"recorder": "my app 1.0"},
    "camera": {"facing": "back", "timestamp_refers_to": "start_of_exposure"},
    "imu": {"bias_corrected": False},
}
with DatasetWriter(out_dir, recording) as w:  # write in timestamp order
    w.add_imu(t_ns, gyro_xyz, accel_xyz)
    w.add_image(t_ns, gray_uint8_image)
    w.add_frame_metadata(t_ns, exposure_time_s=0.008)
    w.add_gps(t_ns, latitude_deg, longitude_deg, altitude_m)
    w.add_magnetic_field(t_ns, field_xyz_tesla, bias_xyz_tesla)  # bias optional
    w.add_pressure(t_ns, pascal)
```

Images are lossless (`/camera/image_raw`) unless the writer gets a JPEG
quality: `DatasetWriter(out_dir, recording, jpeg_quality=90)` stores them as
JPEG on `/camera/image_raw/compressed` and puts the quality into
`recording.yaml`. `add_jpeg(t_ns, data)` takes images that are JPEGs already.
`decode_jpeg(data)` turns one back into a grayscale array.

`recording` is validated against the schema
([`recording.schema.json`](src/vamr_dataset/recording.schema.json)) before
anything is written. Topics appear only if something was written to them. If
the block raises, nothing is left behind (and with `overwrite=True` an
existing dataset is kept).

`check-dataset <dataset>` checks any dataset: `recording.yaml` against the
schema, topic types, image size and encoding (JPEGs by their headers, without
decoding them), rates and gaps, IMU coverage of
the images and plausibility, frame metadata matching the images, GPS ranges,
magnetometer and barometer units.
Exit code 1 means errors.

`convert-images <dataset> <out> --jpeg-quality 90` (or `--lossless`) stores a
dataset's images the other way and copies everything else as it is, e.g. to
make a lossless recording about 6 times smaller. It also upgrades datasets of
format versions 2 to 4.

`validate_recording(doc)` and `load_recording(path)` check a `recording.yaml`
on their own.

Tests: `uv run pytest vamr_dataset/tests`. They also check the
[examples](../docs/examples) against the schema, and that the copy of the
`FrameMetadata` message definition in `format.py` matches
[`vamr_msgs`](../vamr_msgs).
