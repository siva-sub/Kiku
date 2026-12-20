#include "llama_runtime.hpp"

#include <cstdint>
#include <cstdio>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <vector>

#include "../../../llama.cpp/ggml/include/ggml-backend.h"  // IWYU pragma: keep
#include <jni.h>

namespace {

std::mutex g_create_error_mutex;
std::string g_last_create_error;

void set_create_error(const std::string &error) {
    std::lock_guard<std::mutex> lock(g_create_error_mutex);
    g_last_create_error = error;
}

std::string get_create_error() {
    std::lock_guard<std::mutex> lock(g_create_error_mutex);
    return g_last_create_error;
}

std::string read_string(JNIEnv *env, jstring value) {
    if (!value) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string text(chars);
    env->ReleaseStringUTFChars(value, chars);
    return text;
}

// GetStringUTFChars uses modified UTF-8, not the UTF-8 expected by the tokenizer and GBNF parser.
std::string read_bytes(JNIEnv *env, jbyteArray value) {
    const jsize size = env->GetArrayLength(value);
    std::string bytes(static_cast<size_t>(size), '\0');
    if (size > 0) env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte *>(bytes.data()));
    return bytes;
}

jbyteArray to_bytes(JNIEnv *env, const std::string &bytes) {
    auto *array = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (array && !bytes.empty()) {
        env->SetByteArrayRegion(array, 0, static_cast<jsize>(bytes.size()),
                                reinterpret_cast<const jbyte *>(bytes.data()));
    }
    return array;
}

jstring to_string(JNIEnv *env, const std::string &text) {
    return env->NewStringUTF(text.c_str());
}

KikuLlamaSession *as_session(jlong handle) {
    return reinterpret_cast<KikuLlamaSession *>(static_cast<intptr_t>(handle));
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    // The CPU backend variants sit beside this library in the app's extracted native lib directory.
    Dl_info info;
    if (dladdr(reinterpret_cast<void *>(&JNI_OnLoad), &info) && info.dli_fname) {
        const std::string lib_path(info.dli_fname);
        const auto slash = lib_path.rfind('/');
        if (slash != std::string::npos) {
            ggml_backend_load_all_from_path(lib_path.substr(0, slash).c_str());
        }
    }
    if (ggml_backend_reg_count() == 0) {
        fprintf(stderr, "KikuLlama: no ggml backend loaded\n");
    }
    (void) vm;
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeCreate(JNIEnv *env,
                                               jobject,
                                               jstring model_path,
                                               jint n_ctx,
                                               jint n_threads,
                                               jboolean embeddings) {
    std::string error;
    const std::string path = read_string(env, model_path);
    KikuLlamaSession *session = kiku::session_create(path, n_ctx, n_threads, embeddings == JNI_TRUE, error);
    if (!session) {
        set_create_error(error.empty() ? "session_create_failed" : error);
        return 0;
    }
    set_create_error({});
    return static_cast<jlong>(reinterpret_cast<intptr_t>(session));
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeCreatePreformatted(JNIEnv *env,
                                                           jobject,
                                                           jstring model_path,
                                                           jint n_ctx,
                                                           jint n_threads,
                                                           jobject cancelled) {
    jclass cls = env->GetObjectClass(cancelled);
    if (!cls) return 0;
    const jmethodID get = env->GetMethodID(cls, "get", "()Z");
    env->DeleteLocalRef(cls);
    if (!get) return 0;

    struct Flag { JNIEnv *env; jobject object; jmethodID get; } flag{env, cancelled, get};
    const kiku::SpecialistLoad load{
        [](float, void *data) {
            const auto *f = static_cast<const Flag *>(data);
            return f->env->CallBooleanMethod(f->object, f->get) == JNI_FALSE && !f->env->ExceptionCheck();
        },
        &flag,
    };
    std::string error;
    auto *session = kiku::session_create(read_string(env, model_path), n_ctx, n_threads, false, error, &load);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(session));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeSetLora(JNIEnv *env,
                                                jobject,
                                                jlong handle,
                                                jstring path,
                                                jfloat scale) {
    KikuLlamaSession *session = as_session(handle);
    if (!session) return JNI_FALSE;
    std::string error;
    const std::string lora_path = read_string(env, path);
    if (!kiku::session_set_lora(session, lora_path, static_cast<float>(scale), error)) {
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeLastCreateError(JNIEnv *env, jobject) {
    return to_string(env, get_create_error());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeGenerate(JNIEnv *env,
                                                 jobject,
                                                 jlong handle,
                                                 jstring system_prompt,
                                                 jstring user_prompt,
                                                 jstring grammar,
                                                 jint max_tokens,
                                                 jlong deadline_ms,
                                                 jboolean greedy,
                                                 jobject listener) {
    KikuLlamaSession *session = as_session(handle);
    if (!session) return nullptr;

    jmethodID invoke = nullptr;
    if (listener) {
        jclass listener_class = env->GetObjectClass(listener);
        invoke = env->GetMethodID(listener_class, "invoke", "(Ljava/lang/Object;)Ljava/lang/Object;");
        env->DeleteLocalRef(listener_class);
        if (!invoke) return nullptr;
    }

    const std::string system = read_string(env, system_prompt);
    const std::string prompt = read_string(env, user_prompt);
    const std::string grammar_text = read_string(env, grammar);

    std::string output;
    int32_t token_count = 0;
    const auto on_piece = [&](const char *piece, int length) {
        if (!listener) return true;
        jbyteArray chunk = to_bytes(env, std::string(piece, static_cast<size_t>(length)));
        if (!chunk) return false;
        jobject unit = env->CallObjectMethod(listener, invoke, chunk);
        env->DeleteLocalRef(chunk);
        if (unit) env->DeleteLocalRef(unit);
        return !env->ExceptionCheck();
    };

    kiku::session_generate(session, system, prompt, grammar_text, max_tokens, deadline_ms,
                           greedy == JNI_TRUE, output, token_count, on_piece);
    if (env->ExceptionCheck()) return nullptr;
    return to_bytes(env, output);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeGeneratePreformatted(JNIEnv *env,
                                                             jobject,
                                                             jlong handle,
                                                             jbyteArray prompt,
                                                             jbyteArray grammar,
                                                             jint max_tokens,
                                                             jlong deadline_ms) {
    KikuLlamaSession *session = as_session(handle);
    if (!session || !prompt || !grammar) return nullptr;
    const std::string text = read_bytes(env, prompt);
    if (env->ExceptionCheck()) return nullptr;
    const std::string rules = read_bytes(env, grammar);
    if (env->ExceptionCheck()) return nullptr;
    std::string output;
    int32_t token_count = 0;
    const auto status = kiku::session_generate(session, {}, text, rules, max_tokens, deadline_ms,
                                               true, output, token_count, {});
    return status == kiku::GenerationStatus::ENDED ? to_bytes(env, output) : nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeCancel(JNIEnv *, jobject, jlong handle) {
    kiku::session_cancel(as_session(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeLastStatus(JNIEnv *, jobject, jlong handle) {
    return kiku::session_last_status(as_session(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeLastTokenCount(JNIEnv *, jobject, jlong handle) {
    return kiku::session_last_token_count(as_session(handle));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeContextTokens(JNIEnv *, jobject, jlong handle) {
    return kiku::session_context_tokens(as_session(handle));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeLastError(JNIEnv *env, jobject, jlong handle) {
    return to_string(env, kiku::session_last_error(as_session(handle)));
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeEmbed(JNIEnv *env,
                                              jobject,
                                              jlong handle,
                                              jstring text) {
    KikuLlamaSession *session = as_session(handle);
    if (!session) return nullptr;
    std::vector<float> embedding;
    std::string error;
    if (!kiku::session_embed(session, read_string(env, text), embedding, error)) {
        return nullptr;
    }
    auto *array = env->NewFloatArray(static_cast<jsize>(embedding.size()));
    if (!array) return nullptr;
    env->SetFloatArrayRegion(array, 0, static_cast<jsize>(embedding.size()), embedding.data());
    return array;
}

extern "C" JNIEXPORT void JNICALL
Java_com_kiku_ml_text_LlamaNative_nativeDestroy(JNIEnv *, jobject, jlong handle) {
    kiku::session_destroy(as_session(handle));
}
