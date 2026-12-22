package io.github.slam_dunk_app.dataset

/**
 * The topics of the dataset format (docs/dataset-format.md) and their ROS 2 message types: the
 * message definitions as MCAP stores them, and how to serialize each one in CDR.
 */
enum class Topic(
    val topic: String,
    val type: String,
    /** The type's RIHS01 hash, as rosbag2 writes it into metadata.yaml. */
    val typeHash: String,
    val schema: String,
) {
    IMAGE(
        "/camera/image_raw",
        "sensor_msgs/msg/Image",
        "RIHS01_d31d41a9a4c4bc8eae9be757b0beed306564f7526c88ea6a4588fb9582527d47",
        """
        std_msgs/Header header
        uint32 height
        uint32 width
        string encoding
        uint8 is_bigendian
        uint32 step
        uint8[] data
        """.trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME,
    ),
    /** JPEG images; a dataset has these or [IMAGE] (docs/dataset-format.md, "Images"). */
    COMPRESSED_IMAGE(
        "/camera/image_raw/compressed",
        "sensor_msgs/msg/CompressedImage",
        "RIHS01_15640771531571185e2efc8a100baf923961a4d15d5569652e6cb6691e8e371a",
        """
        std_msgs/Header header
        string format
        uint8[] data
        """.trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME,
    ),
    IMU(
        "/imu/data_raw",
        "sensor_msgs/msg/Imu",
        "RIHS01_7d9a00ff131080897a5ec7e26e315954b8eae3353c3f995c55faf71574000b5b",
        """
        std_msgs/Header header
        geometry_msgs/Quaternion orientation
        float64[9] orientation_covariance
        geometry_msgs/Vector3 angular_velocity
        float64[9] angular_velocity_covariance
        geometry_msgs/Vector3 linear_acceleration
        float64[9] linear_acceleration_covariance
        """.trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME + Schemas.QUATERNION + Schemas.VECTOR3,
    ),
    FRAME_METADATA(
        "/camera/frame_metadata",
        "slam_dunk_msgs/msg/FrameMetadata",
        "RIHS01_feda23d8c7acec459fcb7e3d005c992f6c04f3aad2782883aad5738ba1656ba0",
        """
        std_msgs/Header header
        float64 exposure_time_s
        float64 rolling_shutter_readout_s
        float32 iso
        float32 focus_distance_diopters
        float32 post_raw_gain
        """.trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME,
    ),
    GPS(
        "/gps/fix",
        "sensor_msgs/msg/NavSatFix",
        "RIHS01_62223ab3fe210a15976021da7afddc9e200dc9ec75231c1b6a557fc598a65404",
        """
        uint8 COVARIANCE_TYPE_UNKNOWN=0
        uint8 COVARIANCE_TYPE_APPROXIMATED=1
        uint8 COVARIANCE_TYPE_DIAGONAL_KNOWN=2
        uint8 COVARIANCE_TYPE_KNOWN=3
        std_msgs/Header header
        sensor_msgs/NavSatStatus status
        float64 latitude
        float64 longitude
        float64 altitude
        float64[9] position_covariance
        uint8 position_covariance_type
        """.trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME + Schemas.NAV_SAT_STATUS,
    ),
    MAG("/imu/mag", MAGNETIC_FIELD_TYPE, MAGNETIC_FIELD_HASH, MAGNETIC_FIELD_SCHEMA),
    MAG_BIAS("/imu/mag_bias", MAGNETIC_FIELD_TYPE, MAGNETIC_FIELD_HASH, MAGNETIC_FIELD_SCHEMA),
    PRESSURE(
        "/baro/pressure",
        "sensor_msgs/msg/FluidPressure",
        "RIHS01_22dfb2b145a0bd5a31a1ac3882a1b32148b51d9b2f3bab250290d66f3595bc32",
        """
        std_msgs/Header header
        float64 fluid_pressure
        float64 variance
        """.trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME,
    ),
    ;

    companion object {
        fun byTopic(topic: String): Topic? = entries.firstOrNull { it.topic == topic }
    }
}

private const val MAGNETIC_FIELD_TYPE = "sensor_msgs/msg/MagneticField"
private const val MAGNETIC_FIELD_HASH = "RIHS01_e80f32f56a20486c9923008fc1a1db07bbb273cbbf6a5b3bfa00835ee00e4dff"
private val MAGNETIC_FIELD_SCHEMA = """
    std_msgs/Header header
    geometry_msgs/Vector3 magnetic_field
    float64[9] magnetic_field_covariance
""".trimIndent() + "\n" + Schemas.HEADER + Schemas.TIME + Schemas.VECTOR3

/** Definitions of the nested types, in the layout rosbag2 uses (and `rosbags`, which we match). */
private object Schemas {
    private const val RULE = "================================================================================\n"
    const val HEADER = RULE + "MSG: std_msgs/Header\nbuiltin_interfaces/Time stamp\nstring frame_id\n"
    const val TIME = RULE + "MSG: builtin_interfaces/Time\nint32 sec\nuint32 nanosec\n"
    const val QUATERNION = RULE + "MSG: geometry_msgs/Quaternion\nfloat64 x\nfloat64 y\nfloat64 z\nfloat64 w\n"
    const val VECTOR3 = RULE + "MSG: geometry_msgs/Vector3\nfloat64 x\nfloat64 y\nfloat64 z\n"
    const val NAV_SAT_STATUS = RULE + "MSG: sensor_msgs/NavSatStatus\n" +
        "int8 STATUS_NO_FIX=-1\nint8 STATUS_FIX=0\nint8 STATUS_SBAS_FIX=1\nint8 STATUS_GBAS_FIX=2\n" +
        "uint16 SERVICE_GPS=1\nuint16 SERVICE_GLONASS=2\nuint16 SERVICE_COMPASS=4\nuint16 SERVICE_GALILEO=8\n" +
        "int8 status\nuint16 service\n"
}

const val CAMERA_FRAME = "camera"
const val IMU_FRAME = "imu"
const val GPS_FRAME = "gps"
const val BAROMETER_FRAME = "barometer"

/**
 * Writes one message in CDR (little-endian, with the 4-byte encapsulation header) straight into
 * [sink]. Alignment is relative to the start of the payload after the encapsulation header.
 */
class Cdr(private val sink: ByteSink) {
    private val origin: Int

    init {
        sink.bytes(ENCAPSULATION_LE)
        origin = sink.size
    }

    private fun align(n: Int) {
        val pad = (n - (sink.size - origin) % n) % n
        repeat(pad) { sink.u8(0) }
    }

    fun u8(v: Int) = sink.u8(v)

    fun u16(v: Int) {
        align(2)
        sink.u16(v)
    }

    fun i32(v: Int) {
        align(4)
        sink.i32(v)
    }

    fun u32(v: Long) {
        align(4)
        sink.u32(v)
    }

    fun f32(v: Float) {
        align(4)
        sink.f32(v)
    }

    fun f64(v: Double) {
        align(8)
        sink.f64(v)
    }

    fun string(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        u32(bytes.size + 1L)
        sink.bytes(bytes)
        sink.u8(0)
    }

    fun header(stampNs: Long, frameId: String) {
        require(stampNs >= 0) { "negative timestamp $stampNs" }
        i32((stampNs / 1_000_000_000L).toInt())
        u32(stampNs % 1_000_000_000L)
        string(frameId)
    }

    fun f64s(values: DoubleArray) = values.forEach(::f64)

    /** A uint8[] sequence of [length] bytes of [src] from [offset]. */
    fun bytes(src: ByteArray, offset: Int, length: Int) {
        u32(length.toLong())
        sink.bytes(src, offset, length)
    }

    /** A uint8[] sequence: count, then bytes. Copies [height] rows of [width] bytes. */
    fun rows(src: ByteArray, offset: Int, rowStride: Int, width: Int, height: Int) {
        u32(width.toLong() * height)
        sink.ensure(width * height)
        if (rowStride == width) {
            sink.bytes(src, offset, width * height)
        } else {
            for (row in 0 until height) sink.bytes(src, offset + row * rowStride, width)
        }
    }

    companion object {
        private val ENCAPSULATION_LE = byteArrayOf(0, 1, 0, 0)
    }
}

/** NaN covariance would be invalid; ROS uses zeros for "unknown" and -1 in [0] for "not provided". */
internal val ZERO_COVARIANCE = DoubleArray(9)
internal val NO_ORIENTATION_COVARIANCE = DoubleArray(9).also { it[0] = -1.0 }
