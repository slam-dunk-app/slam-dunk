# vamr_msgs

ROS 2 message types of the [dataset format](../docs/dataset-format.md).
Currently one: `FrameMetadata`, per-frame camera metadata.

The Python tools don't need this package built: `vamr_dataset` registers the
type from its own copy of the definition, and a test checks that the copy
matches `msg/FrameMetadata.msg`. Build it (`colcon build`) only to use the
type from ROS itself, e.g. `ros2 topic echo`.
