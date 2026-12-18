package gr.molibi.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import gr.molibi.core.DocumentStats
import gr.molibi.core.EditSession
import gr.molibi.core.FocusVisuals
import gr.molibi.core.Grapheme
import gr.molibi.core.LayoutSnapshot
import gr.molibi.core.MisspelledWord
import gr.molibi.core.TextLayoutUtils
import gr.molibi.core.ViewportMath
import gr.molibi.core.VisualDocument
import kotlin.math.roundToInt

/** Text measurement backed by Compose's TextMeasurer with per-grapheme caching. */
class ComposeTextMeasurer(
    private val textMeasurer: TextMeasurer,
    private val density: Density,
    private val fontFamily: FontFamily = FontFamily.Default,
) : gr.molibi.core.ITextMeasurer {
    private val widths = HashMap<Pair<String, Double>, Double>()
    private val layouts = HashMap<Pair<String, Double>, TextLayoutResult>()
    private val lineHeights = HashMap<Double, Double>()

    fun styleFor(sizePx: Double): TextStyle = TextStyle(
        fontSize = (sizePx / density.density / density.fontScale).sp,
        fontFamily = fontFamily,
    )

    fun glyphLayout(grapheme: String, sizePx: Double): TextLayoutResult =
        layouts.getOrPut(grapheme to sizePx) {
            textMeasurer.measure(AnnotatedString(grapheme), styleFor(sizePx))
        }

    fun glyphWidth(grapheme: String, sizePx: Double): Double =
        widths.getOrPut(grapheme to sizePx) { glyphLayout(grapheme, sizePx).size.width.toDouble() }

    override fun charWidth(fontSizePx: Double): Double = glyphWidth("0", fontSizePx)

    override fun measureTextWidth(text: String, fontSizePx: Double): Double {
        if (text.isEmpty()) return 0.0
        var total = 0.0
        var pos = 0
        while (pos < text.length) {
            val element = Grapheme.nextElement(text, pos)
            total += glyphWidth(element, fontSizePx)
            pos += element.length
        }
        return total
    }

    override fun lineHeight(fontSizePx: Double): Double = lineHeights.getOrPut(fontSizePx) {
        textMeasurer.measure(AnnotatedString("Ag"), styleFor(fontSizePx)).size.height.toDouble()
    }
}

class EditorCallbacks(
    val onChange: () -> Unit,
    val onCopy: () -> Unit,
    val onCut: () -> Unit,
    val onPaste: () -> Unit,
    val onSelectAll: () -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onLookup: () -> Unit,
    val onToggleDictation: () -> Unit,
    val onToggleRead: () -> Unit,
    val onSave: () -> Unit,
    val onOpen: () -> Unit,
    val onNew: () -> Unit,
    val onCycleTheme: () -> Unit,
    val onToggleTypewriter: () -> Unit,
    val onToggleFullscreen: () -> Unit,
    val suggest: (String) -> List<String>,
)

private class TapTracker {
    var timeMs: Long = 0
    var pos: Offset = Offset.Zero
}

private data class ContextMenuData(val offset: Int, val position: Offset)

private fun prefixWidth(text: String, withinUtf16: Int, measurer: ComposeTextMeasurer, sizePx: Double): Float {
    var total = 0.0
    var pos = 0
    val limit = withinUtf16.coerceIn(0, text.length)
    while (pos < limit) {
        val element = Grapheme.nextElement(text, pos)
        if (pos + element.length > limit) break
        total += measurer.glyphWidth(element, sizePx)
        pos += element.length
    }
    return total.toFloat()
}

@Composable
fun EditorView(
    session: EditSession,
    revision: Int,
    layout: LayoutSnapshot,
    visual: VisualDocument,
    measurer: ComposeTextMeasurer,
    scrollLine: Int,
    onScrollLineChange: (Int) -> Unit,
    misspellings: List<MisspelledWord>,
    colors: MolibiColors,
    schemeName: String,
    isAndroid: Boolean,
    callbacks: EditorCallbacks,
    horizontalPaddingPx: Float,
    verticalPaddingPx: Float,
    modifier: Modifier = Modifier,
    onSizeChanged: (IntSize) -> Unit,
) {
    val viewConfig = LocalViewConfiguration.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    var proxy by remember {
        mutableStateOf(
            TextFieldValue(
                session.document.text,
                TextRange(session.caretOffset.coerceIn(0, session.document.length)),
            ),
        )
    }
    var menu by remember { mutableStateOf<ContextMenuData?>(null) }
    val tapTracker = remember { TapTracker() }

    val layoutState = rememberUpdatedState(layout)
    val visualState = rememberUpdatedState(visual)
    val scrollState = rememberUpdatedState(scrollLine)
    val callbacksState = rememberUpdatedState(callbacks)
    val colorsState = rememberUpdatedState(colors)
    val measurerState = rememberUpdatedState(measurer)
    val scrollChangeState = rememberUpdatedState(onScrollLineChange)

    fun syncProxy() {
        val text = session.document.text
        val caret = session.caretOffset.coerceIn(0, text.length)
        val target = TextFieldValue(text, TextRange(caret))
        if (proxy.text != target.text || proxy.selection != target.selection || proxy.composition != null) {
            proxy = target
        }
    }

    fun applyImeText(newText: String) {
        val oldText = session.document.text
        if (newText == oldText) return
        val minLen = minOf(oldText.length, newText.length)
        var prefix = 0
        while (prefix < minLen && oldText[prefix] == newText[prefix]) prefix++
        var suffix = 0
        while (suffix < minLen - prefix &&
            oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
        ) suffix++
        val removed = oldText.length - prefix - suffix
        val inserted = newText.substring(prefix, newText.length - suffix)

        if (session.hasSelection) {
            if (inserted.isNotEmpty()) session.insertText(inserted) else session.deleteBackward()
        } else if (removed == 0) {
            if (prefix == session.caretOffset) session.insertText(inserted)
            else session.replaceRange(prefix, 0, inserted)
        } else if (inserted.isEmpty() && prefix + removed == session.caretOffset) {
            repeat(removed.coerceAtMost(8)) { session.deleteBackward() }
        } else if (inserted.isEmpty() && prefix == session.caretOffset) {
            repeat(removed.coerceAtMost(8)) { session.deleteForward() }
        } else {
            session.replaceRange(prefix, removed, inserted)
        }
        callbacksState.value.onChange()
        syncProxy()
    }

    fun edited() {
        callbacksState.value.onChange()
        syncProxy()
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val ctrl = event.isCtrlPressed || event.isMetaPressed
        val shift = event.isShiftPressed
        val key = event.key
        val cb = callbacksState.value
        val l = layoutState.value
        val v = visualState.value
        when {
            key == Key.F7 -> { cb.onToggleDictation(); return true }
            key == Key.F8 -> { cb.onToggleRead(); return true }
            key == Key.F11 -> { cb.onToggleFullscreen(); return true }
            ctrl && key == Key.S -> { cb.onSave(); return true }
            ctrl && key == Key.O -> { cb.onOpen(); return true }
            ctrl && key == Key.N -> { cb.onNew(); return true }
            ctrl && shift && key == Key.T -> { cb.onCycleTheme(); return true }
            ctrl && shift && key == Key.Y -> { cb.onToggleTypewriter(); return true }
            ctrl && key == Key.L -> { cb.onLookup(); return true }
            ctrl && key == Key.C -> { cb.onCopy(); return true }
            ctrl && key == Key.X -> { cb.onCut(); return true }
            ctrl && key == Key.V -> { cb.onPaste(); return true }
            ctrl && key == Key.A -> { cb.onSelectAll(); return true }
            ctrl && key == Key.Z && shift -> { cb.onRedo(); return true }
            ctrl && key == Key.Z -> { cb.onUndo(); return true }
            ctrl && key == Key.Y -> { cb.onRedo(); return true }
            key == Key.Enter -> { session.insertNewline(); edited(); return true }
            key == Key.Backspace && ctrl -> { session.deleteWordBackward(); edited(); return true }
            key == Key.Backspace -> { session.deleteBackward(); edited(); return true }
            key == Key.Delete -> { session.deleteForward(); edited(); return true }
            key == Key.DirectionLeft && ctrl && shift -> { session.extendWordLeft(); edited(); return true }
            key == Key.DirectionRight && ctrl && shift -> { session.extendWordRight(); edited(); return true }
            key == Key.DirectionLeft && shift -> { session.extendLeft(); edited(); return true }
            key == Key.DirectionRight && shift -> { session.extendRight(); edited(); return true }
            key == Key.DirectionLeft && ctrl -> { session.moveWordLeft(); edited(); return true }
            key == Key.DirectionRight && ctrl -> { session.moveWordRight(); edited(); return true }
            key == Key.DirectionLeft -> { session.moveLeft(); edited(); return true }
            key == Key.DirectionRight -> { session.moveRight(); edited(); return true }
            key == Key.DirectionUp -> { session.moveUp(v); edited(); return true }
            key == Key.DirectionDown -> { session.moveDown(v); edited(); return true }
            key == Key.PageUp -> { session.movePageUp(v, l.linesPerViewport); edited(); return true }
            key == Key.PageDown -> { session.movePageDown(v, l.linesPerViewport); edited(); return true }
            key == Key.MoveHome && ctrl -> { session.moveToDocumentStart(); edited(); return true }
            key == Key.MoveEnd && ctrl -> { session.moveToDocumentEnd(); edited(); return true }
            key == Key.MoveHome && shift -> {
                val line = session.document.offsetToLineColumn(session.caretOffset).first
                session.extendTo(session.document.getLineStartOffset(line)); edited(); return true
            }
            key == Key.MoveEnd && shift -> {
                val line = session.document.offsetToLineColumn(session.caretOffset).first
                session.extendTo(session.document.getLineEndOffset(line)); edited(); return true
            }
            key == Key.MoveHome -> { session.moveHome(); edited(); return true }
            key == Key.MoveEnd -> { session.moveEnd(); edited(); return true }
        }
        return false
    }

    LaunchedEffect(revision) { syncProxy() }
    LaunchedEffect(Unit) {
        if (!isAndroid) runCatching { focusRequester.requestFocus() }
    }

    Box(modifier = modifier.onPreviewKeyEvent { event -> handleKeyEvent(event) }) {
        BasicTextField(
            value = proxy,
            onValueChange = { value -> applyImeText(value.text) },
            modifier = Modifier
                .matchParentSize()
                .alpha(0f)
                .focusRequester(focusRequester),
            textStyle = TextStyle(fontSize = 16.sp, color = Color.Transparent),
            cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )

        Canvas(
            modifier = Modifier
                .matchParentSize()
                .onSizeChanged(onSizeChanged)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = down.position
                        val downTime = System.currentTimeMillis()
                        val secondary = currentEvent.buttons.isSecondaryPressed
                        val l = layoutState.value
                        val v = visualState.value
                        val colX = maxOf(0f, (size.width - l.columnWidthPx.toFloat()) / 2f)

                        fun offsetAt(position: Offset): Int {
                            if (l.visualLines.isEmpty()) return 0
                            val lineHeight = l.lineHeightPx.toFloat().coerceAtLeast(1f)
                            val visibleIndex = kotlin.math.floor(((position.y - verticalPaddingPx) / lineHeight).toDouble()).toInt()
                            val visualIndex = (scrollState.value + visibleIndex).coerceIn(0, v.count - 1)
                            val line = l.visualLines[visualIndex]
                            val column = TextLayoutUtils.graphemeColumnAtX(
                                line.text, (position.x - colX).toDouble(),
                                measurerState.value, l.fontSizePx,
                            )
                            return v.offsetAt(visualIndex, column)
                        }

                        runCatching { focusRequester.requestFocus() }
                        if (isAndroid) keyboard?.show()

                        if (secondary) {
                            menu = ContextMenuData(offsetAt(downPos), downPos)
                            down.consume()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                            }
                            return@awaitEachGesture
                        }

                        val now = System.currentTimeMillis()
                        val isDoubleTap = now - tapTracker.timeMs <= 350 &&
                            (downPos - tapTracker.pos).getDistance() < viewConfig.touchSlop * 2.5f
                        tapTracker.timeMs = now
                        tapTracker.pos = downPos

                        if (isDoubleTap) {
                            session.selectWordAt(offsetAt(downPos))
                            syncProxy()
                            callbacksState.value.onChange()
                            tapTracker.timeMs = 0
                            down.consume()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                            }
                            return@awaitEachGesture
                        }

                        session.placeCaret(offsetAt(downPos))
                        syncProxy()
                        callbacksState.value.onChange()
                        down.consume()
                        var dragged = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            if ((change.position - downPos).getDistance() > viewConfig.touchSlop) {
                                dragged = true
                                session.extendTo(offsetAt(change.position))
                                syncProxy()
                                callbacksState.value.onChange()
                                change.consume()
                            }
                        }
                        if (!dragged && System.currentTimeMillis() - downTime >= viewConfig.longPressTimeoutMillis) {
                            val off = offsetAt(downPos)
                            session.selectWordAt(off)
                            syncProxy()
                            callbacksState.value.onChange()
                            menu = ContextMenuData(off, downPos)
                        }
                    }
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Scroll) {
                                val delta = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                if (delta != 0f) {
                                    val l = layoutState.value
                                    val v = visualState.value
                                    val maxScroll = ViewportMath.maxScroll(v.count, l.linesPerViewport)
                                    val next = (scrollState.value + if (delta > 0f) 3 else -3).coerceIn(0, maxScroll)
                                    if (next != scrollState.value) {
                                        scrollChangeState.value(next)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                    }
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            revision
            val width = size.width
            drawRect(colorsState.value.background, size = size)
            val l = layout
            val v = visual
            if (l.visualLines.isEmpty()) return@Canvas
            val c = colorsState.value
            val columnX = maxOf(0f, (width - l.columnWidthPx.toFloat()) / 2f)
            val lineHeight = l.lineHeightPx.toFloat()
            val visible = minOf(l.linesPerViewport, v.count - scrollLine)
            val caretVisualLine = FocusVisuals.currentVisualLine(v, session.caretOffset)
            val top = verticalPaddingPx

            for (i in 0 until visible) {
                val visualIndex = scrollLine + i
                val line = l.visualLines[visualIndex]
                val y = top + i * lineHeight

                if (visualIndex == caretVisualLine) {
                    drawRect(
                        color = c.selection.copy(alpha = 60f / 255f),
                        topLeft = Offset(columnX, y),
                        size = Size(l.columnWidthPx.toFloat(), lineHeight),
                    )
                }

                // selection highlight
                val lineStart = line.startOffset
                val lineEnd = lineStart + line.text.length
                val selStart = session.selectionStart
                val selEnd = session.selectionEnd
                if (selEnd > lineStart && selStart < lineEnd) {
                    val from = maxOf(selStart, lineStart)
                    val to = minOf(selEnd, lineEnd)
                    if (from < to) {
                        val xFrom = columnX + prefixWidth(line.text, from - lineStart, measurer, l.fontSizePx)
                        val xTo = columnX + prefixWidth(line.text, to - lineStart, measurer, l.fontSizePx)
                        drawRect(
                            color = c.selection.copy(alpha = 170f / 255f),
                            topLeft = Offset(xFrom, y),
                            size = Size(maxOf(1f, xTo - xFrom), lineHeight),
                        )
                    }
                }

                if (line.text.isNotEmpty()) {
                    val dimmed = FocusVisuals.isDimmed(v, session.caretOffset, visualIndex)
                    val color = if (dimmed) c.dimmedInk else c.ink
                    var cx = columnX
                    var utf16 = 0
                    while (utf16 < line.text.length) {
                        val element = Grapheme.nextElement(line.text, utf16)
                        val glyphLayout = measurer.glyphLayout(element, l.fontSizePx)
                        drawText(glyphLayout, color = color, topLeft = Offset(cx, y))
                        cx += measurer.glyphWidth(element, l.fontSizePx).toFloat()
                        utf16 += element.length
                    }
                }
            }

            // spell-check squiggles
            if (misspellings.isNotEmpty()) {
                val squiggleYOffset = lineHeight - 3f
                for (i in 0 until visible) {
                    val visualIndex = scrollLine + i
                    val line = l.visualLines[visualIndex]
                    val lineStart = line.startOffset
                    val lineEnd = lineStart + line.text.length
                    val y = top + i * lineHeight + squiggleYOffset
                    for (miss in misspellings) {
                        if (miss.start + miss.length <= lineStart || miss.start >= lineEnd) continue
                        val from = maxOf(miss.start, lineStart)
                        val to = minOf(miss.start + miss.length, lineEnd)
                        var x = columnX + prefixWidth(line.text, from - lineStart, measurer, l.fontSizePx)
                        val xEnd = columnX + prefixWidth(line.text, to - lineStart, measurer, l.fontSizePx)
                        val path = Path()
                        var sign = 1f
                        while (x < xEnd) {
                            val next = minOf(x + 4f, xEnd)
                            path.moveTo(x, y + sign * 1.5f)
                            path.lineTo(next, y - sign * 1.5f)
                            x = next
                            sign = -sign
                        }
                        drawPath(path, color = c.spellError, style = Stroke(width = 1f))
                    }
                }
            }

            // block caret
            val caretLine = v.visualLineAt(session.caretOffset)
            if (caretLine in scrollLine until scrollLine + l.linesPerViewport) {
                val line = l.visualLines[caretLine]
                val within = (session.caretOffset - line.startOffset).coerceIn(0, line.text.length)
                val x = columnX + prefixWidth(line.text, within, measurer, l.fontSizePx)
                val y = top + (caretLine - scrollLine) * lineHeight
                var glyph: String? = null
                var cellWidth = measurer.charWidth(l.fontSizePx).toFloat()
                if (within < line.text.length) {
                    val element = Grapheme.nextElement(line.text, within)
                    glyph = element
                    cellWidth = maxOf(cellWidth, measurer.measureTextWidth(element, l.fontSizePx).toFloat())
                }
                drawRect(color = c.caret, topLeft = Offset(x, y), size = Size(cellWidth, lineHeight))
                if (glyph != null) {
                    drawText(measurer.glyphLayout(glyph, l.fontSizePx), color = c.background, topLeft = Offset(x, y))
                }
            }
        }

        menu?.let { currentMenu ->
            Box(
                modifier = Modifier.offset {
                    IntOffset(currentMenu.position.x.roundToInt(), currentMenu.position.y.roundToInt())
                },
            ) {
                DropdownMenu(expanded = true, onDismissRequest = { menu = null }) {
                    DropdownMenuItem(text = { Text("Αποκοπή") }, onClick = {
                        menu = null
                        callbacksState.value.onCut()
                    })
                    DropdownMenuItem(text = { Text("Αντιγραφή") }, onClick = {
                        menu = null
                        callbacksState.value.onCopy()
                    })
                    DropdownMenuItem(text = { Text("Επικόλληση") }, onClick = {
                        menu = null
                        callbacksState.value.onPaste()
                    })
                    DropdownMenuItem(text = { Text("Επιλογή όλων") }, onClick = {
                        menu = null
                        callbacksState.value.onSelectAll()
                    })
                    DropdownMenuItem(text = { Text("Λεξικό") }, onClick = {
                        menu = null
                        session.placeCaret(currentMenu.offset.coerceIn(0, session.document.length))
                        callbacksState.value.onLookup()
                    })
                    val miss = misspellings.firstOrNull {
                        currentMenu.offset >= it.start && currentMenu.offset <= it.start + it.length
                    }
                    if (miss != null) {
                        HorizontalDivider()
                        val suggestions = callbacksState.value.suggest(miss.word).take(6)
                        if (suggestions.isEmpty()) {
                            DropdownMenuItem(text = { Text("Δεν υπάρχουν προτάσεις") }, onClick = {}, enabled = false)
                        } else {
                            suggestions.forEach { suggestion ->
                                DropdownMenuItem(text = { Text(suggestion) }, onClick = {
                                    menu = null
                                    session.replaceRange(miss.start, miss.length, suggestion)
                                    edited()
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}
