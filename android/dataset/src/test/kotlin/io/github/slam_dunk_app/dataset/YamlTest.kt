package io.github.slam_dunk_app.dataset

import kotlin.test.Test
import kotlin.test.assertEquals

class YamlTest {
    @Test
    fun `numbers are plain decimals`() {
        assertEquals("0.00003", Yaml.number(3e-5))
        assertEquals("460.0", Yaml.number(460.0))
        assertEquals("-0.0239", Yaml.number(-0.0239))
        assertEquals("1.0E-20".let { "0.00000000000000000001" }, Yaml.number(1e-20))
    }

    @Test
    fun `strings are quoted only when needed`() {
        assertEquals("Google Pixel 9a", Yaml.string("Google Pixel 9a"))
        assertEquals("back ultra-wide (3)", Yaml.string("back ultra-wide (3)"))
        assertEquals("\"\"", Yaml.string(""))
        assertEquals("\"yes\"", Yaml.string("yes"))
        assertEquals("\"1.5\"", Yaml.string("1.5"))
        assertEquals("\"a: b\"", Yaml.string("a: b"))
        assertEquals("\"say \\\"hi\\\"\"", Yaml.string("say \"hi\""))
    }

    @Test
    fun `nested maps and lists of maps are blocks`() {
        val text = Yaml.write(
            mapOf(
                "a" to mapOf("b" to 1, "c" to listOf(1.5, 2.0)),
                "files" to listOf(mapOf("d" to mapOf("n" to 3), "p" to "x")),
                "m" to listOf(listOf(1.0, 0.0), listOf(0.0, 1.0)),
                "e" to emptyMap<String, Any>(),
            ),
        )
        assertEquals(
            """
            a:
              b: 1
              c: [1.5, 2.0]
            files:
            - d:
                n: 3
              p: x
            m:
            - [1.0, 0.0]
            - [0.0, 1.0]
            e: {}

            """.trimIndent(),
            text,
        )
    }
}
