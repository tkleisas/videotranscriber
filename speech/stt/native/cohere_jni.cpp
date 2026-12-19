// JNI bridge between the Kotlin apps and transcribe.cpp's C API.
//
// Kotlin side (same class name on Android and Desktop), package
// com.tkleisas.athina.speech.stt, internal object CohereJni:
//   external fun nativeLoad(modelPath: String, threads: Int): Long
//   external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String?, clean: Boolean): String
//   external fun nativeTranscribeDetailed(handle: Long, pcm: FloatArray, language: String?, clean: Boolean, timestamps: Int): Array<Any?>?
//   external fun nativeUnload(handle: Long)
//   external fun nativeVersion(): String
//   external fun nativeVadLoad(modelPath: String): Long
//   external fun nativeVadRun(handle: Long, pcm: FloatArray, threshold: Double, minSpeechMs: Int, minSilenceMs: Int, padMs: Int, maxSpeechMs: Int): DoubleArray
//   external fun nativeVadUnload(handle: Long)
//
// nativeTranscribeDetailed returns Object[7]:
//   0: String        full text
//   1: String        detected language ("" when unknown)
//   2: double[]      segment rows, 5 values per row: t0_ms, t1_ms, first_word, n_words, speaker_id
//   3: String[]      segment texts
//   4: double[]      word rows, 3 values per row: t0_ms, t1_ms, seg_index
//   5: String[]      word texts
//   6: double[]      metadata: [returned_timestamp_kind]

#include <jni.h>
#include <transcribe.h>
#include <transcribe/vad.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <utility>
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

struct VadHandle {
    transcribe_model *model = nullptr;
    transcribe_vad_session *session = nullptr;
    std::mutex mu;

    ~VadHandle() {
        if (session != nullptr) {
            transcribe_vad_session_free(session);
            session = nullptr;
        }
        if (model != nullptr) {
            transcribe_model_free(model);
            model = nullptr;
        }
    }
};

struct SegmentRow {
    int64_t t0_ms;
    int64_t t1_ms;
    int first_word;
    int n_words;
    int speaker_id;
    std::string text;
};

struct WordRow {
    int64_t t0_ms;
    int64_t t1_ms;
    int seg_index;
    std::string text;
};

std::mutex g_registry_mu;
std::unordered_map<jlong, std::shared_ptr<EngineHandle>> g_registry;
std::mutex g_vad_registry_mu;
std::unordered_map<jlong, std::shared_ptr<VadHandle>> g_vad_registry;
std::atomic<jlong> g_next_id{1};

std::shared_ptr<EngineHandle> lookup(jlong id) {
    std::lock_guard<std::mutex> lock(g_registry_mu);
    auto it = g_registry.find(id);
    return it == g_registry.end() ? nullptr : it->second;
}

std::shared_ptr<VadHandle> lookup_vad(jlong id) {
    std::lock_guard<std::mutex> lock(g_vad_registry_mu);
    auto it = g_vad_registry.find(id);
    return it == g_vad_registry.end() ? nullptr : it->second;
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

jdoubleArray doubles_to_jarray(JNIEnv *env, const std::vector<jdouble> &values) {
    jdoubleArray array = env->NewDoubleArray(static_cast<jsize>(values.size()));
    if (array == nullptr) {
        return nullptr;
    }
    if (!values.empty()) {
        env->SetDoubleArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
    }
    return array;
}

jobjectArray strings_to_jarray(JNIEnv *env, const std::vector<std::string> &values) {
    jclass string_cls = env->FindClass("java/lang/String");
    if (string_cls == nullptr) {
        return nullptr;
    }
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(values.size()), string_cls, nullptr);
    env->DeleteLocalRef(string_cls);
    if (array == nullptr) {
        return nullptr;
    }
    for (size_t i = 0; i < values.size(); ++i) {
        jstring item = utf8_to_jstring(env, values[i]);
        if (item == nullptr) {
            return nullptr;
        }
        env->SetObjectArrayElement(array, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
        if (env->ExceptionCheck()) {
            return nullptr;
        }
    }
    return array;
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

JNIEXPORT jobjectArray JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeTranscribeDetailed(
        JNIEnv *env, jobject /*thiz*/, jlong handle_id, jfloatArray pcm_array,
        jstring language, jboolean clean, jint timestamps) {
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
        throw_java(env, "java/lang/IllegalArgumentException", "Audio buffer is empty.");
        return nullptr;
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
    int ts = static_cast<int>(timestamps);
    if (ts < 0 || ts > 4) {
        ts = static_cast<int>(TRANSCRIBE_TIMESTAMPS_WORD);
    }
    run_params.timestamps = static_cast<transcribe_timestamp_kind>(ts);
    run_params.transcript_style = clean ? TRANSCRIBE_TRANSCRIPT_STYLE_CLEAN
                                        : TRANSCRIBE_TRANSCRIPT_STYLE_VERBATIM;

    std::string full_text;
    std::string detected_language;
    int returned_kind = 0;
    std::vector<SegmentRow> segments;
    std::vector<WordRow> words;
    std::string error;
    {
        std::lock_guard<std::mutex> lock(handle->mu);
        const transcribe_status st = transcribe_run(
            handle->session, pcm.data(), static_cast<int>(pcm.size()), &run_params);
        const char *raw = transcribe_full_text(handle->session);
        if (raw != nullptr) {
            full_text = raw;
        }
        if (st != TRANSCRIBE_OK && full_text.empty()) {
            error = "Transcription failed: ";
            error += transcribe_status_string(st);
        } else {
            returned_kind = static_cast<int>(transcribe_returned_timestamp_kind(handle->session));
            const char *dl = transcribe_detected_language(handle->session);
            if (dl != nullptr) {
                detected_language = dl;
            }
            const int n_segments = transcribe_n_segments(handle->session);
            segments.reserve(static_cast<size_t>(n_segments > 0 ? n_segments : 0));
            for (int i = 0; i < n_segments; ++i) {
                transcribe_segment seg;
                transcribe_segment_init(&seg);
                if (transcribe_get_segment(handle->session, i, &seg) == TRANSCRIBE_OK && seg.text != nullptr) {
                    segments.push_back(SegmentRow{
                        seg.t0_ms,
                        seg.t1_ms,
                        seg.first_word,
                        seg.n_words,
                        seg.speaker_id,
                        std::string(seg.text),
                    });
                }
            }
            const int n_words = transcribe_n_words(handle->session);
            words.reserve(static_cast<size_t>(n_words > 0 ? n_words : 0));
            for (int i = 0; i < n_words; ++i) {
                transcribe_word word;
                transcribe_word_init(&word);
                if (transcribe_get_word(handle->session, i, &word) == TRANSCRIBE_OK && word.text != nullptr) {
                    words.push_back(WordRow{
                        word.t0_ms,
                        word.t1_ms,
                        word.seg_index,
                        std::string(word.text),
                    });
                }
            }
        }
    }

    if (!error.empty()) {
        throw_java(env, "java/lang/IllegalStateException", error);
        return nullptr;
    }

    jclass object_cls = env->FindClass("java/lang/Object");
    if (object_cls == nullptr) {
        return nullptr;
    }
    jobjectArray result = env->NewObjectArray(7, object_cls, nullptr);
    env->DeleteLocalRef(object_cls);
    if (result == nullptr) {
        return nullptr;
    }

    jstring text_item = utf8_to_jstring(env, full_text);
    jstring lang_item = utf8_to_jstring(env, detected_language);
    env->SetObjectArrayElement(result, 0, text_item);
    env->SetObjectArrayElement(result, 1, lang_item);
    env->DeleteLocalRef(text_item);
    env->DeleteLocalRef(lang_item);

    std::vector<jdouble> segment_meta;
    segment_meta.reserve(segments.size() * 5);
    std::vector<std::string> segment_texts;
    segment_texts.reserve(segments.size());
    for (const SegmentRow &row : segments) {
        segment_meta.push_back(static_cast<jdouble>(row.t0_ms));
        segment_meta.push_back(static_cast<jdouble>(row.t1_ms));
        segment_meta.push_back(static_cast<jdouble>(row.first_word));
        segment_meta.push_back(static_cast<jdouble>(row.n_words));
        segment_meta.push_back(static_cast<jdouble>(row.speaker_id));
        segment_texts.push_back(row.text);
    }
    jdoubleArray seg_meta_array = doubles_to_jarray(env, segment_meta);
    jobjectArray seg_text_array = strings_to_jarray(env, segment_texts);
    if (seg_meta_array != nullptr) {
        env->SetObjectArrayElement(result, 2, seg_meta_array);
        env->DeleteLocalRef(seg_meta_array);
    }
    if (seg_text_array != nullptr) {
        env->SetObjectArrayElement(result, 3, seg_text_array);
        env->DeleteLocalRef(seg_text_array);
    }
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(result);
        return nullptr;
    }

    std::vector<jdouble> word_meta;
    word_meta.reserve(words.size() * 3);
    std::vector<std::string> word_texts;
    word_texts.reserve(words.size());
    for (const WordRow &row : words) {
        word_meta.push_back(static_cast<jdouble>(row.t0_ms));
        word_meta.push_back(static_cast<jdouble>(row.t1_ms));
        word_meta.push_back(static_cast<jdouble>(row.seg_index));
        word_texts.push_back(row.text);
    }
    jdoubleArray word_meta_array = doubles_to_jarray(env, word_meta);
    jobjectArray word_text_array = strings_to_jarray(env, word_texts);
    if (word_meta_array != nullptr) {
        env->SetObjectArrayElement(result, 4, word_meta_array);
        env->DeleteLocalRef(word_meta_array);
    }
    if (word_text_array != nullptr) {
        env->SetObjectArrayElement(result, 5, word_text_array);
        env->DeleteLocalRef(word_text_array);
    }
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(result);
        return nullptr;
    }

    std::vector<jdouble> meta = {static_cast<jdouble>(returned_kind)};
    jdoubleArray meta_array = doubles_to_jarray(env, meta);
    if (meta_array != nullptr) {
        env->SetObjectArrayElement(result, 6, meta_array);
        env->DeleteLocalRef(meta_array);
    }
    return result;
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

JNIEXPORT jlong JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeVadLoad(
        JNIEnv *env, jobject /*thiz*/, jstring model_path) {
    const std::string path = jstring_to_utf8(env, model_path);
    if (path.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "VAD model path is empty.");
        return 0;
    }

    transcribe_model *model = nullptr;
    const transcribe_status load_st = transcribe_model_load_file(path.c_str(), nullptr, &model);
    if (load_st != TRANSCRIBE_OK || model == nullptr) {
        std::string msg = "Could not load VAD model: ";
        msg += transcribe_status_string(load_st);
        throw_java(env, "java/lang/IllegalStateException", msg);
        return 0;
    }
    if ((transcribe_model_roles(model) & TRANSCRIBE_ROLE_VAD) == 0) {
        transcribe_model_free(model);
        throw_java(env, "java/lang/IllegalStateException", "Model does not support the VAD role.");
        return 0;
    }

    transcribe_vad_session *session = nullptr;
    const transcribe_status session_st = transcribe_vad_session_init(model, nullptr, &session);
    if (session_st != TRANSCRIBE_OK || session == nullptr) {
        transcribe_model_free(model);
        std::string msg = "Could not create VAD session: ";
        msg += transcribe_status_string(session_st);
        throw_java(env, "java/lang/IllegalStateException", msg);
        return 0;
    }

    auto handle = std::make_shared<VadHandle>();
    handle->model = model;
    handle->session = session;
    const jlong id = g_next_id.fetch_add(1);
    {
        std::lock_guard<std::mutex> lock(g_vad_registry_mu);
        g_vad_registry.emplace(id, std::move(handle));
    }
    return id;
}

JNIEXPORT jdoubleArray JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeVadRun(
        JNIEnv *env, jobject /*thiz*/, jlong handle_id, jfloatArray pcm_array,
        jdouble threshold, jint min_speech_ms, jint min_silence_ms,
        jint pad_ms, jint max_speech_ms) {
    auto handle = lookup_vad(handle_id);
    if (!handle || !handle->session) {
        throw_java(env, "java/lang/IllegalStateException", "VAD model is not loaded.");
        return nullptr;
    }
    if (pcm_array == nullptr) {
        throw_java(env, "java/lang/IllegalArgumentException", "Audio buffer is null.");
        return nullptr;
    }
    const jsize n_samples = env->GetArrayLength(pcm_array);
    if (n_samples <= 0) {
        return doubles_to_jarray(env, {});
    }
    std::vector<float> pcm(static_cast<size_t>(n_samples));
    env->GetFloatArrayRegion(pcm_array, 0, n_samples, pcm.data());
    if (env->ExceptionCheck()) {
        return nullptr;
    }

    transcribe_vad_params params;
    transcribe_vad_params_init(&params);
    if (threshold >= 0.0) {
        params.threshold = static_cast<double>(threshold);
    }
    if (min_speech_ms >= 0) {
        params.min_speech_ms = static_cast<int32_t>(min_speech_ms);
    }
    if (min_silence_ms >= 0) {
        params.min_silence_ms = static_cast<int32_t>(min_silence_ms);
    }
    if (pad_ms >= 0) {
        params.speech_pad_ms = static_cast<int32_t>(pad_ms);
    }
    if (max_speech_ms >= 0) {
        params.max_speech_ms = static_cast<int32_t>(max_speech_ms);
    }

    std::vector<jdouble> spans;
    std::string error;
    {
        std::lock_guard<std::mutex> lock(handle->mu);
        const transcribe_status st = transcribe_vad_run(
            handle->session, pcm.data(), static_cast<int>(pcm.size()), &params);
        if (st != TRANSCRIBE_OK) {
            error = "VAD failed: ";
            error += transcribe_status_string(st);
        } else {
            transcribe_vad_result result;
            transcribe_vad_result_init(&result);
            const transcribe_status rst = transcribe_vad_get_result(handle->session, &result);
            if (rst != TRANSCRIBE_OK) {
                error = "VAD result unavailable: ";
                error += transcribe_status_string(rst);
            } else {
                spans.reserve(static_cast<size_t>(result.n_segments > 0 ? result.n_segments : 0) * 2);
                for (int i = 0; i < result.n_segments; ++i) {
                    transcribe_vad_segment seg;
                    transcribe_vad_segment_init(&seg);
                    if (transcribe_vad_get_segment(handle->session, i, &seg) == TRANSCRIBE_OK) {
                        spans.push_back(static_cast<jdouble>(seg.start_sample));
                        spans.push_back(static_cast<jdouble>(seg.end_sample));
                    }
                }
            }
        }
    }

    if (!error.empty()) {
        throw_java(env, "java/lang/IllegalStateException", error);
        return nullptr;
    }
    return doubles_to_jarray(env, spans);
}

JNIEXPORT void JNICALL
Java_com_tkleisas_athina_speech_stt_CohereJni_nativeVadUnload(
        JNIEnv *env, jobject /*thiz*/, jlong handle_id) {
    if (handle_id == 0) {
        return;
    }
    std::shared_ptr<VadHandle> removed;
    {
        std::lock_guard<std::mutex> lock(g_vad_registry_mu);
        auto it = g_vad_registry.find(handle_id);
        if (it != g_vad_registry.end()) {
            removed = std::move(it->second);
            g_vad_registry.erase(it);
        }
    }
    (void)env;
}

}  // extern "C"
