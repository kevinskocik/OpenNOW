#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <jni.h>
#include <algorithm>
#include <cstdint>

// The shared library also loads on API 24. Never require AAudio at link time.
namespace {
struct Api {
    void *lib = dlopen("libaaudio.so", RTLD_NOW | RTLD_LOCAL);
#define RESOLVE(name) decltype(&name) name##Fn = lib ? reinterpret_cast<decltype(&name)>(dlsym(lib, #name)) : nullptr
    RESOLVE(AAudio_createStreamBuilder);
    RESOLVE(AAudioStreamBuilder_delete);
    RESOLVE(AAudioStreamBuilder_setSampleRate);
    RESOLVE(AAudioStreamBuilder_setChannelCount);
    RESOLVE(AAudioStreamBuilder_setUsage);
    RESOLVE(AAudioStreamBuilder_setSharingMode);
    RESOLVE(AAudioStreamBuilder_setPerformanceMode);
    RESOLVE(AAudioStreamBuilder_setFormat);
    RESOLVE(AAudioStreamBuilder_setBufferCapacityInFrames);
    RESOLVE(AAudioStreamBuilder_openStream);
    RESOLVE(AAudioStream_getPerformanceMode);
    RESOLVE(AAudioStream_setBufferSizeInFrames);
    RESOLVE(AAudioStream_requestStart);
    RESOLVE(AAudioStream_write);
    RESOLVE(AAudioStream_getXRunCount);
    RESOLVE(AAudioStream_getFramesRead);
    RESOLVE(AAudioStream_getFramesWritten);
    RESOLVE(AAudioStream_close);
#undef RESOLVE
    bool ready() const {
        return AAudio_createStreamBuilderFn && AAudioStreamBuilder_deleteFn &&
            AAudioStreamBuilder_setSampleRateFn && AAudioStreamBuilder_setChannelCountFn &&
            AAudioStreamBuilder_setUsageFn && AAudioStreamBuilder_setSharingModeFn &&
            AAudioStreamBuilder_setPerformanceModeFn && AAudioStreamBuilder_setFormatFn &&
            AAudioStreamBuilder_setBufferCapacityInFramesFn && AAudioStreamBuilder_openStreamFn &&
            AAudioStream_getPerformanceModeFn && AAudioStream_setBufferSizeInFramesFn &&
            AAudioStream_requestStartFn && AAudioStream_writeFn && AAudioStream_getXRunCountFn &&
            AAudioStream_getFramesReadFn && AAudioStream_getFramesWrittenFn && AAudioStream_closeFn;
    }
};
const Api &api() {
    static const Api table;
    return table;
}
AAudioStream *stream(jlong h) { return reinterpret_cast<AAudioStream *>(h); }
}

#define AUDIO(name) Java_com_opencloudgaming_opennow_FireTvAudio_##name
extern "C" JNIEXPORT jlong JNICALL AUDIO(open)(JNIEnv *, jobject, jint capacity) {
    const auto &a = api();
    AAudioStreamBuilder *b = nullptr;
    if (!a.ready() || a.AAudio_createStreamBuilderFn(&b) != AAUDIO_OK) return 0;
    a.AAudioStreamBuilder_setSampleRateFn(b, 48000);
    a.AAudioStreamBuilder_setChannelCountFn(b, 2);
    a.AAudioStreamBuilder_setFormatFn(b, AAUDIO_FORMAT_PCM_I16);
    a.AAudioStreamBuilder_setUsageFn(b, AAUDIO_USAGE_GAME);
    a.AAudioStreamBuilder_setSharingModeFn(b, AAUDIO_SHARING_MODE_SHARED);
    a.AAudioStreamBuilder_setPerformanceModeFn(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    a.AAudioStreamBuilder_setBufferCapacityInFramesFn(b, capacity);
    AAudioStream *s = nullptr;
    const auto result = a.AAudioStreamBuilder_openStreamFn(b, &s);
    a.AAudioStreamBuilder_deleteFn(b);
    if (result != AAUDIO_OK) return 0;
    if (a.AAudioStream_getPerformanceModeFn(s) != AAUDIO_PERFORMANCE_MODE_LOW_LATENCY) {
        a.AAudioStream_closeFn(s);
        return 0;
    }
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT jint JNICALL AUDIO(write)(JNIEnv *env, jobject, jlong h, jobject pcm,
                                                jint offset, jint bytes, jboolean muted) {
    static const int16_t silence[2 * 960] = {};
    auto *data = static_cast<const uint8_t *>(env->GetDirectBufferAddress(pcm));
    if (!data || offset < 0 || bytes < 0 || bytes % 4 ||
        offset + static_cast<jlong>(bytes) > env->GetDirectBufferCapacity(pcm)) return -1;
    const void *src = muted ? static_cast<const void *>(silence) : data + offset;
    const int frames = muted ? std::min(bytes / 4, 960) : bytes / 4;
    const int n = api().AAudioStream_writeFn(stream(h), src, frames, 0);
    return n < 0 ? n : n * 4;
}

extern "C" JNIEXPORT jint JNICALL AUDIO(start)(JNIEnv *, jobject, jlong h) {
    return api().AAudioStream_requestStartFn(stream(h));
}
extern "C" JNIEXPORT jint JNICALL AUDIO(resize)(JNIEnv *, jobject, jlong h, jint frames) {
    return api().AAudioStream_setBufferSizeInFramesFn(stream(h), frames);
}
extern "C" JNIEXPORT jint JNICALL AUDIO(xruns)(JNIEnv *, jobject, jlong h) {
    return api().AAudioStream_getXRunCountFn(stream(h));
}
// Called on an idle audio tick or after starvation, never on the video thread.
// The shared mixer can advance its read counter past the writer during a gap.
// Top up only a depleted output. Bound work even after a long suspension.
extern "C" JNIEXPORT jint JNICALL AUDIO(bridgeGap)(JNIEnv *, jobject, jlong h) {
    const auto &a = api();
    auto *s = stream(h);
    const int64_t read = a.AAudioStream_getFramesReadFn(s);
    const int64_t written = a.AAudioStream_getFramesWrittenFn(s);
    if (read < 0 || written < 0) return 0;
    const int64_t queued = written - read;
    // The idle worker ticks every 5 ms. Leave room for a delayed tick
    // plus one mixer burst without changing the normal playback buffer.
    constexpr int burst = 192; // 4 ms on AFTKRT at 48 kHz
    if (queued >= 3 * burst) return 0;
    static const int16_t silence[2 * 960] = {};
    const int frames = static_cast<int>(std::min<int64_t>(960, 4 * burst - queued));
    return a.AAudioStream_writeFn(s, silence, frames, 0);
}

extern "C" JNIEXPORT void JNICALL AUDIO(close)(JNIEnv *, jobject, jlong h) {
    api().AAudioStream_closeFn(stream(h));
}
