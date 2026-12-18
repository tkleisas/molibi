package com.tkleisas.athina.speech.stt

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CohereSpeechRecognizerTest {
    @Test
    fun rejectsMissingModelFileBeforeLoadingNative() {
        val error = assertFailsWith<IllegalArgumentException> {
            CohereSpeechRecognizer("/tmp/definitely-not-a-cohere-model.gguf")
        }
        assertTrue(error.message!!.contains("model not found"), error.message)
    }
}
