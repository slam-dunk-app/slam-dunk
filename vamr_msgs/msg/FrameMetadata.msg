# Per-frame camera metadata for /camera/image_raw.
# header.stamp equals the stamp of the image it describes.
# Unknown values are NaN.

std_msgs/Header header             # frame_id: camera
float64 exposure_time_s            # exposure time of this frame
float64 rolling_shutter_readout_s  # time from first to last image row
float32 iso                        # sensor sensitivity (ISO)
float32 focus_distance_diopters    # 1 / focus distance in m; 0 = infinity
float32 post_raw_gain              # gain the image processor adds after the sensor; 1 = none
