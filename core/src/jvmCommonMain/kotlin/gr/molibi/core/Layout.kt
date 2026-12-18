package gr.molibi.core

/** Text measurement abstraction; production uses Compose/Skiko text measurement. */
interface ITextMeasurer {
    /** Advance width of the glyph '0' at [fontSizePx]. */
    fun charWidth(fontSizePx: Double): Double

    /** Total advance width of [text] at [fontSizePx]. */
    fun measureTextWidth(text: String, fontSizePx: Double): Double

    /** Full line height at [fontSizePx]. */
    fun lineHeight(fontSizePx: Double): Double
}

data class WrappedLine(val text: String, val logicalLine: Int, val startOffset: Int)

class WrapOptions(
    val measurer: ITextMeasurer,
    val wrapColumn: Int = 80,
    val fontSizePx: Double = 16.0,
) {
    val columnWidthPx: Double get() = wrapColumn * measurer.charWidth(fontSizePx)
}

data class FontScaleResult(val fontSizePx: Double, val iterations: Int, val errorPx: Double)

data class LayoutOptions(
    val wrapColumn: Int,
    val minFontSizePx: Double,
    val maxFontSizePx: Double,
    val initialFontSizePx: Double,
) {
    companion object {
        val Default = LayoutOptions(80, 8.0, 72.0, 16.0)
    }
}

data class LayoutSnapshot(
    val fontSizePx: Double,
    val lineHeightPx: Double,
    val columnWidthPx: Double,
    val visualLines: List<WrappedLine>,
    val linesPerViewport: Int,
    val totalPages: Int,
)

object FontScaler {
    const val MAX_ITERATIONS = 6
    const val TOLERANCE_PX = 0.5

    fun computeFontSize(
        viewportWidthPx: Double,
        wrapColumn: Int,
        measurer: ITextMeasurer,
        minSizePx: Double = 8.0,
        maxSizePx: Double = 72.0,
        initialSizePx: Double = 16.0,
    ): FontScaleResult {
        if (wrapColumn <= 0 || viewportWidthPx <= 0.0 || minSizePx >= maxSizePx)
            return FontScaleResult(minSizePx, 0, Double.POSITIVE_INFINITY)

        var size = initialSizePx.coerceIn(minSizePx, maxSizePx)
        var iterations = 0
        var error = Double.POSITIVE_INFINITY
        while (iterations < MAX_ITERATIONS) {
            val columnWidth = wrapColumn * measurer.charWidth(size)
            error = kotlin.math.abs(columnWidth - viewportWidthPx)
            if (error <= TOLERANCE_PX) break
            if (columnWidth <= 0.0) {
                size = maxSizePx
                break
            }
            val next = (size * viewportWidthPx / columnWidth).coerceIn(minSizePx, maxSizePx)
            if (kotlin.math.abs(next - size) < 1e-9) {
                size = next
                break
            }
            size = next
            iterations++
        }
        return FontScaleResult(size, iterations, error)
    }
}

object WrapEngine {
    private val tokenPattern = Regex("\\s+|\\S+")

    fun wrapLine(logicalLine: String, options: WrapOptions): List<String> =
        wrapLineDetailed(logicalLine, 0, 0, options).map { it.text }

    fun wrapLineDetailed(logicalLine: String, logicalLineIndex: Int, baseOffset: Int, options: WrapOptions): List<WrappedLine> {
        if (logicalLine.isEmpty()) return listOf(WrappedLine("", logicalLineIndex, baseOffset))

        val maxWidth = maxOf(1.0, options.columnWidthPx)
        val lines = ArrayList<WrappedLine>()
        val current = ArrayList<Pair<String, Int>>()
        var currentWidth = 0.0
        var atLineStart = true
        var firstTokenOfLogicalLine = true

        fun append(token: String, docStart: Int, width: Double) {
            current.add(token to docStart)
            currentWidth += width
        }

        fun flush(keepTrailingWhitespace: Boolean) {
            if (current.isEmpty()) return
            var last = current.size
            if (!keepTrailingWhitespace) {
                while (last > 0 && current[last - 1].first[0].isWhitespace()) last--
            }
            if (last == 0) {
                current.clear()
                currentWidth = 0.0
                atLineStart = true
                return
            }
            val builder = StringBuilder()
            for (j in 0 until last) builder.append(current[j].first)
            lines.add(WrappedLine(builder.toString(), logicalLineIndex, current[0].second))
            current.clear()
            currentWidth = 0.0
            atLineStart = true
        }

        for (match in tokenPattern.findAll(logicalLine)) {
            val token = match.value
            val tokenStart = baseOffset + match.range.first
            val isWhitespace = token[0].isWhitespace()
            val tokenWidth = options.measurer.measureTextWidth(token, options.fontSizePx)

            if (atLineStart) {
                if (isWhitespace && !firstTokenOfLogicalLine) continue
                append(token, tokenStart, tokenWidth)
                atLineStart = false
                firstTokenOfLogicalLine = false
                continue
            }

            if (currentWidth + tokenWidth <= maxWidth) {
                append(token, tokenStart, tokenWidth)
            } else {
                val isLastToken = match.range.last + 1 >= logicalLine.length
                flush(keepTrailingWhitespace = false)
                if (isWhitespace && !isLastToken) continue
                append(token, tokenStart, tokenWidth)
                atLineStart = false
            }
            firstTokenOfLogicalLine = false
        }
        flush(keepTrailingWhitespace = true)
        if (lines.isEmpty()) lines.add(WrappedLine("", logicalLineIndex, baseOffset))

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (options.measurer.measureTextWidth(line.text, options.fontSizePx) > maxWidth) {
                val broken = softBreakDetailed(line, options, maxWidth)
                lines.removeAt(i)
                lines.addAll(i, broken)
                i += broken.size - 1
            }
            i++
        }
        return lines
    }

    fun wrapDocument(document: TextDocument, options: WrapOptions): List<WrappedLine> {
        val result = ArrayList<WrappedLine>()
        for (i in 0 until document.lineCount) {
            result.addAll(wrapLineDetailed(document.getLine(i), i, document.getLineStartOffset(i), options))
        }
        return result
    }

    private fun softBreakDetailed(line: WrappedLine, options: WrapOptions, maxWidth: Double): List<WrappedLine> {
        val chunks = ArrayList<WrappedLine>()
        var start = 0
        while (start < line.text.length) {
            val lo = longestPrefixFitting(line.text, start, options, maxWidth)
            val snapped = Grapheme.snapToBoundary(line.text, start + lo)
            var length = snapped - start
            if (length <= 0) length = lo
            chunks.add(WrappedLine(line.text.substring(start, start + length), line.logicalLine, line.startOffset + start))
            start += length
        }
        return chunks
    }

    private fun longestPrefixFitting(text: String, start: Int, options: WrapOptions, maxWidth: Double): Int {
        var lo = 1
        var hi = text.length - start
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (options.measurer.measureTextWidth(text.substring(start, start + mid), options.fontSizePx) <= maxWidth) lo = mid
            else hi = mid - 1
        }
        return lo
    }
}

class VisualDocument(private val lines: List<WrappedLine>) {
    val count: Int get() = lines.size
    operator fun get(index: Int): WrappedLine = lines[index]

    fun visualLineAt(documentOffset: Int): Int {
        var lo = 0
        var hi = lines.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (lines[mid].startOffset <= documentOffset) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun caretColumn(visualLine: Int, documentOffset: Int): Int {
        val line = lines[visualLine]
        if (documentOffset <= line.startOffset) return 0
        val within = minOf(documentOffset - line.startOffset, line.text.length)
        return Grapheme.countUpTo(line.text, within)
    }

    fun offsetAt(visualLine: Int, columnInGraphemes: Int): Int {
        val line = lines[visualLine]
        var utf16 = 0
        var column = 0
        while (column < columnInGraphemes && utf16 < line.text.length) {
            utf16 += Grapheme.nextElement(line.text, utf16).length
            column++
        }
        return line.startOffset + utf16
    }
}

class EditorLayoutEngine(private val measurer: ITextMeasurer) {
    fun computeLayout(
        document: TextDocument,
        viewportWidthPx: Double,
        viewportHeightPx: Double,
        options: LayoutOptions,
    ): LayoutSnapshot {
        val scale = FontScaler.computeFontSize(
            viewportWidthPx, options.wrapColumn, measurer,
            options.minFontSizePx, options.maxFontSizePx, options.initialFontSizePx,
        )
        val size = scale.fontSizePx
        var wrap = WrapOptions(measurer, options.wrapColumn, size)
        if (wrap.columnWidthPx > viewportWidthPx) {
            val charWidth = measurer.charWidth(size)
            val fitColumns = maxOf(1, ((viewportWidthPx - OVERFLOW_MARGIN_PX) / charWidth).toInt())
            wrap = WrapOptions(measurer, fitColumns, size)
        }
        val lines = WrapEngine.wrapDocument(document, wrap)
        val lineHeight = measurer.lineHeight(size)
        val linesPerViewport = if (viewportHeightPx > 0) maxOf(1, (viewportHeightPx / lineHeight).toInt()) else 1
        return LayoutSnapshot(
            fontSizePx = size,
            lineHeightPx = lineHeight,
            columnWidthPx = wrap.columnWidthPx,
            visualLines = lines,
            linesPerViewport = linesPerViewport,
            totalPages = DocumentStats.totalPages(lines.size),
        )
    }

    companion object {
        private const val OVERFLOW_MARGIN_PX = 24.0
    }
}

object ViewportMath {
    fun maxScroll(totalLines: Int, linesPerViewport: Int): Int =
        if (linesPerViewport <= 0) 0 else maxOf(0, totalLines - linesPerViewport)

    fun keepCaretVisible(scrollLine: Int, caretLine: Int, linesPerViewport: Int, totalLines: Int): Int {
        if (linesPerViewport <= 0) return 0
        val max = maxScroll(totalLines, linesPerViewport)
        if (caretLine < scrollLine) return maxOf(0, caretLine)
        if (caretLine >= scrollLine + linesPerViewport) return minOf(caretLine - linesPerViewport + 1, max)
        return scrollLine.coerceIn(0, max)
    }

    fun centerCaret(scrollLine: Int, caretLine: Int, linesPerViewport: Int, totalLines: Int, focusOffset: Int): Int {
        if (linesPerViewport <= 0) return 0
        val max = maxScroll(totalLines, linesPerViewport)
        return (caretLine - focusOffset).coerceIn(0, max)
    }
}

object FocusVisuals {
    fun currentVisualLine(visual: VisualDocument, caretOffset: Int): Int = visual.visualLineAt(caretOffset)

    fun isDimmed(visual: VisualDocument, caretOffset: Int, visualLine: Int): Boolean =
        visual[visualLine].logicalLine != visual[currentVisualLine(visual, caretOffset)].logicalLine
}

object TextLayoutUtils {
    /** Largest grapheme column whose cumulative glyph width does not exceed [xPx]. */
    fun graphemeColumnAtX(text: String, xPx: Double, measurer: ITextMeasurer, fontSizePx: Double): Int {
        if (xPx <= 0.0 || text.isEmpty()) return 0
        var consumed = 0.0
        var utf16 = 0
        var column = 0
        while (utf16 < text.length) {
            val element = Grapheme.nextElement(text, utf16)
            val width = measurer.measureTextWidth(element, fontSizePx)
            if (consumed + width > xPx) break
            consumed += width
            utf16 += element.length
            column++
        }
        return column
    }
}
