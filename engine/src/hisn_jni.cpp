#include <jni.h>

#include "hisn/engine.hpp"

#include <memory>
#include <string>

namespace {

using hisn::HisnEngine;

std::string jstringToStd(JNIEnv* env, jstring jstr) {
    if (jstr == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_hisn_app_HisnNative_nativeCreate(JNIEnv* /*env*/, jobject /*thiz*/, jint inputSize) {
    hisn::EngineConfig config{};
    config.inputSize = static_cast<uint32_t>(inputSize > 0 ? inputSize : 320);
    auto engine = std::make_unique<HisnEngine>(config);
    return reinterpret_cast<jlong>(engine.release());
}

JNIEXPORT void JNICALL
Java_com_hisn_app_HisnNative_nativeDestroy(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    delete reinterpret_cast<HisnEngine*>(handle);
}

JNIEXPORT jboolean JNICALL
Java_com_hisn_app_HisnNative_nativeInit(JNIEnv* env,
                                        jobject /*thiz*/,
                                        jlong handle,
                                        jstring modelPath) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    if (engine == nullptr) {
        return JNI_FALSE;
    }
    return engine->initialize(jstringToStd(env, modelPath)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_hisn_app_HisnNative_nativeActiveBackend(JNIEnv* env, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    if (engine == nullptr) {
        return env->NewStringUTF("None");
    }
    return env->NewStringUTF(hisn::toString(engine->activeBackend()));
}

JNIEXPORT jboolean JNICALL
Java_com_hisn_app_HisnNative_nativeIsVulkanReady(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    return (engine != nullptr && engine->isVulkanReady()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_hisn_app_HisnNative_nativeIsModelLoaded(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    return (engine != nullptr && engine->isModelLoaded()) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
