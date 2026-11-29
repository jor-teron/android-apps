#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <thread>
#include "engine.h"
#include "llama.h"

#define TAG "LLMClusterNative"

static void log_cb(enum ggml_log_level level, const char * text, void *) {
    int prio = level >= GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : level >= GGML_LOG_LEVEL_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(prio, TAG, "%s", text);
}

static std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return "";
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

// Java strings -> UTF-8 (proper, handles surrogate pairs) via String.getBytes("UTF-8")
static std::string jstr_utf8(JNIEnv * env, jstring s) {
    if (!s) return "";
    jclass sc = env->GetObjectClass(s);
    jmethodID gb = env->GetMethodID(sc, "getBytes", "(Ljava/lang/String;)[B");
    jstring enc = env->NewStringUTF("UTF-8");
    jbyteArray arr = (jbyteArray) env->CallObjectMethod(s, gb, enc);
    std::string r;
    if (arr) {
        jsize n = env->GetArrayLength(arr);
        r.resize(n);
        env->GetByteArrayRegion(arr, 0, n, (jbyte *) r.data());
        env->DeleteLocalRef(arr);
    }
    env->DeleteLocalRef(enc);
    env->DeleteLocalRef(sc);
    return r;
}

static std::string g_last_error;

extern "C" {

JNIEXPORT void JNICALL
Java_com_jor_llmcluster_LlamaEngine_nativeInit(JNIEnv * env, jclass, jstring libDir) {
    llama_log_set(log_cb, nullptr);
    std::string dir = jstr(env, libDir);
    engine_backend_init(dir.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_jor_llmcluster_LlamaEngine_nativeLoad(JNIEnv * env, jclass, jstring path, jint nCtx, jint nThreads) {
    std::string err;
    Engine * e = engine_load(jstr(env, path), nCtx, nThreads, err);
    g_last_error = err;
    return (jlong) e;
}

JNIEXPORT jstring JNICALL
Java_com_jor_llmcluster_LlamaEngine_nativeLastError(JNIEnv * env, jclass) {
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT void JNICALL
Java_com_jor_llmcluster_LlamaEngine_nativeFree(JNIEnv *, jclass, jlong h) {
    engine_free((Engine *) h);
}

JNIEXPORT jstring JNICALL
Java_com_jor_llmcluster_LlamaEngine_nativeInfo(JNIEnv * env, jclass, jlong h) {
    return env->NewStringUTF(engine_info((Engine *) h).c_str());
}

// returns long[]{ok, prompt_tokens, cached_tokens, gen_tokens, prompt_ms, gen_ms, dropped, finish(0 stop,1 length,2 abort,3 error)}
JNIEXPORT jlongArray JNICALL
Java_com_jor_llmcluster_LlamaEngine_nativeGenerate(JNIEnv * env, jclass, jlong h, jobjectArray roles, jobjectArray contents,
                                                   jboolean thinking, jint maxTokens, jobject callback) {
    std::vector<EngineMsg> msgs;
    jsize n = env->GetArrayLength(roles);
    for (jsize i = 0; i < n; i++) {
        jstring r = (jstring) env->GetObjectArrayElement(roles, i);
        jstring c = (jstring) env->GetObjectArrayElement(contents, i);
        msgs.push_back({jstr_utf8(env, r), jstr_utf8(env, c)});
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }
    jclass cbc = env->GetObjectClass(callback);
    jmethodID onPiece = env->GetMethodID(cbc, "onPiece", "([B)Z");
    auto cb = [&](const std::string & piece) -> bool {
        jbyteArray arr = env->NewByteArray((jsize) piece.size());
        env->SetByteArrayRegion(arr, 0, (jsize) piece.size(), (const jbyte *) piece.data());
        jboolean cont = env->CallBooleanMethod(callback, onPiece, arr);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
        return cont == JNI_TRUE;
    };
    EngineStats st = engine_generate((Engine *) h, msgs, thinking == JNI_TRUE, maxTokens, cb);
    g_last_error = st.error;
    jlong fin = st.finish_reason == "stop" ? 0 : st.finish_reason == "length" ? 1 : st.finish_reason == "abort" ? 2 : 3;
    jlong vals[8] = {st.ok ? 1 : 0, st.prompt_tokens, st.cached_tokens, st.gen_tokens,
                     (jlong) st.prompt_ms, (jlong) st.gen_ms, st.dropped_messages, fin};
    jlongArray out = env->NewLongArray(8);
    env->SetLongArrayRegion(out, 0, 8, vals);
    return out;
}

}
