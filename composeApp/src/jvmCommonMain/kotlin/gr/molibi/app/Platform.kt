package gr.molibi.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

/** Observable speech state read by Compose. */
class SpeechUiState {
    var dictating by mutableStateOf(false)
    var speaking by mutableStateOf(false)
    var loadingStt by mutableStateOf(false)
    var loadingTts by mutableStateOf(false)
    var inputLevel by mutableStateOf(0f)
    var pendingTranscriptions by mutableStateOf(0)
    var status by mutableStateOf<String?>(null)
}

/** Platform speech bridge used by the shared UI (Cohere STT + Supertonic TTS). */
interface SpeechController {
    val state: SpeechUiState
    fun toggleDictation(onText: (String) -> Unit)
    fun stopDictation()
    fun speak(text: String, voice: String, speed: Float)
    fun stopSpeaking()
    fun showStatus(message: String)
    fun clearStatus()
    fun close()
}

/** Platform seams: files/data, dialogs, clipboard, fullscreen and speech. */
interface Platform {
    /** Directory containing the offline `data/` folder (and optionally models/). */
    val dataFilesDir: File

    /** Writable directory for settings.json and autosave.txt. */
    val userDir: File

    val isAndroid: Boolean

    fun createSpeechController(): SpeechController

    fun openDocument(onResult: (ok: Boolean, name: String?, text: String?, error: String?) -> Unit)

    fun saveDocument(suggestedName: String, text: String, onResult: (ok: Boolean, name: String?, error: String?) -> Unit)

    fun copyToClipboard(text: String)

    fun pasteFromClipboard(): String?

    fun toggleFullscreen()
}

const val SAMPLE_GREEK_TEXT =
    "Ο ήλιος έδυε αργά πίσω από τα βουνά και η θάλασσα έμοιαζε φωτισμένη από χρυσάφι. " +
        "Ο γέρος ψαράς τράβηξε το δίχτυ του στην άμμο και κοίταξε τον ορίζοντα, όπου τα τελευταία σύννεφα έκαιγαν με πορτοκαλί φως.\n\n" +
        "Αύριο θα ξημέρωνε μια καινούρια μέρα, με τον ίδιο αέρα και την ίδια υπομονή. " +
        "Κάθε κύμα έφερνε μαζί του μια ιστορία, και κάθε ιστορία είχε τη δική της μυρωδιά από αλάτι και πίσσα.\n\n" +
        "Έτσι ήταν πάντα η ζωή στο νησί: αργή, βαθιά και γεμάτη σιωπή. " +
        "Ο ψαράς έκλεισε τα μάτια και άφησε τον ήχο του νερού να τον πάρει μακριά, " +
        "εκεί όπου τα λόγια δεν χρειάζονταν για να ειπωθούν οι μεγάλες αλήθειες."

val SUPPORTED_VOICES = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")
