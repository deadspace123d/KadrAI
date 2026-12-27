#include <jni.h>
#include <llama.h>
#include <cstdint>
#include <mutex>
#include <string>

namespace {
std::once_flag backend_once;
std::mutex model_mutex;

void throwJava(JNIEnv* env, const char* type, const char* message) {
    jclass cls = env->FindClass(type);
    if (cls != nullptr) {
        env->ThrowNew(cls, message);
        env->DeleteLocalRef(cls);
    }
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_ru_jarvis_app_llm_NativeLlama_nativeLoad(
    JNIEnv* env, jobject, jstring path) {
    if (path == nullptr) {
        throwJava(env, "java/lang/IllegalArgumentException", "Model path is null");
        return 0;
    }
    const char* raw = env->GetStringUTFChars(path, nullptr);
    if (raw == nullptr) return 0;
    std::string file(raw);
    env->ReleaseStringUTFChars(path, raw);
    if (file.empty()) {
        throwJava(env, "java/lang/IllegalArgumentException", "Model path is empty");
        return 0;
    }

    std::lock_guard<std::mutex> lock(model_mutex);
    std::call_once(backend_once, [] { llama_backend_init(); });
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    llama_model* model = llama_model_load_from_file(file.c_str(), params);
    if (model == nullptr) {
        throwJava(env, "java/io/IOException", "Unable to load GGUF model");
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(model));
}

extern "C" JNIEXPORT void JNICALL
Java_ru_jarvis_app_llm_NativeLlama_nativeFree(
    JNIEnv*, jobject, jlong handle) {
    if (handle == 0) return;
    std::lock_guard<std::mutex> lock(model_mutex);
    auto* model = reinterpret_cast<llama_model*>(static_cast<intptr_t>(handle));
    llama_model_free(model);
}

extern "C" JNIEXPORT jlong JNICALL
Java_ru_jarvis_app_llm_NativeLlama_nativeCreateContext(
    JNIEnv* env, jobject, jlong modelHandle, jint nCtx, jint nThreads) {
    if (modelHandle == 0 || nCtx <= 0 || nThreads <= 0) {
        throwJava(env, "java/lang/IllegalArgumentException", "Invalid model or context parameters");
        return 0;
    }
    std::lock_guard<std::mutex> lock(model_mutex);
    auto* model = reinterpret_cast<llama_model*>(static_cast<intptr_t>(modelHandle));
    auto params = llama_context_default_params();
    params.n_ctx = static_cast<uint32_t>(nCtx);
    params.n_threads = nThreads;
    params.n_threads_batch = nThreads;
    auto* ctx = llama_init_from_model(model, params);
    if (ctx == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "Unable to create llama context");
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(ctx));
}

extern "C" JNIEXPORT void JNICALL
Java_ru_jarvis_app_llm_NativeLlama_nativeFreeContext(
    JNIEnv*, jobject, jlong contextHandle) {
    if (contextHandle == 0) return;
    std::lock_guard<std::mutex> lock(model_mutex);
    auto* ctx = reinterpret_cast<llama_context*>(static_cast<intptr_t>(contextHandle));
    llama_free(ctx);
}
