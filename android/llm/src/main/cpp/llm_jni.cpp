#include <jni.h>
#include <android/log.h>
#include <memory>
#include <mutex>
#include <unistd.h>

#include "llm_core.h"
#include "llama.h"
#include "ggml-backend.h"

#define TAG "aimm-llm"

static std::unique_ptr<aimm::LlmEngine> g_engine;
static std::mutex g_mutex;   // one generation at a time
static bool g_backend_ready = false;

static void log_cb(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, TAG, "%s", text);
}

static std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return "";
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

// Strings crossing JNI are built from raw UTF-8 bytes (NewStringUTF expects modified UTF-8 and breaks on emoji).
static jstring utf8(JNIEnv *env, const std::string &s) {
    jbyteArray bytes = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) s.size(), (const jbyte *) s.data());
    jclass cls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    jstring cs = env->NewStringUTF("UTF-8");
    auto r = (jstring) env->NewObject(cls, ctor, bytes, cs);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(cs);
    env->DeleteLocalRef(cls);
    return r;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_aimusicmaster_app_offline_NativeLlm_nativeLoad(JNIEnv *env, jobject, jstring libDir, jstring path, jlong offset,
                                                       jint nCtx, jint nThreads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_backend_ready) {
        llama_log_set(log_cb, nullptr);
        ggml_backend_load_all_from_path(jstr(env, libDir).c_str());
        llama_backend_init();
        g_backend_ready = true;
    }
    g_engine = std::make_unique<aimm::LlmEngine>();
    std::string err;
    if (!g_engine->load(jstr(env, path), (long) offset, nCtx, nThreads, err)) {
        g_engine.reset();
        return utf8(env, err);
    }
    return nullptr;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_aimusicmaster_app_offline_NativeLlm_nativeGenerate(JNIEnv *env, jobject thiz, jstring prompt, jstring grammar,
                                                           jint maxTokens, jfloat temp, jfloat topP, jint topK,
                                                           jfloat repeat, jint seed) {
    std::lock_guard<std::mutex> lock(g_mutex);
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(3, strCls, nullptr);
    if (!g_engine) {
        env->SetObjectArrayElement(result, 1, utf8(env, "model_not_loaded"));
        return result;
    }
    aimm::GenParams p;
    p.prompt = jstr(env, prompt);
    p.grammar = jstr(env, grammar);
    p.max_tokens = maxTokens;
    p.temperature = temp;
    p.top_p = topP;
    p.top_k = topK;
    p.repeat_penalty = repeat;
    p.seed = (unsigned int) seed;
    jclass cls = env->GetObjectClass(thiz);
    jmethodID onPiece = env->GetMethodID(cls, "onPiece", "(Ljava/lang/String;)Z");
    std::string err;
    int n = 0;
    std::string out = g_engine->generate(p, [&](const std::string &piece) {
        jstring js = utf8(env, piece);
        jboolean keep = env->CallBooleanMethod(thiz, onPiece, js);
        env->DeleteLocalRef(js);
        return keep == JNI_TRUE;
    }, err, n);
    env->SetObjectArrayElement(result, 0, utf8(env, out));
    if (!err.empty()) env->SetObjectArrayElement(result, 1, utf8(env, err));
    env->SetObjectArrayElement(result, 2, utf8(env, std::to_string(n)));
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aimusicmaster_app_offline_NativeLlm_nativeCancel(JNIEnv *, jobject) {
    // no lock: must interrupt a running generation
    if (g_engine) g_engine->cancel();
}

extern "C" JNIEXPORT void JNICALL
Java_com_aimusicmaster_app_offline_NativeLlm_nativeUnload(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_engine.reset();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_aimusicmaster_app_offline_NativeLlm_nativeSystemInfo(JNIEnv *env, jobject) {
    return utf8(env, llama_print_system_info());
}
