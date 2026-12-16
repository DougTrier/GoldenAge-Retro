/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

// JNI surface and the AAudio output stream. Nothing here runs inside the data callback except
// Engine::render and two wait-free AAudio queries.
#include <aaudio/AAudio.h>
#include <jni.h>

#include <atomic>
#include <cstdlib>
#include <new>
#include <time.h>

#include "vinyl_engine.h"

namespace {

struct Deck {
    gave::Engine* engine = nullptr;
    AAudioStream* stream = nullptr;
    int32_t sampleRate = 0;
    int32_t burst = 0;
    int32_t lastXRuns = 0;                    // Audio thread only.
    int32_t appliedXRuns = 0;                 // Control thread only.
    std::atomic<int32_t> disconnected{0};
    std::atomic<int32_t> xruns{0};
};

aaudio_data_callback_result_t onAudio(AAudioStream* stream, void* user, void* data, int32_t frames) {
    auto* deck = static_cast<Deck*>(user);
    deck->engine->render(static_cast<float*>(data), frames, deck->sampleRate);
    // Wait-free xrun observation only; buffer growth runs off the audio thread in streamInfo().
    const int32_t xruns = AAudioStream_getXRunCount(stream);
    if (xruns > deck->lastXRuns) {
        deck->lastXRuns = xruns;
        deck->xruns.store(xruns, std::memory_order_relaxed);
    }
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void onError(AAudioStream*, void* user, aaudio_result_t) {
    // Device removed or rerouted. The stream is closed and reopened by the control thread, never here.
    static_cast<Deck*>(user)->disconnected.store(1, std::memory_order_relaxed);
}

void closeStream(Deck* deck) {
    if (!deck->stream) return;
    AAudioStream_requestStop(deck->stream);
    AAudioStream_close(deck->stream);  // Returns after the last callback has finished.
    deck->stream = nullptr;
}

inline Deck* deckOf(jlong handle) { return reinterpret_cast<Deck*>(handle); }

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_goldenageretro_vinyl_VinylNative_create(JNIEnv*, jobject, jlong cacheBytes) {
    void* memory = calloc(1, sizeof(Deck));
    if (!memory) return 0;
    Deck* deck = new (memory) Deck();
    deck->engine = gave::Engine::create(cacheBytes);
    if (!deck->engine) { free(deck); return 0; }
    return reinterpret_cast<jlong>(deck);
}

JNIEXPORT void JNICALL
Java_com_goldenageretro_vinyl_VinylNative_destroy(JNIEnv*, jobject, jlong handle) {
    Deck* deck = deckOf(handle);
    if (!deck) return;
    closeStream(deck);
    gave::Engine::destroy(deck->engine);
    free(deck);
}

JNIEXPORT jint JNICALL
Java_com_goldenageretro_vinyl_VinylNative_slotCount(JNIEnv*, jobject, jlong handle) {
    return deckOf(handle)->engine->slotCount();
}

JNIEXPORT jboolean JNICALL
Java_com_goldenageretro_vinyl_VinylNative_openTrack(JNIEnv*, jobject, jlong handle, jint sampleRate, jlong frames) {
    return deckOf(handle)->engine->openTrack(sampleRate, frames) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_goldenageretro_vinyl_VinylNative_setTotalFrames(JNIEnv*, jobject, jlong handle, jlong frames) {
    deckOf(handle)->engine->setTotalFrames(frames);
}

JNIEXPORT jboolean JNICALL
Java_com_goldenageretro_vinyl_VinylNative_writeChunk(JNIEnv* env, jobject, jlong handle, jint chunk,
                                                     jshortArray pcm, jint frames, jint evict) {
    if (!pcm || frames < 0 || env->GetArrayLength(pcm) < frames * 2) return JNI_FALSE;
    jshort* data = env->GetShortArrayElements(pcm, nullptr);
    if (!data) return JNI_FALSE;
    const bool written = deckOf(handle)->engine->writeChunk(chunk, data, frames, evict);
    env->ReleaseShortArrayElements(pcm, data, JNI_ABORT);
    return written ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_goldenageretro_vinyl_VinylNative_evictChunk(JNIEnv*, jobject, jlong handle, jint chunk) {
    deckOf(handle)->engine->evictChunk(chunk);
}

JNIEXPORT jboolean JNICALL
Java_com_goldenageretro_vinyl_VinylNative_loadSfx(JNIEnv* env, jobject, jlong handle, jint slot, jshortArray pcm,
                                                  jint channels, jint sampleRate) {
    if (!pcm || (channels != 1 && channels != 2)) return JNI_FALSE;
    const jint samples = env->GetArrayLength(pcm);
    jshort* data = env->GetShortArrayElements(pcm, nullptr);
    if (!data) return JNI_FALSE;
    const bool loaded = deckOf(handle)->engine->loadSfx(slot, data, samples / channels, channels, sampleRate);
    env->ReleaseShortArrayElements(pcm, data, JNI_ABORT);
    return loaded ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_goldenageretro_vinyl_VinylNative_post(JNIEnv*, jobject, jlong handle, jint type, jdouble a, jdouble b) {
    return deckOf(handle)->engine->post(type, a, b) ? JNI_TRUE : JNI_FALSE;
}

/** Fills 14 doubles in Snapshot order; counters are exact below 2^53. */
JNIEXPORT void JNICALL
Java_com_goldenageretro_vinyl_VinylNative_snapshot(JNIEnv* env, jobject, jlong handle, jdoubleArray out) {
    if (!out || env->GetArrayLength(out) < 14) return;
    gave::Snapshot s{};
    deckOf(handle)->engine->snapshot(&s);
    const jdouble values[14] = {
        s.position, s.rate, s.turns, s.vuLeft, s.vuRight, s.peakLeft, s.peakRight,
        static_cast<jdouble>(s.flags), static_cast<jdouble>(s.missFrames), static_cast<jdouble>(s.clippedSamples),
        static_cast<jdouble>(s.callbacks), static_cast<jdouble>(s.maxCallbackNanos),
        static_cast<jdouble>(s.renderedFrames), static_cast<jdouble>(s.positionNanos)};
    env->SetDoubleArrayRegion(out, 0, 14, values);
}

/** The same render path the AAudio callback runs, into a caller buffer. Refused while a stream is open. */
JNIEXPORT jboolean JNICALL
Java_com_goldenageretro_vinyl_VinylNative_renderOffline(JNIEnv* env, jobject, jlong handle, jfloatArray out,
                                                        jint frames, jint outputRate) {
    Deck* deck = deckOf(handle);
    if (deck->stream || !out || frames < 0 || env->GetArrayLength(out) < frames * 2 || outputRate < 4000) return JNI_FALSE;
    jfloat* data = env->GetFloatArrayElements(out, nullptr);
    if (!data) return JNI_FALSE;
    deck->engine->render(data, frames, outputRate);
    env->ReleaseFloatArrayElements(out, data, 0);
    return JNI_TRUE;
}

/** Opens and starts the low-latency output. Returns the device sample rate, or a negative AAudio error. */
JNIEXPORT jint JNICALL
Java_com_goldenageretro_vinyl_VinylNative_startStream(JNIEnv*, jobject, jlong handle) {
    Deck* deck = deckOf(handle);
    closeStream(deck);
    AAudioStreamBuilder* builder = nullptr;
    aaudio_result_t result = AAudio_createStreamBuilder(&builder);
    if (result != AAUDIO_OK) return result;
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
    AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
    AAudioStreamBuilder_setDataCallback(builder, onAudio, deck);
    AAudioStreamBuilder_setErrorCallback(builder, onError, deck);
    AAudioStream* stream = nullptr;
    result = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (result != AAUDIO_OK) return result;
    if (AAudioStream_getFormat(stream) != AAUDIO_FORMAT_PCM_FLOAT || AAudioStream_getChannelCount(stream) != 2) {
        AAudioStream_close(stream);
        return AAUDIO_ERROR_INVALID_FORMAT;
    }
    deck->sampleRate = AAudioStream_getSampleRate(stream);
    deck->burst = AAudioStream_getFramesPerBurst(stream);
    deck->lastXRuns = 0;
    deck->appliedXRuns = 0;
    deck->xruns.store(0, std::memory_order_relaxed);
    deck->disconnected.store(0, std::memory_order_relaxed);
    // Two bursts to start with: measured free of underruns on both a fast path (4 ms bursts) and a normal
    // mixer (20 ms bursts). The callback grows it by a burst whenever the mixer reports an underrun.
    AAudioStream_setBufferSizeInFrames(stream, deck->burst * 2);
    deck->stream = stream;
    result = AAudioStream_requestStart(stream);
    if (result != AAUDIO_OK) { closeStream(deck); return result; }
    return deck->sampleRate;
}

JNIEXPORT void JNICALL
Java_com_goldenageretro_vinyl_VinylNative_stopStream(JNIEnv*, jobject, jlong handle) {
    closeStream(deckOf(handle));
}

/** sampleRate, burst, bufferSize, bufferCapacity, xruns, disconnected, outputLatencyMicros (-1 unknown), mmap. */
JNIEXPORT void JNICALL
Java_com_goldenageretro_vinyl_VinylNative_streamInfo(JNIEnv* env, jobject, jlong handle, jintArray out) {
    Deck* deck = deckOf(handle);
    if (!out || env->GetArrayLength(out) < 8) return;
    jint values[8] = {0, 0, 0, 0, 0, deck->disconnected.load(std::memory_order_relaxed), -1, 0};
    if (deck->stream) {
        const int32_t seenXRuns = deck->xruns.load(std::memory_order_relaxed);
        if (seenXRuns > deck->appliedXRuns && deck->burst > 0) {
            const int32_t current = AAudioStream_getBufferSizeInFrames(deck->stream);
            const int32_t capacity = AAudioStream_getBufferCapacityInFrames(deck->stream);
            const int32_t grown = current + deck->burst <= capacity ? current + deck->burst : capacity;
            if (grown > current) AAudioStream_setBufferSizeInFrames(deck->stream, grown);
            deck->appliedXRuns = seenXRuns;
        }
        values[0] = deck->sampleRate;
        values[1] = deck->burst;
        values[2] = AAudioStream_getBufferSizeInFrames(deck->stream);
        values[3] = AAudioStream_getBufferCapacityInFrames(deck->stream);
        values[4] = seenXRuns;
        // Output latency: when the frame written now will reach the DAC, from the mixer's own timestamp.
        int64_t presentedFrame = 0, presentedNanos = 0;
        if (AAudioStream_getTimestamp(deck->stream, CLOCK_MONOTONIC, &presentedFrame, &presentedNanos) == AAUDIO_OK) {
            timespec now{};
            clock_gettime(CLOCK_MONOTONIC, &now);
            const int64_t nowNanos = static_cast<int64_t>(now.tv_sec) * 1000000000LL + now.tv_nsec;
            const int64_t written = AAudioStream_getFramesWritten(deck->stream);
            const int64_t writtenAtNanos = presentedNanos + (written - presentedFrame) * 1000000000LL / deck->sampleRate;
            const int64_t micros = (writtenAtNanos - nowNanos) / 1000;
            if (micros >= 0 && micros < 2000000) values[6] = static_cast<jint>(micros);
        }
        values[7] = AAudioStream_getPerformanceMode(deck->stream) == AAUDIO_PERFORMANCE_MODE_LOW_LATENCY ? 1 : 0;
    }
    env->SetIntArrayRegion(out, 0, 8, values);
}

}  // extern "C"
