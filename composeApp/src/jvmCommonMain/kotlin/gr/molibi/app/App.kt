package gr.molibi.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gr.molibi.core.AppSettings
import gr.molibi.core.AppSettingsStore
import gr.molibi.core.ColorSchemes
import gr.molibi.core.CombinedLexicon
import gr.molibi.core.CombinedSpellChecker
import gr.molibi.core.DictionarySpellChecker
import gr.molibi.core.DocumentStats
import gr.molibi.core.DocumentStore
import gr.molibi.core.EditSession
import gr.molibi.core.EditorLayoutEngine
import gr.molibi.core.ILexicon
import gr.molibi.core.ISpellChecker
import gr.molibi.core.JsonLexicon
import gr.molibi.core.LayoutOptions
import gr.molibi.core.LayoutSnapshot
import gr.molibi.core.LexiconEntry
import gr.molibi.core.MisspelledWord
import gr.molibi.core.SpellCheckService
import gr.molibi.core.SpeechText
import gr.molibi.core.TextDocument
import gr.molibi.core.VersionDisplay
import gr.molibi.core.ViewportMath
import gr.molibi.core.VisualDocument
import gr.molibi.core.WordNetLexicon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MolibiApp(platform: Platform) {
    val baseDensity = LocalDensity.current
    val fixedDensity = remember(baseDensity.density) { Density(baseDensity.density, 1f) }
    val settingsFile = remember { File(platform.userDir, "settings.json") }
    val autosaveFile = remember { File(platform.userDir, "autosave.txt") }
    val settings = remember { AppSettingsStore.load(settingsFile) }

    var schemeIndex by remember {
        mutableStateOf(ColorSchemes.all.indexOfFirst { it.id == settings.colorSchemeId }.coerceAtLeast(0))
    }
    val scheme = ColorSchemes.all[schemeIndex]
    val colors = remember(scheme) { scheme.toMolibiColors() }

    MolibiTheme(scheme) {
        CompositionLocalProvider(LocalDensity provides fixedDensity) {
            val textMeasurer = rememberTextMeasurer()
            val measurer = remember(textMeasurer, fixedDensity) { ComposeTextMeasurer(textMeasurer, fixedDensity) }
            val layoutEngine = remember(measurer) { EditorLayoutEngine(measurer) }

            val session = remember {
                val initial = DocumentStore.load(autosaveFile) ?: SAMPLE_GREEK_TEXT
                EditSession(TextDocument(initial)).also {
                    it.placeCaret(settings.caretOffset.coerceIn(0, it.document.length))
                }
            }
            var revision by remember { mutableStateOf(0) }
            var documentName by remember { mutableStateOf<String?>(null) }
            var wrapColumn by remember { mutableStateOf(settings.wrapColumn.coerceIn(40, 120)) }
            var typewriterMode by remember { mutableStateOf(settings.typewriterMode) }
            var voice by remember { mutableStateOf(settings.ttsVoice.takeIf { it in SUPPORTED_VOICES } ?: "F2") }
            var speed by remember { mutableStateOf(settings.ttsSpeed.coerceIn(0.75f, 1.5f)) }
            var scrollLine by remember { mutableStateOf(settings.scrollLine.coerceAtLeast(0)) }
            var editorSize by remember { mutableStateOf(IntSize.Zero) }
            var misspellings by remember { mutableStateOf<List<MisspelledWord>>(emptyList()) }
            var spellChecker by remember { mutableStateOf<ISpellChecker?>(null) }
            var lexicon by remember { mutableStateOf<ILexicon?>(null) }
            var showSettings by remember { mutableStateOf(false) }
            var showAbout by remember { mutableStateOf(false) }
            var showFileMenu by remember { mutableStateOf(false) }
            var lookupWord by remember { mutableStateOf<String?>(null) }
            var lookupEntry by remember { mutableStateOf<LexiconEntry?>(null) }
            var lookupLoading by remember { mutableStateOf(false) }
            var lexiconLoaded by remember { mutableStateOf(false) }
            var dictationStartedAt by remember { mutableStateOf(0L) }
            var clockMs by remember { mutableStateOf(0L) }

            val speechController = remember { platform.createSpeechController() }
            val speech = speechController.state

            val horizontalPaddingPx = with(fixedDensity) { 12.dp.toPx() }
            val verticalPaddingPx = with(fixedDensity) { 10.dp.toPx() }
            val layout: LayoutSnapshot? = remember(session.document.revision, editorSize, wrapColumn) {
                if (editorSize.width <= 0 || editorSize.height <= 0) return@remember null
                val viewportWidth = (editorSize.width - 2f * horizontalPaddingPx).coerceAtLeast(1f)
                val viewportHeight = (editorSize.height - 2f * verticalPaddingPx).coerceAtLeast(1f)
                layoutEngine.computeLayout(
                    session.document,
                    viewportWidth.toDouble(),
                    viewportHeight.toDouble(),
                    LayoutOptions(wrapColumn, 8.0, 72.0, 16.0),
                )
            }
            val visual: VisualDocument? = remember(layout) { layout?.let { VisualDocument(it.visualLines) } }
            val stats = remember(revision, layout, scrollLine) {
                DocumentStats.compute(
                    session.document,
                    session.caretOffset,
                    scrollLine,
                    layout?.visualLines?.size ?: 1,
                )
            }

            fun persistNow() {
                settings.colorSchemeId = scheme.id
                settings.wrapColumn = wrapColumn
                settings.typewriterMode = typewriterMode
                settings.caretOffset = session.caretOffset
                settings.scrollLine = scrollLine
                settings.ttsVoice = voice
                settings.ttsSpeed = speed
                runCatching { AppSettingsStore.save(settingsFile, settings) }
                runCatching { DocumentStore.save(autosaveFile, session.document.text) }
            }

            fun replaceDocument(text: String) {
                session.replaceRange(0, session.document.length, text)
                session.placeCaret(0)
                scrollLine = 0
                revision++
            }

            fun copySelection() {
                if (!session.hasSelection) return
                platform.copyToClipboard(session.selectedText)
                speechController.showStatus("Αντιγράφηκε")
            }

            fun cutSelection() {
                if (!session.hasSelection) return
                platform.copyToClipboard(session.selectedText)
                session.replaceSelectedText("")
                revision++
            }

            fun pasteClipboard() {
                val text = platform.pasteFromClipboard()
                if (text.isNullOrEmpty()) return
                session.replaceSelectedText(text.replace("\r\n", "\n").replace('\r', '\n'))
                revision++
            }

            fun selectAllText() {
                session.selectAll()
                revision++
            }

            fun undoEdit() {
                session.undo()
                revision++
            }

            fun redoEdit() {
                session.redo()
                revision++
            }

            fun cycleTheme() {
                schemeIndex = (schemeIndex + 1) % ColorSchemes.all.size
            }

            fun toggleTypewriter() {
                typewriterMode = !typewriterMode
            }

            fun lookupAtCaret() {
                if (!lexiconLoaded) {
                    lookupLoading = true
                    return
                }
                val lex = lexicon
                if (lex == null) {
                    speechController.showStatus("Δεν βρέθηκε λεξικό")
                    return
                }
                if (!session.hasSelection) session.selectWordAt(session.caretOffset)
                if (!session.hasSelection) {
                    speechController.showStatus("Δεν βρέθηκε λέξη")
                    return
                }
                val word = session.selectedText.trim()
                val entry = runCatching { lex.lookup(word) }.getOrNull()
                lookupWord = word
                lookupEntry = entry
                revision++
            }

            fun newDocument() {
                documentName = null
                replaceDocument("")
                speechController.showStatus("Νέο έγγραφο")
            }

            fun openDocumentFlow() {
                platform.openDocument { ok, name, text, error ->
                    if (ok && text != null) {
                        documentName = name
                        replaceDocument(text)
                        speechController.showStatus("Άνοιξε: ${name ?: ""}")
                    } else if (error != null) {
                        speechController.showStatus("Άνοιγμα απέτυχε: $error")
                    }
                }
            }

            fun saveDocumentFlow() {
                platform.saveDocument(documentName ?: "έγγραφο.txt", session.document.text) { ok, name, error ->
                    if (ok) {
                        if (name != null) documentName = name
                        speechController.showStatus("Αποθηκεύτηκε${name?.let { ": $it" } ?: ""}")
                    } else if (error != null) {
                        speechController.showStatus("Αποθήκευση απέτυχε: $error")
                    }
                }
            }

            fun toggleDictationFlow() {
                speechController.toggleDictation { dictated ->
                    val cleaned = dictated.trim()
                    if (cleaned.isNotEmpty()) {
                        session.replaceSelectedText("$cleaned ")
                        revision++
                    }
                }
            }

            fun toggleReadFlow() {
                if (speech.speaking) {
                    speechController.stopSpeaking()
                } else {
                    val text = SpeechText.textToRead(
                        session.document.text, session.selectionStart, session.selectionEnd, session.caretOffset,
                    )
                    if (text.isBlank()) speechController.showStatus("Δεν υπάρχει κείμενο για ανάγνωση")
                    else speechController.speak(text, voice, speed)
                }
            }

            val callbacks = EditorCallbacks(
                onChange = { revision++ },
                onCopy = { copySelection() },
                onCut = { cutSelection() },
                onPaste = { pasteClipboard() },
                onSelectAll = { selectAllText() },
                onUndo = { undoEdit() },
                onRedo = { redoEdit() },
                onLookup = { lookupAtCaret() },
                onToggleDictation = { toggleDictationFlow() },
                onToggleRead = { toggleReadFlow() },
                onSave = { saveDocumentFlow() },
                onOpen = { openDocumentFlow() },
                onNew = { newDocument() },
                onCycleTheme = { cycleTheme() },
                onToggleTypewriter = { toggleTypewriter() },
                onToggleFullscreen = { platform.toggleFullscreen() },
                suggest = { word -> runCatching { spellChecker?.suggest(word) }.getOrNull() ?: emptyList() },
            )

            // Load offline dictionaries once (in the background).
            LaunchedEffect(Unit) {
                val loaded = withContext(Dispatchers.IO) {
                    val data = File(platform.dataFilesDir, "data")
                    val checker = runCatching {
                        val greek = DictionarySpellChecker(
                            File(data, "spell/el_GR.aff").path,
                            File(data, "spell/el_GR.dic").path,
                            "el",
                        )
                        val english = DictionarySpellChecker(
                            File(data, "spell/en_US.aff").path,
                            File(data, "spell/en_US.dic").path,
                            "en",
                        )
                        CombinedSpellChecker(listOf(greek, english))
                    }.getOrNull()
                    val lex = runCatching {
                        val list = ArrayList<ILexicon>()
                        val greek = File(data, "greek/lexicon.json.gz")
                        if (greek.isFile) list.add(JsonLexicon.load(greek.path))
                        val wn = File(data, "wordnet/dict")
                        if (wn.isDirectory) list.add(WordNetLexicon.loadFromDirectory(wn))
                        if (list.isEmpty()) null else CombinedLexicon(list)
                    }.getOrNull()
                    checker to lex
                }
                spellChecker = loaded.first
                lexicon = loaded.second
                lexiconLoaded = true
            }

            LaunchedEffect(revision, spellChecker) {
                val checker = spellChecker ?: return@LaunchedEffect
                val text = session.document.text
                misspellings = withContext(Dispatchers.Default) {
                    runCatching { SpellCheckService.scanMisspellings(text, checker) }.getOrDefault(emptyList())
                }
            }

            LaunchedEffect(layout, revision, typewriterMode) {
                val l = layout ?: return@LaunchedEffect
                val v = visual ?: return@LaunchedEffect
                if (v.count == 0) return@LaunchedEffect
                val caretLine = v.visualLineAt(session.caretOffset.coerceIn(0, session.document.length))
                scrollLine = if (typewriterMode) {
                    ViewportMath.centerCaret(
                        scrollLine, caretLine, l.linesPerViewport, v.count,
                        maxOf(1, l.linesPerViewport / 2),
                    )
                } else {
                    ViewportMath.keepCaretVisible(scrollLine, caretLine, l.linesPerViewport, v.count)
                }
            }

            LaunchedEffect(speech.dictating) {
                if (speech.dictating) {
                    dictationStartedAt = System.currentTimeMillis()
                    while (true) {
                        clockMs = System.currentTimeMillis()
                        delay(200)
                    }
                }
            }

            LaunchedEffect(speech.status) {
                if (speech.status != null) {
                    delay(6000)
                    speechController.clearStatus()
                }
            }

            LaunchedEffect(revision, scrollLine, schemeIndex, wrapColumn, typewriterMode, voice, speed, documentName) {
                delay(400)
                persistNow()
            }

            LaunchedEffect(lexiconLoaded, lexicon) {
                if (lexiconLoaded && lookupLoading) {
                    lookupLoading = false
                    lookupAtCaret()
                }
            }

            DisposableEffect(Unit) {
                onDispose {
                    runCatching { persistNow() }
                    speechController.close()
                }
            }

            Scaffold(
                modifier = Modifier.fillMaxSize().imePadding(),
                containerColor = colors.background,
                contentColor = colors.ink,
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    text = "μολύβι",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    color = colors.ink,
                                )
                                Text(
                                    text = buildString {
                                        append(
                                            if (BuildInfo.version.isBlank() || BuildInfo.version.equals("dev", ignoreCase = true)) "(dev)"
                                            else BuildInfo.version + (if (BuildInfo.shortHash.isNotBlank()) " (${BuildInfo.shortHash})" else ""),
                                        )
                                        documentName?.let { append(" · $it") }
                                    },
                                    fontSize = 10.sp,
                                    color = colors.barForeground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = colors.barBackground,
                            titleContentColor = colors.ink,
                            actionIconContentColor = colors.barForeground,
                        ),
                        actions = {
                            TextButton(
                                onClick = { undoEdit() },
                                enabled = session.canUndo,
                                contentPadding = PaddingValues(horizontal = 6.dp),
                            ) { Text("↶", fontSize = 18.sp) }
                            TextButton(
                                onClick = { redoEdit() },
                                enabled = session.canRedo,
                                contentPadding = PaddingValues(horizontal = 6.dp),
                            ) { Text("↷", fontSize = 18.sp) }
                            Box {
                                TextButton(
                                    onClick = { showFileMenu = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) { Text("⋮", fontSize = 20.sp) }
                                DropdownMenu(
                                    expanded = showFileMenu,
                                    onDismissRequest = { showFileMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Νέο") },
                                        onClick = { showFileMenu = false; newDocument() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Άνοιγμα") },
                                        onClick = { showFileMenu = false; openDocumentFlow() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Αποθήκευση") },
                                        onClick = { showFileMenu = false; saveDocumentFlow() },
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("Θέμα: ${scheme.displayName}") },
                                        onClick = { showFileMenu = false; cycleTheme() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Ρυθμίσεις") },
                                        onClick = { showFileMenu = false; showSettings = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Σχετικά") },
                                        onClick = { showFileMenu = false; showAbout = true },
                                    )
                                }
                            }
                        },
                    )
                },
                bottomBar = {
                    Surface(color = colors.barBackground, contentColor = colors.ink) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Λέξεις ${stats.words} · Χαρακτήρες ${stats.characters} · " +
                                    "Θέση ${stats.line}:${stats.column} · Σελίδα ${stats.pageNumber}/${stats.totalPages}",
                                fontSize = 10.5.sp,
                                color = colors.barForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            if (speech.dictating) {
                                val seconds = ((clockMs - dictationStartedAt).coerceAtLeast(0L) / 1000).toInt()
                                val blocks = (speech.inputLevel * 5f).roundToInt().coerceIn(0, 5)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "● ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}",
                                        fontSize = 11.sp,
                                        color = colors.spellError,
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        repeat(5) { index ->
                                            Box(
                                                modifier = Modifier
                                                    .width(4.dp)
                                                    .height(10.dp)
                                                    .background(
                                                        color = if (index < blocks) colors.spellError
                                                        else colors.spellError.copy(alpha = 0.25f),
                                                        shape = RoundedCornerShape(1.dp),
                                                    ),
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (speech.pendingTranscriptions > 0) "Μεταγραφή…"
                                        else (speech.status ?: "Ακούω…"),
                                        fontSize = 11.sp,
                                        color = colors.spellError,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else if (speech.speaking) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("● Ανάγνωση", fontSize = 11.sp, color = colors.spellError)
                                    speech.status?.let { status ->
                                        Text(
                                            text = status,
                                            fontSize = 11.sp,
                                            color = colors.barForeground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            } else {
                                speech.status?.let { status ->
                                    Text(
                                        text = status,
                                        fontSize = 11.sp,
                                        color = colors.barForeground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = { lookupAtCaret() },
                                    modifier = Modifier.weight(1f).height(42.dp),
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                ) { Text("Λεξικό", fontSize = 12.sp, maxLines = 1) }
                                FilledTonalButton(
                                    onClick = { toggleDictationFlow() },
                                    enabled = !speech.loadingStt && !speech.loadingTts,
                                    modifier = Modifier.weight(1.25f).height(42.dp),
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                ) {
                                    Text(
                                        text = when {
                                            speech.dictating -> "■ Διακοπή"
                                            speech.loadingStt -> "Φόρτωση…"
                                            else -> "Υπαγόρευση"
                                        },
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { toggleReadFlow() },
                                    enabled = !speech.loadingTts && !speech.loadingStt,
                                    modifier = Modifier.weight(1.1f).height(42.dp),
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                ) {
                                    Text(
                                        text = when {
                                            speech.speaking -> "■ Διακοπή"
                                            speech.loadingTts -> "Φόρτωση…"
                                            else -> "Ανάγνωση"
                                        },
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (layout != null && visual != null) {
                        EditorView(
                            session = session,
                            revision = revision,
                            layout = layout,
                            visual = visual,
                            measurer = measurer,
                            scrollLine = scrollLine,
                            onScrollLineChange = { scrollLine = it },
                            misspellings = misspellings,
                            colors = colors,
                            schemeName = scheme.displayName,
                            isAndroid = platform.isAndroid,
                            callbacks = callbacks,
                            horizontalPaddingPx = horizontalPaddingPx,
                            verticalPaddingPx = verticalPaddingPx,
                            modifier = Modifier.fillMaxSize(),
                            onSizeChanged = { editorSize = it },
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { editorSize = it },
                        )
                    }

                    if (lookupWord != null) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(10.dp)
                                .fillMaxWidth(0.94f),
                            color = colors.barBackground,
                            contentColor = colors.ink,
                            shape = RoundedCornerShape(12.dp),
                            shadowElevation = 6.dp,
                            tonalElevation = 2.dp,
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = lookupWord ?: "",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 17.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    lookupEntry?.partOfSpeech?.let { pos ->
                                        Text(
                                            text = pos,
                                            fontSize = 11.sp,
                                            color = colors.barForeground,
                                            modifier = Modifier.padding(end = 8.dp),
                                        )
                                    }
                                    TextButton(onClick = { lookupWord = null; lookupEntry = null }) {
                                        Text("✕")
                                    }
                                }
                                val entry = lookupEntry
                                if (lookupLoading) {
                                    Text("Φόρτωση λεξικού…", fontSize = 13.sp, color = colors.barForeground)
                                } else if (entry == null) {
                                    Text("Δεν βρέθηκε ορισμός", fontSize = 13.sp, color = colors.barForeground)
                                } else {
                                    entry.senses.take(4).forEach { sense ->
                                        Text("• ${sense.gloss}", fontSize = 13.sp)
                                    }
                                    if (entry.synonyms.isNotEmpty()) {
                                        Text(
                                            text = "Συνώνυμα: " + entry.synonyms.take(8).joinToString(", "),
                                            fontSize = 12.sp,
                                            color = colors.barForeground,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showSettings) {
                val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ModalBottomSheet(
                    onDismissRequest = { showSettings = false },
                    sheetState = sheetState,
                    containerColor = colors.barBackground,
                    contentColor = colors.ink,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Ρυθμίσεις", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

                        Text("Θέμα", fontSize = 12.sp, color = colors.barForeground)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ColorSchemes.all.forEachIndexed { index, item ->
                                FilterChip(
                                    selected = schemeIndex == index,
                                    onClick = { schemeIndex = index },
                                    label = { Text(item.displayName, fontSize = 12.sp) },
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Στήλη $wrapColumn",
                                fontSize = 12.sp,
                                modifier = Modifier.width(105.dp),
                            )
                            Slider(
                                value = wrapColumn.toFloat(),
                                onValueChange = { wrapColumn = it.roundToInt().coerceIn(40, 120) },
                                valueRange = 40f..120f,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Ροή γραφομηχανής",
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = typewriterMode,
                                onCheckedChange = { typewriterMode = it },
                            )
                        }

                        HorizontalDivider(color = colors.barForeground.copy(alpha = 0.25f))
                        Text("Ανάγνωση (Supertonic 3)", fontSize = 12.sp, color = colors.barForeground)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SUPPORTED_VOICES.forEach { id ->
                                FilterChip(
                                    selected = voice == id,
                                    onClick = { voice = id },
                                    label = { Text(id, fontSize = 12.sp) },
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Ταχύτητα ${(speed * 100).roundToInt() / 100.0}×",
                                fontSize = 12.sp,
                                modifier = Modifier.width(130.dp),
                            )
                            Slider(
                                value = speed,
                                onValueChange = { speed = (it * 100).roundToInt() / 100f },
                                valueRange = 0.75f..1.5f,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Text(
                            text = "STT: Cohere Transcribe 2 Nano · TTS: Supertonic 3\n" +
                                "Τα δεδομένα βρίσκονται στον φάκελο εφαρμογής· δείτε data/LICENSES.md.",
                            fontSize = 11.sp,
                            color = colors.barForeground,
                        )
                    }
                }
            }

            if (showAbout) {
                AlertDialog(
                    onDismissRequest = { showAbout = false },
                    containerColor = colors.barBackground,
                    titleContentColor = colors.ink,
                    textContentColor = colors.ink,
                    title = { Text("μολύβι", fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            text = VersionDisplay.format(BuildInfo.version, BuildInfo.shortHash) + "\n\n" +
                                "Δεδομένα, με άδειες ανοιχτού περιεχομένου:\n" +
                                "• Ελληνικό & αγγλικό λεξικό ορθογραφίας — LibreOffice (LGPL/MPL)\n" +
                                "• Ελληνικό λεξικό & συνώνυμα — Βικιλεξικό (CC BY-SA 4.0)\n" +
                                "• Αγγλικό λεξικό & συνώνυμα — WordNet 3.1, Princeton University\n" +
                                "• Μοντέλο φωνής — Cohere Transcribe 2 Nano (Apache-2.0, transcribe.cpp MIT)\n" +
                                "• Μοντέλο ανάγνωσης — Supertonic 3 (OpenRAIL-M, ONNX Runtime MIT)\n\n" +
                                ".NET-free: Kotlin · Compose Multiplatform · Skiko · ONNX Runtime",
                            fontSize = 12.5.sp,
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { showAbout = false }) { Text("Κλείσιμο") }
                    },
                )
            }
        }
    }
}
