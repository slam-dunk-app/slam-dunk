# 2D features a SLAM backend tracked in one image, for /slam/features.
# See docs/backend-interface.md.
# u, v are pixel coordinates in the image as published on /camera/image_raw,
# with pixel (0, 0) at the centre of the top-left pixel.

std_msgs/Header header   # stamp: of the image; frame_id: camera
uint32[] ids             # empty, or one per feature; see the id rules
float32[] u              # x pixel coordinate of each feature
float32[] v              # y pixel coordinate of each feature
