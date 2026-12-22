package io.github.slam_dunk_app.core

import io.github.slam_dunk_app.core.tokens.Tokens
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Conformance check 1 of design/README.md: the generated tokens, turned back into the canonical
 * form, equal what the design's own resolver writes (npm run tokens → out/tokens.canonical.json).
 */
class TokensTest {
    @Test
    fun `generated tokens match the design's canonical tokens`() {
        val file = TestSupport.design.resolve("out/tokens.canonical.json")
        if (!file.isFile) {
            // Write it with the design's tooling, where Node is installed.
            val ok = runCatching {
                ProcessBuilder("npm", "run", "--silent", "tokens").directory(TestSupport.design).inheritIO().start().waitFor(5, TimeUnit.MINUTES)
            }.getOrDefault(false)
            assumeTrue(ok && file.isFile, "design/out/tokens.canonical.json missing and Node unavailable")
        }
        val expected = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals(expected.keys.toList(), Tokens.canonical.keys.toList(), "same tokens, same order")
        for ((path, value) in Tokens.canonical) assertSame(expected.getValue(path), value, path)
    }

    private fun assertSame(json: JsonElement, value: Any, path: String) {
        when (value) {
            is String -> assertEquals((json as JsonPrimitive).content, value, path)
            is Double -> assertEquals((json as JsonPrimitive).double, value, 1e-12, path)
            is List<*> -> {
                val array = json as JsonArray
                assertEquals(array.size, value.size, path)
                value.forEachIndexed { i, v -> assertSame(array[i], v!!, "$path[$i]") }
            }
            is Map<*, *> -> {
                val obj = json as JsonObject
                assertEquals(obj.keys, value.keys.map { it as String }.toSet(), path)
                for ((k, v) in value) assertSame(obj.getValue(k as String), v!!, "$path.$k")
            }
            else -> error("$path: unexpected ${value::class}")
        }
    }
}
