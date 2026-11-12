# vamr_dataset

Writes and checks datasets in the project's [dataset format](../docs/dataset-format.md):
a rosbag2 with `/camera/image_raw` and `/imu/data_raw`, plus `recording.yaml`.

Importers for specific recorder apps (under [`importers/`](../importers)) use
`DatasetWriter`. This package never depends on an importer.

```python
from vamr_dataset import DatasetWriter

with DatasetWriter(out_dir, {"source": {"recorder": "my app"}}) as w:
    w.add_imu(t_ns, gyro_xyz, accel_xyz)   # in time order across both streams
    w.add_image(t_ns, gray_uint8_image)
```

If the block raises, the half-written dataset is deleted.

`check-dataset <dataset>` checks any dataset; see the format document for what
it reports.

Tests: `uv run pytest vamr_dataset/tests`.
