package com.tkleisas.athina.speech.core

/**
 * Splits long text into chunks of at most [maxLen] characters, keeping paragraphs
 * and sentences together where possible, so TTS models stay within comfortable
 * input lengths.
 */
object TextChunker {
    fun chunk(input: String, maxLen: Int = 300): List<String> {
        val limit = maxLen.coerceAtLeast(40)
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= limit) return listOf(trimmed)

        val chunks = mutableListOf<String>()
        val paragraphs = trimmed.split(Regex("\\n\\s*\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
        for (paragraph in if (paragraphs.isEmpty()) listOf(trimmed) else paragraphs) {
            val sentences = splitSentences(paragraph)
            val buffer = StringBuilder()
            for (sentence in sentences) {
                val clean = sentence.trim()
                if (clean.isEmpty()) continue
                val candidateLength = if (buffer.isEmpty()) clean.length else buffer.length + 1 + clean.length
                if (candidateLength <= limit) {
                    if (buffer.isNotEmpty()) buffer.append(' ')
                    buffer.append(clean)
                } else {
                    if (buffer.isNotEmpty()) {
                        chunks += buffer.toString()
                        buffer.clear()
                    }
                    if (clean.length <= limit) buffer.append(clean) else chunks += splitLong(clean, limit)
                }
            }
            if (buffer.isNotEmpty()) chunks += buffer.toString()
        }
        return chunks.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private val sentenceBoundary = Regex(
        "(?<!Mr\\.)(?<!Mrs\\.)(?<!Ms\\.)(?<!Dr\\.)(?<!Prof\\.)(?<!Sr\\.)(?<!Jr\\.)(?<!Ph\\.D\\.)" +
            "(?<!etc\\.)(?<!e\\.g\\.)(?<!i\\.e\\.)(?<!vs\\.)(?<!Inc\\.)(?<!Ltd\\.)(?<!Co\\.)" +
            "(?<!Corp\\.)(?<!St\\.)(?<!Ave\\.)(?<!Blvd\\.)(?<!\\b[A-Z]\\.)(?<=[.!?;\u2026])\\s+",
    )

    private fun splitSentences(paragraph: String): List<String> {
        val parts = paragraph.split(sentenceBoundary)
        if (parts.size > 1) return parts
        return paragraph.replace('\u037e', ';').replace('\u0387', '\u00b7')
            .split(Regex("(?<=[.!?;\\u2026\\u00b7])\\s*"))
            .filter { it.isNotBlank() }
    }

    private fun splitLong(sentence: String, limit: Int): List<String> {
        if (sentence.length <= limit) return listOf(sentence)
        val pieces = mutableListOf<String>()
        val buffer = StringBuilder()
        for (ch in sentence) {
            buffer.append(ch)
            if (ch in ",;:-" && buffer.length >= limit / 2) {
                val piece = buffer.toString().trim()
                if (piece.isNotEmpty()) pieces += piece
                buffer.clear()
            }
        }
        if (buffer.isNotEmpty()) {
            val piece = buffer.toString().trim()
            if (piece.isNotEmpty()) pieces += piece
        }
        val result = mutableListOf<String>()
        for (piece in if (pieces.isEmpty()) listOf(sentence) else pieces) {
            if (piece.length <= limit) {
                result += piece
            } else {
                var start = 0
                while (start < piece.length) {
                    var end = (start + limit).coerceAtMost(piece.length)
                    if (end < piece.length) {
                        val space = piece.lastIndexOf(' ', end)
                        if (space > start) end = space
                    }
                    val part = piece.substring(start, end).trim()
                    if (part.isNotEmpty()) result += part
                    start = end
                    while (start < piece.length && piece[start] == ' ') start++
                }
            }
        }
        return result
    }
}
