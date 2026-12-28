#include <jni.h>
#include <android/log.h>
#define LOG_TAG "JARVIS_NATIVE"
#include <cstdarg>
#include <cstdio>
namespace { void appendLog(const char* fmt, ...); }
#define LOGD(...) appendLog(__VA_ARGS__)
#include <llama.h>
#include <cstdint>
#include <mutex>
#include <string>

namespace {
std::once_flag backend_once;
std::mutex model_mutex;
std::mutex log_mutex;
std::string g_last_log;
constexpr size_t LOG_CAP = 8192;

void appendLog(const char* fmt, ...) {
    char line[1024];
    va_list args;
    va_start(args, fmt);
    std::vsnprintf(line, sizeof(line), fmt, args);
    va_end(args);
    __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, "%s", line);
    std::lock_guard<std::mutex> guard(log_mutex);
    g_last_log.append(line).push_back('\n');
    if (g_last_log.size() > LOG_CAP) {
        size_t cut = g_last_log.size() - LOG_CAP + 32;
        size_t next = g_last_log.find('\n', cut);
        if (next != std::string::npos) g_last_log.erase(0, next + 1);
        else g_last_log.erase(0, cut);
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ru_jarvis_app_llm_NativeLlama_nativeGetLastLog(JNIEnv* env, jobject) {
    std::string snapshot;
    {
        std::lock_guard<std::mutex> guard(log_mutex);
        snapshot = g_last_log;
    }
    auto result = env->NewByteArray(static_cast<jsize>(snapshot.size()));
    if (result && !snapshot.empty()) env->SetByteArrayRegion(result, 0, static_cast<jsize>(snapshot.size()), reinterpret_cast<const jbyte*>(snapshot.data()));
    return result;
}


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
    params.no_perf = false;
    LOGD("ctx params: n_ctx=%u n_batch=%u n_ubatch=%u n_threads=%d n_threads_batch=%d flash_attn=%d type_k=%d type_v=%d offload_kqv=%d no_perf=%d",params.n_ctx,params.n_batch,params.n_ubatch,params.n_threads,params.n_threads_batch,(int)params.flash_attn_type,(int)params.type_k,(int)params.type_v,(int)params.offload_kqv,(int)params.no_perf);
    auto* ctx = llama_init_from_model(model, params);
    LOGD("context created=%d",ctx != nullptr);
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

#include <algorithm>
#include <climits>
#include <memory>
#include <vector>

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ru_jarvis_app_llm_NativeLlama_nativeGenerate(JNIEnv* env, jobject, jlong mh, jlong ch, jbyteArray bytes, jint maxTokens) {
    { std::lock_guard<std::mutex> guard(log_mutex); g_last_log.clear(); }
    LOGD("generate entry model=%lld ctx=%lld maxTokens=%d promptSize=%d", (long long)mh, (long long)ch, maxTokens, bytes ? env->GetArrayLength(bytes) : -1);
    std::lock_guard<std::mutex> lock(model_mutex);
    LOGD("generate mutex acquired");
    auto fail = [&](const char* msg) -> jbyteArray { LOGD("generate error: %s", msg); throwJava(env, "java/lang/IllegalStateException", msg); return nullptr; };
    if (!mh || !ch || !bytes || maxTokens <= 0) return fail("Invalid generation parameters");
    auto* model = reinterpret_cast<llama_model*>(static_cast<intptr_t>(mh));
    auto* ctx = reinterpret_cast<llama_context*>(static_cast<intptr_t>(ch));
    if (llama_get_model(ctx) != model) return fail("Context belongs to another model");
    const auto* vocab = llama_model_get_vocab(model);
    int32_t size = env->GetArrayLength(bytes);
    if (size <= 0) return fail("Empty prompt");
    std::string prompt(static_cast<size_t>(size), '\0');
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(prompt.data()));
    if (env->ExceptionCheck()) return nullptr;
    int32_t n = llama_tokenize(vocab, prompt.data(), size, nullptr, 0, true, true);
    if (n >= 0 || n == INT32_MIN) return fail("Token count failed");
    std::vector<llama_token> tokens(static_cast<size_t>(-n));
    n = llama_tokenize(vocab, prompt.data(), size, tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    if (n <= 0) return fail("Tokenization failed");
    LOGD("tokenized nTokens=%d", n);
    uint32_t nc = llama_n_ctx(ctx), nb = llama_n_batch(ctx);
    LOGD("nCtx=%u nBatch=%u nUbatch=%u nThreads=%d nThreadsBatch=%d", nc, nb, llama_n_ubatch(ctx), llama_n_threads(ctx), llama_n_threads_batch(ctx));
    if (static_cast<uint32_t>(n) >= nc || !nb) return fail("Prompt exceeds context size");
    int32_t limit = static_cast<int32_t>(std::min<uint32_t>(static_cast<uint32_t>(maxTokens), nc-static_cast<uint32_t>(n)));
    int32_t bs = std::min<int32_t>(nb, JARVIS_PROMPT_BATCH);
    LOGD("prompt batch size=%d", bs);
    const bool hasEncoder = llama_model_has_encoder(model);
    LOGD("model has encoder=%d", hasEncoder ? 1 : 0);
    if (hasEncoder) return fail("Encoder models are not supported");
    auto memory = llama_get_memory(ctx);
    if (!memory) return fail("Context memory is null");
    llama_memory_clear(memory, true);
    LOGD("memory clear: done");
    struct Guard {
        llama_batch_ext* b;
        explicit Guard(llama_context* ctx) : b(llama_batch_ext_init(ctx)) {}
        ~Guard() { if (b) llama_batch_ext_free(b); }
    } batch(ctx);
    if (!batch.b) return fail("Batch allocation failed");
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!sampler) return fail("Sampler allocation failed");
    auto* penalties=llama_sampler_init_penalties(llama_vocab_n_tokens(vocab),64,1.1f,0.0f,0.0f);
    auto* topP=llama_sampler_init_top_p(0.9f,1);
    auto* temp=llama_sampler_init_temp(0.7f);
    auto* dist=llama_sampler_init_dist(LLAMA_DEFAULT_SEED);
    if (!penalties || !topP || !temp || !dist) {
        if(penalties) llama_sampler_free(penalties);
        if(topP) llama_sampler_free(topP);
        if(temp) llama_sampler_free(temp);
        if(dist) llama_sampler_free(dist);
        return fail("Sampler allocation failed");
    }
    llama_sampler_chain_add(sampler.get(),penalties);
    llama_sampler_chain_add(sampler.get(),topP);
    llama_sampler_chain_add(sampler.get(),temp);
    llama_sampler_chain_add(sampler.get(),dist);
    for(int32_t off=0;off<n;) {
        int32_t count=std::min(bs,n-off);
        llama_batch_ext_clear(batch.b);
        for(int32_t i=0;i<count;++i) {
            const int32_t idx=llama_batch_ext_add_token(batch.b,0,tokens[off+i]);
            llama_pos pos=off+i;
            if(idx<0 || !llama_batch_ext_set_pos(batch.b,idx,&pos)) return fail("Prompt batch setup failed");
            if(off+i==n-1 && !llama_batch_ext_set_output_logits(batch.b,idx,true)) return fail("Prompt logits setup failed");
        }
        LOGD("prompt process before offset=%d count=%d n_tokens=%d",off,count,count);
        int32_t rc=llama_process(ctx,LLAMA_PROCESS_TYPE_DECODE,batch.b);
        LOGD("prompt process after rc=%d",rc);
        if(rc!=0) return fail("Prompt decode failed");
        off+=count;
    }
    for(auto token:tokens) llama_sampler_accept(sampler.get(),token);
    std::string out;
    for(int32_t i=0;i<limit;++i) {
        LOGD("sample before i=%d",i);
        llama_token token=llama_sampler_sample(sampler.get(),ctx,-1);
        if(i<30) LOGD("sample after i=%d token=%d",i,token);
        if(token==LLAMA_TOKEN_NULL) return fail("Sampling failed");
        if(llama_vocab_is_eog(vocab,token)) break;
        char buf[256];
        int32_t len=llama_token_to_piece(vocab,token,buf,sizeof(buf),0,false);
        if(i<30) LOGD("piece i=%d token=%d len=%d",i,token,len);
        if(len==INT32_MIN) return fail("Token conversion overflow");
        if(len<0) {
            std::vector<char> large(static_cast<size_t>(-len));
            len=llama_token_to_piece(vocab,token,large.data(),static_cast<int32_t>(large.size()),0,false);
            if(len<0) return fail("Token conversion failed");
            out.append(large.data(),static_cast<size_t>(len));
        } else out.append(buf,static_cast<size_t>(len));
        if(i+1==limit) break;
        llama_batch_ext_clear(batch.b);
        const int32_t idx=llama_batch_ext_add_token(batch.b,0,token);
        llama_pos pos=n+i;
        if(idx<0 || !llama_batch_ext_set_pos(batch.b,idx,&pos) || !llama_batch_ext_set_output_logits(batch.b,idx,true)) return fail("Generation batch setup failed");
        LOGD("generation process before i=%d n_tokens=1 pos=%d",i,pos);
        int32_t rc=llama_process(ctx,LLAMA_PROCESS_TYPE_DECODE,batch.b);
        LOGD("generation process after i=%d rc=%d",i,rc);
        if(rc!=0) return fail("Generation decode failed");
    }
    LOGD("generate end output.size=%zu",out.size());
    llama_perf_context_print(ctx);
    auto result=env->NewByteArray(static_cast<jsize>(out.size()));
    if(result && !out.empty()) env->SetByteArrayRegion(result,0,static_cast<jsize>(out.size()),reinterpret_cast<const jbyte*>(out.data()));
    return result;
}
