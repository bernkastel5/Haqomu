package com.bernkastel5.haqomu.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Свой JSON: разбор ответов провайдеров и сборка тел запросов. Проверяются
 * экранирование, юникод, числа, вложенность и отказ на битом вводе.
 */
class AiJsonTest {

    @Test
    fun parsesObjectsArraysAndScalars() {
        val value = Json.parse("""{"a":1,"b":[true,false,null,"x"],"c":{"d":-2.5e1}}""")
        val map = value as Map<*, *>
        assertEquals(1.0, map["a"])
        assertEquals(listOf(true, false, null, "x"), map["b"])
        val c = map["c"] as Map<*, *>
        assertEquals(-25.0, c["d"])
    }

    @Test
    fun parsesEscapesAndUnicode() {
        val text = """{"w":"\u0627\u0644\u0643\u062A\u0627\u0628\n\t\"x\"\\"}"""
        val map = Json.parse(text) as Map<*, *>
        assertEquals("الكتاب\n\t\"x\"\\", map["w"])
    }

    @Test
    fun parsesArabicRaw() {
        val map = Json.parse("""{"word":"كتاب","line":"هذا كتاب" }""") as Map<*, *>
        assertEquals("كتاب", map["word"])
        assertEquals("هذا كتاب", map["line"])
    }

    @Test
    fun keepsKeyOrderOnWrite() {
        val map = LinkedHashMap<String, Any?>()
        map["b"] = 1
        map["a"] = "x"
        assertEquals("""{"b":1,"a":"x"}""", Json.write(map))
    }

    @Test
    fun writesWholeNumbersWithoutFraction() {
        val map = LinkedHashMap<String, Any?>()
        map["i"] = 256
        map["d"] = 100.0
        map["f"] = 0.5
        map["b"] = true
        map["n"] = null
        map["arr"] = listOf(1, 2)
        assertEquals("""{"i":256,"d":100,"f":0.5,"b":true,"n":null,"arr":[1,2]}""", Json.write(map))
    }

    @Test
    fun escapesControlCharacters() {
        assertEquals("\"a\\nb\\\"c\\\\d\"", Json.write("a\nb\"c\\d"))
        assertEquals("\"\\u0001\"", Json.write("\u0001"))
    }

    @Test
    fun writesArabicWithoutEscaping() {
        assertEquals("\"كتاب\"", Json.write("كتاب"))
    }

    @Test
    fun rejectsGarbage() {
        val bad = listOf("", "  ", "{", "{\"a\":}", "[1,]", "\"unterminated", "nul", "{} extra", "[1,2")
        for (text in bad) {
            var failed = false
            try {
                Json.parse(text)
            } catch (_: Json.ParseException) {
                failed = true
            }
            assertTrue("должен отвергнуть: $text", failed)
        }
    }

    @Test
    fun rejectsTooDeepNesting() {
        val deep = "{".repeat(80) + "}".repeat(80)
        var failed = false
        try {
            Json.parse(deep)
        } catch (_: Json.ParseException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun roundTripKeepsValues() {
        val original = LinkedHashMap<String, Any?>()
        original["word"] = "ذَهَبَ"
        original["line"] = "line with \"quotes\" and \\slash"
        original["n"] = 3
        val parsed = Json.parse(Json.write(original)) as Map<*, *>
        assertEquals("ذَهَبَ", parsed["word"])
        assertEquals("line with \"quotes\" and \\slash", parsed["line"])
        assertEquals(3.0, parsed["n"])
    }

    @Test
    fun parseEmptyObject() {
        val map = Json.parse("{}") as Map<*, *>
        assertTrue(map.isEmpty())
        assertNull(Json.parse("null"))
    }
}
