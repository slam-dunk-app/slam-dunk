package io.github.slam_dunk_app.dataset

import java.math.BigDecimal

/**
 * A small YAML emitter for the two YAML files of a dataset (recording.yaml and rosbag2's
 * metadata.yaml). Input is a tree of maps, lists, strings, numbers, booleans and nulls.
 *
 * Maps and lists of maps are written as indented blocks, lists of plain values inline
 * (`[1, 2, 3]`), like the reference writer. Strings are double-quoted when they could be read as
 * something else.
 */
object Yaml {
    fun write(tree: Map<String, Any?>): String = StringBuilder().also { block(it, tree, 0) }.toString()

    private fun block(out: StringBuilder, map: Map<String, Any?>, indent: Int) {
        for ((key, value) in map) {
            out.append(" ".repeat(indent)).append(key).append(':')
            value(out, value, indent)
        }
    }

    private fun value(out: StringBuilder, value: Any?, indent: Int) {
        when {
            value is Map<*, *> && value.isNotEmpty() -> {
                out.append('\n')
                @Suppress("UNCHECKED_CAST")
                block(out, value as Map<String, Any?>, indent + 2)
            }
            value is Map<*, *> -> out.append(" {}\n")
            value is List<*> && value.isNotEmpty() && value.all { it is Map<*, *> || it is List<*> } -> {
                out.append('\n')
                for (item in value) {
                    out.append(" ".repeat(indent)).append("- ")
                    if (item is Map<*, *>) {
                        @Suppress("UNCHECKED_CAST")
                        val entries = (item as Map<String, Any?>).entries.toList()
                        entries.forEachIndexed { i, (k, v) ->
                            if (i > 0) out.append(" ".repeat(indent + 2))
                            out.append(k).append(':')
                            value(out, v, indent + 2)
                        }
                    } else {
                        out.append(scalar(item)).append('\n')
                    }
                }
            }
            else -> out.append(' ').append(scalar(value)).append('\n')
        }
    }

    fun scalar(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> value.toString()
        is Int, is Long, is Short, is Byte -> value.toString()
        is Double -> number(value)
        is Float -> number(value.toDouble())
        is String -> string(value)
        is List<*> -> value.joinToString(", ", "[", "]") { scalar(it) }
        is DoubleArray -> value.joinToString(", ", "[", "]") { number(it) }
        else -> throw IllegalArgumentException("can't write ${value::class.simpleName} as YAML")
    }

    /** Plain decimal notation, shortest round-trip digits; YAML has no NaN in our files. */
    fun number(d: Double): String {
        require(d.isFinite()) { "non-finite number in YAML: $d" }
        if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString() + ".0"
        return BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
    }

    private val PLAIN = Regex("^[A-Za-z_/][A-Za-z0-9_ ./()-]*$")
    private val SPECIAL = setOf("true", "false", "yes", "no", "on", "off", "null", "y", "n", "~")

    fun string(s: String): String =
        if (s.isNotEmpty() && PLAIN.matches(s) && s.lowercase() !in SPECIAL && !s.endsWith(' ') && !s.contains(": ")) {
            s
        } else {
            buildString {
                append('"')
                for (c in s) {
                    when {
                        c == '"' -> append("\\\"")
                        c == '\\' -> append("\\\\")
                        c == '\n' -> append("\\n")
                        c.code < 0x20 -> append("\\u%04x".format(c.code))
                        else -> append(c)
                    }
                }
                append('"')
            }
        }
}
