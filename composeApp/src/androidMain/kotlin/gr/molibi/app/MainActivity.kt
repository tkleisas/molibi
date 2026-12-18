package gr.molibi.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : ComponentActivity(), Platform {
    override val dataFilesDir: File get() = filesDir
    override val userDir: File get() = filesDir
    override val isAndroid: Boolean get() = true

    private var speech: AndroidSpeechController? = null
    private var pendingOpen: ((Boolean, String?, String?, String?) -> Unit)? = null
    private var pendingSave: Pair<((Boolean, String?, String?) -> Unit), String>? = null
    private var pendingMicGrant: (() -> Unit)? = null
    private var pendingMicDenied: (() -> Unit)? = null

    private val micPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val grant = pendingMicGrant
        val deny = pendingMicDenied
        pendingMicGrant = null
        pendingMicDenied = null
        if (granted) grant?.invoke() else deny?.invoke()
    }

    private val openDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val callback = pendingOpen
        pendingOpen = null
        if (uri == null) {
            callback?.invoke(false, null, null, null)
            return@registerForActivityResult
        }
        runCatching {
            val name = displayName(uri)
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            callback?.invoke(true, name, text, null)
        }.onFailure { callback?.invoke(false, null, null, it.message ?: "Σφάλμα ανάγνωσης") }
    }

    private val createDocumentLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        val pending = pendingSave
        pendingSave = null
        if (pending == null) return@registerForActivityResult
        val callback = pending.first
        val text = pending.second
        if (uri == null) {
            callback(false, null, null)
            return@registerForActivityResult
        }
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(text) }
            val name = displayName(uri) ?: uri.lastPathSegment
            callback(true, name, null)
        }.onFailure { callback(false, null, it.message ?: "Σφάλμα εγγραφής") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        copyDataAssets()
        val controller = AndroidSpeechController(
            context = applicationContext,
            requestMicPermission = { onGranted, onDenied ->
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    onGranted()
                } else {
                    pendingMicGrant = onGranted
                    pendingMicDenied = onDenied
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
        )
        speech = controller
        setContent { MolibiApp(this) }
    }

    override fun onDestroy() {
        speech?.close()
        speech = null
        super.onDestroy()
    }

    override fun createSpeechController(): SpeechController =
        speech ?: error("Speech controller is not initialized")

    override fun openDocument(onResult: (Boolean, String?, String?, String?) -> Unit) {
        pendingOpen = onResult
        openDocumentLauncher.launch(arrayOf("text/plain", "text/*", "*/*"))
    }

    override fun saveDocument(
        suggestedName: String,
        text: String,
        onResult: (Boolean, String?, String?) -> Unit,
    ) {
        pendingSave = onResult to text
        createDocumentLauncher.launch(suggestedName)
    }

    override fun copyToClipboard(text: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("molibi", text))
    }

    override fun pasteFromClipboard(): String? {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    override fun toggleFullscreen() {
        // Phones are already fullscreen; desktop handles F11.
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun copyDataAssets() {
        val destination = File(filesDir, "data")
        val marker = File(filesDir, ".data-version")
        val stamp = "${BuildInfo.version}-${BuildInfo.shortHash}"
        if (marker.isFile && marker.readText() == stamp && File(destination, "greek/lexicon.json.gz").isFile &&
            File(destination, "spell/el_GR.dic").isFile
        ) return
        runCatching {
            fun copyTree(assetPath: String, output: File) {
                val children = assets.list(assetPath) ?: emptyArray()
                if (children.isEmpty()) {
                    output.parentFile?.mkdirs()
                    assets.open(assetPath).use { input ->
                        output.outputStream().use { out -> input.copyTo(out) }
                    }
                } else {
                    output.mkdirs()
                    for (child in children) copyTree("$assetPath/$child", File(output, child))
                }
            }
            copyTree("data", destination)
            marker.writeText(stamp)
        }
    }
}
