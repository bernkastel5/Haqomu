package com.bernkastel5.haqomu.ai

/**
 * Минимальный JSON для модуля ИИ: свой разбор и своя запись.
 *
 * Почему не `org.json`: модуль обязан проверяться на обычной JVM, где Android-классов нет
 * (тот же приём, что в `gloss/BundleJson.kt`). Поддержано ровно то, что нужно протоколам:
 * объекты, массивы, строки (включая escape `\uXXXX`), числа, `true`/`false`/`null`.
 * Глубина вложенности ограничена, чтобы битый ответ не переполнил стек.
 */
object Json {

    class ParseException(message: String) : Exception(message)

    private const val MAX_DEPTH = 64

    /** Разобранное значение: Map, List, String, Double, Boolean или null. */
    fun parse(text: String): Any? {
        val parser = Parser(text)
        parser.skipSpace()
        val value = parser.readValue(0)
        parser.skipSpace()
        if (!parser.atEnd()) throw ParseException("лишние символы в позиции ${parser.position}")
        return value
    }

    /** Запись значения в JSON. Арабский текст остаётся как есть (UTF-8). */
    fun write(value: Any?): String {
        val out = StringBuilder()
        writeValue(out, value)
        return out.toString()
    }

    private fun writeValue(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long -> out.append(value.toString())
            is Float, is Double -> {
                val d = (value as Number).toDouble()
                if (!d.isInfinite() && !d.isNaN() && d == Math.floor(d)) {
                    out.append(d.toLong().toString())
                } else {
                    out.append(d.toString())
                }
            }
            is String -> writeString(out, value)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(out, k?.toString() ?: "")
                    out.append(':')
                    writeValue(out, v)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    writeValue(out, item)
                }
                out.append(']')
            }
            else -> writeString(out, value.toString())
        }
    }

    private fun writeString(out: StringBuilder, text: String) {
        out.append('"')
        for (c in text) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c < ' ') {
                    out.append("\\u")
                    out.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(c)
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        var position = 0
            private set

        fun atEnd(): Boolean = position >= text.length

        fun skipSpace() {
            while (position < text.length) {
                val c = text[position]
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') position++ else break
            }
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw ParseException("слишком глубокая вложенность")
            skipSpace()
            if (atEnd()) throw ParseException("неожиданный конец текста")
            return when (val c = text[position]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> {
                    expectWord("true")
                    true
                }
                'f' -> {
                    expectWord("false")
                    false
                }
                'n' -> {
                    expectWord("null")
                    null
                }
                else -> if (c == '-' || c.isDigit()) readNumber() else throw ParseException("неожиданный символ '$c' в позиции $position")
            }
        }

        private fun expectWord(word: String) {
            if (!text.startsWith(word, position)) throw ParseException("ожидалось $word в позиции $position")
            position += word.length
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            position++
            val map = LinkedHashMap<String, Any?>()
            skipSpace()
            if (!atEnd() && text[position] == '}') {
                position++
                return map
            }
            while (true) {
                skipSpace()
                if (atEnd() || text[position] != '"') throw ParseException("ожидался ключ в позиции $position")
                val key = readString()
                skipSpace()
                if (atEnd() || text[position] != ':') throw ParseException("ожидалось : в позиции $position")
                position++
                map[key] = readValue(depth + 1)
                skipSpace()
                if (atEnd()) throw ParseException("неожиданный конец объекта")
                when (text[position]) {
                    ',' -> {
                        position++
                        continue
                    }
                    '}' -> {
                        position++
                        return map
                    }
                    else -> throw ParseException("ожидалось , или } в позиции $position")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            position++
            val list = ArrayList<Any?>()
            skipSpace()
            if (!atEnd() && text[position] == ']') {
                position++
                return list
            }
            while (true) {
                list += readValue(depth + 1)
                skipSpace()
                if (atEnd()) throw ParseException("неожиданный конец массива")
                when (text[position]) {
                    ',' -> {
                        position++
                        continue
                    }
                    ']' -> {
                        position++
                        return list
                    }
                    else -> throw ParseException("ожидалось , или ] в позиции $position")
                }
            }
        }

        private fun readString(): String {
            position++
            val out = StringBuilder()
            while (true) {
                if (atEnd()) throw ParseException("незакрытая строка")
                val c = text[position++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd()) throw ParseException("незакрытый escape")
                        when (val e = text[position++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (position + 4 > text.length) throw ParseException("обрыв \\u в позиции $position")
                                val hex = text.substring(position, position + 4)
                                val code = hex.toIntOrNull(16) ?: throw ParseException("плохой \\u$hex")
                                out.append(code.toChar())
                                position += 4
                            }
                            else -> throw ParseException("неизвестный escape \\$e")
                        }
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun readNumber(): Double {
            val start = position
            if (text[position] == '-') position++
            while (position < text.length && text[position].isDigit()) position++
            if (position < text.length && text[position] == '.') {
                position++
                while (position < text.length && text[position].isDigit()) position++
            }
            if (position < text.length && (text[position] == 'e' || text[position] == 'E')) {
                position++
                if (position < text.length && (text[position] == '+' || text[position] == '-')) position++
                while (position < text.length && text[position].isDigit()) position++
            }
            val raw = text.substring(start, position)
            return raw.toDoubleOrNull() ?: throw ParseException("плохое число $raw")
        }
    }
}
