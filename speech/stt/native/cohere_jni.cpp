// JNI bridge between the Kotlin apps and transcribe.cpp's C API.
//
// Kotlin side (same class name on Android and Desktop):
//   package com.tkleisas.localspeech.nativebridge
//   internal object CohereJni {
//       external fun nativeLoad(modelPath: String, threads: Int): Long
//       external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String?, clean: Boolean): String
//       external fun nativeUnload(handle: Long)
//       external fun nativeVersion(): String
//   }

#include <jni.h>
#include <transcribe.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct EngineHandle {
    transcribe_session *session = nullptr;
    std::mutex mu;

    ~EngineHandle() {
        if (session != nullptr) {
            transcribe_session_free(session);
            session = nullptr;
        }
    }
};

std::mutex g_registry_mu;
std::unordered_map<jlong, std::shared_ptr<EngineHandle>> g_registry;
std::atomic<jlong> g_next_id{1};

std::shared_ptr<EngineHandle> lookup(jlong id) {
    std::lock_guard<std::mutex> lock(g_registry_mu);
    auto it = g_registry.find(id);
    return it == g_registry.end() ? nullptr : it->second;
}

void throw_java(JNIEnv *env, const char *class_name, const std::string &message) {
    if (env->ExceptionCheck()) {
        return;
    }
    jclass cls = env->FindClass(class_name);
    if (cls != nullptr) {
        env->ThrowNew(cls, message.c_str());
        env->DeleteLocalRef(cls);
    }
}

// UTF-16 (Java) -> UTF-8 (C++ / transcribe.cpp).
std::string jstring_to_utf8(JNIEnv *env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const jsize len = env->GetStringLength(value);
    const jchar *chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string out;
    out.reserve(static_cast<size_t>(len) * 2);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len) {
            uint32_t lo = chars[i + 1];
            if (lo >= 0xDC00 && lo <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                ++i;
            }
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return out;
}

// UTF-8 (C++ / transcripts) -> UTF-16 (Java), so Greek and any non-BMP text is safe.
jstring utf8_to_jstring(JNIEnv *env, const std::string &input) {
    std::vector<jchar> utf16;
    utf16.reserve(input.size());
    size_t i = 0;
    while (i < input.size()) {
        uint32_t cp = 0;
        unsigned char c = static_cast<unsigned char>(input[i]);
        if (c < 0x80) {
            cp = c;
            i += 1;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < input.size()) {
            cp = ((c & 0x1F) << 6) | (static_cast<unsigned char>(input[i + 1]) & 0x3F);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < input.size()) {
            cp = ((c & 0x0F) << 12) |
                 ((static_cast<unsigned char>(input[i + 1]) & 0x3F) << 6) |
                 (static_cast<unsigned char>(input[i + 2]) & 0x3F);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < input.size()) {
            cp = ((c & 0x07) << 18) |
                 ((static_cast<unsigned char>(input[i + 1]) & 0x3F) << 12) |
                 ((static_cast<unsigned char>(input[i + 2]) & 0x3F) << 6) |
                 (static_cast<unsigned char>(input[i + 3]) & 0x3F);
            i += 4;
        } else {
            // Invalid byte: substitute U+FFFD and advance one byte.
            cp = 0xFFFD;
            i += 1;
        }
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 | (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 | (cp & 0x3FF)));
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeLoad(
        JNIEnv *env, jobject /*thiz*/, jstring model_path, jint threads) {
    const std::string path = jstring_to_utf8(env, model_path);
    if (path.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "Model path is empty.");
        return 0;
    }

    transcribe_model_load_params load_params;
    transcribe_model_load_params_init(&load_params);
    load_params.backend = TRANSCRIBE_BACKEND_AUTO;

    transcribe_session_params session_params;
    transcribe_session_params_init(&session_params);
    session_params.n_threads = threads > 0 ? static_cast<int>(threads) : 0;

    transcribe_session *session = nullptr;
    const transcribe_status st = transcribe_open(path.c_str(), &load_params, &session_params, &session);
    if (st != TRANSCRIBE_OK || session == nullptr) {
        std::string msg = "Could not load model: ";
        msg += transcribe_status_string(st);
        throw_java(env, "java/lang/IllegalStateException", msg);
        return 0;
    }

    auto handle = std::make_shared<EngineHandle>();
    handle->session = session;
    const jlong id = g_next_id.fetch_add(1);
    {
        std::lock_guard<std::mutex> lock(g_registry_mu);
        g_registry.emplace(id, std::move(handle));
    }
    return id;
}

JNIEXPORT jstring JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeTranscribe(
        JNIEnv *env, jobject /*thiz*/, jlong handle_id, jfloatArray pcm_array,
        jstring language, jboolean clean) {
    auto handle = lookup(handle_id);
    if (!handle || !handle->session) {
        throw_java(env, "java/lang/IllegalStateException", "Model is not loaded.");
        return nullptr;
    }
    if (pcm_array == nullptr) {
        throw_java(env, "java/lang/IllegalArgumentException", "Audio buffer is null.");
        return nullptr;
    }
    const jsize n_samples = env->GetArrayLength(pcm_array);
    if (n_samples <= 0) {
        return utf8_to_jstring(env, "");
    }

    std::vector<float> pcm(static_cast<size_t>(n_samples));
    env->GetFloatArrayRegion(pcm_array, 0, n_samples, pcm.data());
    if (env->ExceptionCheck()) {
        return nullptr;
    }

    const std::string lang = jstring_to_utf8(env, language);
    transcribe_run_params run_params;
    transcribe_run_params_init(&run_params);
    run_params.language = lang.empty() ? nullptr : lang.c_str();
    run_params.timestamps = TRANSCRIBE_TIMESTAMPS_NONE;
    run_params.transcript_style = clean ? TRANSCRIBE_TRANSCRIPT_STYLE_CLEAN
                                        : TRANSCRIBE_TRANSCRIPT_STYLE_VERBATIM;

    std::string text;
    std::string error;
    {
        std::lock_guard<std::mutex> lock(handle->mu);
        const transcribe_status st = transcribe_run(
            handle->session, pcm.data(), static_cast<int>(pcm.size()), &run_params);
        const char *raw = transcribe_full_text(handle->session);
        if (raw != nullptr) {
            text = raw;
        }
        if (st != TRANSCRIBE_OK && text.empty()) {
            error = "Transcription failed: ";
            error += transcribe_status_string(st);
        }
    }

    if (!error.empty()) {
        throw_java(env, "java/lang/IllegalStateException", error);
        return nullptr;
    }
    return utf8_to_jstring(env, text);
}

JNIEXPORT void JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeUnload(
        JNIEnv *env, jobject /*thiz*/, jlong handle_id) {
    if (handle_id == 0) {
        return;
    }
    std::shared_ptr<EngineHandle> removed;
    {
        std::lock_guard<std::mutex> lock(g_registry_mu);
        auto it = g_registry.find(handle_id);
        if (it != g_registry.end()) {
            removed = std::move(it->second);
            g_registry.erase(it);
        }
    }
    // `removed` destructor frees the session once any in-flight call releases it.
    (void)env;
}

JNIEXPORT jstring JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeVersion(
        JNIEnv *env, jobject /*thiz*/) {
    return utf8_to_jstring(env, transcribe_version());
}

}  // extern "C"
