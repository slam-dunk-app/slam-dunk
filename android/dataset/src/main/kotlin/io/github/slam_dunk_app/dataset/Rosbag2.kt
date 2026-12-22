package io.github.slam_dunk_app.dataset

/**
 * rosbag2's own index of a bag (bag/metadata.yaml), version 8, as `rosbag2` and the `rosbags`
 * library write it for one MCAP file.
 */
object Rosbag2 {
    const val BAG_FILE = "bag.mcap"
    const val DISTRO = "slam-dunk"

    fun metadata(counts: Map<Topic, Long>, startNs: Long, endNs: Long): Map<String, Any?> {
        val total = counts.values.sum()
        val duration = (endNs - startNs).coerceAtLeast(0)
        val topics = counts.filterValues { it > 0 }.map { (topic, n) ->
            mapOf(
                "message_count" to n,
                "topic_metadata" to mapOf(
                    "name" to topic.topic,
                    "offered_qos_profiles" to "",
                    "serialization_format" to "cdr",
                    "type" to topic.type,
                    "type_description_hash" to topic.typeHash,
                ),
            )
        }
        return mapOf(
            "rosbag2_bagfile_information" to mapOf(
                "compression_format" to "",
                "compression_mode" to "",
                "custom_data" to null,
                "duration" to mapOf("nanoseconds" to duration),
                "files" to listOf(
                    mapOf(
                        "duration" to mapOf("nanoseconds" to duration),
                        "message_count" to total,
                        "path" to BAG_FILE,
                        "starting_time" to mapOf("nanoseconds_since_epoch" to startNs),
                    ),
                ),
                "message_count" to total,
                "relative_file_paths" to listOf(BAG_FILE),
                "ros_distro" to DISTRO,
                "starting_time" to mapOf("nanoseconds_since_epoch" to startNs),
                "storage_identifier" to "mcap",
                "topics_with_message_count" to topics,
                "version" to 8,
            ),
        )
    }

    /** The same document, as rosbag2 also stores it inside the MCAP file (Metadata "rosbag2"). */
    fun mcapMetadata(counts: Map<Topic, Long>, startNs: Long, endNs: Long): List<Pair<String, Map<String, String>>> {
        @Suppress("UNCHECKED_CAST")
        val inner = metadata(counts, startNs, endNs)["rosbag2_bagfile_information"] as Map<String, Any?>
        return listOf("rosbag2" to mapOf("serialized_metadata" to Yaml.write(inner).trimEnd()))
    }
}
