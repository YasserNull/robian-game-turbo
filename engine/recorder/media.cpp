// Run-time lookup of the NDK media and hardware buffer functions (media.h).
#include "media.h"
#include <android/log.h>
#include <dlfcn.h>

namespace robian::recorder {
namespace {

template <class T>
void bind(void* library, const char* name, T& target) {
    target = library ? reinterpret_cast<T>(dlsym(library, name)) : nullptr;
}

Media load() {
    Media m;
    void* media = dlopen("libmediandk.so", RTLD_NOW | RTLD_LOCAL);
    void* window = dlopen("libnativewindow.so", RTLD_NOW | RTLD_LOCAL);
    void* android = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
    bind(media, "AMediaCodec_createEncoderByType", m.createEncoder);
    bind(media, "AMediaCodec_configure", m.configure);
    bind(media, "AMediaCodec_createInputSurface", m.createInputSurface);
    bind(media, "AMediaCodec_start", m.start);
    bind(media, "AMediaCodec_stop", m.stop);
    bind(media, "AMediaCodec_delete", m.destroy);
    bind(media, "AMediaCodec_dequeueInputBuffer", m.dequeueInput);
    bind(media, "AMediaCodec_getInputBuffer", m.inputBuffer);
    bind(media, "AMediaCodec_queueInputBuffer", m.queueInput);
    bind(media, "AMediaCodec_dequeueOutputBuffer", m.dequeueOutput);
    bind(media, "AMediaCodec_getOutputBuffer", m.outputBuffer);
    bind(media, "AMediaCodec_releaseOutputBuffer", m.releaseOutput);
    bind(media, "AMediaCodec_getOutputFormat", m.outputFormat);
    bind(media, "AMediaCodec_signalEndOfInputStream", m.endOfInput);
    bind(media, "AMediaFormat_new", m.newFormat);
    bind(media, "AMediaFormat_delete", m.deleteFormat);
    bind(media, "AMediaFormat_setInt32", m.setInt32);
    bind(media, "AMediaFormat_setFloat", m.setFloat);
    bind(media, "AMediaFormat_setString", m.setString);
    bind(media, "AMediaMuxer_new", m.newMuxer);
    bind(media, "AMediaMuxer_delete", m.deleteMuxer);
    bind(media, "AMediaMuxer_addTrack", m.addTrack);
    bind(media, "AMediaMuxer_start", m.startMuxer);
    bind(media, "AMediaMuxer_stop", m.stopMuxer);
    bind(media, "AMediaMuxer_writeSampleData", m.writeSample);
    bind(window, "AHardwareBuffer_allocate", m.allocate);
    bind(window, "AHardwareBuffer_release", m.release);
    bind(window, "ANativeWindow_release", m.releaseWindow);
    if (!m.releaseWindow) bind(android, "ANativeWindow_release", m.releaseWindow);
    m.ok = m.createEncoder && m.configure && m.createInputSurface && m.start && m.stop && m.destroy &&
           m.dequeueInput && m.inputBuffer && m.queueInput && m.dequeueOutput && m.outputBuffer && m.releaseOutput &&
           m.outputFormat && m.endOfInput && m.newFormat && m.deleteFormat && m.setInt32 && m.setFloat &&
           m.setString && m.newMuxer && m.deleteMuxer && m.addTrack && m.startMuxer && m.stopMuxer &&
           m.writeSample && m.allocate && m.release && m.releaseWindow;
    if (!m.ok) __android_log_print(ANDROID_LOG_WARN, "Recorder", "Media APIs unavailable (Android 8.0+ required)");
    return m;
}

}  // namespace

const Media& media() {
    static const Media api = load();
    return api;
}

}  // namespace robian::recorder
