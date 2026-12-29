// JNI bridge from the menu and provider added to a patched game to the engine.
#include <android/log.h>
#include <jni.h>
#include <string>
#include "engine/art/art_hooks.h"
#include "engine/device/device.h"
#include "engine/engine.h"
#include "engine/session_log.h"

namespace engine = robian::engine;

extern "C" {
JNIEXPORT jboolean JNICALL Java_robian_embed_Engine_hookJava(JNIEnv* env, jclass, jclass screenHooks) {
    robian::art::allowHiddenApi(env);
    return robian::art::init(env) && robian::art::registerScreenNatives(env, screenHooks) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_robian_embed_Engine_startSessionLog(JNIEnv* env, jclass, jstring folder) {
    const char* chars = env->GetStringUTFChars(folder, nullptr);
    if (!chars) return;
    engine::startSessionLog(chars);
    env->ReleaseStringUTFChars(folder, chars);
}

JNIEXPORT jint JNICALL Java_robian_embed_Engine_installOverrides(JNIEnv* env, jclass, jclass overrideHooks) {
    return robian::art::init(env) ? robian::art::installOverrides(env, overrideHooks) : 0;
}

JNIEXPORT jboolean JNICALL Java_robian_embed_Engine_start(JNIEnv* env, jclass, jstring path, jint width, jint height,
                                                          jfloat refreshRate, jboolean javaLayer) {
    if (!engine::loadGraphicsLibraries()) {
        __android_log_print(ANDROID_LOG_ERROR, "RobianGameTurbo", "EGL and GLES are not available; nothing is hooked");
        return JNI_FALSE;
    }
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (!chars) return JNI_FALSE;
    const std::string file = chars;
    env->ReleaseStringUTFChars(path, chars);
    engine::Host host;
    host.displayWidth = width;
    host.displayHeight = height;
    host.displayMaxRefreshRate = refreshRate;
    // Without the Java layer (ScreenHooks) Android's own drawing keeps its size: a game's Java
    // launcher was drawn at full size into the reduced buffer, and one corner of it filled the screen.
    host.scalesAndroidUi = javaLayer;
    host.package = file.substr(file.rfind('/') + 1);  // the profile's name
    engine::startFromFile(file, host);                // and follows the menu's changes
    // Build was filled before the property hooks.
    robian::device::applyBuildFields(env);
    __android_log_print(ANDROID_LOG_INFO, "RobianGameTurbo", "Engine started: display %dx%d %.0f Hz", width, height,
                        refreshRate);
    return JNI_TRUE;
}
}
