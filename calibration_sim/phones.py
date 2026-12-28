"""The three simulated phones: what is true about each, which the calibration has to find.

    Phone 1  the reference: an ordinary lens, no rolling shutter (the whole picture taken at one
             instant), an IMU that reads exactly what happens to it;
    Phone 2  the same lens and the same movements, with a rolling shutter and a phone's IMU noise;
    Phone 3  another phone: an ultra-wide, fisheye lens, the IMU at another place, another offset
             between the clocks, with the same rolling shutter and the same IMU noise.

Lengths are in metres, angles in degrees, times in seconds unless a name says otherwise.

Frames: the camera frame is OpenCV's (x right in the image, y down, z out of the lens). The IMU
frame is the phone's sensor frame as Android has it. `imu_in_camera_m` is where the IMU sits as
seen from the camera: (-0.020, 0.012, -0.002) is 2 cm to the left in the image, 1.2 cm down and
0.2 cm behind the lens.

Of these values the calibration is given the image size, the readout time and the board's square
size; everything else is the truth it is scored against.
"""

# How a back camera with sensor orientation 90 sits on an Android phone: camera x along the phone's
# -y, camera y along its -x, looking along -z. This is all a phone needs to report (the app
# derives it from the facing and the sensor orientation where a phone reports no lens pose).
NOMINAL_IMU_FROM_CAMERA = [[0.0, -1.0, 0.0], [-1.0, 0.0, 0.0], [0.0, 0.0, -1.0]]

READOUT_S = 0.0258
IMU_RATE_HZ = 400.0

# The ordinary lens, 70° wide, in OpenCV's radial and tangential model as the app fits it.
ORDINARY_LENS = dict(model="radtan", fx=742.0, fy=743.2, cx=518.4, cy=377.2, k1=0.085, k2=-0.21, p1=0.0006, p2=-0.0009)
# The ultra-wide one, 98° wide, in OpenCV's fisheye (equidistant) model.
ULTRA_WIDE_LENS = dict(model="equidistant", fx=560.5, fy=559.8, cx=474.3, cy=366.0, k1=-0.012, k2=0.006, k3=-0.0015, k4=0.0002)

# The IMU's white noise is that of an IMU made for smartphones, the Bosch BMI260, as its product
# flyer gives it (marked preliminary): gyroscope 0.008 °/s/√Hz, accelerometer 160 µg/√Hz.
# https://www.bosch-sensortec.com/media/boschsensortec/downloads/product_flyer/bst-bmi260-fl000.pdf
# A sample's noise is the density times the square root of the sample rate (the discrete-time
# rule Kalibr's IMU noise model uses): at 400 samples a second, 0.0028 rad/s and 0.031 m/s².
BMI260_GYRO_DENSITY = 0.008 * 3.141592653589793 / 180  # rad/s/√Hz
BMI260_ACCEL_DENSITY = 160e-6 * 9.80665  # m/s²/√Hz

# An IMU that reads exactly what happens to it.
IDEAL_IMU = dict(rate_hz=IMU_RATE_HZ, gyro_noise=0.0, accel_noise=0.0, gyro_bias=[0.0, 0.0, 0.0], accel_bias=[0.0, 0.0, 0.0], gyro_walk=0.0, accel_walk=0.0)
# A phone's IMU. The white noise is the BMI260's. The biases and how fast they drift are not in
# the flyer: they are assumed, at the size phones' IMUs have.
NOISY_IMU = dict(
    rate_hz=IMU_RATE_HZ,
    gyro_noise=BMI260_GYRO_DENSITY * IMU_RATE_HZ**0.5,  # rad/s per sample
    accel_noise=BMI260_ACCEL_DENSITY * IMU_RATE_HZ**0.5,  # m/s² per sample
    gyro_bias=[0.004, -0.006, 0.002],  # rad/s
    accel_bias=[0.06, -0.04, 0.09],  # m/s²
    gyro_walk=2e-5,  # rad/s per √s
    accel_walk=3e-4,  # m/s² per √s
)


def phone(title, about, rolling, noisy, lens=ORDINARY_LENS, size=(1024, 768), imu_in_camera_m=(-0.020, 0.012, -0.002), mounting_deg=(0.5, -0.3, 0.7), time_offset_s=0.0042):
    return dict(
        title=title,
        about=about,
        width=size[0],
        height=size[1],
        lens=dict(lens),
        imu_in_camera_m=list(imu_in_camera_m),
        # How far the lens is turned from the nominal mounting, as a rotation vector in the camera frame.
        mounting_deg=list(mounting_deg),
        # The camera's clock against the IMU's.
        time_offset_s=time_offset_s,
        # From the first image row to the last; 0 is a global shutter. The phone reports it as it is.
        readout_s=READOUT_S if rolling else 0.0,
        fps=30.0,
        imu=dict(NOISY_IMU if noisy else IDEAL_IMU),
        square_mm=35.0,
    )


PHONES = {
    "phone-1": phone("Phone 1", "ideal reference: no rolling shutter, no noise", rolling=False, noisy=False),
    "phone-2": phone("Phone 2", "ordinary camera: rolling shutter (25.8 ms), IMU noise", rolling=True, noisy=True),
    "phone-3": phone(
        "Phone 3", "ultra-wide camera, IMU at another place: rolling shutter (25.8 ms), IMU noise", rolling=True, noisy=True,
        lens=ULTRA_WIDE_LENS, size=(960, 720), imu_in_camera_m=(0.058, 0.034, -0.004), mounting_deg=(-0.9, 0.6, 0.2), time_offset_s=-0.0065,
    ),
}

# The board, as io.github.slam_dunk_app.calibration.Board has it.
SQUARES_X = 5
SQUARES_Y = 7
MARKER_RATIO = 0.75

GRAVITY = 9.8067  # Zurich
