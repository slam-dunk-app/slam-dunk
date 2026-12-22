"""The simulated phones: what is true about each, which the calibration has to find.

Lengths are in metres, angles in degrees, times in seconds unless a name says otherwise.

Frames: the camera frame is OpenCV's (x right in the image, y down, z out of the lens). The IMU
frame is the phone's sensor frame as Android has it. `imu_in_camera_m` is where the IMU sits as
seen from the camera: (-0.020, 0.012, -0.002) is 2 cm to the left in the image, 1.2 cm down and
0.2 cm behind the lens.

Only `reported` and the board's square size reach the calibration; everything else is the truth
it is scored against.
"""

# How a back camera with sensor orientation 90 sits on an Android phone: camera x along the phone's
# -y, camera y along its -x, looking along -z. This is all a phone needs to report (the app
# derives it from the facing and the sensor orientation where a phone reports no lens pose).
NOMINAL_IMU_FROM_CAMERA = [[0.0, -1.0, 0.0], [-1.0, 0.0, 0.0], [0.0, 0.0, -1.0]]

PHONES = {
    "phone-a": dict(
        title="Phone A",
        about="main camera, 69° wide, IMU 2.3 cm from the lens",
        # The test in a sentence, for the results page.
        test="The placement asked for: the IMU 2 cm left of the lens, 1.2 cm below it and 0.2 cm behind it. A main camera with mild distortion.",
        width=1024,
        height=768,
        lens=dict(model="radtan", fx=742.0, fy=743.2, cx=518.4, cy=377.2, k1=0.085, k2=-0.21, p1=0.0006, p2=-0.0009, k3=0.11),
        imu_in_camera_m=[-0.020, 0.012, -0.002],
        # How far the lens is turned from the nominal mounting, as a rotation vector in the camera frame.
        mounting_deg=[0.5, -0.3, 0.7],
        time_offset_s=0.0042,
        readout_s=0.0258,
        fps=30.0,
        imu=dict(
            rate_hz=401.0,
            gyro_noise=0.0016,  # rad/s per sample
            accel_noise=0.018,  # m/s² per sample
            gyro_bias=[0.004, -0.006, 0.002],
            accel_bias=[0.06, -0.04, 0.09],
            gyro_walk=2e-5,  # rad/s per √s
            accel_walk=3e-4,  # m/s² per √s
            accel_scale=[1.0, 1.0, 1.0],
        ),
        square_mm=35.0,
        reported=dict(readout_s=0.0266),
    ),
    "phone-b": dict(
        title="Phone B",
        about="ultra-wide camera, 122° across the diagonal, IMU 6.7 cm from the lens, noisier IMU",
        # The test in a sentence, for the results page.
        test="An ultra-wide, fisheye-like lens with the IMU far from it (6.7 cm), and a slower, noisier IMU.",
        width=960,
        height=720,
        lens=dict(model="equidistant", fx=560.5, fy=559.8, cx=474.3, cy=366.0, k1=-0.012, k2=0.006, k3=-0.0015, k4=0.0002),
        imu_in_camera_m=[0.058, 0.034, -0.004],
        mounting_deg=[-0.9, 0.6, 0.2],
        time_offset_s=-0.0065,
        readout_s=0.0315,
        fps=30.0,
        imu=dict(
            rate_hz=208.0,
            gyro_noise=0.003,
            accel_noise=0.035,
            gyro_bias=[-0.011, 0.007, 0.015],
            accel_bias=[-0.12, 0.08, 0.05],
            gyro_walk=4e-5,
            accel_walk=6e-4,
            # A cheaper accelerometer: its axes read 0.2 % off, which the fit doesn't model.
            accel_scale=[1.002, 0.998, 1.001],
        ),
        square_mm=35.0,
        reported=dict(readout_s=0.0302),
    ),
    "phone-c": dict(
        title="Phone C",
        about="16:9 sensor, 62° wide, strong barrel distortion, IMU 2.9 cm from the lens, fast readout",
        # The test in a sentence, for the results page.
        test="A 16:9 sensor with strong barrel distortion and a fast rolling shutter, the IMU on the other side of the lens.",
        width=1280,
        height=720,
        lens=dict(model="radtan", fx=1065.0, fy=1063.4, cx=652.8, cy=349.5, k1=-0.24, k2=0.11, p1=-0.0012, p2=0.0015, k3=-0.02),
        imu_in_camera_m=[0.011, -0.027, -0.0035],
        mounting_deg=[0.2, 1.1, -0.6],
        time_offset_s=0.0118,
        readout_s=0.0166,
        fps=30.0,
        imu=dict(
            rate_hz=500.0,
            gyro_noise=0.0012,
            accel_noise=0.012,
            gyro_bias=[0.002, 0.003, -0.004],
            accel_bias=[0.03, 0.05, -0.07],
            gyro_walk=1.5e-5,
            accel_walk=2e-4,
            accel_scale=[1.0, 1.0, 1.0],
        ),
        square_mm=30.0,
        reported=dict(readout_s=0.0174),
    ),
    # A harder case, closer to a real phone: the lens, the readout time the phone reports, the IMU's
    # rate and its noise are those of a Pixel 9 Pro's ultra-wide camera (the noise as measured in
    # two recordings of that phone lying still, 17 November 2026: its size per axis and how much
    # one sample resembles the last). On top of it, what the other phones leave out; see `harder`.
    "phone-d": dict(
        title="Phone D",
        about="like a Pixel 9 Pro's ultra-wide (110° wide), with its measured IMU noise and what real phones add",
        # The test in a sentence, for the results page.
        test="The realistic one, modelled on a real Pixel 9 Pro's ultra-wide camera: its measured IMU noise, a hand that shakes as in a real run, a print that isn't flat, dropped frames.",
        width=1024,
        height=768,
        lens=dict(model="radtan", fx=361.7, fy=361.2, cx=508.9, cy=384.4, k1=-0.0108, k2=-0.0058, p1=-0.0009, p2=-0.0003, k3=0.0012),
        imu_in_camera_m=[0.021, 0.008, -0.005],
        mounting_deg=[0.4, -0.5, 0.3],
        time_offset_s=0.0014,
        readout_s=0.0249,
        fps=30.0,
        imu=dict(
            rate_hz=401.4,
            gyro_noise=[0.00099, 0.00092, 0.00074],
            accel_noise=[0.0157, 0.0142, 0.0230],
            # How much of one sample's noise is still in the next (0: none).
            gyro_noise_memory=[0.35, 0.25, 0.07],
            accel_noise_memory=[0.60, 0.58, 0.58],
            gyro_bias=[0.0018, 0.0008, 0.0008],
            accel_bias=[-0.09, 0.07, -0.05],
            gyro_walk=4e-5,
            accel_walk=8e-4,
            accel_scale=[1.003, 0.998, 1.002],
            gyro_scale=[1.002, 0.999, 1.001],
            # The accelerometer's axes sit a fraction of a degree off the gyroscope's.
            accel_axes_deg=[0.15, -0.2, 0.1],
            # The accelerometer is read at its own instants, and its readings lag the gyroscope's.
            accel_phase_s=0.0011,
            accel_delay_s=0.002,
        ),
        square_mm=35.0,
        reported=dict(readout_s=0.02584),
        # The board fills less of an ultra-wide's picture: it is held 17 to 45 cm away, as on the real phone.
        fill=(0.2, 0.5),
        moving_fill=0.3,
        harder=dict(
            # The print isn't flat: its corners curl up this far off the table. With this much, the
            # app's still views fit about as well as on the real phone (0.35 px).
            board_bow_m=0.0025,
            # This part of the frames never reaches the app while the phone moves (a real run: 12 %).
            dropped_frames=0.12,
            # A shakier hand, a darker room (more sensor noise), and the phone's shadow on the table.
            tremor=1.6,
            # How the hand shook the real phone while moving it (calibration run of 17 November 2026,
            # from its IMU): per band in Hz, turning about the camera's x, y, z (rad/s RMS) and
            # pushing along the world's (m/s² RMS).
            hand=[
                (2, 5, [0.146, 0.134, 0.083], [0.15, 0.15, 0.25]),
                (5, 15, [0.162, 0.148, 0.072], [0.25, 0.25, 0.42]),
                (15, 50, [0.025, 0.012, 0.013], [0.09, 0.09, 0.085]),
            ],
            sensor_noise=1.6,
            shadow=0.22,
        ),
    ),
    # The worst case: a cheap phone in a dim room. Everything Phone D has, and more of it, and the
    # IMU's chip soldered on 10° askew, far from the axis swap the phone reports.
    "phone-e": dict(
        title="Phone E",
        about="a cheap phone in a dim room: three times the real IMU noise, a quarter of the frames dropped, the IMU mounted 10° askew",
        # The test in a sentence, for the results page.
        test="The worst case: three times the real phone's IMU noise at half its rate, a quarter of the frames dropped, a noisy picture, a print curled 3 mm, and the IMU mounted 10° askew.",
        width=1024,
        height=768,
        lens=dict(model="radtan", fx=771.5, fy=770.2, cx=498.7, cy=392.6, k1=0.118, k2=-0.275, p1=-0.0011, p2=0.0008, k3=0.16),
        imu_in_camera_m=[-0.034, 0.047, -0.006],
        mounting_deg=[5.8, -7.0, 4.2],
        time_offset_s=-0.0143,
        readout_s=0.0214,
        fps=30.0,
        imu=dict(
            rate_hz=199.2,
            gyro_noise=[0.0030, 0.0028, 0.0022],
            accel_noise=[0.047, 0.043, 0.069],
            gyro_noise_memory=[0.35, 0.25, 0.07],
            accel_noise_memory=[0.60, 0.58, 0.58],
            gyro_bias=[-0.006, 0.004, 0.003],
            accel_bias=[0.21, -0.16, 0.12],
            gyro_walk=1.5e-4,
            accel_walk=3e-3,
            accel_scale=[1.006, 0.995, 1.004],
            gyro_scale=[1.004, 0.997, 1.003],
            accel_axes_deg=[0.3, -0.4, 0.25],
            accel_phase_s=0.0023,
            accel_delay_s=0.004,
            # How far a sample's timestamp is off the instant it is of (the other phones: 15 µs).
            stamp_jitter_s=120e-6,
        ),
        square_mm=35.0,
        reported=dict(readout_s=0.0229),
        harder=dict(
            board_bow_m=0.003,
            dropped_frames=0.25,
            tremor=2.0,
            sensor_noise=2.5,
            shadow=0.3,
            hand=[
                (2, 5, [0.146, 0.134, 0.083], [0.15, 0.15, 0.25]),
                (5, 15, [0.162, 0.148, 0.072], [0.25, 0.25, 0.42]),
                (15, 50, [0.025, 0.012, 0.013], [0.09, 0.09, 0.085]),
            ],
        ),
        # What it adds, in words, for the results.
        harder_words=[
            "IMU noise three times that measured on the real phone, at 199 samples a second, with timestamps that jitter by 0.12 ms",
            "the IMU mounted 10° off the axis swap the phone reports",
            "accelerometer read at other instants than the gyroscope, its readings lagging by 4 ms; scales up to 0.6 % off, axes 0.6° apart",
            "a print whose corners curl 3 mm up off the table",
            "a quarter of the frames dropped while moving",
            "a hand that shakes the phone as in the real run, a darker room (2.5 times the sensor noise), the phone's shadow",
            "the phone reports its readout time 7 % too long, and the clocks are 14 ms apart",
        ],
    ),
}

# What `harder` says in words, for the results.
HARDER = [
    "IMU noise as measured on a Pixel 9 Pro lying still, with its sample-to-sample memory",
    "accelerometer read at other instants than the gyroscope and paired by the app's own code; its readings lag by 2 ms",
    "accelerometer and gyroscope scales 0.1 to 0.3 % off, the accelerometer's axes 0.3° off the gyroscope's",
    "a print that isn't flat: its corners curl 2.5 mm up off the table",
    "12 % of the frames dropped while moving",
    "a hand that shakes the phone while moving it, as much from 2 to 50 Hz as the IMU of a real calibration run shows",
    "a shakier hand while holding still, more sensor noise, the phone's shadow on the table",
    "the phone reports its readout time 4 % too long",
]

# The board, as io.github.slam_dunk_app.calibration.Board has it.
SQUARES_X = 5
SQUARES_Y = 7
MARKER_RATIO = 0.75

GRAVITY = 9.8067  # Zurich
