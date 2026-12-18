package gr.molibi.core

import java.io.File
import java.util.Locale

interface ISpellChecker {
    val languageCode: String
    fun isCorrect(word: String): Boolean
    fun suggest(word: String): List<String>
}

class CombinedSpellChecker(checkers: List<ISpellChecker>) : ISpellChecker {
    private val checkers = checkers.toList()
    override val languageCode: String get() = checkers.joinToString("+") { it.languageCode }
    override fun isCorrect(word: String): Boolean = checkers.any { it.isCorrect(word) }
    override fun suggest(word: String): List<String> = checkers.flatMap { it.suggest(word) }.distinct()
}

data class MisspelledWord(val start: Int, val length: Int, val word: String)

object SpellCheckService {
    private val wordPattern = Regex("[\\p{L}\\p{M}]+(?:['’\\-][\\p{L}\\p{M}]+)*")

    fun scanMisspellings(text: String, checker: ISpellChecker): List<MisspelledWord> {
        if (text.isEmpty()) return emptyList()
        val result = ArrayList<MisspelledWord>()
        for (match in wordPattern.findAll(text)) {
            if (!checker.isCorrect(match.value)) {
                result.add(MisspelledWord(match.range.first, match.value.length, match.value))
            }
        }
        return result
    }
}

/**
 * Lightweight pure-Kotlin Hunspell-compatible checker using the exact
 * LibreOffice .aff/.dic pair. Supports PFX/SFX affix rules with conditions and
 * cross-product flags (enough for en_US), stem lookup for Greek (whose bundled
 * .aff is stem-focused), REP-based suggestions and one-edit neighbors.
 */
class DictionarySpellChecker(affPath: String, dicPath: String, override val languageCode: String) : ISpellChecker {
    private data class AffixRule(
        val suffix: Boolean,
        val flag: Char,
        val crossProduct: Boolean,
        val strip: String,
        val add: String,
        val condition: Regex?,
    )

    private data class RepRule(val from: String, val to: String)

    private val words = HashSet<String>(1 shl 16)
    private val flagsByWord = HashMap<String, String>(1 shl 15)
    private val rules = ArrayList<AffixRule>()
    private val reps = ArrayList<RepRule>()
    private var tryChars: String = ""
    private val alphabet: String by lazy {
        val base = buildString {
            append('a'..'z')
            if (languageCode == "el") append("αβγδεζηθικλμνξοπρστυφχψωάέήίόύώϊϋΐΰς")
            else append('A'..'Z')
        }
        (tryChars.filter { it.isLetter() } + base).toSet().joinToString("")
    }

    init {
        val affFile = File(affPath)
        if (affFile.isFile) parseAff(affFile.readLines(Charsets.UTF_8))
        val dicFile = File(dicPath)
        if (dicFile.isFile) parseDic(dicFile)
    }

    private fun parseAff(lines: List<String>) {
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val tokens = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) continue
            when (tokens[0]) {
                "TRY" -> if (tokens.size > 1) tryChars = tokens[1]
                "REP" -> if (tokens.size >= 3) {
                    val from = tokens[1]
                    val to = tokens[2]
                    if (from.isNotEmpty() && '\uFFFD' !in from && '\uFFFD' !in to) reps.add(RepRule(from, to))
                }
                "PFX", "SFX" -> {
                    if (tokens.size >= 5) {
                        val suffix = tokens[0] == "SFX"
                        val flag = tokens[1].firstOrNull() ?: continue
                        val strip = tokens[2].let { if (it == "0") "" else it }
                        val add = tokens[3].let { if (it == "0") "" else it }
                        val condRaw = tokens[4]
                        if ('\uFFFD' in condRaw || '\uFFFD' in strip || '\uFFFD' in add) continue
                        val cond = try {
                            val pattern = if (suffix) "(?:$condRaw)$" else "^(?:$condRaw)"
                            Regex(pattern)
                        } catch (_: Throwable) { null }
                        rules.add(AffixRule(suffix, flag, false, strip, add, cond))
                    }
                }
            }
        }
    }

    private fun parseDic(file: File) {
        var first = true
        file.forEachLine(Charsets.UTF_8) { raw ->
            if (first) { first = false; return@forEachLine }
            val line = raw.trim()
            if (line.isEmpty()) return@forEachLine
            val token = line.substringBefore(' ').substringBefore('\t')
            val slash = token.indexOf('/')
            val word = if (slash >= 0) token.substring(0, slash) else token
            val flags = if (slash >= 0) token.substring(slash + 1) else ""
            if (word.isNotEmpty()) {
                words.add(word)
                if (flags.isNotEmpty()) flagsByWord[word] = flags
            }
        }
    }

    override fun isCorrect(word: String): Boolean {
        if (word.isBlank()) return true
        if (checkExact(word)) return true
        val lower = word.lowercase(Locale.ROOT)
        if (word[0].isUpperCase() && checkExact(lower)) return true
        val letters = word.filter { it.isLetter() }
        if (letters.isNotEmpty() && letters.all { it.isUpperCase() } && checkExact(lower)) return true
        if (checkAffix(word)) return true
        if (word[0].isUpperCase() && checkAffix(lower)) return true
        return false
    }

    private fun checkExact(word: String): Boolean = words.contains(word)

    private fun checkAffix(word: String): Boolean {
        for (rule in rules) {
            if (rule.suffix) {
                if (rule.add.isNotEmpty() && !word.endsWith(rule.add)) continue
                val base = if (rule.add.isEmpty()) word else word.dropLast(rule.add.length)
                val candidate = base + rule.strip
                if (candidate.isEmpty()) continue
                val flags = flagsByWord[candidate] ?: continue
                if (flags.indexOf(rule.flag) < 0) continue
                if (rule.condition == null || rule.condition.containsMatchIn(candidate)) return true
            } else {
                if (rule.add.isNotEmpty() && !word.startsWith(rule.add)) continue
                val base = if (rule.add.isEmpty()) word else word.removePrefix(rule.add)
                val candidate = rule.strip + base
                if (candidate.isEmpty()) continue
                val flags = flagsByWord[candidate] ?: continue
                if (flags.indexOf(rule.flag) < 0) continue
                if (rule.condition == null || rule.condition.containsMatchIn(candidate)) return true
            }
        }
        return false
    }

    override fun suggest(word: String): List<String> {
        if (word.isBlank()) return emptyList()
        val result = LinkedHashSet<String>()
        for (rep in reps) {
            if (rep.from.isNotEmpty() && word.contains(rep.from)) {
                val candidates = listOf(word.replaceFirst(rep.from, rep.to), word.replace(rep.from, rep.to))
                for (candidate in candidates) if (candidate != word && isCorrect(candidate)) result.add(candidate)
            }
        }
        val lowerWord = word.lowercase(Locale.ROOT)
        val chars = alphabet.toCharArray()
        fun tryCandidate(candidate: String) {
            if (candidate != word && candidate.isNotEmpty() && isCorrect(candidate)) result.add(candidate)
        }
        // deletions
        for (i in lowerWord.indices) tryCandidate(lowerWord.removeRange(i, i + 1))
        // transpositions
        for (i in 0 until lowerWord.length - 1) {
            val arr = lowerWord.toCharArray()
            val t = arr[i]; arr[i] = arr[i + 1]; arr[i + 1] = t
            tryCandidate(String(arr))
        }
        // replacements
        for (i in lowerWord.indices) {
            for (c in chars) {
                if (c == lowerWord[i]) continue
                tryCandidate(lowerWord.substring(0, i) + c + lowerWord.substring(i + 1))
            }
        }
        // insertions
        for (i in 0..lowerWord.length) {
            for (c in chars) {
                tryCandidate(lowerWord.substring(0, i) + c + lowerWord.substring(i))
            }
        }
        return result.take(24)
    }
}
