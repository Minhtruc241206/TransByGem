package com.example.dichthuatgem.gemini

sealed interface JsonVal {
    data class Obj(val entries: Map<String, JsonVal>) : JsonVal {
        operator fun get(key: String): JsonVal? = entries[key]
        fun str(key: String): String? = (entries[key] as? Str)?.value
        fun bool(key: String): Boolean? = (entries[key] as? Bool)?.value
        fun arr(key: String): List<JsonVal>? = (entries[key] as? Arr)?.items
        fun obj(key: String): Obj? = entries[key] as? Obj
    }

    data class Arr(val items: List<JsonVal>) : JsonVal
    data class Str(val value: String) : JsonVal
    data class Num(val value: Double) : JsonVal {
        fun toInt(): Int = value.toInt()
    }
    data class Bool(val value: Boolean) : JsonVal
    data object Null : JsonVal
}

object SimpleJson {

    fun escape(raw: String): String = buildString(raw.length + 16) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    fun parse(input: String): JsonVal = Parser(input).parseRoot()

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseRoot(): JsonVal {
            skipWs()
            return parseValue()
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun parseValue(): JsonVal {
            skipWs()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val c = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonVal.Str(parseString())
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                else -> if (c == '-' || c.isDigit()) parseNumber()
                else throw IllegalArgumentException("Unexpected JSON char '$c' at $pos")
            }
        }

        private fun parseObject(): JsonVal.Obj {
            pos++ // '{'
            skipWs()
            val map = LinkedHashMap<String, JsonVal>()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return JsonVal.Obj(map)
            }
            while (pos < src.length) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWs()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    expect('}')
                    break
                }
            }
            return JsonVal.Obj(map)
        }

        private fun parseArray(): JsonVal.Arr {
            pos++ // '['
            skipWs()
            val list = ArrayList<JsonVal>()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return JsonVal.Arr(list)
            }
            while (pos < src.length) {
                list.add(parseValue())
                skipWs()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    expect(']')
                    break
                }
            }
            return JsonVal.Arr(list)
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (pos >= src.length) break
                    when (val esc = src[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = src.substring(pos, (pos + 4).coerceAtMost(src.length))
                            pos += hex.length
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseBoolean(): JsonVal.Bool {
            return if (src.startsWith("true", pos)) {
                pos += 4
                JsonVal.Bool(true)
            } else if (src.startsWith("false", pos)) {
                pos += 5
                JsonVal.Bool(false)
            } else {
                throw IllegalArgumentException("Invalid boolean at $pos")
            }
        }

        private fun parseNull(): JsonVal.Null {
            if (src.startsWith("null", pos)) {
                pos += 4
                return JsonVal.Null
            }
            throw IllegalArgumentException("Invalid null at $pos")
        }

        private fun parseNumber(): JsonVal.Num {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && (src[pos].isDigit() || src[pos] in ".eE+-")) {
                pos++
            }
            val num = src.substring(start, pos).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid number at $start")
            return JsonVal.Num(num)
        }

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos++
        }
    }
}
