package gr.molibi.core

import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Grapheme-cluster ("user-perceived character") helpers. Greek combining
 * accents (e.g. υ + U+0301), CRLF and emoji ZWJ sequences count as one
 * character, so caret movement and statistics match what the user sees.
 */
object Grapheme {
    fun normalizeNfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    private fun isExtend(cp: Int): Boolean {
        if (cp == 0x200D) return true
        if (cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF || cp in 0xE0020..0xE007F || cp in 0xE0100..0xE01EF) return true
        return when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> false
        }
    }

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    /** Returns the UTF-16 end offset of the grapheme cluster starting at [start]. */
    fun clusterEnd(text: String, start: Int): Int {
        if (start >= text.length) return text.length
        var i = start
        var clusterStart = start
        var lastCp = -1
        var prevWasZwj = false
        var regionalCount = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            if (i > clusterStart) {
                val attach = (lastCp == '\r'.code && cp == '\n'.code) ||
                    isExtend(cp) || prevWasZwj || (isRegionalIndicator(cp) && regionalCount == 1)
                if (!attach) break
            }
            if (isRegionalIndicator(cp)) regionalCount++ else if (!isExtend(cp)) regionalCount = 0
            if (cp == 0x200D) prevWasZwj = true else if (!isExtend(cp)) prevWasZwj = false
            lastCp = cp
            i += len
        }
        return i
    }

    fun elements(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<String>(text.length)
        var pos = 0
        while (pos < text.length) {
            val end = clusterEnd(text, pos)
            out.add(text.substring(pos, end))
            pos = end
        }
        return out
    }

    fun nextElement(text: String, offset: Int): String {
        if (offset >= text.length) return ""
        val start = offset.coerceAtLeast(0)
        return text.substring(start, clusterEnd(text, start))
    }

    fun count(text: String): Int {
        if (text.isEmpty()) return 0
        var count = 0
        var pos = 0
        while (pos < text.length) {
            pos = clusterEnd(text, pos)
            count++
        }
        return count
    }

    fun countUpTo(text: String, utf16Length: Int): Int {
        if (text.isEmpty() || utf16Length <= 0) return 0
        var count = 0
        var pos = 0
        while (pos < text.length && pos < utf16Length) {
            pos = clusterEnd(text, pos)
            count++
        }
        return count
    }

    /** UTF-16 offset of the grapheme boundary strictly after [offset] (or text.length). */
    fun nextBoundary(text: String, offset: Int): Int {
        if (offset >= text.length) return text.length
        var pos = 0
        while (pos < text.length) {
            val end = clusterEnd(text, pos)
            if (end > offset) return end
            pos = end
        }
        return text.length
    }

    /** UTF-16 offset of the grapheme boundary strictly before [offset]. */
    fun prevBoundary(text: String, offset: Int): Int {
        if (offset <= 0) return 0
        var pos = 0
        var last = 0
        while (pos < text.length) {
            val end = clusterEnd(text, pos)
            if (end >= offset) break
            last = end
            pos = end
        }
        return last
    }

    /** Largest grapheme boundary at or before [end] (never splits a cluster). */
    fun snapToBoundary(text: String, end: Int): Int {
        if (end <= 0 || end >= text.length) return end.coerceIn(0, text.length)
        var pos = 0
        var last = 0
        while (pos < text.length) {
            val next = clusterEnd(text, pos)
            if (next > end) break
            last = next
            pos = next
        }
        return last
    }
}

/** A plain-text document. UTF-16 offsets are the canonical edit unit. */
class TextDocument(text: String = "") {
    private var value: String = Grapheme.normalizeNfc(text)
    private var version: Int = 0
    private var lineStarts: List<Int>? = null
    private var lineIndexVersion: Int = -1

    /** Increments on every text edit (for layout caching / Compose invalidation). */
    val revision: Int get() = version
    val text: String get() = value
    val length: Int get() = value.length
    val graphemeCount: Int get() = Grapheme.count(value)

    fun insert(offset: Int, inserted: String) {
        require(offset in 0..value.length) { "Offset out of range: $offset" }
        value = value.substring(0, offset) + Grapheme.normalizeNfc(inserted) + value.substring(offset)
        version++
    }

    fun delete(offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset + length <= value.length) { "Range out of bounds" }
        value = value.removeRange(offset, offset + length)
        version++
    }

    fun replace(offset: Int, length: Int, replacement: String) {
        delete(offset, length)
        insert(offset, replacement)
    }

    val lineCount: Int get() { ensureLineIndex(); return lineStarts!!.size }

    fun getLine(lineIndex: Int): String {
        ensureLineIndex()
        val starts = lineStarts!!
        require(lineIndex in starts.indices) { "Line out of range: $lineIndex" }
        val start = starts[lineIndex]
        val end = if (lineIndex + 1 < starts.size) starts[lineIndex + 1] else value.length
        var line = value.substring(start, end)
        if (line.endsWith("\n")) line = line.dropLast(1)
        if (line.endsWith("\r")) line = line.dropLast(1)
        return line
    }

    /** Maps a UTF-16 offset to (line, column in graphemes). */
    fun offsetToLineColumn(offset: Int): Pair<Int, Int> {
        require(offset in 0..value.length) { "Offset out of range: $offset" }
        ensureLineIndex()
        val starts = lineStarts!!
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= offset) lo = mid else hi = mid - 1
        }
        val column = Grapheme.countUpTo(value, offset - starts[lo])
        return lo to column
    }

    fun lineColumnToOffset(line: Int, columnInGraphemes: Int): Int {
        ensureLineIndex()
        val starts = lineStarts!!
        require(line in starts.indices) { "Line out of range: $line" }
        val start = starts[line]
        var end = if (line + 1 < starts.size) starts[line + 1] else value.length
        while (end > start && (value[end - 1] == '\n' || value[end - 1] == '\r')) end--
        var target = start
        var col = 0
        while (col < columnInGraphemes && target < end) {
            val element = Grapheme.nextElement(value, target)
            if (target + element.length > end) break
            target += element.length
            col++
        }
        return target
    }

    fun graphemePositionAt(offset: Int): Int = Grapheme.countUpTo(value, offset)

    fun getLineStartOffset(lineIndex: Int): Int {
        ensureLineIndex()
        val starts = lineStarts!!
        require(lineIndex in starts.indices) { "Line out of range: $lineIndex" }
        return starts[lineIndex]
    }

    fun getLineEndOffset(lineIndex: Int): Int {
        ensureLineIndex()
        val starts = lineStarts!!
        require(lineIndex in starts.indices) { "Line out of range: $lineIndex" }
        var end = if (lineIndex + 1 < starts.size) starts[lineIndex + 1] else value.length
        if (end > starts[lineIndex] && value[end - 1] == '\n') end--
        if (end > starts[lineIndex] && value[end - 1] == '\r') end--
        return end
    }

    private fun ensureLineIndex() {
        if (lineStarts != null && lineIndexVersion == version) return
        val starts = ArrayList<Int>()
        starts.add(0)
        for (i in value.indices) if (value[i] == '\n') starts.add(i + 1)
        lineStarts = starts
        lineIndexVersion = version
    }
}

/** UTF-8 (no BOM) document persistence for save/open/autosave. */
object DocumentStore {
    fun save(path: String, text: String) {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(text, Charsets.UTF_8)
    }

    fun save(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text, Charsets.UTF_8)
    }

    fun load(path: String): String? = if (File(path).isFile) File(path).readText(Charsets.UTF_8) else null
    fun load(file: File): String? = if (file.isFile) file.readText(Charsets.UTF_8) else null
}

data class EditRecord(val start: Int, val removed: String, val inserted: String, val caretBefore: Int, val caretAfter: Int)

/**
 * The editing state machine: document + caret + selection + undo/redo.
 * Grapheme-aware edits and visual up/down navigation (which takes the current
 * WrappedLine layout). Consecutive typing is coalesced into one undo unit.
 */
class EditSession(val document: TextDocument) {
    private val undo = ArrayDeque<EditRecord>()
    private val redo = ArrayDeque<EditRecord>()

    var caretOffset: Int = 0
        private set
    var selectionStart: Int = 0
        private set
    var selectionEnd: Int = 0
        private set

    val hasSelection: Boolean get() = selectionStart != selectionEnd
    val selectedText: String get() = if (hasSelection) document.text.substring(selectionStart, selectionEnd) else ""
    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    fun insertText(text: String) {
        if (text.isEmpty()) return
        if (hasSelection) { replaceSelection(text); return }
        val start = caretOffset
        if (undo.isNotEmpty()) {
            val last = undo.last()
            if (last.removed.isEmpty() && last.caretAfter == start) {
                undo.removeLast()
                undo.addLast(EditRecord(last.start, "", last.inserted + text, last.caretBefore, start + text.length))
                document.insert(start, text)
                setCaret(start + text.length)
                redo.clear()
                return
            }
        }
        pushEdit(EditRecord(start, "", text, start, start + text.length))
        document.insert(start, text)
        setCaret(start + text.length)
    }

    fun insertNewline() = insertText("\n")

    fun deleteBackward() {
        if (hasSelection) { replaceSelection(""); return }
        val target = Grapheme.prevBoundary(document.text, caretOffset)
        if (target == caretOffset) return
        deleteRange(target, caretOffset)
    }

    fun deleteForward() {
        if (hasSelection) { replaceSelection(""); return }
        val target = Grapheme.nextBoundary(document.text, caretOffset)
        if (target == caretOffset) return
        deleteRange(caretOffset, target)
    }

    fun deleteWordBackward() {
        if (hasSelection) { replaceSelection(""); return }
        val text = document.text
        var start = caretOffset
        while (start > 0 && text[start - 1].isWhitespace()) start--
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        while (start > 0 && text[start - 1].isWhitespace()) start--
        if (start == caretOffset) return
        deleteRange(start, caretOffset)
    }

    fun placeCaret(offset: Int) = setCaret(offset.coerceIn(0, document.length))

    fun replaceRange(start: Int, length: Int, text: String) {
        val s = start.coerceIn(0, document.length)
        val len = length.coerceIn(0, document.length - s)
        if (len == 0 && text.isEmpty()) return
        val removed = document.text.substring(s, s + len)
        pushEdit(EditRecord(s, removed, text, s, s + text.length))
        document.replace(s, len, text)
        setCaret(s + text.length)
    }

    fun replaceSelectedText(text: String) {
        if (hasSelection) replaceSelection(text) else insertText(text)
    }

    fun selectAll() {
        if (document.length == 0) return
        caretOffset = document.length
        selectionStart = 0
        selectionEnd = document.length
    }

    fun selectWordAt(offset: Int) {
        val off = offset.coerceIn(0, document.length)
        val text = document.text
        var start = off
        var end = off
        if (off < text.length && !isWordChar(text[off])) {
            var next = off
            while (next < text.length && !isWordChar(text[next])) next++
            if (next >= text.length) { setCaret(off); return }
            start = next
            end = next
        }
        while (start > 0 && isWordChar(text[start - 1])) start--
        while (end < text.length && isWordChar(text[end])) end++
        if (start == end) { setCaret(off); return }
        selectionStart = start
        selectionEnd = end
        caretOffset = end
    }

    fun extendTo(offset: Int) {
        val clamped = offset.coerceIn(0, document.length)
        if (!hasSelection) selectionStart = caretOffset
        val anchor = selectionStart
        caretOffset = clamped
        selectionStart = minOf(anchor, clamped)
        selectionEnd = maxOf(anchor, clamped)
    }

    fun moveLeft() {
        if (hasSelection) { placeCaret(selectionStart); return }
        placeCaret(Grapheme.prevBoundary(document.text, caretOffset))
    }

    fun moveRight() {
        if (hasSelection) { placeCaret(selectionEnd); return }
        placeCaret(Grapheme.nextBoundary(document.text, caretOffset))
    }

    fun extendLeft() {
        if (!hasSelection) selectionStart = caretOffset
        val anchor = selectionStart
        val target = Grapheme.prevBoundary(document.text, caretOffset)
        caretOffset = target
        selectionStart = minOf(anchor, target)
        selectionEnd = maxOf(anchor, target)
    }

    fun extendRight() {
        if (!hasSelection) selectionStart = caretOffset
        val anchor = selectionStart
        val target = Grapheme.nextBoundary(document.text, caretOffset)
        caretOffset = target
        selectionStart = minOf(anchor, target)
        selectionEnd = maxOf(anchor, target)
    }

    fun moveUp(visual: VisualDocument) {
        if (hasSelection) placeCaret(selectionEnd)
        val line = visual.visualLineAt(caretOffset)
        if (line == 0) { moveHome(); return }
        val column = visual.caretColumn(line, caretOffset)
        placeCaret(visual.offsetAt(line - 1, column))
    }

    fun moveDown(visual: VisualDocument) {
        if (hasSelection) placeCaret(selectionEnd)
        val line = visual.visualLineAt(caretOffset)
        if (line == visual.count - 1) { moveEnd(); return }
        val column = visual.caretColumn(line, caretOffset)
        placeCaret(visual.offsetAt(line + 1, column))
    }

    fun moveHome() = placeCaret(document.getLineStartOffset(document.offsetToLineColumn(caretOffset).first))
    fun moveEnd() = placeCaret(document.getLineEndOffset(document.offsetToLineColumn(caretOffset).first))
    fun moveToDocumentStart() = placeCaret(0)
    fun moveToDocumentEnd() = placeCaret(document.length)

    fun moveWordLeft() {
        if (hasSelection) { placeCaret(selectionStart); return }
        val text = document.text
        var position = caretOffset
        while (position > 0 && text[position - 1].isWhitespace()) position--
        while (position > 0 && !text[position - 1].isWhitespace()) position--
        placeCaret(position)
    }

    fun moveWordRight() {
        if (hasSelection) { placeCaret(selectionEnd); return }
        val text = document.text
        var position = caretOffset
        while (position < text.length && !text[position].isWhitespace()) position++
        while (position < text.length && text[position].isWhitespace()) position++
        placeCaret(position)
    }

    fun extendWordRight() {
        val text = document.text
        var position = caretOffset
        while (position < text.length && text[position].isWhitespace()) position++
        while (position < text.length && !text[position].isWhitespace()) position++
        extendTo(position)
    }

    fun extendWordLeft() {
        val text = document.text
        var position = caretOffset
        while (position > 0 && text[position - 1].isWhitespace()) position--
        while (position > 0 && !text[position - 1].isWhitespace()) position--
        extendTo(position)
    }

    fun movePageUp(visual: VisualDocument, linesPerViewport: Int) {
        if (hasSelection) placeCaret(selectionEnd)
        val line = visual.visualLineAt(caretOffset)
        val targetLine = maxOf(0, line - maxOf(1, linesPerViewport))
        val column = visual.caretColumn(line, caretOffset)
        placeCaret(visual.offsetAt(targetLine, column))
    }

    fun movePageDown(visual: VisualDocument, linesPerViewport: Int) {
        if (hasSelection) placeCaret(selectionEnd)
        val line = visual.visualLineAt(caretOffset)
        val targetLine = minOf(visual.count - 1, line + maxOf(1, linesPerViewport))
        val column = visual.caretColumn(line, caretOffset)
        placeCaret(visual.offsetAt(targetLine, column))
    }

    fun undo() {
        if (undo.isEmpty()) return
        val record = undo.removeLast()
        document.replace(record.start, record.inserted.length, record.removed)
        placeCaret(record.caretBefore)
        redo.addLast(record)
    }

    fun redo() {
        if (redo.isEmpty()) return
        val record = redo.removeLast()
        document.replace(record.start, record.removed.length, record.inserted)
        placeCaret(record.caretAfter)
        undo.addLast(record)
    }

    private fun replaceSelection(text: String) {
        val start = selectionStart
        val end = selectionEnd
        val removed = document.text.substring(start, end)
        pushEdit(EditRecord(start, removed, text, start, start + text.length))
        document.replace(start, end - start, text)
        setCaret(start + text.length)
    }

    private fun deleteRange(start: Int, end: Int) {
        val removed = document.text.substring(start, end)
        pushEdit(EditRecord(start, removed, "", start, start))
        document.delete(start, end - start)
        setCaret(start)
    }

    private fun pushEdit(record: EditRecord) {
        undo.addLast(record)
        redo.clear()
    }

    private fun isWordChar(c: Char): Boolean {
        if (c.isLetter()) return true
        return when (Character.getType(c)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> false
        }
    }

    private fun setCaret(offset: Int) {
        caretOffset = offset.coerceIn(0, document.length)
        selectionStart = caretOffset
        selectionEnd = caretOffset
    }
}

data class EditorStats(
    val words: Int,
    val characters: Int,
    val codePoints: Int,
    val line: Int,
    val column: Int,
    val caretPosition: Int,
    val pageNumber: Int,
    val totalPages: Int,
)

object DocumentStats {
    const val LINES_PER_PAGE = 50
    private val wordPattern = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’\\-][\\p{L}\\p{M}\\p{N}]+)*")

    fun countWords(text: String): Int = if (text.isEmpty()) 0 else wordPattern.findAll(text).count()

    fun compute(document: TextDocument, caretOffset: Int, topVisibleLine: Int, totalVisualLines: Int): EditorStats {
        val (line, column) = document.offsetToLineColumn(caretOffset.coerceIn(0, document.length))
        return EditorStats(
            words = countWords(document.text),
            characters = document.graphemeCount,
            codePoints = document.text.codePointCount(0, document.text.length),
            line = line + 1,
            column = column + 1,
            caretPosition = document.graphemePositionAt(caretOffset),
            pageNumber = pageNumber(topVisibleLine),
            totalPages = totalPages(totalVisualLines),
        )
    }

    fun pageNumber(topVisibleLine: Int): Int = maxOf(0, topVisibleLine) / LINES_PER_PAGE + 1
    fun totalPages(totalLines: Int): Int = maxOf(1, (maxOf(0, totalLines) + LINES_PER_PAGE - 1) / LINES_PER_PAGE)
}
