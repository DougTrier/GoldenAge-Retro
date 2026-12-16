/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

// GoldenAge Vinyl Engine (GAVE): the real-time core. No Android, JNI, file or allocation dependency is
// reachable from render(); every buffer it touches is allocated by a control-thread call beforehand.
#pragma once

#include <atomic>
#include <cstdint>

namespace gave {

constexpr int kChunkShift = 14;
constexpr int32_t kChunkFrames = 1 << kChunkShift;  // 16384 stereo frames, 64 KiB of int16 PCM.
constexpr int32_t kChunkMask = kChunkFrames - 1;
constexpr int64_t kChunkBytes = static_cast<int64_t>(kChunkFrames) * 2 * sizeof(int16_t);
constexpr double kMaxRate = 4.0;         // Commanded (motor) rates: -4.0x .. +4.0x.
constexpr double kMaxScratchRate = 8.0;  // A hand moves a record faster than a motor does.
constexpr int kSfxSlots = 16;
constexpr int kSfxVoices = 8;
constexpr uint32_t kCommandCapacity = 256;  // Power of two.

enum CommandType : int32_t {
    kCmdMotor = 1,         // a: 1 on, 0 off (platter spins up / brakes with inertia).
    kCmdBaseRate = 2,      // a: signed motor rate, clamped to +-kMaxRate.
    kCmdSeek = 3,          // a: source frame.
    kCmdPause = 4,         // a: 1 pause at the cursor, 0 resume.
    kCmdTouchBegin = 5,    // The record is held; the cursor follows the hand.
    kCmdTouchMove = 6,     // a: target source frame, b: hand velocity as a signed rate.
    kCmdTouchEnd = 7,      // Released; the motor takes the platter back with inertia.
    kCmdGains = 8,         // a: music gain, b: effects gain.
    kCmdCrackle = 9,       // a: intensity 0..1.
    kCmdSfxTrigger = 10,   // a: slot, b: gain.
    kCmdInertia = 11,      // a: seconds 0 -> 1.0x, b: seconds 1.0x -> 0. Zero is immediate.
    kCmdRecordRpm = 12,    // a: the RPM the record was mastered for (platter angle only).
    kCmdStylus = 13,       // a: 1 down (audible), 0 lifted.
    kCmdKeepPitch = 14,    // a: 1 pitch-preserving tempo (Digital Listening Mode), 0 vinyl resampling.
    kCmdReset = 15,        // New track: cursor to 0, platter stopped, latches cleared.
};

enum StateFlag : int32_t {
    kFlagMotor = 1, kFlagTouching = 2, kFlagPaused = 4, kFlagAtStart = 8, kFlagAtEnd = 16,
    kFlagStarved = 32, kFlagStylusDown = 64, kFlagTrack = 128,
};

struct Command { int32_t type; double a; double b; };

/** One decoded track's chunk map. `slot[i]` is the pool slot holding chunk i, or -1. */
struct Track {
    double sampleRate;
    std::atomic<int64_t> totalFrames;
    int32_t chunkCount;
    std::atomic<int32_t> slot[1];  // chunkCount entries; allocated as one block.
};

struct SfxSample { int16_t* data; int32_t frames; int32_t channels; double sampleRate; };

struct Snapshot {
    double position, rate, turns, vuLeft, vuRight, peakLeft, peakRight;
    int64_t flags, missFrames, clippedSamples, callbacks, maxCallbackNanos, renderedFrames, positionNanos;
};

class Engine {
public:
    /** Control thread. Null when the pool cannot be allocated; never partially constructed. */
    static Engine* create(int64_t cacheBytes);
    static void destroy(Engine* engine);

    // ---- Control / decoder threads (never the audio callback). ----
    bool openTrack(int32_t sampleRate, int64_t totalFrames);
    void setTotalFrames(int64_t totalFrames);
    /** Decoder thread only. `evictChunk` is unmapped first when no slot is free; -1 refuses instead. */
    bool writeChunk(int32_t chunk, const int16_t* stereo, int32_t frames, int32_t evictChunk);
    void evictChunk(int32_t chunk);
    bool loadSfx(int32_t slot, const int16_t* pcm, int32_t frames, int32_t channels, int32_t sampleRate);
    /** Any single control thread. False when the queue is full; the caller may retry. */
    bool post(int32_t type, double a, double b);
    void snapshot(Snapshot* out) const;
    int32_t slotCount() const { return slotCount_; }

    // ---- Audio thread (or an offline caller while no stream runs). Wait-free. ----
    void render(float* out, int32_t frames, double outputRate);

private:
    Engine() = default;
    void waitQuiescent() const;
    void drainCommands();
    void apply(const Command& command);
    void configure(double outputRate);
    bool frameAt(const Track* track, int64_t total, int64_t index, float* left, float* right) const;
    bool sampleAt(const Track* track, int64_t total, double position, float* left, float* right) const;
    void effects(float* left, float* right, double outputRate, double speed);
    void publish(double blockSquaresLeft, double blockSquaresRight, float blockPeakLeft, float blockPeakRight,
                 int32_t frames, double outputRate, bool starved, bool hasTrack, int64_t startedNanos);

    // Shared, lock-free.
    std::atomic<uint32_t> epoch_{0};  // Odd while a render is in progress.
    std::atomic<bool> resetPending_{false};
    std::atomic<Track*> track_{nullptr};
    std::atomic<SfxSample*> sfx_[kSfxSlots] = {};
    std::atomic<uint32_t> commandHead_{0}, commandTail_{0};
    Command commands_[kCommandCapacity] = {};

    // Decoder-thread owned.
    int16_t* pool_ = nullptr;
    int32_t slotCount_ = 0;
    int32_t* freeSlots_ = nullptr;
    int32_t freeCount_ = 0;

    // Audio-thread owned.
    double position_ = 0, rate_ = 0, baseRate_ = 1, turns_ = 0, recordRpm_ = 100.0 / 3.0;
    double touchTarget_ = 0, touchVelocity_ = 0, seekFrame_ = 0;
    double spinUpSeconds_ = 0.7, spinDownSeconds_ = 0.9;
    int32_t touchAge_ = 0;
    bool motor_ = false, paused_ = false, pausePending_ = false, touching_ = false, seekPending_ = false;
    bool endLatch_ = false, startLatch_ = false, stylus_ = true, keepPitch_ = false;
    bool recoupling_ = false;  // Just released: the record slips back to platter speed on the mat.
    float gate_ = 0, musicGain_ = 1, effectsGain_ = 1, crackle_ = 0;
    // Per-output-rate coefficients.
    double configuredRate_ = 0, gateStep_ = 0, touchCoefficient_ = 0, recoupleCoefficient_ = 0;
    int32_t extrapolationFrames_ = 0, declickFrames_ = 0, grainFrames_ = 0;
    // Pitch-preserving grains.
    double grainStart_[2] = {0, 0};
    int32_t grainAge_[2] = {0, 0};
    bool grainLive_[2] = {false, false};
    int32_t grainClock_ = 0;
    // Effects.
    struct Voice { const SfxSample* sample; double cursor; float gain; };
    Voice voices_[kSfxVoices] = {};
    uint32_t random_ = 0x9E3779B9u;
    float clickLeft_ = 0, clickRight_ = 0, hissLeft_ = 0, hissRight_ = 0;
    double vuSquaresLeft_ = 0, vuSquaresRight_ = 0;
    float peakLeft_ = 0, peakRight_ = 0;
    int64_t missFrames_ = 0, clipped_ = 0, callbacks_ = 0, maxNanos_ = 0, rendered_ = 0;

    // Published once per render for the UI.
    std::atomic<double> outPosition_{0}, outRate_{0}, outTurns_{0}, outVuLeft_{0}, outVuRight_{0},
        outPeakLeft_{0}, outPeakRight_{0};
    std::atomic<int64_t> outFlags_{0}, outMiss_{0}, outClipped_{0}, outCallbacks_{0}, outMaxNanos_{0},
        outRendered_{0}, outPositionNanos_{0};
};

}  // namespace gave
