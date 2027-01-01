package com.example.util

import java.util.regex.Pattern

/**
 * Pure, eval-free Dean Edwards Packer unpacker (`eval(function(p,a,c,k,e,d|r)...)`).
 * Decodes all packed blocks in a script, unescapes string literals, and supports base 2..95.
 */
object JsUnpacker {

    private val PACKER_SIGNATURE = Pattern.compile(
        """eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[dr]\s*\)""",
        Pattern.CASE_INSENSITIVE
    )

    private val PACKER_REGEX = Pattern.compile(
        """\}\s*\(\s*(['"])((?:\\.|(?!\1)[\s\S])*?)\1\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(['"])((?:\\.|(?!\5)[\s\S])*?)\5\s*\.\s*split\s*\(\s*['"]\|['"]\s*\)""",
        Pattern.DOTALL
    )

    private val BASE95_ALPHABET = (32..126).map { it.toChar() }.joinToString("")
    private val WORD_PATTERN = Pattern.compile("""\b[0-9a-zA-Z]+\b""")
    private val BASE95_TOKEN_PATTERN = Pattern.compile("""[^\s"'`:,;(){}\[\]=+.,<>?!|]+""")

    fun isPacked(script: String): Boolean {
        return PACKER_SIGNATURE.matcher(script).find()
    }

    /**
     * Unpacks all packed JavaScript blocks present, or returns the original script when none match.
     */
    fun unpack(script: String): String {
        if (!isPacked(script)) return script

        val matcher = PACKER_REGEX.matcher(script)
        val unpackedBlocks = mutableListOf<String>()

        while (matcher.find()) {
            val payloadQuote = matcher.group(1)?.firstOrNull() ?: '\''
            val rawPayload = matcher.group(2) ?: continue
            val radix = matcher.group(3)?.toIntOrNull() ?: continue
            val count = matcher.group(4)?.toIntOrNull() ?: continue
            val keysQuote = matcher.group(5)?.firstOrNull() ?: '\''
            val rawKeys = matcher.group(6) ?: ""
            if (radix < 2 || radix > 95) continue

            val payload = unescapeJsLiteral(rawPayload, payloadQuote)
            val keywords = unescapeJsLiteral(rawKeys, keysQuote).split("|")

            val decoded = runCatching {
                val pattern = if (radix <= 62) WORD_PATTERN else BASE95_TOKEN_PATTERN
                val wordMatcher = pattern.matcher(payload)
                val sb = StringBuffer()
                while (wordMatcher.find()) {
                    val word = wordMatcher.group()
                    val index = unbase(word, radix)
                    if (index in keywords.indices && index < count) {
                        val replacement = keywords[index]
                        if (replacement.isNotEmpty()) {
                            wordMatcher.appendReplacement(sb, quoteReplacement(replacement))
                            continue
                        }
                    }
                    wordMatcher.appendReplacement(sb, quoteReplacement(word))
                }
                wordMatcher.appendTail(sb)
                sb.toString()
            }.getOrNull()

            if (!decoded.isNullOrBlank()) {
                unpackedBlocks.add(decoded)
            }
        }

        return if (unpackedBlocks.isNotEmpty()) unpackedBlocks.joinToString("\n") else script
    }

    private fun unescapeJsLiteral(value: String, quote: Char): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                val next = value[i + 1]
                when (next) {
                    quote, '\\', '/', '\'', '"' -> { sb.append(next); i += 2; continue }
                    'n' -> { sb.append('\n'); i += 2; continue }
                    'r' -> { sb.append('\r'); i += 2; continue }
                    't' -> { sb.append('\t'); i += 2; continue }
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun unbase(str: String, radix: Int): Int {
        if (radix in 2..62) {
            var result = 0
            for (c in str) {
                val digit = when (c) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'z' -> c - 'a' + 10
                    in 'A'..'Z' -> c - 'A' + 36
                    else -> return -1
                }
                if (digit >= radix) return -1
                result = result * radix + digit
            }
            return result
        }
        if (radix in 63..95) {
            var result = 0
            for (c in str) {
                val digit = BASE95_ALPHABET.indexOf(c)
                if (digit < 0 || digit >= radix) return -1
                result = result * radix + digit
            }
            return result
        }
        return -1
    }

    private fun quoteReplacement(s: String): String {
        return s.replace("\\", "\\\\").replace("$", "\\$")
    }
}
