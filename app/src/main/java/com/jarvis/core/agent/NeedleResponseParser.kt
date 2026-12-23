package com.jarvis.core.agent

/**
 * Pure-Kotlin JSON parser/serializer (zero Android/org.json dependency) so
 * Needle 3 parsing and tool execution stay 100% unit-testable on the JVM.
 */
internal object MiniJson {
    fun parseObject(input: String): Map<String, Any?>? {
        val parsed = try {
            Parser(input).parseValue()
        } catch (_: IllegalArgumentException) {
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return parsed as? Map<String, Any?>
    }

    fun stringify(value: Any?): String = when (value) {
        null -> "null"
        is String -> buildString {
            append('"')
            for (c in value) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(c)
                }
            }
            append('"')
        }
        is Boolean, is Number -> value.toString()
        is Map<*, *> -> value.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
            "${stringify(k.toString())}:${stringify(v)}"
        }
        is List<*> -> value.joinToString(prefix = "[", postfix = "]", separator = ",") { stringify(it) }
        else -> stringify(value.toString())
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') {
                    throw IllegalArgumentException("Expected object key at $pos")
                }
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' at $pos")
                }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        val esc = src[pos++]
                        when (esc) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Bad unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: '?')
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("Bad number: $token")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Bad number: $token")
            }
        }

        private fun expectLiteral(literal: String, result: Any?): Any? {
            if (!src.startsWith(literal, pos)) {
                throw IllegalArgumentException("Expected '$literal' at $pos")
            }
            pos += literal.length
            return result
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}

/**
 * Parses raw JSON emitted by Cactus Needle 3 (cactus_complete) into a [RouterResponse].
 * Handles missing confidence safely (defaults to 0.50 -> confirmation gate, never blind auto-execute).
 */
object NeedleResponseParser {
    private const val DEFAULT_MISSING_CONFIDENCE = 0.50

    fun parse(rawOutput: String): RouterResponse {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) {
            return RouterResponse(emptyList(), 0.0, rawOutput)
        }

        val root = MiniJson.parseObject(trimmed)
            ?: return RouterResponse(emptyList(), 0.0, rawOutput)

        // Native error payloads always fall back with zero confidence.
        // Note: Needle 3 success envelopes include "error_code": null.
        if (root["error_code"] != null || root["ok"] == false || root["success"] == false) {
            return RouterResponse(emptyList(), 0.0, rawOutput)
        }

        val callsRaw = (root["function_calls"] ?: root["tool_calls"]) as? List<*>
        val parsedCalls = callsRaw?.mapNotNull(::parseToolCall).orEmpty()

        val explicitConfidence = extractConfidence(root)
        val confidence = when {
            explicitConfidence != null -> explicitConfidence.coerceIn(0.0, 1.0)
            parsedCalls.isNotEmpty() -> DEFAULT_MISSING_CONFIDENCE
            else -> 0.0
        }

        return RouterResponse(
            functionCalls = parsedCalls,
            confidence = confidence,
            raw = rawOutput
        )
    }

    private fun parseToolCall(entry: Any?): ToolCall? {
        val obj = entry as? Map<*, *> ?: return null
        val name = (obj["name"] as? String)?.trim().orEmpty()
        if (name.isEmpty()) return null

        val rawArgs = obj["arguments"] ?: obj["args"]
        val argsJson = when (rawArgs) {
            null -> "{}"
            is String -> rawArgs.trim().ifEmpty { "{}" }
            is Map<*, *> -> MiniJson.stringify(rawArgs)
            else -> "{}"
        }
        return ToolCall(name = name, argsJson = argsJson)
    }

    private fun extractConfidence(root: Map<String, Any?>): Double? {
        val raw = root["confidence"] ?: root["score"] ?: return null
        return when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.toDoubleOrNull()
            else -> null
        }
    }
}
