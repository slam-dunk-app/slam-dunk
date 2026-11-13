import groovy.json.JsonSlurper
import java.io.File
import kotlin.math.roundToInt

/**
 * Reads design/tokens.json (W3C Design Tokens Format 2025.10, the subset the design uses) and
 * resolves it to canonical values, like design/src/tokens/dtcg.ts: colours as "#rrggbbaa",
 * dimensions as px (dp) numbers, durations as ms numbers. Throws on anything malformed.
 */
class DesignTokens(file: File) {
    sealed interface Value

    data class Color(val hex: String) : Value

    data class Number(val value: Double) : Value

    data class Text(val value: String) : Value

    data class Bezier(val values: List<Double>) : Value

    data class Composite(val type: String, val fields: LinkedHashMap<String, Value>) : Value

    class Token(val path: String, val type: String, val value: Value, val description: String?)

    private class Raw(val type: String, val value: Any?, val description: String?)

    val tokens: List<Token>

    init {
        @Suppress("UNCHECKED_CAST")
        val document = JsonSlurper().parse(file) as Map<String, Any?>
        val raw = LinkedHashMap<String, Raw>()
        collect(document, "", null, raw)
        val resolved = HashMap<String, Token>()
        val resolving = HashSet<String>()
        fun resolve(path: String, expected: String?, from: String): Token {
            resolved[path]?.let { return check(it, expected, from) }
            val r = raw[path] ?: fail(from, "alias to unknown token {$path}")
            if (!resolving.add(path)) fail(from, "alias cycle through {$path}")
            val value = canonical(r.type, r.value, path) { p, t -> resolve(p, t, path).value }
            resolving.remove(path)
            return Token(path, r.type, value, r.description).also { resolved[path] = it }.let { check(it, expected, from) }
        }
        tokens = raw.keys.map { resolve(it, null, it) }
    }

    private fun check(t: Token, expected: String?, from: String): Token {
        if (expected != null && t.type != expected) fail(from, "alias points to a ${t.type} token, expected $expected")
        return t
    }

    private fun fail(path: String, message: String): Nothing = throw IllegalArgumentException("tokens.json: ${path.ifEmpty { "(root)" }}: $message")

    @Suppress("UNCHECKED_CAST")
    private fun collect(node: Map<String, Any?>, path: String, inherited: String?, out: MutableMap<String, Raw>) {
        val own = node["\$type"] as String?
        if (own != null && own !in TYPES) fail(path, "unsupported \$type $own")
        val type = own ?: inherited
        if ("\$value" in node) {
            for (key in node.keys) if (key !in TOKEN_PROPERTIES) fail(path, "unexpected property \"$key\"")
            out[path] = Raw(type ?: fail(path, "token without \$type"), node["\$value"], node["\$description"] as String?)
            return
        }
        for ((key, child) in node) {
            if (key.startsWith("$")) {
                if (key !in GROUP_PROPERTIES) fail(path, "unexpected property \"$key\"")
                continue
            }
            val childPath = if (path.isEmpty()) key else "$path.$key"
            if (!Regex("^[A-Za-z][A-Za-z0-9]*$").matches(key)) fail(childPath, "names must be identifiers")
            val map = child as? Map<String, Any?> ?: fail(childPath, "expected a token or a group")
            collect(map, childPath, type, out)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun canonical(type: String, value: Any?, path: String, lookup: (String, String) -> Value): Value {
        if (value is String) {
            Regex("^\\{([^{}]+)\\}$").find(value)?.let { return lookup(it.groupValues[1], type) }
        }
        fun sub(t: String, field: String): Value {
            val map = value as? Map<String, Any?> ?: fail(path, "expected an object")
            return canonical(t, map[field] ?: fail(path, "missing $field"), "$path.$field", lookup)
        }
        fun fields(names: List<String>): LinkedHashMap<String, Value>? = null.also {
            val map = value as? Map<String, Any?> ?: fail(path, "expected an object")
            for (k in map.keys) if (k !in names) fail(path, "unexpected field \"$k\"")
        }
        return when (type) {
            "color" -> color(value, path)
            "dimension" -> Number(measure(value, path, mapOf("px" to 1.0)))
            "duration" -> Number(measure(value, path, mapOf("ms" to 1.0, "s" to 1000.0)))
            "number" -> Number(finite(value, path))
            "fontFamily" -> Text((value as? String)?.takeIf { it.isNotEmpty() } ?: fail(path, "fontFamily must be a non-empty string"))
            "fontWeight" -> Number(finite(value, path).also { if (it < 1 || it > 1000) fail(path, "fontWeight must be 1-1000") })
            "cubicBezier" -> {
                val list = (value as? List<Any?>)?.takeIf { it.size == 4 } ?: fail(path, "cubicBezier must be [x1, y1, x2, y2]")
                val v = list.map { finite(it, path) }
                if (v[0] !in 0.0..1.0 || v[2] !in 0.0..1.0) fail(path, "x1 and x2 must be 0-1")
                Bezier(v)
            }
            "transition" -> {
                fields(listOf("duration", "delay", "timingFunction"))
                Composite(type, linkedMapOf("duration" to sub("duration", "duration"), "delay" to sub("duration", "delay"), "timingFunction" to sub("cubicBezier", "timingFunction")))
            }
            "shadow" -> {
                fields(listOf("color", "offsetX", "offsetY", "blur", "spread"))
                Composite(type, linkedMapOf("color" to sub("color", "color"), "offsetX" to sub("dimension", "offsetX"), "offsetY" to sub("dimension", "offsetY"), "blur" to sub("dimension", "blur"), "spread" to sub("dimension", "spread")))
            }
            "typography" -> {
                fields(listOf("fontFamily", "fontSize", "fontWeight", "letterSpacing", "lineHeight"))
                Composite(type, linkedMapOf("fontFamily" to sub("fontFamily", "fontFamily"), "fontSize" to sub("dimension", "fontSize"), "fontWeight" to sub("fontWeight", "fontWeight"), "letterSpacing" to sub("dimension", "letterSpacing"), "lineHeight" to sub("number", "lineHeight")))
            }
            else -> fail(path, "unsupported type $type")
        }
    }

    private fun finite(v: Any?, path: String): Double {
        val d = (v as? kotlin.Number)?.toDouble() ?: fail(path, "expected a finite number")
        if (!d.isFinite()) fail(path, "expected a finite number")
        return d
    }

    @Suppress("UNCHECKED_CAST")
    private fun measure(v: Any?, path: String, units: Map<String, Double>): Double {
        val map = v as? Map<String, Any?> ?: fail(path, "expected an object")
        for (k in map.keys) if (k != "value" && k != "unit") fail(path, "unexpected field \"$k\"")
        val factor = units[map["unit"] as? String] ?: fail(path, "unit must be one of ${units.keys.joinToString()}")
        return finite(map["value"], path) * factor
    }

    @Suppress("UNCHECKED_CAST")
    private fun color(v: Any?, path: String): Color {
        val map = v as? Map<String, Any?> ?: fail(path, "expected an object")
        for (k in map.keys) if (k !in listOf("colorSpace", "components", "alpha", "hex")) fail(path, "unexpected field \"$k\"")
        if (map["colorSpace"] != "srgb") fail(path, "only the \"srgb\" colour space is used")
        val c = (map["components"] as? List<Any?>)?.takeIf { it.size == 3 } ?: fail(path, "components must be [r, g, b]")
        val rgb = c.map { finite(it, path) }
        val alpha = if ("alpha" in map) finite(map["alpha"], path) else 1.0
        if ((rgb + alpha).any { it < 0 || it > 1 }) fail(path, "components and alpha must be 0-1")
        fun byte(u: Double) = "%02x".format((u * 255).roundToInt())
        val hex = "#" + rgb.joinToString("") { byte(it) }
        (map["hex"] as String?)?.let { if (it.lowercase() != hex) fail(path, "hex $it doesn't match components ($hex)") }
        return Color(hex + byte(alpha))
    }

    companion object {
        val TYPES = setOf("color", "dimension", "duration", "number", "fontFamily", "fontWeight", "cubicBezier", "transition", "shadow", "typography")
        val GROUP_PROPERTIES = setOf("\$type", "\$description", "\$extensions")
        val TOKEN_PROPERTIES = setOf("\$value", "\$type", "\$description", "\$extensions")
    }
}
