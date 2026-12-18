package gr.molibi.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.math.pow

enum class ThemeKind { LIGHT, DARK }

data class ColorScheme(
    val id: String,
    val displayName: String,
    val kind: ThemeKind,
    val background: Long,
    val ink: Long,
    val statusBarBackground: Long,
    val statusBarForeground: Long,
    val caret: Long,
    val selection: Long,
    val dimmedInk: Long,
    val spellError: Long,
)

object ColorSchemes {
    val paper = ColorScheme(
        "paper", "Χαρτί", ThemeKind.LIGHT,
        background = 0xFDFBF7, ink = 0x1F1B14,
        statusBarBackground = 0xF3F0E8, statusBarForeground = 0x6E685C,
        caret = 0x1F1B14, selection = 0xDCCFB0, dimmedInk = 0x9A9488, spellError = 0xBC3F32,
    )
    val dark = ColorScheme(
        "dark", "Σκοτάδι", ThemeKind.DARK,
        background = 0x1A1815, ink = 0xD8D2C4,
        statusBarBackground = 0x24211D, statusBarForeground = 0x9E978A,
        caret = 0xD8D2C4, selection = 0x3A352E, dimmedInk = 0x6E685E, spellError = 0xE07A7A,
    )
    val sepia = ColorScheme(
        "sepia", "Σέπια", ThemeKind.LIGHT,
        background = 0xF4ECD8, ink = 0x5B4636,
        statusBarBackground = 0xEAE0C6, statusBarForeground = 0x6B5945,
        caret = 0x5B4636, selection = 0xDCCFB0, dimmedInk = 0x9A8770, spellError = 0xA03B2E,
    )
    val forest = ColorScheme(
        "forest", "Δάσος", ThemeKind.DARK,
        background = 0x101B12, ink = 0xC9E2C0,
        statusBarBackground = 0x16251A, statusBarForeground = 0x8FB58A,
        caret = 0xC9E2C0, selection = 0x243A29, dimmedInk = 0x5F7A5A, spellError = 0xE08060,
    )
    val all: List<ColorScheme> = listOf(paper, dark, sepia, forest)
    fun find(id: String?): ColorScheme? = all.firstOrNull { it.id == id }
}

object ColorMath {
    fun relativeLuminance(rgb: Long): Double {
        val r = ((rgb shr 16) and 0xFF) / 255.0
        val g = ((rgb shr 8) and 0xFF) / 255.0
        val b = (rgb and 0xFF) / 255.0
        fun linear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }

    fun contrastRatio(a: Long, b: Long): Double {
        val l1 = maxOf(relativeLuminance(a), relativeLuminance(b))
        val l2 = minOf(relativeLuminance(a), relativeLuminance(b))
        return (l1 + 0.05) / (l2 + 0.05)
    }
}

/** Persisted user settings (JSON); unknown/corrupt files fall back to defaults. */
data class AppSettings(
    var colorSchemeId: String = "paper",
    var wrapColumn: Int = 80,
    var typewriterMode: Boolean = true,
    var caretOffset: Int = 0,
    var scrollLine: Int = 0,
    var ttsVoice: String = "F2",
    var ttsSpeed: Float = 1.0f,
)

object AppSettingsStore {
    fun load(path: File): AppSettings {
        return try {
            if (!path.isFile) return AppSettings()
            val root = Json.parseToJsonElement(path.readText()).jsonObject
            val defaults = AppSettings()
            AppSettings(
                colorSchemeId = root["colorSchemeId"]?.jsonPrimitive?.contentOrNull ?: defaults.colorSchemeId,
                wrapColumn = root["wrapColumn"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: defaults.wrapColumn,
                typewriterMode = root["typewriterMode"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: defaults.typewriterMode,
                caretOffset = root["caretOffset"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: defaults.caretOffset,
                scrollLine = root["scrollLine"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: defaults.scrollLine,
                ttsVoice = root["ttsVoice"]?.jsonPrimitive?.contentOrNull ?: defaults.ttsVoice,
                ttsSpeed = root["ttsSpeed"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: defaults.ttsSpeed,
            )
        } catch (_: Throwable) {
            AppSettings()
        }
    }

    fun save(path: File, settings: AppSettings) {
        path.parentFile?.mkdirs()
        val json = buildJsonObject {
            put("colorSchemeId", settings.colorSchemeId)
            put("wrapColumn", settings.wrapColumn)
            put("typewriterMode", settings.typewriterMode)
            put("caretOffset", settings.caretOffset)
            put("scrollLine", settings.scrollLine)
            put("ttsVoice", settings.ttsVoice)
            put("ttsSpeed", settings.ttsSpeed)
        }
        path.writeText(Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json))
    }
}

object VersionDisplay {
    const val APP_NAME = "μολύβι"

    fun format(version: String?, shortHash: String?): String {
        if (version.isNullOrBlank() || version.equals("dev", ignoreCase = true)) return "$APP_NAME (dev)"
        val normalized = if (version.startsWith('v') || version.startsWith('V')) version else "v$version"
        return if (shortHash.isNullOrBlank()) "$APP_NAME $normalized" else "$APP_NAME $normalized ($shortHash)"
    }
}
