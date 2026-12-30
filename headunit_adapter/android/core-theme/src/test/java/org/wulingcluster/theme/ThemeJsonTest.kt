package org.wulingcluster.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeJsonTest {
    @Test
    fun readsThemeFieldsAndEscapes() {
        val parsed = parseThemeJson(
            "\uFEFF \t" + """{"name":"夜景 \uD83C\uDF03","paths":["a\/b","\"\\\n\t\b\f\r"],""" +
                """ "version":2,"scale":-1.5E+2,"flags":[true,false,null],"meta":{}}""" + "\r\n"
        )
        assertEquals("夜景 🌃", parsed.getString("name"))
        assertEquals("a/b", parsed.getJSONArray("paths").getString(0))
        assertEquals("\"\\\n\t\b\u000C\r", parsed.getJSONArray("paths").getString(1))
        assertEquals(2, parsed.getInt("version"))
        assertEquals(-150.0, parsed.getDouble("scale"), 0.0)
        val flags = parsed.getJSONArray("flags")
        assertTrue(flags.getBoolean(0) && !flags.getBoolean(1) && flags.isNull(2))
        assertEquals(0, parsed.getJSONObject("meta").length())
    }

    @Test
    fun onlyAcceptsUnambiguousObjects() {
        listOf(
            """{"id":null,"\u0069d":"two"}""",
            """{"nodes":[{"x":2,"x":3}]}""",
            """{id:'name'}""",
            """{"a":[1,]}""",
            """{"a":1,}""",
            """{} {}""",
            """{"a":/* note */false}""",
            """{"a":"\uDC00"}""",
            """{"a":"\uD800"}""",
            "{\"a\":\"\n\"}",
            "[]", "null", "",
        ).forEach { input ->
            assertThrows(IllegalArgumentException::class.java) { parseThemeJson(input) }
        }
    }

    @Test
    fun requiresFiniteJsonNumbers() {
        for (value in listOf("NaN", "Infinity", "1e999", ".4", "2.", "1e+", "00", "+1", "0x10")) {
            assertThrows(IllegalArgumentException::class.java) {
                parseThemeJson("""{"x":$value}""")
            }
        }
    }

    @Test
    fun enforcesDepthAndCollectionLimitsAtReadTime() {
        fun nested(n: Int) = "{\"n\":" + "[".repeat(n) + "]".repeat(n) + "}"
        fun list(n: Int) = "{\"n\":[" + "1,".repeat(n - 1) + "1]}"
        parseThemeJson(nested(63))
        assertThrows(IllegalArgumentException::class.java) { parseThemeJson(nested(64)) }
        assertEquals(1024, parseThemeJson(list(1024)).getJSONArray("n").length())
        assertThrows(IllegalArgumentException::class.java) { parseThemeJson(list(1025)) }
        assertThrows(IllegalArgumentException::class.java) {
            parseThemeJson("{\"n\":\"" + "x".repeat(65_537) + "\"}")
        }
    }
}
