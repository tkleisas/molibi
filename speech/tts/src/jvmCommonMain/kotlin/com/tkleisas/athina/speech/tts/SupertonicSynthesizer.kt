package com.tkleisas.athina.speech.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.tkleisas.athina.speech.core.PcmAudio
import com.tkleisas.athina.speech.core.SpeechSynthesizer
import com.tkleisas.athina.speech.core.TextChunker
import com.tkleisas.athina.speech.core.TtsRequest
import com.tkleisas.athina.speech.core.VoiceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.ceil

/**
 * Supertonic 3 text-to-speech on ONNX Runtime (CPU). Construct on a background
 * thread: the constructor loads the four ONNX sessions.
 *
 * @param modelDir folder containing the ONNX files (flat or `onnx/`), `tts.json`,
 *                 `unicode_indexer.json` and the JSON voice styles under `voice_styles/`.
 * @param preferInt8 prefer `*.int8.onnx` files (used on Android to save RAM/disk).
 */
class SupertonicSynthesizer(
    private val modelDir: File,
    preferInt8: Boolean = false,
    threads: Int = 4,
    private val steps: Int = DEFAULT_STEPS,
) : SpeechSynthesizer {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private var dpSession: OrtSession? = null
    private var textEncoderSession: OrtSession? = null
    private var vectorEstimatorSession: OrtSession? = null
    private var vocoderSession: OrtSession? = null

    private var indexer: IntArray = IntArray(0)
    private var sampleRateValue: Int = 44_100
    private var baseChunkSize: Int = 512
    private var chunkCompressFactor: Int = 6
    private var latentDim: Int = 24

    private val voiceCache = HashMap<String, VoiceStyle>()
    private var voiceIds: List<String> = emptyList()
    private var voiceStylesDir: File? = null

    @Volatile
    private var closed = false

    override val voices: List<VoiceInfo>
        get() = voiceIds.map { VoiceInfo(it, if (it.startsWith("F", ignoreCase = true)) "female" else "male") }

    override val sampleRateHz: Int get() = sampleRateValue

    init {
        val dpFile = TtsFiles.findModelFile(modelDir, "duration_predictor", preferInt8)
            ?: error("duration_predictor.onnx not found in ${modelDir.absolutePath}")
        val textEncoderFile = TtsFiles.findModelFile(modelDir, "text_encoder", preferInt8)
            ?: error("text_encoder.onnx not found in ${modelDir.absolutePath}")
        val vectorEstimatorFile = TtsFiles.findModelFile(modelDir, "vector_estimator", preferInt8)
            ?: error("vector_estimator.onnx not found in ${modelDir.absolutePath}")
        val vocoderFile = TtsFiles.findModelFile(modelDir, "vocoder", preferInt8)
            ?: error("vocoder.onnx not found in ${modelDir.absolutePath}")
        val configFile = TtsFiles.findMetaFile(modelDir, "tts.json")
            ?: error("tts.json not found in ${modelDir.absolutePath}")
        val indexerFile = TtsFiles.findMetaFile(modelDir, "unicode_indexer.json")
            ?: error("unicode_indexer.json not found in ${modelDir.absolutePath}")
        val stylesDir = TtsFiles.findVoiceStylesDir(modelDir)
            ?: error("voice_styles/*.json not found in ${modelDir.absolutePath}")

        parseConfig(configFile.readText())
        indexer = parseIntArray(indexerFile.readText())
        voiceStylesDir = stylesDir
        voiceIds = stylesDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .map { it.nameWithoutExtension }
            .sortedWith(compareBy({ if (it.startsWith("F", ignoreCase = true)) 0 else 1 }, { it }))
        check(voiceIds.isNotEmpty()) { "No voice styles found in ${stylesDir.absolutePath}" }

        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        try {
            dpSession = env.createSession(dpFile.absolutePath, options)
            textEncoderSession = env.createSession(textEncoderFile.absolutePath, options)
            vectorEstimatorSession = env.createSession(vectorEstimatorFile.absolutePath, options)
            vocoderSession = env.createSession(vocoderFile.absolutePath, options)
        } catch (t: Throwable) {
            close()
            throw t
        } finally {
            runCatching { options.close() }
        }
    }

    /** Global load counter so apps can see whether initialization finished. */
    val isLoaded: Boolean get() = dpSession != null && !closed

    override suspend fun synthesize(request: TtsRequest): PcmAudio = withContext(Dispatchers.Default) {
        val chunks = TextChunker.chunk(request.text, request.maxChunkChars)
        require(chunks.isNotEmpty()) { "Text is empty" }
        var result: PcmAudio? = null
        for (chunk in chunks) {
            val pcm = PcmAudio(synthesizeChunk(chunk, request.language, request.voice, request.speed), sampleRateValue, 1)
            result = if (result == null) pcm else result.concat(PcmAudio(FloatArray((sampleRateValue * SILENCE_BETWEEN_CHUNKS).toInt()), sampleRateValue, 1)).concat(pcm)
        }
        result ?: PcmAudio(FloatArray(0), sampleRateValue, 1)
    }

    override fun stream(request: TtsRequest): Flow<PcmAudio> = flow {
        val chunks = TextChunker.chunk(request.text, request.maxChunkChars)
        require(chunks.isNotEmpty()) { "Text is empty" }
        for (chunk in chunks) {
            check(!closed) { "Speech synthesizer is closed" }
            val pcm = withContext(Dispatchers.Default) {
                synthesizeChunk(chunk, request.language, request.voice, request.speed)
            }
            if (pcm.isNotEmpty()) emit(PcmAudio(pcm, sampleRateValue, 1))
        }
    }.flowOn(Dispatchers.Default)

    override fun close() {
        closed = true
        runCatching { dpSession?.close() }
        runCatching { textEncoderSession?.close() }
        runCatching { vectorEstimatorSession?.close() }
        runCatching { vocoderSession?.close() }
        dpSession = null
        textEncoderSession = null
        vectorEstimatorSession = null
        vocoderSession = null
        voiceCache.clear()
    }

    /**
     * Synthesizes one already-short chunk. [speed] is relative to the
     * reference pace (1.0 = 1.05x in the original model convention).
     */
    fun synthesizeChunk(
        text: String,
        lang: String,
        voiceId: String,
        speed: Float = 1.0f,
    ): FloatArray {
        check(!closed) { "Speech synthesizer is closed" }
        val dp = dpSession ?: error("TTS model is not loaded.")
        val textEncoder = textEncoderSession ?: error("TTS model is not loaded.")
        val vectorEstimator = vectorEstimatorSession ?: error("TTS model is not loaded.")
        val vocoder = vocoderSession ?: error("TTS model is not loaded.")
        val style = loadVoiceStyle(voiceId)
        val processed = TtsText.normalizeForModel(text, lang)
        if (processed.isEmpty()) return FloatArray(0)
        val tokenIds = TtsText.tokenize(processed, indexer)
        if (tokenIds.isEmpty()) return FloatArray(0)

        val textLen = tokenIds.size.toLong()
        val latentChannels = latentDim * chunkCompressFactor
        val chunkSize = baseChunkSize * chunkCompressFactor
        val totalSteps = steps.coerceIn(1, 16).toFloat()
        val effectiveSpeed = speed.coerceIn(0.5f, 2.0f) * 1.05f
        val rng = Random()

        val textIds = OnnxTensor.createTensor(env, LongBuffer.wrap(tokenIds), longArrayOf(1, textLen))
        val styleTtl = OnnxTensor.createTensor(env, FloatBuffer.wrap(style.ttl), longArrayOf(1, 50, 256))
        val styleDp = OnnxTensor.createTensor(env, FloatBuffer.wrap(style.dp), longArrayOf(1, 8, 16))
        val textMask = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(tokenIds.size) { 1f }), longArrayOf(1, 1, textLen))
        try {
            val durationSec: Float
            dp.run(mapOf("text_ids" to textIds, "style_dp" to styleDp, "text_mask" to textMask)).use { result ->
                val durationTensor = result.get("duration").get() as OnnxTensor
                durationSec = durationTensor.floatBuffer.get(0) / effectiveSpeed
            }
            check(durationSec.isFinite() && durationSec > 0f) { "TTS duration prediction failed." }

            val wavLenMax = durationSec.toDouble() * sampleRateValue
            val wavLengths = (durationSec.toDouble() * sampleRateValue).toLong()
            val latentLen = ceil(wavLenMax / chunkSize).toInt().coerceAtLeast(1)
            val maskLen = ((wavLengths + chunkSize - 1) / chunkSize).toInt().coerceIn(1, latentLen)

            val latentMaskData = FloatArray(latentLen) { if (it < maskLen) 1f else 0f }
            val noisyLatent = FloatArray(latentChannels * latentLen)
            for (c in 0 until latentChannels) {
                val offset = c * latentLen
                for (l in 0 until latentLen) {
                    noisyLatent[offset + l] = if (latentMaskData[l] > 0f) rng.nextGaussian().toFloat() else 0f
                }
            }

            textEncoder.run(mapOf("text_ids" to textIds, "style_ttl" to styleTtl, "text_mask" to textMask)).use { encoderResult ->
                val textEmb = encoderResult.get("text_emb").get() as OnnxTensor
                val latentShape = longArrayOf(1, latentChannels.toLong(), latentLen.toLong())
                val latentMask = OnnxTensor.createTensor(env, FloatBuffer.wrap(latentMaskData), longArrayOf(1, 1, latentLen.toLong()))
                val totalStepTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(totalSteps)), longArrayOf(1))
                try {
                    for (step in 0 until totalSteps.toInt()) {
                        val noisyLatentTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(noisyLatent), latentShape)
                        val currentStepTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(step.toFloat())), longArrayOf(1))
                        try {
                            vectorEstimator.run(
                                mapOf(
                                    "noisy_latent" to noisyLatentTensor,
                                    "text_emb" to textEmb,
                                    "style_ttl" to styleTtl,
                                    "latent_mask" to latentMask,
                                    "text_mask" to textMask,
                                    "current_step" to currentStepTensor,
                                    "total_step" to totalStepTensor,
                                ),
                            ).use { veResult ->
                                val out = veResult.get("denoised_latent").get() as OnnxTensor
                                out.floatBuffer.get(noisyLatent)
                            }
                        } finally {
                            runCatching { noisyLatentTensor.close() }
                            runCatching { currentStepTensor.close() }
                        }
                    }
                } finally {
                    runCatching { latentMask.close() }
                    runCatching { totalStepTensor.close() }
                }
            }

            val latentTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(noisyLatent), longArrayOf(1, latentChannels.toLong(), latentLen.toLong()))
            try {
                vocoder.run(mapOf("latent" to latentTensor)).use { vocoderResult ->
                    val wavTensor = vocoderResult.get("wav_tts").get() as OnnxTensor
                    val wavLen = wavTensor.info.shape[1].toInt()
                    val samples = FloatArray(wavLen)
                    wavTensor.floatBuffer.get(samples)
                    return samples
                }
            } finally {
                runCatching { latentTensor.close() }
            }
        } finally {
            runCatching { textIds.close() }
            runCatching { styleTtl.close() }
            runCatching { styleDp.close() }
            runCatching { textMask.close() }
        }
    }

    private fun parseConfig(json: String) {
        val root = Json.parseToJsonElement(json).jsonObject
        val ae = root.getValue("ae").jsonObject
        val ttl = root.getValue("ttl").jsonObject
        sampleRateValue = ae["sample_rate"]?.jsonPrimitive?.int ?: 44_100
        baseChunkSize = ae["base_chunk_size"]?.jsonPrimitive?.int ?: 512
        chunkCompressFactor = ttl["chunk_compress_factor"]?.jsonPrimitive?.int ?: 6
        latentDim = ttl["latent_dim"]?.jsonPrimitive?.int ?: 24
    }

    private fun parseIntArray(json: String): IntArray {
        val arr = Json.parseToJsonElement(json).jsonArray
        return IntArray(arr.size) { arr[it].jsonPrimitive.int }
    }

    private fun loadVoiceStyle(voiceId: String): VoiceStyle {
        val key = voiceId.trim().uppercase()
        voiceCache[key]?.let { return it }
        val dir = voiceStylesDir ?: error("TTS voice styles are not loaded.")
        val file = listOf(File(dir, "$key.json"), File(dir, "${voiceId.trim()}.json"), File(dir, "${voiceId.trim().lowercase()}.json"))
            .firstOrNull { it.isFile }
            ?: error("Voice style '$voiceId' not found. Available: ${voiceIds.joinToString()}")
        val root = Json.parseToJsonElement(file.readText()).jsonObject

        fun parse(name: String, rowsN: Int, colsN: Int): FloatArray {
            val data = root.getValue(name).jsonObject.getValue("data").jsonArray
            val rows = data[0].jsonArray
            check(rows.size >= rowsN) { "$name: expected $rowsN rows, got ${rows.size}" }
            val out = FloatArray(rowsN * colsN)
            for (i in 0 until rowsN) {
                val row = rows[i].jsonArray
                check(row.size >= colsN) { "$name row $i: expected $colsN values, got ${row.size}" }
                for (j in 0 until colsN) out[i * colsN + j] = row[j].jsonPrimitive.float
            }
            return out
        }

        val style = VoiceStyle(parse("style_ttl", 50, 256), parse("style_dp", 8, 16))
        voiceCache[key] = style
        return style
    }

    private class VoiceStyle(val ttl: FloatArray, val dp: FloatArray)

    companion object {
        const val DEFAULT_STEPS = 8
        const val SILENCE_BETWEEN_CHUNKS = 0.3
    }
}
