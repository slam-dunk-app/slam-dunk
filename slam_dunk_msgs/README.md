# slam_dunk_msgs

Our own ROS 2 message types:

- `FrameMetadata`: per-frame camera metadata, part of the
  [dataset format](../docs/dataset-format.md).
- `Features`: 2D features a SLAM backend tracked in an image, part of the
  [backend interface](../docs/backend-interface.md).

The Python tools don't need this package built: `slam_dunk_dataset` registers the
type from its own copy of the definition, and a test checks that the copy
matches `msg/FrameMetadata.msg`. Build it (`colcon build`) only to use the
type from ROS itself, e.g. `ros2 topic echo`.
