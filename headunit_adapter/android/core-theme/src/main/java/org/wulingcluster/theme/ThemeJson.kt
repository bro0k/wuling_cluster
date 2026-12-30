package org.wulingcluster.theme

import org.json.JSONArray
import org.json.JSONObject

/**
 * Android's JSONTokener accepts extensions and silently replaces duplicate fields. Build the
 * same org.json tree on Android and the JVM, enforcing limits before allocating nested values.
 * Archive byte limits apply separately, before decoding the text.
 */
fun parseThemeJson(text: String): JSONObject = ThemeJsonReader(text).read()

private class ThemeJsonReader(private val text: String) {
    private var position = if (text.startsWith('\uFEFF')) 1 else 0
    private var remainingValues = 200_000

    fun read(): JSONObject {
        val root = value(0)
        whitespace()
        require(root is JSONObject && position == text.length) { "主题 JSON 必须是单个对象" }
        return root
    }

    private fun value(depth: Int): Any {
        require(--remainingValues >= 0) { "主题 JSON 内容过多" }
        whitespace()
        return when (text.getOrNull(position)) {
            '{', '[' -> {
                require(depth < 64) { "主题 JSON 层级超过 64" }
                if (take('{')) readObject(depth + 1) else readArray(depth + 1)
            }
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", JSONObject.NULL)
            else -> number()
        }
    }

    private fun readObject(depth: Int): JSONObject {
        val obj = JSONObject()
        whitespace()
        if (take('}')) return obj
        do {
            require(obj.length() < 1024) { "主题 JSON 对象字段过多" }
            whitespace()
            val key = string()
            require(!obj.has(key)) { "主题 JSON 字段重复" }
            whitespace()
            expect(':')
            obj.put(key, value(depth))
            whitespace()
        } while (take(','))
        expect('}')
        return obj
    }

    private fun readArray(depth: Int): JSONArray {
        expect('[')
        val array = JSONArray()
        whitespace()
        if (take(']')) return array
        do {
            require(array.length() < 1024) { "主题 JSON 数组过长" }
            array.put(value(depth))
            whitespace()
        } while (take(','))
        expect(']')
        return array
    }

    private fun string(): String {
        expect('"')
        val result = StringBuilder()
        var pendingHigh = false
        while (!take('"')) {
            val raw = next()
            require(raw >= ' ') { "主题 JSON 字符串包含控制符" }
            val c = if (raw == '\\') escaped() else raw
            require(c.isLowSurrogate() == pendingHigh) { "主题 JSON 字符编码无效" }
            pendingHigh = c.isHighSurrogate()
            require(result.length < 65_536) { "主题 JSON 字符串过长" }
            result.append(c)
        }
        require(!pendingHigh) { "主题 JSON 字符编码无效" }
        return result.toString()
    }

    private fun escaped(): Char = when (val c = next()) {
        '"', '\\', '/' -> c
        'b' -> '\b'
        'f' -> '\u000C'
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        'u' -> {
            var code = 0
            repeat(4) {
                val hex = next()
                require(hex <= '\u007F') { "主题 JSON 转义无效" }
                code = code * 16 + (hex.digitToIntOrNull(16) ?: invalid())
            }
            code.toChar()
        }
        else -> invalid()
    }

    private fun number(): Number {
        val start = position
        while (position < text.length && text[position] in "-+.eE0123456789") {
            require(position - start < 64) { "主题 JSON 数字过长" }
            position++
        }
        val token = text.substring(start, position)
        if (!NUMBER.matches(token)) invalid()
        if (token.none { it in ".eE" }) return token.toIntOrNull() ?: token.toLongOrNull() ?: invalid()
        return token.toDoubleOrNull()?.takeIf { it.isFinite() } ?: invalid()
    }

    private fun literal(token: String, result: Any): Any {
        if (!text.startsWith(token, position)) invalid()
        position += token.length
        return result
    }

    private fun whitespace() {
        while (position < text.length && text[position] in " \n\r\t") position++
    }

    private fun next() = text.getOrNull(position++) ?: invalid()

    private fun take(c: Char): Boolean {
        if (text.getOrNull(position) != c) return false
        position++
        return true
    }

    private fun expect(c: Char) {
        if (!take(c)) invalid()
    }

    private fun invalid(): Nothing = throw IllegalArgumentException("主题 JSON 格式无效（位置 $position）")

    private companion object {
        val NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
    }
}
