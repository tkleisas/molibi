package gr.molibi.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPInputStream

data class LexiconSense(val gloss: String, val examples: List<String>)

data class LexiconEntry(
    val word: String,
    val partOfSpeech: String?,
    val senses: List<LexiconSense>,
    val synonyms: List<String>,
)

interface ILexicon {
    val languageCode: String
    fun lookup(word: String): LexiconEntry?
}

class CombinedLexicon(lexicons: List<ILexicon>) : ILexicon {
    private val lexicons = lexicons.toList()
    override val languageCode: String get() = lexicons.joinToString("+") { it.languageCode }

    override fun lookup(word: String): LexiconEntry? {
        for (lexicon in lexicons) lexicon.lookup(word)?.let { return it }
        return null
    }
}

private fun nfcLowerStripMarks(word: String): String {
    val lower = Grapheme.normalizeNfc(word).lowercase(Locale.ROOT)
    val decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD)
    val builder = StringBuilder(decomposed.length)
    for (c in decomposed) {
        val type = Character.getType(c)
        if (type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
        ) continue
        builder.append(c)
    }
    return builder.toString()
}

/** Greek Wiktionary-derived lexicon (array of word/pos/senses/synonyms, optional .gz). */
class JsonLexicon private constructor(private val entries: Map<String, LexiconEntry>) : ILexicon {
    override val languageCode: String = "el"
    val count: Int get() = entries.size

    override fun lookup(word: String): LexiconEntry? {
        if (word.isEmpty()) return null
        return entries[nfcLowerStripMarks(word)]
    }

    companion object {
        fun loadFromText(json: String): JsonLexicon {
            val entries = HashMap<String, LexiconEntry>()
            val root = Json.parseToJsonElement(json).jsonArray
            for (element in root) {
                val obj = element.jsonObject
                val word = obj["word"]?.jsonPrimitive?.contentOrNull ?: continue
                if (word.isEmpty()) continue
                val pos = obj["pos"]?.jsonPrimitive?.contentOrNull
                val senses = obj["senses"]?.jsonArray?.map { sense ->
                    val s = sense.jsonObject
                    LexiconSense(
                        gloss = s["gloss"]?.jsonPrimitive?.contentOrNull ?: "",
                        examples = s["examples"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList(),
                    )
                } ?: emptyList()
                val synonyms = obj["synonyms"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
                entries[nfcLowerStripMarks(word)] = LexiconEntry(word, pos, senses, synonyms)
            }
            return JsonLexicon(entries)
        }

        fun load(path: String): JsonLexicon {
            val file = File(path)
            val text = if (path.endsWith(".gz", ignoreCase = true)) {
                GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                file.readText(Charsets.UTF_8)
            }
            return loadFromText(text)
        }
    }
}

/**
 * English dictionary/thesaurus from classic WordNet 3.1 data files
 * (index.<pos> + data.<pos>, optionally gzipped).
 */
class WordNetLexicon private constructor(
    private val index: Map<String, List<SynsetRef>>,
    private val synsets: Map<Long, Synset>,
) : ILexicon {
    override val languageCode: String = "en"
    val count: Int get() = index.size

    override fun lookup(word: String): LexiconEntry? {
        if (word.isBlank()) return null
        val key = normalize(word)
        val refs = index[key] ?: return null
        val senses = ArrayList<LexiconSense>()
        val synonyms = ArrayList<String>()
        val posLabels = ArrayList<String>()
        val seenSynonyms = HashSet<String>()
        val seenPos = HashSet<String>()
        for (ref in refs) {
            val synset = synsets[ref.offset] ?: continue
            posLabelsFor[synset.ssType]?.let { label -> if (seenPos.add(label)) posLabels.add(label) }
            val (definition, examples) = parseGloss(synset.gloss)
            senses.add(LexiconSense(definition, examples))
            for (wordSyn in synset.words) {
                val display = wordSyn.replace('_', ' ')
                if (display.equals(key.replace('_', ' '), ignoreCase = true)) continue
                if (seenSynonyms.add(display)) synonyms.add(display)
            }
        }
        if (senses.isEmpty()) return null
        return LexiconEntry(key.replace('_', ' '), posLabels.joinToString(", "), senses, synonyms)
    }

    companion object {
        private val posFiles = listOf("noun", "verb", "adj", "adv")
        private val posLabelsFor = mapOf(
            'n' to "ουσιαστικό",
            'v' to "ρήμα",
            'a' to "επίθετο",
            's' to "επίθετο",
            'r' to "επίρρημα",
        )

        fun normalize(word: String): String = word.trim().lowercase(Locale.ROOT).replace(' ', '_')

        fun parseGloss(gloss: String): Pair<String, List<String>> {
            val open = gloss.lastIndexOf('(')
            val close = gloss.lastIndexOf(')')
            if (open >= 0 && close > open) {
                val definition = gloss.substring(0, open).trim()
                val examples = gloss.substring(open + 1, close)
                    .split(';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                return definition to examples
            }
            return gloss.trim() to emptyList()
        }

        fun loadFromDirectory(directory: String): WordNetLexicon = loadFromDirectory(File(directory))

        fun loadFromDirectory(directory: File): WordNetLexicon {
            val index = HashMap<String, MutableList<SynsetRef>>()
            val synsets = HashMap<Long, Synset>()
            if (!directory.isDirectory) return WordNetLexicon(index, synsets)
            for (pos in posFiles) {
                val indexPath = File(directory, "index.$pos")
                val dataPath = File(directory, "data.$pos")
                if (!indexPath.isFile && !File(indexPath.path + ".gz").isFile) continue

                for (line in readLines(indexPath)) {
                    if (line.isEmpty() || line[0] == ' ') continue
                    val parts = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    if (parts.size < 5) continue
                    val lemma = parts[0]
                    val synsetCount = parts[2].toIntOrNull() ?: continue
                    val pointerCount = parts[3].toIntOrNull() ?: continue
                    val offsetStart = 4 + pointerCount + 2
                    if (offsetStart + synsetCount > parts.size) continue
                    val refs = index.getOrPut(lemma) { ArrayList() }
                    for (i in 0 until synsetCount) {
                        val offset = parts[offsetStart + i].toLongOrNull() ?: continue
                        refs.add(SynsetRef(pos, offset))
                    }
                }

                for (line in readLines(dataPath)) {
                    if (line.isEmpty() || !line[0].isDigit()) continue
                    val bar = line.indexOf("| ")
                    val head = if (bar >= 0) line.substring(0, bar) else line
                    val gloss = if (bar >= 0) line.substring(bar + 2) else ""
                    val parts = head.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    if (parts.size < 4) continue
                    val offset = parts[0].toLongOrNull() ?: continue
                    val ssType = parts[2][0]
                    val wordCount = parts[3].toIntOrNull(16) ?: continue
                    val words = ArrayList<String>()
                    for (i in 0 until wordCount) {
                        val idx = 4 + i * 2
                        if (idx < parts.size) words.add(parts[idx])
                    }
                    synsets[offset] = Synset(ssType, words, gloss)
                }
            }
            return WordNetLexicon(index, synsets)
        }

        private fun readLines(path: File): Sequence<String> {
            val actual = if (path.isFile) path else File(path.path + ".gz")
            val stream = actual.inputStream()
            val reader = if (actual.name.endsWith(".gz", ignoreCase = true)) {
                GZIPInputStream(stream).bufferedReader(Charsets.UTF_8)
            } else {
                stream.bufferedReader(Charsets.UTF_8)
            }
            return reader.lineSequence()
        }
    }

    private data class SynsetRef(val pos: String, val offset: Long)
    private data class Synset(val ssType: Char, val words: List<String>, val gloss: String)
}
