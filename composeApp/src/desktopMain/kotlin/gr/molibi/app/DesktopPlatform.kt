package gr.molibi.app

import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File

/** Desktop platform services: data/config paths, AWT file dialogs, clipboard, speech. */
class DesktopPlatform : Platform {
    override val isAndroid: Boolean = false

    override val dataFilesDir: File = findDataDir()

    override val userDir: File = run {
        val xdg = System.getenv("XDG_CONFIG_HOME")
        val base = if (!xdg.isNullOrBlank()) File(xdg) else File(System.getProperty("user.home"), ".config")
        File(base, "Molibi").also { it.mkdirs() }
    }

    var onToggleFullscreen: (() -> Unit)? = null

    private var speech: DesktopSpeechController? = null

    override fun createSpeechController(): SpeechController {
        val existing = speech
        if (existing != null) return existing
        return DesktopSpeechController(dataFilesDir, userDir).also { speech = it }
    }

    override fun openDocument(onResult: (Boolean, String?, String?, String?) -> Unit) {
        try {
            val dialog = FileDialog(null as Frame?, "Άνοιγμα", FileDialog.LOAD)
            dialog.isVisible = true
            val name = dialog.file
            val directory = dialog.directory
            if (name == null || directory == null) return
            val file = File(directory, name)
            val text = file.readText(Charsets.UTF_8)
            onResult(true, name, text, null)
        } catch (t: Throwable) {
            onResult(false, null, null, t.message ?: "Σφάλμα ανάγνωσης")
        }
    }

    override fun saveDocument(suggestedName: String, text: String, onResult: (Boolean, String?, String?) -> Unit) {
        try {
            val dialog = FileDialog(null as Frame?, "Αποθήκευση", FileDialog.SAVE)
            dialog.file = suggestedName
            dialog.isVisible = true
            val name = dialog.file
            val directory = dialog.directory
            if (name == null || directory == null) return
            val file = File(directory, name)
            file.writeText(text, Charsets.UTF_8)
            onResult(true, name, null)
        } catch (t: Throwable) {
            onResult(false, null, t.message ?: "Σφάλμα εγγραφής")
        }
    }

    override fun copyToClipboard(text: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }

    override fun pasteFromClipboard(): String? = runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) return@runCatching null
        clipboard.getData(DataFlavor.stringFlavor) as? String
    }.getOrNull()

    override fun toggleFullscreen() {
        onToggleFullscreen?.invoke()
    }

    fun close() {
        speech?.close()
        speech = null
    }

    private fun findDataDir(): File {
        val candidates = ArrayList<File>()
        System.getProperty("molibi.data.dir")?.takeIf { it.isNotBlank() }?.let { candidates.add(File(it)) }
        System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { candidates.add(File(it)) }
        candidates.add(File("resources/common"))
        candidates.add(File("../resources/common"))
        candidates.add(File("composeApp/../resources/common"))
        return candidates.firstOrNull { File(it, "data/greek/lexicon.json.gz").isFile } ?: File("resources/common")
    }
}
