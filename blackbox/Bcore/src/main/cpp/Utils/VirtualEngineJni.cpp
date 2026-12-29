// JNI bridge from the virtual environment's NativeCore to the shared graphics
// engine in engine. The engine itself has no JNI.
#include <jni.h>
#include <string>
#include <utility>
#include <vector>
#include "engine/device/device.h"
#include "engine/device/overrides.h"
#include "engine/engine.h"
#include "engine/session_log.h"

namespace {
std::string text(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return result;
}
}  // namespace

extern "C" {
JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualMsaa(JNIEnv*, jclass, jint samples) {
    robian::engine::setMsaa(samples);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualTextureSettings(JNIEnv*, jclass, jfloat bias, jint filter, jint maxAnisotropy) {
    robian::engine::setTextureSettings(bias, filter, maxAnisotropy);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualDisplayMaxRefreshRate(JNIEnv*, jclass, jfloat fps) {
    robian::engine::setDisplayMaxRefreshRate(fps);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualScreen(JNIEnv*, jclass, jint width, jint height, jfloat fps) {
    robian::engine::setScreen(width, height, fps);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualNativeActivity(JNIEnv*, jclass, jboolean value) {
    robian::engine::setNativeActivity(value);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualDisplayDensity(JNIEnv*, jclass, jint dpi, jboolean follows) {
    robian::engine::setDisplayDensity(dpi, follows);
}

JNIEXPORT jboolean JNICALL Java_top_niunaijun_blackbox_core_NativeCore_mapsVirtualWindowTouches(JNIEnv*, jclass) {
    return robian::engine::mapsWindowTouches() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualWindowSize(JNIEnv*, jclass, jint width, jint height) {
    robian::engine::setWindowSize(width, height);
}

JNIEXPORT jlong JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_getVirtualPresentedFrames(JNIEnv*, jclass) {
    return robian::engine::presentedFrames();
}

// {scaleX, scaleY} from window pixels into the game's drawing size, for Java touches.
JNIEXPORT jfloatArray JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_getVirtualTouchScale(JNIEnv* env, jclass) {
    jfloat values[2];
    robian::engine::touchScale(values);
    jfloatArray result = env->NewFloatArray(2);
    if (result) env->SetFloatArrayRegion(result, 0, 2, values);
    return result;
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualUpscaler(JNIEnv*, jclass, jint mode) {
    robian::engine::setUpscaler(mode);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_startVirtualEngine(JNIEnv* env, jclass, jstring path, jfloat displayMaxRefreshRate) {
    robian::engine::Host host;
    host.displayMaxRefreshRate = displayMaxRefreshRate;
    const std::string file = text(env, path);
    host.package = file.substr(file.rfind('/') + 1);  // the profile's name
    robian::engine::startFromFile(file, host);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_applyVirtualBuildFields(JNIEnv* env, jclass) {
    robian::device::applyBuildFields(env);
}

JNIEXPORT jbyteArray JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_virtualDeviceOverrides(JNIEnv* env, jclass) {
    const std::string payload = robian::device::encode(robian::device::config());
    jbyteArray result = env->NewByteArray(jsize(payload.size()));
    if (result && !payload.empty())
        env->SetByteArrayRegion(result, 0, jsize(payload.size()), reinterpret_cast<const jbyte*>(payload.data()));
    return result;
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_startVirtualSessionLog(JNIEnv* env, jclass, jstring folder) {
    const std::string path = text(env, folder);
    if (!path.empty()) robian::engine::startSessionLog(path);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualLiveConfig(JNIEnv* env, jclass, jstring path) {
    robian::engine::setLiveConfigPath(text(env, path));
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualMotionBlur(JNIEnv*, jclass, jboolean value) {
    robian::engine::setMotionBlur(value);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualMotionBlurSettings(JNIEnv*, jclass, jfloat strength, jfloat exposure, jint scale, jint timeout, jint memory, jboolean debug, jboolean blurLog) {
    robian::engine::setMotionBlurSettings(strength, exposure, scale, timeout, memory, debug, blurLog);
}

JNIEXPORT void JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_setVirtualGpuConfig(JNIEnv* env, jclass, jobjectArray keys, jobjectArray values) {
    if (!keys || !values) return;
    const jsize count = env->GetArrayLength(keys);
    if (count != env->GetArrayLength(values)) return;
    std::vector<std::pair<std::string, std::string>> options;
    for (jsize i = 0; i < count; ++i) {
        auto key = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        auto value = static_cast<jstring>(env->GetObjectArrayElement(values, i));
        if (key && value) options.emplace_back(text(env, key), text(env, value));
        if (key) env->DeleteLocalRef(key);
        if (value) env->DeleteLocalRef(value);
        if (env->ExceptionCheck()) return;
    }
    robian::engine::setGpuConfig(options);
}
}  // extern "C"
