package gr.molibi.core

import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeMeasurer(private val widthFactor: (Char) -> Double = { 0.5 }) : ITextMeasurer {
    override fun charWidth(fontSizePx: Double): Double = widthFactor('0') * fontSizePx
    override fun measureTextWidth(text: String, fontSizePx: Double): Double =
        text.sumOf { widthFactor(it) } * fontSizePx
    override fun lineHeight(fontSizePx: Double): Double = fontSizePx * 1.4

    companion object {
        fun monospace() = FakeMeasurer { 0.5 }
        fun proportional() = FakeMeasurer {
            when (it) {
                'm', 'M', 'w', 'W' -> 0.8
                'i', 'l', 't' -> 0.3
                else -> 0.5
            }
        }
    }
}

class TextCoreTests {
    @Test fun graphemeCountsGreekAndEmoji() {
        assertEquals(3, Grapheme.count("μού"))
        assertEquals(3, Grapheme.count("μου\u0301"))
        assertEquals("μού", Grapheme.normalizeNfc("μου\u0301"))
        assertEquals(1, Grapheme.count("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"))
        assertEquals(1, Grapheme.count("\r\n"))
        assertEquals(1, Grapheme.count("\uD83C\uDDEC\uD83C\uDDF7"))
        assertEquals(2, Grapheme.count("\uD83C\uDDEC\uD83C\uDDF7\uD83C\uDDEB\uD83C\uDDF7"))
    }

    @Test fun graphemeBoundaries() {
        assertEquals(2, Grapheme.countUpTo("μού", 2))
        assertEquals(3, Grapheme.countUpTo("μού", 100))
        assertEquals(0, Grapheme.countUpTo("μού", 0))
        val text = "a\u0301b"
        assertEquals(3, text.length)
        assertEquals(2, Grapheme.nextBoundary(text, 0))
        assertEquals(3, Grapheme.nextBoundary(text, 2))
        assertEquals(0, Grapheme.prevBoundary(text, 1))
        assertEquals(0, Grapheme.prevBoundary(text, 2))
        assertEquals(2, Grapheme.prevBoundary(text, 3))
        assertEquals(listOf("a\u0301", "b"), Grapheme.elements(text))
    }

    @Test fun documentEditsNormalizeAndIndexLines() {
        val doc = TextDocument("μου\u0301\nβ")
        assertEquals("μού\nβ", doc.text)
        assertEquals(2, doc.lineCount)
        assertEquals("μού", doc.getLine(0))
        assertEquals("β", doc.getLine(1))
        assertEquals(0 to 0, doc.offsetToLineColumn(0))
        assertEquals(0 to 3, doc.offsetToLineColumn(3))
        assertEquals(1 to 0, doc.offsetToLineColumn(4))
        assertEquals(4, doc.lineColumnToOffset(1, 0))
        assertEquals(5, doc.lineColumnToOffset(1, 5).coerceAtMost(doc.length))
        doc.insert(0, "x")
        assertEquals("xμού\nβ", doc.text)
        doc.delete(0, 1)
        assertEquals("μού\nβ", doc.text)
        doc.replace(3, 1, "\n\n")
        assertEquals("μού\n\nβ", doc.text)
        assertEquals(3, doc.lineCount)
        assertEquals("", doc.getLine(1))
        assertEquals(5, doc.getLineStartOffset(2))
        assertEquals(3, doc.getLineEndOffset(0))
    }

    @Test fun editSessionCoalescesTypingAndUndoRedo() {
        val session = EditSession(TextDocument(""))
        session.insertText("a")
        session.insertText("b")
        session.insertText("c")
        assertEquals("abc", session.document.text)
        assertEquals(3, session.caretOffset)
        session.undo()
        assertEquals("", session.document.text)
        assertEquals(0, session.caretOffset)
        session.redo()
        assertEquals("abc", session.document.text)
        assertEquals(3, session.caretOffset)
    }

    @Test fun editSessionGraphemeAwareDeletion() {
        val session = EditSession(TextDocument("q\u0301b"))
        assertEquals(3, session.document.length)
        session.placeCaret(2)
        session.deleteBackward()
        assertEquals("b", session.document.text)
        assertEquals(0, session.caretOffset)
        session.deleteForward()
        assertEquals("", session.document.text)
    }

    @Test fun editSessionSelectionAndReplace() {
        val session = EditSession(TextDocument("hello world"))
        session.selectAll()
        assertEquals("hello world", session.selectedText)
        session.replaceSelectedText("Γεια")
        assertEquals("Γεια", session.document.text)
        assertEquals(4, session.caretOffset)
        session.placeCaret(0)
        session.extendTo(2)
        assertTrue(session.hasSelection)
        assertEquals("Γε", session.selectedText)
        session.replaceSelectionByTyping("X")
        assertEquals("Xια", session.document.text)
    }

    private fun EditSession.replaceSelectionByTyping(text: String) = insertText(text)

    @Test fun editSessionWordSelectionAndNavigation() {
        val session = EditSession(TextDocument("Γεια σου κόσμε"))
        session.selectWordAt(1)
        assertEquals("Γεια", session.selectedText)
        session.selectWordAt(4) // space just after word selects next word
        assertEquals("σου", session.selectedText)
        session.placeCaret(11)
        session.moveWordLeft()
        assertEquals(9, session.caretOffset)
        session.moveWordRight()
        assertEquals(14, session.caretOffset)
        session.placeCaret(0)
        session.extendWordRight()
        assertEquals("Γεια", session.selectedText)
        session.extendWordLeft()
        assertEquals("", session.selectedText)
    }

    @Test fun editSessionDeleteWordBackwardAndLineMoves() {
        val session = EditSession(TextDocument("one two   three"))
        session.placeCaret(15)
        session.deleteWordBackward()
        assertEquals("one two", session.document.text)
        session.placeCaret(0)
        session.moveEnd()
        assertEquals(7, session.caretOffset)
        session.moveHome()
        assertEquals(0, session.caretOffset)
        session.placeCaret(4)
        session.moveUp(VisualDocument(listOf(WrappedLine("one two", 0, 0))))
        assertEquals(0, session.caretOffset)
        session.moveDown(VisualDocument(listOf(WrappedLine("one two", 0, 0))))
        assertEquals(7, session.caretOffset)
    }

    @Test fun editSessionPageNavigation() {
        val text = (1..10).joinToString("\n") { "line $it" }
        val session = EditSession(TextDocument(text))
        val visual = VisualDocument(WrapEngine.wrapDocument(session.document, WrapOptions(FakeMeasurer.monospace())))
        session.placeCaret(0)
        session.movePageDown(visual, 3)
        assertEquals(visual.offsetAt(3, 0), session.caretOffset)
        session.movePageUp(visual, 3)
        assertEquals(0, session.caretOffset)
    }

    @Test fun documentStatsCountsWordsAndPages() {
        assertEquals(0, DocumentStats.countWords(""))
        assertEquals(2, DocumentStats.countWords("Γεια σου"))
        assertEquals(2, DocumentStats.countWords("είν' ωραίο"))
        assertEquals(2, DocumentStats.countWords("well-known word"))
        assertEquals(1, DocumentStats.pageNumber(0))
        assertEquals(1, DocumentStats.pageNumber(49))
        assertEquals(2, DocumentStats.pageNumber(50))
        assertEquals(1, DocumentStats.totalPages(0))
        assertEquals(1, DocumentStats.totalPages(50))
        assertEquals(2, DocumentStats.totalPages(51))
        val doc = TextDocument("Γεια σου\nμου\u0301")
        val stats = DocumentStats.compute(doc, 3, 0, 55)
        assertEquals(3, stats.words)
        assertEquals(12, stats.characters)
        assertEquals(1, stats.line)
        assertEquals(4, stats.column)
        assertEquals(1, stats.pageNumber)
        assertEquals(2, stats.totalPages)
    }

    @Test fun appSettingsRoundTripAndCorruptFallback() {
        val dir = File(System.getProperty("java.io.tmpdir"), "molibi-test-" + System.nanoTime())
        dir.mkdirs()
        try {
            val path = File(dir, "settings.json")
            val settings = AppSettings(colorSchemeId = "forest", wrapColumn = 64, typewriterMode = false, caretOffset = 12, scrollLine = 3, ttsVoice = "M2", ttsSpeed = 1.25f)
            AppSettingsStore.save(path, settings)
            val loaded = AppSettingsStore.load(path)
            assertEquals(settings, loaded)
            path.writeText("{not json")
            assertEquals("paper", AppSettingsStore.load(path).colorSchemeId)
            assertEquals("paper", AppSettingsStore.load(File(dir, "missing.json")).colorSchemeId)
        } finally { dir.deleteRecursively() }
    }

    @Test fun colorSchemesAreContrastTested() {
        assertEquals(4, ColorSchemes.all.size)
        assertEquals(ColorSchemes.dark, ColorSchemes.find("dark"))
        assertNull(ColorSchemes.find("nope"))
        for (scheme in ColorSchemes.all) {
            assertTrue(ColorMath.contrastRatio(scheme.background, scheme.ink) >= 4.5, scheme.id)
            assertTrue(ColorMath.contrastRatio(scheme.statusBarBackground, scheme.statusBarForeground) >= 4.5, scheme.id)
        }
    }

    @Test fun versionDisplayFormatsTagAndFallback() {
        assertEquals("μολύβι v0.6.0 (abc123)", VersionDisplay.format("v0.6.0", "abc123"))
        assertEquals("μολύβι v0.6.0", VersionDisplay.format("0.6.0", ""))
        assertEquals("μολύβι (dev)", VersionDisplay.format("", null))
        assertEquals("μολύβι (dev)", VersionDisplay.format("dev", "abc123"))
    }
}

class LayoutCoreTests {
    @Test fun fontScalerLinearAndClamps() {
        val r = FontScaler.computeFontSize(1000.0, 80, FakeMeasurer.monospace(), initialSizePx = 16.0)
        assertEquals(25.0, r.fontSizePx, 0.001)
        assertTrue(r.errorPx <= FontScaler.TOLERANCE_PX)
        assertEquals(20.0, FontScaler.computeFontSize(800.0, 80, FakeMeasurer.monospace(), initialSizePx = 16.0).fontSizePx, 0.001)
        assertEquals(25.0, FontScaler.computeFontSize(1000.0, 80, FakeMeasurer.monospace(), initialSizePx = 72.0).fontSizePx, 0.001)
        assertEquals(8.0, FontScaler.computeFontSize(100.0, 80, FakeMeasurer.monospace()).fontSizePx, 0.001)
        assertEquals(72.0, FontScaler.computeFontSize(10000.0, 80, FakeMeasurer.monospace()).fontSizePx, 0.001)
        assertEquals(8.0, FontScaler.computeFontSize(0.0, 80, FakeMeasurer.monospace()).fontSizePx, 0.001)
        val rng = Random(42)
        repeat(100) {
            val viewport = 100 + rng.nextDouble() * 5000
            val result = FontScaler.computeFontSize(viewport, 80, FakeMeasurer.proportional(), 8.0, 72.0, 16.0)
            assertTrue(result.fontSizePx in 8.0..72.0)
        }
    }

    private fun options(measurer: ITextMeasurer, column: Int = 80, size: Double = 10.0) =
        WrapOptions(measurer, column, size)

    @Test fun wrapsAtWordBoundariesWithinColumn() {
        val measurer = FakeMeasurer.monospace()
        val options = options(measurer)
        val text = List(200) { "aaaaaaaaaa" }.joinToString(" ")
        val lines = WrapEngine.wrapLine(text, options)
        assertTrue(lines.size > 1)
        for (line in lines) {
            assertTrue(line.length <= 80)
            assertTrue(measurer.measureTextWidth(line, 10.0) <= options.columnWidthPx + 0.001)
        }
        assertEquals(text, lines.filter { it.isNotEmpty() }.joinToString(" "))
    }

    @Test fun softBreaksOverlongWordsAndKeepsGraphemes() {
        val measurer = FakeMeasurer.monospace()
        val options = options(measurer)
        val longWord = "m".repeat(200)
        val lines = WrapEngine.wrapLine(longWord, options)
        assertTrue(lines.size >= 3)
        for (line in lines) assertTrue(measurer.measureTextWidth(line, 10.0) <= options.columnWidthPx + 0.001)
        assertEquals(longWord, lines.joinToString(""))
        val text = "a".repeat(75) + "ου\u0301"
        val single = WrapEngine.wrapLine(text, options)
        assertEquals(1, single.size)
        assertEquals(text, single[0])
    }

    @Test fun preservesIndentAndHandlesEmptyLine() {
        val options = options(FakeMeasurer.monospace(), column = 20)
        val text = "    " + List(20) { "word" }.joinToString(" ")
        val lines = WrapEngine.wrapLine(text, options)
        assertTrue(lines[0].startsWith("    "))
        assertFalse(lines[1].startsWith(" "))
        assertEquals(listOf(""), WrapEngine.wrapLine("", options))
    }

    @Test fun proportionalWrapNeverExceedsColumn() {
        val measurer = FakeMeasurer.proportional()
        val options = options(measurer)
        val text = List(60) { "mmmiii mmmiii mmmiii mmmiii" }.joinToString(" ")
        val lines = WrapEngine.wrapLine(text, options)
        assertTrue(lines.size > 1)
        for (line in lines) assertTrue(measurer.measureTextWidth(line, 10.0) <= options.columnWidthPx + 0.001)
    }

    @Test fun wrapDocumentTagsLogicalLinesAndOffsets() {
        val options = options(FakeMeasurer.monospace(), column = 20)
        val doc = TextDocument(List(3) { List(10) { "word" }.joinToString(" ") }.joinToString("\n"))
        val lines = WrapEngine.wrapDocument(doc, options)
        assertTrue(lines.size >= 6)
        assertEquals(0, lines[0].logicalLine)
        assertEquals(2, lines.last().logicalLine)
        val expectedFirstStart = doc.getLineStartOffset(1)
        val line1 = lines.first { it.logicalLine == 1 }
        assertEquals(expectedFirstStart, line1.startOffset)
        for (line in lines) {
            assertEquals(line.text, doc.text.substring(line.startOffset, line.startOffset + line.text.length))
        }
    }

    @Test fun visualDocumentMappings() {
        val doc = TextDocument("Γεια σου κόσμε")
        val lines = WrapEngine.wrapLineDetailed(doc.text, 0, 0, options(FakeMeasurer.monospace(), column = 8))
        val visual = VisualDocument(lines)
        assertTrue(visual.count >= 2)
        assertEquals(0, visual.visualLineAt(0))
        val secondStart = visual[1].startOffset
        assertEquals(1, visual.visualLineAt(secondStart))
        assertEquals(0, visual.caretColumn(0, 0))
        assertEquals(1, visual.caretColumn(0, Grapheme.nextBoundary(doc.text, 0)))
        assertEquals(secondStart, visual.offsetAt(1, 0))
    }

    @Test fun layoutEngineHandlesNarrowViewportAndOptions() {
        val measurer = FakeMeasurer.monospace()
        val engine = EditorLayoutEngine(measurer)
        val doc = TextDocument(List(10) { "a".repeat(18) }.joinToString("\n"))
        val layout = engine.computeLayout(doc, 100.0, 200.0, LayoutOptions.Default)
        assertEquals(8.0, layout.fontSizePx, 0.001)
        assertTrue(layout.columnWidthPx <= 100.0)
        // fitColumns = (100 - 24) / (0.5*8) = 19
        assertTrue(layout.visualLines.all { it.text.length <= 19 })
        assertEquals(maxOf(1, (200.0 / layout.lineHeightPx).toInt()), layout.linesPerViewport)
        assertEquals(DocumentStats.totalPages(layout.visualLines.size), layout.totalPages)
    }

    @Test fun viewportMathAndFocusAndHitMapping() {
        assertEquals(0, ViewportMath.maxScroll(10, 0))
        assertEquals(7, ViewportMath.maxScroll(10, 3))
        assertEquals(5, ViewportMath.keepCaretVisible(5, 6, 3, 20))
        assertEquals(0, ViewportMath.keepCaretVisible(5, 0, 3, 20))
        assertEquals(0, ViewportMath.centerCaret(0, 5, 10, 50, 5))
        assertEquals(20, ViewportMath.centerCaret(0, 25, 10, 50, 5))
        val visual = VisualDocument(listOf(WrappedLine("ab", 0, 0), WrappedLine("cd", 1, 2), WrappedLine("ef", 2, 4)))
        assertTrue(FocusVisuals.isDimmed(visual, 1, 2))
        assertFalse(FocusVisuals.isDimmed(visual, 1, 0))
        val measurer = FakeMeasurer.monospace()
        assertEquals(0, TextLayoutUtils.graphemeColumnAtX("abc", 0.0, measurer, 10.0))
        assertEquals(2, TextLayoutUtils.graphemeColumnAtX("abc", 10.0, measurer, 10.0))
        assertEquals(3, TextLayoutUtils.graphemeColumnAtX("abc", 100.0, measurer, 10.0))
    }
}

class LexiconAndSpellTests {
    @Test fun jsonLexiconIsAccentAndCaseInsensitive() {
        val lexicon = JsonLexicon.loadFromText(
            """[{"word":"Θάλασσα","pos":"ουσιαστικό","senses":[{"gloss":"η μεγάλη έκταση νερού","examples":["η θάλασσα είναι γαλάζια"]}],"synonyms":["πέλαγος"]}]"""
        )
        assertEquals(1, lexicon.count)
        assertEquals("Θάλασσα", lexicon.lookup("θαλασσα")?.word)
        assertEquals("Θάλασσα", lexicon.lookup("ΘΑΛΑΣΣΑ")?.word)
        assertEquals("Θάλασσα", lexicon.lookup("ΘΆΛΑΣΣΑ")?.word)
        assertNull(lexicon.lookup(""))
        assertNull(lexicon.lookup("άγνωστο"))
        val entry = lexicon.lookup("θάλασσα")!!
        assertEquals("η μεγάλη έκταση νερού", entry.senses[0].gloss)
        assertEquals(listOf("πέλαγος"), entry.synonyms)
        assertNull(CombinedLexicon(listOf(lexicon)).lookup("missing"))
    }

    @Test fun wordNetParsesIndexDataAndGloss() {
        val dir = File(System.getProperty("java.io.tmpdir"), "wn-test-" + System.nanoTime())
        dir.mkdirs()
        try {
            File(dir, "index.noun").writeText(
                "  header line ignored\n" +
                    "dog n 1 2 @ ; 1 0 00001740\n"
            )
            File(dir, "data.noun").writeText(
                "00001740 03 n 02 dog 0 canine 0 001 @ 00001930 n 0000 | a domesticated canine (a loyal dog; man's best friend)\n"
            )
            val wn = WordNetLexicon.loadFromDirectory(dir)
            assertEquals(1, wn.count)
            val entry = wn.lookup("Dog")!!
            assertEquals("dog", entry.word)
            assertEquals("ουσιαστικό", entry.partOfSpeech)
            assertEquals("a domesticated canine", entry.senses[0].gloss)
            assertEquals(listOf("a loyal dog", "man's best friend"), entry.senses[0].examples)
            assertEquals(listOf("canine"), entry.synonyms)
            assertNull(wn.lookup(""))
            assertEquals("definition" to listOf("ex"), WordNetLexicon.parseGloss("definition (ex)"))
            assertEquals("plain" to emptyList(), WordNetLexicon.parseGloss("plain"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun dictionarySpellCheckerHandlesAffixesAndSuggestions() {
        val dir = File(System.getProperty("java.io.tmpdir"), "spell-test-" + System.nanoTime())
        dir.mkdirs()
        try {
            val aff = File(dir, "t.aff")
            val dic = File(dir, "t.dic")
            aff.writeText(
                "SET UTF-8\n" +
                    "TRY abcdefghijklmnopqrstuvwxyz\n" +
                    "PFX U Y 1\n" +
                    "PFX U 0 un .\n" +
                    "SFX S Y 2\n" +
                    "SFX S 0 s [^s]\n" +
                    "SFX S 0 es [sxz]\n"
            )
            dic.writeText("3\nhello/US\ndog/S\nbox/S\n")
            val checker = DictionarySpellChecker(aff.path, dic.path, "en")
            assertTrue(checker.isCorrect("hello"))
            assertTrue(checker.isCorrect("hellos"))
            assertTrue(checker.isCorrect("unhello"))
            assertTrue(checker.isCorrect("dogs"))
            assertTrue(checker.isCorrect("boxes"))
            assertTrue(checker.isCorrect("  "))
            assertFalse(checker.isCorrect("helo"))
            assertFalse(checker.isCorrect("zzz"))
            val suggestions = checker.suggest("helo")
            assertTrue(suggestions.contains("hello"), "suggestions=$suggestions")
        } finally { dir.deleteRecursively() }
    }

    @Test fun scanMisspellingsFindsWords() {
        val checker = object : ISpellChecker {
            override val languageCode = "xx"
            override fun isCorrect(word: String) = word != "bad" && word != "κακό"
            override fun suggest(word: String) = emptyList<String>()
        }
        val found = SpellCheckService.scanMisspellings("good bad, κακό good", checker)
        assertEquals(listOf("bad", "κακό"), found.map { it.word })
        assertEquals(5, found[0].start)
        assertEquals(3, found[0].length)
        assertTrue(SpellCheckService.scanMisspellings("", checker).isEmpty())
        val combined = CombinedSpellChecker(listOf(
            object : ISpellChecker {
                override val languageCode = "a"
                override fun isCorrect(word: String) = word == "a"
                override fun suggest(word: String) = listOf("s1")
            },
            object : ISpellChecker {
                override val languageCode = "b"
                override fun isCorrect(word: String) = word == "b"
                override fun suggest(word: String) = listOf("s1", "s2")
            },
        ))
        assertEquals("a+b", combined.languageCode)
        assertTrue(combined.isCorrect("a") && combined.isCorrect("b"))
        assertEquals(listOf("s1", "s2"), combined.suggest("x"))
    }
}

class SpeechCoreTests {
    @Test fun speechTextHelpers() {
        val doc = "First paragraph.\n\nSecond line here.\nThird."
        assertEquals("Second line here.", SpeechText.paragraphAt(doc, 25))
        assertEquals("First paragraph.", SpeechText.paragraphAt(doc, 0))
        assertEquals("Third.", SpeechText.paragraphAt(doc, doc.length))
        assertEquals("Second", SpeechText.textToRead(doc, 18, 25, 0))
        assertEquals("Second line here.", SpeechText.textToRead(doc, 4, 4, 25))
        assertEquals("", SpeechText.paragraphAt("", 3))
        assertEquals("el", SpeechText.detectLanguage("Γεια σου"))
        assertEquals("en", SpeechText.detectLanguage("Hello"))
        assertTrue(SpeechText.isGreek("ἄνθρωπος"))
    }

    @Test fun relativeImportanceOfSttChunking() = kotlinx.coroutines.runBlocking {
        val engineCalls = ArrayList<FloatArray>()
        val texts = ArrayDeque(listOf("πρώτο", "δεύτερο"))
        val service = SttService({ samples, _ ->
            engineCalls.add(samples)
            if (texts.isNotEmpty()) texts.removeFirst() else "καλημέρα"
        }, SttOptions(
            rmsThreshold = 0.01f, silenceCutoffSeconds = 0.15, minSpeechSeconds = 0.1,
            preRollSeconds = 0.1, trailingPaddingSeconds = 0.05,
        ))
        val received = ArrayList<String>()
        service.onTextReady = { received.add(it) }
        service.start()
        // 0.3s speech, 0.3s silence, 0.3s speech, 0.3s silence (16 kHz -> 4800 samples each)
        service.feed(FloatArray(4800) { 0.1f })
        service.feed(FloatArray(4800))
        service.feed(FloatArray(4800) { 0.1f })
        service.feed(FloatArray(4800))
        service.stop()
        service.awaitIdle()
        assertEquals(listOf("πρώτο", "δεύτερο"), received)
        assertEquals(2, engineCalls.size)
        assertTrue(service.currentInputLevel == 0f)
        service.shutdown()
    }

    @Test fun sttStopFlushesPendingSpeechAndErrorsDoNotKillPump() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val service = SttService({ _, _ ->
            calls++
            if (calls == 1) throw IllegalStateException("boom")
            "επόμενο"
        }, SttOptions(rmsThreshold = 0.01f, silenceCutoffSeconds = 0.15, minSpeechSeconds = 0.1, preRollSeconds = 0.1))
        val received = ArrayList<String>()
        val errors = ArrayList<String>()
        service.onTextReady = { received.add(it) }
        service.onError = { errors.add(it) }
        service.start()
        service.feed(FloatArray(4800) { 0.1f })
        service.feed(FloatArray(4800))
        service.feed(FloatArray(4800) { 0.1f })
        service.stop()
        service.awaitIdle()
        assertEquals(listOf("επόμενο"), received)
        assertEquals(listOf("boom"), errors)
        service.shutdown()

        val service2 = SttService({ _, _ -> "τελικό" }, SttOptions(rmsThreshold = 0.01f, minSpeechSeconds = 0.1))
        val got = ArrayList<String>()
        service2.onTextReady = { got.add(it) }
        service2.start()
        service2.feed(FloatArray(9600) { 0.1f })
        assertTrue(service2.pendingCount == 0)
        service2.stop()
        service2.awaitIdle()
        // Stop flushes the in-progress chunk and the pump handles it.
        assertTrue(service2.pendingCount == 0)
        service2.shutdown()
    }

    @Test fun sttIgnoresShortBlipsAndEmptyInput() = kotlinx.coroutines.runBlocking {
        val calls = ArrayList<FloatArray>()
        val service = SttService({ s, _ -> calls.add(s); "x" }, SttOptions(
            rmsThreshold = 0.01f, silenceCutoffSeconds = 0.15, minSpeechSeconds = 0.3, preRollSeconds = 0.1,
        ))
        service.start()
        service.feed(FloatArray(1600) { 0.1f }) // 0.1s blip
        service.feed(FloatArray(4800))
        service.stop()
        service.awaitIdle()
        assertTrue(calls.isEmpty())
        service.shutdown()
    }
}
