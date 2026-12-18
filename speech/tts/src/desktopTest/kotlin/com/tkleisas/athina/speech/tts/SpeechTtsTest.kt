package com.tkleisas.athina.speech.tts

import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechLanguages
import com.tkleisas.athina.speech.core.TtsRequest
import com.tkleisas.athina.speech.core.WavCodec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TtsTextTest {
    @Test
    fun englishPreprocessingAddsPeriodAndLanguageTags() {
        assertEquals("<en>Hello, world.</en>", TtsText.normalizeForModel("  Hello,   world ", "en"))
        assertEquals("<en>What time is it?</en>", TtsText.normalizeForModel("What time is it?", "en"))
        assertEquals("<en>I like it.</en>", TtsText.normalizeForModel("I like it 😀👍", "en"))
    }

    @Test
    fun greekPreprocessingDecomposesAccentsAndKeepsPunctuation() {
        val normalized = TtsText.normalizeForModel("Γεια σου, τι κάνεις;", "el")
        assertTrue(normalized.startsWith("<el>"), normalized)
        assertTrue(normalized.endsWith("</el>"), normalized)
        assertTrue('\u03AC' !in normalized, "expected decomposed accent: $normalized")
        assertTrue('\u0301' in normalized, "expected combining acute: $normalized")
        assertTrue(normalized.contains("κ\u03B1\u0301νεις"), normalized)
        assertTrue(normalized.contains(";"), normalized)
        assertTrue(!normalized.contains(";."), normalized)
    }

    @Test
    fun greekTextTokenizesToSupportedIds() {
        val indexerFile = repoFile("models/tts/supertonic-3/onnx/unicode_indexer.json")
        val indexer = Regex("-?\\d+").findAll(indexerFile.readText()).map { it.value.toInt() }.toList().toIntArray()
        assertEquals(65536, indexer.size)
        val tokens = TtsText.tokenize(TtsText.normalizeForModel("Καλημέρα, τι ώρα είναι;", "el"), indexer)
        assertTrue(tokens.size > 15, "too few tokens: ${tokens.size}")
        assertTrue(tokens.all { it >= 0 })
    }

    @Test
    fun languageDetectionFromScript() {
        assertEquals("el", SpeechLanguages.detect("Γεια σου"))
        assertEquals("en", SpeechLanguages.detect("Hello there"))
        assertEquals("el", SpeechLanguages.detect("Okay, ας πάμε"))
    }

    private fun repoFile(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir?.parentFile
        }
        error("Could not find $relative from ${System.getProperty("user.dir")}")
    }
}

class SupertonicSynthesizerTest {
    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            if (dir != null && File(dir, "models/tts/supertonic-3").isDirectory) return dir!!
            dir = dir?.parentFile
        }
        error("Could not find repo root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun synthesizesEnglishAndGreekWithFp32AndInt8() = runBlocking {
        val root = repoRoot()
        val variants = listOf(
            Triple(File(root, "models/tts/supertonic-3"), false, "fp32"),
            Triple(File(root, "models/tts/supertonic-3-int8"), true, "int8"),
        ).filter { TtsFiles.isComplete(it.first) }
        assertTrue(variants.isNotEmpty(), "No Supertonic model folder found under ${root.path}")

        for ((dir, preferInt8, tag) in variants) {
            SupertonicSynthesizer(dir, preferInt8, threads = 6).use { synth ->
                assertTrue(synth.isLoaded)
                assertEquals(44_100, synth.sampleRateHz)
                assertEquals(10, synth.voices.size)
                assertEquals("female", synth.voices.first { it.id == "F2" }.gender)

                val cases = listOf(
                    Triple("Hello! This is a local voice test.", "en", "M1"),
                    Triple("Γεια σου! Αυτή είναι μια δοκιμή φωνής.", "el", "F2"),
                )
                for ((text, lang, voice) in cases) {
                    val audio = synth.synthesize(TtsRequest(text = text, language = lang, voice = voice))
                    assertTrue(audio.samples.size > 44_100, "$tag/$voice/$lang: audio too short (${audio.samples.size})")
                    assertTrue(audio.rms() > 0.02, "$tag/$voice/$lang: nearly silent rms=${audio.rms()}")
                    assertTrue(audio.samples.all { it.isFinite() })
                    val out = File("/tmp/opencode/tts-test-$tag-$lang-$voice.wav")
                    out.parentFile?.mkdirs()
                    out.writeBytes(WavCodec.encode(audio))
                }

                // Streaming a multi-sentence text emits one PCM chunk per sentence.
                val chunks = synth.stream(
                    TtsRequest(
                        text = "Good morning. How are you today? I hope you have a wonderful day.",
                        language = "en",
                        voice = "F2",
                        maxChunkChars = 30,
                    ),
                ).toList()
                assertTrue(chunks.size >= 2, "expected multiple streamed chunks, got ${chunks.size}")
                assertTrue(chunks.all { it.samples.isNotEmpty() && it.sampleRateHz == 44_100 })
                assertTrue(chunks.map { it.durationSeconds }.sum() > 2.0)
            }
        }
    }
}
