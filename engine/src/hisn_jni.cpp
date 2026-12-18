#include <jni.h>

#include "hisn/engine.hpp"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#ifdef __ANDROID__
#include <dlfcn.h>
#endif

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

#ifdef __ANDROID__
struct AImageDecoder;
struct AImageDecoderHeaderInfo;

constexpr int32_t kBitmapFormatRgba8888 = 1;
constexpr int kImageDecoderSuccess = 0;

struct ImageDecoderApi {
    using CreateFromBufferFn = int (*)(const void*, size_t, AImageDecoder**);
    using GetHeaderInfoFn = const AImageDecoderHeaderInfo* (*)(const AImageDecoder*);
    using GetWidthFn = int32_t (*)(const AImageDecoderHeaderInfo*);
    using GetHeightFn = int32_t (*)(const AImageDecoderHeaderInfo*);
    using SetFormatFn = int (*)(AImageDecoder*, int32_t);
    using SetTargetSizeFn = int (*)(AImageDecoder*, int32_t, int32_t);
    using GetMinStrideFn = size_t (*)(AImageDecoder*);
    using DecodeImageFn = int (*)(AImageDecoder*, void*, size_t, size_t);
    using DeleteFn = void (*)(AImageDecoder*);

    CreateFromBufferFn createFromBuffer = nullptr;
    GetHeaderInfoFn getHeaderInfo = nullptr;
    GetWidthFn getWidth = nullptr;
    GetHeightFn getHeight = nullptr;
    SetFormatFn setFormat = nullptr;
    SetTargetSizeFn setTargetSize = nullptr;
    GetMinStrideFn getMinStride = nullptr;
    DecodeImageFn decodeImage = nullptr;
    DeleteFn destroy = nullptr;
    bool loaded = false;

    template <typename Fn>
    static bool loadSym(void* lib, const char* name, Fn& out) noexcept {
        void* sym = dlsym(lib, name);
        if (sym == nullptr) {
            return false;
        }
        std::memcpy(&out, &sym, sizeof(Fn));
        return true;
    }

    static const ImageDecoderApi& get() noexcept {
        static ImageDecoderApi api = []() {
            ImageDecoderApi a{};
            void* lib = dlopen("libjnigraphics.so", RTLD_LAZY);
            if (lib == nullptr) {
                return a;
            }
            const bool ok =
                loadSym(lib, "AImageDecoder_createFromBuffer", a.createFromBuffer) &&
                loadSym(lib, "AImageDecoder_getHeaderInfo", a.getHeaderInfo) &&
                loadSym(lib, "AImageDecoderHeaderInfo_getWidth", a.getWidth) &&
                loadSym(lib, "AImageDecoderHeaderInfo_getHeight", a.getHeight) &&
                loadSym(lib, "AImageDecoder_setAndroidBitmapFormat", a.setFormat) &&
                loadSym(lib, "AImageDecoder_setTargetSize", a.setTargetSize) &&
                loadSym(lib, "AImageDecoder_getMinimumStride", a.getMinStride) &&
                loadSym(lib, "AImageDecoder_decodeImage", a.decodeImage) &&
                loadSym(lib, "AImageDecoder_delete", a.destroy);
            a.loaded = ok;
            return a;
        }();
        return api;
    }
};

bool decodeEncodedToRgba(const uint8_t* data,
                         size_t size,
                         std::vector<uint8_t>& outRgba,
                         uint32_t& outW,
                         uint32_t& outH,
                         uint32_t& outStride) noexcept {
    const auto& api = ImageDecoderApi::get();
    if (!api.loaded || data == nullptr || size == 0) {
        return false;
    }

    AImageDecoder* decoder = nullptr;
    if (api.createFromBuffer(data, size, &decoder) != kImageDecoderSuccess || decoder == nullptr) {
        return false;
    }

    struct DecoderGuard {
        const ImageDecoderApi& api;
        AImageDecoder* dec;
        ~DecoderGuard() { api.destroy(dec); }
    } guard{api, decoder};

    const AImageDecoderHeaderInfo* info = api.getHeaderInfo(decoder);
    if (info == nullptr) {
        return false;
    }

    const int32_t srcW = api.getWidth(info);
    const int32_t srcH = api.getHeight(info);
    if (srcW <= 0 || srcH <= 0) {
        return false;
    }

    // Downscale directly inside native decoder to keep decode fast and memory bounded.
    constexpr int32_t kMaxDim = 128;
    int32_t dstW = srcW;
    int32_t dstH = srcH;
    if (srcW > kMaxDim || srcH > kMaxDim) {
        if (srcW >= srcH) {
            dstW = kMaxDim;
            dstH = std::max(1, static_cast<int32_t>((static_cast<int64_t>(srcH) * kMaxDim) / srcW));
        } else {
            dstH = kMaxDim;
            dstW = std::max(1, static_cast<int32_t>((static_cast<int64_t>(srcW) * kMaxDim) / srcH));
        }
    }

    if (api.setFormat(decoder, kBitmapFormatRgba8888) != kImageDecoderSuccess) {
        return false;
    }
    if (api.setTargetSize(decoder, dstW, dstH) != kImageDecoderSuccess) {
        return false;
    }

    const size_t stride = api.getMinStride(decoder);
    if (stride < static_cast<size_t>(dstW) * 4u) {
        return false;
    }
    const size_t totalBytes = stride * static_cast<size_t>(dstH);
    if (totalBytes == 0 || totalBytes > 1024u * 1024u) {
        return false;
    }

    outRgba.resize(totalBytes);
    if (api.decodeImage(decoder, outRgba.data(), stride, totalBytes) != kImageDecoderSuccess) {
        return false;
    }

    outW = static_cast<uint32_t>(dstW);
    outH = static_cast<uint32_t>(dstH);
    outStride = static_cast<uint32_t>(stride);
    return true;
}
#endif // __ANDROID__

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

JNIEXPORT void JNICALL
Java_com_hisn_app_HisnNative_nativeUpdateSettings(JNIEnv* /*env*/,
                                                  jobject /*thiz*/,
                                                  jlong handle,
                                                  jboolean readingMode,
                                                  jfloat scoreThreshold,
                                                  jint enabledMask) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    if (engine == nullptr) {
        return;
    }
    hisn::EngineConfig cfg = engine->config();
    cfg.readingMode = (readingMode == JNI_TRUE);
    cfg.scoreThreshold = std::clamp(static_cast<float>(scoreThreshold), 0.1f, 0.95f);
    for (std::size_t i = 0; i < cfg.enabledClasses.size(); ++i) {
        cfg.enabledClasses[i] = ((enabledMask >> i) & 1) != 0;
    }
    engine->setConfig(cfg);
}

JNIEXPORT jint JNICALL
Java_com_hisn_app_HisnNative_nativeEvaluateImageBytes(JNIEnv* env,
                                                      jobject /*thiz*/,
                                                      jlong handle,
                                                      jbyteArray encodedBytes) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    if (engine == nullptr || encodedBytes == nullptr) {
        return static_cast<jint>(hisn::ImageEvalStatus::UnverifiedBlur);
    }

    const jsize len = env->GetArrayLength(encodedBytes);
    if (len <= 0) {
        return static_cast<jint>(hisn::ImageEvalStatus::UnverifiedBlur);
    }

    jbyte* raw = env->GetByteArrayElements(encodedBytes, nullptr);
    if (raw == nullptr) {
        return static_cast<jint>(hisn::ImageEvalStatus::UnverifiedBlur);
    }

    std::vector<uint8_t> rgba;
    uint32_t w = 0;
    uint32_t h = 0;
    uint32_t stride = 0;
    bool decoded = false;
#ifdef __ANDROID__
    decoded = decodeEncodedToRgba(reinterpret_cast<const uint8_t*>(raw),
                                  static_cast<size_t>(len),
                                  rgba,
                                  w,
                                  h,
                                  stride);
#endif
    env->ReleaseByteArrayElements(encodedBytes, raw, JNI_ABORT);

    if (!decoded) {
        return static_cast<jint>(hisn::ImageEvalStatus::UnverifiedBlur);
    }

    const auto result = engine->evaluateRgbaImage(rgba, w, h, stride);
    return static_cast<jint>(result.status);
}

JNIEXPORT jlong JNICALL
Java_com_hisn_app_HisnNative_nativeCacheHits(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    return engine != nullptr ? static_cast<jlong>(engine->hashCache().stats().hits) : 0L;
}

JNIEXPORT jlong JNICALL
Java_com_hisn_app_HisnNative_nativeCacheMisses(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    return engine != nullptr ? static_cast<jlong>(engine->hashCache().stats().misses) : 0L;
}

JNIEXPORT jint JNICALL
Java_com_hisn_app_HisnNative_nativeCacheSize(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    return engine != nullptr ? static_cast<jint>(engine->hashCache().stats().size) : 0;
}

JNIEXPORT void JNICALL
Java_com_hisn_app_HisnNative_nativeClearCache(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    if (engine != nullptr) {
        engine->hashCache().clear();
    }
}

JNIEXPORT jfloat JNICALL
Java_com_hisn_app_HisnNative_nativeLastDecisionMs(JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    auto* engine = reinterpret_cast<HisnEngine*>(handle);
    return engine != nullptr ? engine->lastDecisionMs() : 0.0f;
}

} // extern "C"
