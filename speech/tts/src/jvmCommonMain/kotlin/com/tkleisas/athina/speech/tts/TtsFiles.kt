package com.tkleisas.athina.speech.tts

import java.io.File

/** Locates the files of a Supertonic 3 ONNX model directory (flat or `onnx/` layout). */
object TtsFiles {
    val MODEL_BASES = listOf("duration_predictor", "text_encoder", "vector_estimator", "vocoder")

    fun searchDirs(dir: File): List<File> = listOf(dir, File(dir, "onnx"))

    fun findModelFile(dir: File, base: String, preferInt8: Boolean): File? {
        val names = if (preferInt8) {
            listOf("$base.int8.onnx", "$base.onnx")
        } else {
            listOf("$base.onnx", "$base.int8.onnx")
        }
        for (searchDir in searchDirs(dir)) {
            if (!searchDir.isDirectory) continue
            for (name in names) {
                val candidate = File(searchDir, name)
                if (candidate.isFile && candidate.length() > 0L) return candidate
            }
        }
        return null
    }

    fun findMetaFile(dir: File, name: String): File? {
        for (searchDir in listOf(dir, File(dir, "onnx"))) {
            val candidate = File(searchDir, name)
            if (candidate.isFile) return candidate
        }
        return null
    }

    fun findVoiceStylesDir(dir: File): File? {
        val candidates = listOf(File(dir, "voice_styles"), File(dir, "onnx/voice_styles"), File(dir, "styles"))
        return candidates.firstOrNull { it.isDirectory && (it.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.isNotEmpty() == true) }
    }

    fun isComplete(dir: File): Boolean {
        if (!dir.isDirectory) return false
        if (MODEL_BASES.any { findModelFile(dir, it, preferInt8 = false) == null }) return false
        if (findMetaFile(dir, "tts.json") == null) return false
        if (findMetaFile(dir, "unicode_indexer.json") == null) return false
        return findVoiceStylesDir(dir) != null
    }

    fun isComplete(path: String?): Boolean = !path.isNullOrBlank() && isComplete(File(path))
}
