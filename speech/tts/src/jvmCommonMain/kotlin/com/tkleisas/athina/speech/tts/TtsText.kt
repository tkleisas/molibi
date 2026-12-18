package com.tkleisas.athina.speech.tts

import java.text.Normalizer
import java.util.Locale

/**
 * Text handling for Supertonic 3: preprocessing is a faithful port of the
 * reference `helper.py` (NFKD, emoji/symbol cleanup, punctuation spacing,
 * `<lang>...</lang>` language tags), followed by the unicode indexer tokenizer.
 */
internal object TtsText {
    val LANGUAGES = listOf(
        "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr",
        "hu", "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
    )

    fun normalizeForModel(input: String, lang: String): String {
        val code = lang.trim().lowercase(Locale.ROOT)
        val language = if (code in LANGUAGES) code else "en"
        var text = Normalizer.normalize(input, Normalizer.Form.NFKD)
        text = removeEmojis(text)

        val replacements = mapOf(
            "\u2013" to "-", "\u2011" to "-", "\u2014" to "-", "_" to " ",
            "\u201c" to "\"", "\u201d" to "\"", "\u2018" to "'", "\u2019" to "'",
            "\u00b4" to "'", "`" to "'", "[" to " ", "]" to " ", "|" to " ",
            "/" to " ", "#" to " ", "\u2192" to " ", "\u2190" to " ",
        )
        for ((from, to) in replacements) text = text.replace(from, to)
        for (symbol in listOf("\u2665", "\u2606", "\u2661", "\u00a9", "\\")) {
            text = text.replace(symbol, "")
        }
        text = text.replace("@", " at ")
            .replace("e.g.,", "for example, ")
            .replace("i.e.,", "that is, ")

        text = text.replace(" ,", ",")
            .replace(" .", ".")
            .replace(" !", "!")
            .replace(" ?", "?")
            .replace(" ;", ";")
            .replace(" :", ":")
            .replace(" '", "'")
        while (text.contains("\"\"")) text = text.replace("\"\"", "\"")
        while (text.contains("''")) text = text.replace("''", "'")
        text = text.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return ""
        if (!text.endsWithSentencePunctuation()) text += "."
        return "<$language>$text</$language>"
    }

    private fun removeEmojis(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val count = Character.charCount(cp)
            if (!isEmojiCodePoint(cp)) out.appendCodePoint(cp)
            i += count
        }
        return out.toString()
    }

    private fun isEmojiCodePoint(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F || cp in 0x1F300..0x1F5FF || cp in 0x1F680..0x1F6FF ||
            cp in 0x1F700..0x1F77F || cp in 0x1F780..0x1F7FF || cp in 0x1F800..0x1F8FF ||
            cp in 0x1F900..0x1F9FF || cp in 0x1FA00..0x1FA6F || cp in 0x1FA70..0x1FAFF ||
            cp in 0x2600..0x26FF || cp in 0x2700..0x27BF || cp in 0x1F1E6..0x1F1FF

    private fun String.endsWithSentencePunctuation(): Boolean {
        val last = lastOrNull() ?: return false
        return last in ".!?;:,'\"')]}…。」』】〉》›»"
    }

    fun tokenize(processed: String, indexer: IntArray): LongArray {
        val tokens = ArrayList<Long>(processed.length)
        for (ch in processed) {
            val code = ch.code
            if (code in indexer.indices) {
                val id = indexer[code]
                if (id >= 0) tokens += id.toLong()
            }
        }
        return tokens.toLongArray()
    }
}
