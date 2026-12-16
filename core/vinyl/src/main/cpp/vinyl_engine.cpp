/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

#include "vinyl_engine.h"

#include <cmath>
#include <cstdlib>
#include <cstring>
#include <new>
#include <time.h>
#include <unistd.h>

namespace gave {
namespace {

constexpr float kToFloat = 1.0f / 32768.0f;
constexpr double kServoSeconds = 0.012;    // The cursor closes on the hand's position within ~12 ms.
constexpr double kTouchSmoothSeconds = 0.003;
constexpr double kExtrapolateSeconds = 0.030;
constexpr double kRecoupleSeconds = 0.09;  // A released record settles onto the turning platter in ~0.4 s.
constexpr double kDeclickSeconds = 0.005;
constexpr double kGrainSeconds = 0.060;
constexpr double kStallRate = 0.03;        // Below this speed a stylus produces no usable signal.
constexpr double kVuSeconds = 0.065;       // One-pole constant giving the ~300 ms VU rise.

inline int64_t nowNanos() {
    timespec time{};
    clock_gettime(CLOCK_MONOTONIC, &time);  // vDSO; no syscall, no lock.
    return static_cast<int64_t>(time.tv_sec) * 1000000000LL + time.tv_nsec;
}

inline double clampDouble(double value, double low, double high) {
    return value < low ? low : (value > high ? high : value);
}

inline float catmullRom(float p0, float p1, float p2, float p3, float t) {
    return p1 + 0.5f * t * (p2 - p0 + t * (2.0f * p0 - 5.0f * p1 + 4.0f * p2 - p3
        + t * (3.0f * (p1 - p2) + p3 - p0)));
}

inline uint32_t nextRandom(uint32_t* state) {
    uint32_t x = *state;
    x ^= x << 13; x ^= x >> 17; x ^= x << 5;
    *state = x;
    return x;
}

inline float randomUnit(uint32_t* state) {  // [0, 1)
    return static_cast<float>(nextRandom(state) >> 8) * (1.0f / 16777216.0f);
}

}  // namespace

Engine* Engine::create(int64_t cacheBytes) {
    int64_t slots = cacheBytes / kChunkBytes;
    if (slots < 4 || slots > 65536) return nullptr;
    void* memory = calloc(1, sizeof(Engine));
    auto* pool = static_cast<int16_t*>(malloc(static_cast<size_t>(slots * kChunkBytes)));
    auto* free = static_cast<int32_t*>(malloc(static_cast<size_t>(slots) * sizeof(int32_t)));
    if (!memory || !pool || !free) {
        ::free(memory); ::free(pool); ::free(free);
        return nullptr;
    }
    Engine* engine = new (memory) Engine();
    engine->pool_ = pool;
    engine->freeSlots_ = free;
    engine->slotCount_ = static_cast<int32_t>(slots);
    engine->freeCount_ = engine->slotCount_;
    for (int32_t i = 0; i < engine->slotCount_; ++i) free[i] = engine->slotCount_ - 1 - i;
    return engine;
}

void Engine::destroy(Engine* engine) {
    if (!engine) return;
    engine->waitQuiescent();
    ::free(engine->track_.exchange(nullptr));
    for (auto& entry : engine->sfx_) {
        SfxSample* sample = entry.exchange(nullptr);
        if (sample) { ::free(sample->data); ::free(sample); }
    }
    ::free(engine->pool_);
    ::free(engine->freeSlots_);
    engine->~Engine();
    ::free(engine);
}

/*
 * A render marks the epoch odd before it reads any chunk map and even when it is done. A writer first
 * unmaps (sequentially consistent store) and then reads the epoch: even means every later render sees
 * the unmapped entry; odd means one render may still hold the old slot, so the writer waits for it to
 * finish. The audio thread never waits for anything.
 */
void Engine::waitQuiescent() const {
    const uint32_t seen = epoch_.load(std::memory_order_seq_cst);
    if ((seen & 1u) == 0) return;
    while (epoch_.load(std::memory_order_seq_cst) == seen) usleep(200);
}

bool Engine::openTrack(int32_t sampleRate, int64_t totalFrames) {
    if (sampleRate < 4000 || sampleRate > 768000 || totalFrames < 1) return false;
    const int64_t chunks = (totalFrames + kChunkFrames - 1) >> kChunkShift;
    if (chunks > (1 << 22)) return false;
    auto* track = static_cast<Track*>(malloc(sizeof(Track) + static_cast<size_t>(chunks) * sizeof(std::atomic<int32_t>)));
    if (!track) return false;
    track->sampleRate = sampleRate;
    new (&track->totalFrames) std::atomic<int64_t>(totalFrames);
    track->chunkCount = static_cast<int32_t>(chunks);
    for (int64_t i = 0; i < chunks; ++i) new (&track->slot[i]) std::atomic<int32_t>(-1);
    Track* old = track_.exchange(track, std::memory_order_seq_cst);
    waitQuiescent();
    ::free(old);
    freeCount_ = slotCount_;
    for (int32_t i = 0; i < slotCount_; ++i) freeSlots_[i] = slotCount_ - 1 - i;
    if (!post(kCmdReset, 0, 0)) resetPending_.store(true, std::memory_order_release);
    return true;
}

void Engine::setTotalFrames(int64_t totalFrames) {
    Track* track = track_.load(std::memory_order_seq_cst);
    if (!track || totalFrames < 1) return;
    const int64_t capacity = static_cast<int64_t>(track->chunkCount) << kChunkShift;
    track->totalFrames.store(totalFrames > capacity ? capacity : totalFrames, std::memory_order_relaxed);
}

bool Engine::writeChunk(int32_t chunk, const int16_t* stereo, int32_t frames, int32_t evict) {
    Track* track = track_.load(std::memory_order_seq_cst);
    if (!track || chunk < 0 || chunk >= track->chunkCount || frames < 0 || frames > kChunkFrames) return false;
    if (track->slot[chunk].load(std::memory_order_seq_cst) >= 0) return true;
    int32_t slot;
    if (freeCount_ > 0) {
        slot = freeSlots_[--freeCount_];
    } else {
        if (evict < 0 || evict >= track->chunkCount || evict == chunk) return false;
        slot = track->slot[evict].exchange(-1, std::memory_order_seq_cst);
        if (slot < 0) return false;
        waitQuiescent();
    }
    int16_t* target = pool_ + (static_cast<int64_t>(slot) << (kChunkShift + 1));
    memcpy(target, stereo, static_cast<size_t>(frames) * 2 * sizeof(int16_t));
    memset(target + static_cast<int64_t>(frames) * 2, 0, static_cast<size_t>(kChunkFrames - frames) * 2 * sizeof(int16_t));
    track->slot[chunk].store(slot, std::memory_order_seq_cst);
    return true;
}

void Engine::evictChunk(int32_t chunk) {
    Track* track = track_.load(std::memory_order_seq_cst);
    if (!track || chunk < 0 || chunk >= track->chunkCount) return;
    const int32_t slot = track->slot[chunk].exchange(-1, std::memory_order_seq_cst);
    if (slot < 0) return;
    waitQuiescent();
    freeSlots_[freeCount_++] = slot;
}

bool Engine::loadSfx(int32_t slot, const int16_t* pcm, int32_t frames, int32_t channels, int32_t sampleRate) {
    if (slot < 0 || slot >= kSfxSlots || frames < 1 || frames > 48000 * 30 || (channels != 1 && channels != 2)
            || sampleRate < 4000 || sampleRate > 192000) return false;
    // A published sample is immutable until the engine is destroyed: a playing voice may hold it.
    if (sfx_[slot].load(std::memory_order_seq_cst)) return false;
    auto* sample = static_cast<SfxSample*>(malloc(sizeof(SfxSample)));
    const size_t bytes = static_cast<size_t>(frames) * static_cast<size_t>(channels) * sizeof(int16_t);
    auto* data = static_cast<int16_t*>(malloc(bytes));
    if (!sample || !data) { ::free(sample); ::free(data); return false; }
    memcpy(data, pcm, bytes);
    *sample = SfxSample{data, frames, channels, static_cast<double>(sampleRate)};
    sfx_[slot].store(sample, std::memory_order_seq_cst);
    return true;
}

bool Engine::post(int32_t type, double a, double b) {
    const uint32_t head = commandHead_.load(std::memory_order_relaxed);
    const uint32_t tail = commandTail_.load(std::memory_order_acquire);
    if (head - tail >= kCommandCapacity) return false;
    commands_[head & (kCommandCapacity - 1)] = Command{type, a, b};
    commandHead_.store(head + 1, std::memory_order_release);
    return true;
}

void Engine::snapshot(Snapshot* out) const {
    out->position = outPosition_.load(std::memory_order_relaxed);
    out->rate = outRate_.load(std::memory_order_relaxed);
    out->turns = outTurns_.load(std::memory_order_relaxed);
    out->vuLeft = outVuLeft_.load(std::memory_order_relaxed);
    out->vuRight = outVuRight_.load(std::memory_order_relaxed);
    out->peakLeft = outPeakLeft_.load(std::memory_order_relaxed);
    out->peakRight = outPeakRight_.load(std::memory_order_relaxed);
    out->flags = outFlags_.load(std::memory_order_relaxed);
    out->missFrames = outMiss_.load(std::memory_order_relaxed);
    out->clippedSamples = outClipped_.load(std::memory_order_relaxed);
    out->callbacks = outCallbacks_.load(std::memory_order_relaxed);
    out->maxCallbackNanos = outMaxNanos_.load(std::memory_order_relaxed);
    out->renderedFrames = outRendered_.load(std::memory_order_relaxed);
    out->positionNanos = outPositionNanos_.load(std::memory_order_relaxed);
}

void Engine::drainCommands() {
    if (resetPending_.exchange(false, std::memory_order_acquire)) {
        apply(Command{kCmdReset, 0.0, 0.0});
    }
    uint32_t tail = commandTail_.load(std::memory_order_relaxed);
    const uint32_t head = commandHead_.load(std::memory_order_acquire);
    while (tail != head) {
        apply(commands_[tail & (kCommandCapacity - 1)]);
        ++tail;
    }
    commandTail_.store(tail, std::memory_order_release);
}

void Engine::apply(const Command& command) {
    const double a = std::isfinite(command.a) ? command.a : 0.0;
    const double b = std::isfinite(command.b) ? command.b : 0.0;
    switch (command.type) {
        case kCmdMotor: motor_ = a != 0; break;
        case kCmdBaseRate:
            baseRate_ = clampDouble(a, -kMaxRate, kMaxRate);
            if (baseRate_ < 0) endLatch_ = false;
            if (baseRate_ > 0) startLatch_ = false;
            break;
        case kCmdSeek: seekFrame_ = a; seekPending_ = true; break;
        case kCmdPause:
            if (a != 0) { if (!paused_) pausePending_ = true; }
            else { paused_ = false; pausePending_ = false; }
            break;
        case kCmdTouchBegin:
            touching_ = true; recoupling_ = false; touchTarget_ = position_; touchVelocity_ = 0; touchAge_ = 0;
            endLatch_ = startLatch_ = false;
            break;
        case kCmdTouchMove:
            if (touching_) { touchTarget_ = a; touchVelocity_ = clampDouble(b, -kMaxScratchRate, kMaxScratchRate); touchAge_ = 0; }
            break;
        case kCmdTouchEnd: if (touching_) { touching_ = false; recoupling_ = true; } break;
        case kCmdGains:
            musicGain_ = static_cast<float>(clampDouble(a, 0, 2));
            effectsGain_ = static_cast<float>(clampDouble(b, 0, 2));
            break;
        case kCmdCrackle: crackle_ = static_cast<float>(clampDouble(a, 0, 1)); break;
        case kCmdSfxTrigger: {
            const int slot = static_cast<int>(a);
            if (slot < 0 || slot >= kSfxSlots) break;
            const SfxSample* sample = sfx_[slot].load(std::memory_order_acquire);
            if (!sample) break;
            int chosen = 0;
            double furthest = -1;
            for (int i = 0; i < kSfxVoices; ++i) {
                if (!voices_[i].sample) { chosen = i; break; }
                if (voices_[i].cursor > furthest) { furthest = voices_[i].cursor; chosen = i; }
            }
            voices_[chosen] = Voice{sample, 0.0, static_cast<float>(clampDouble(b, 0, 2))};
            break;
        }
        case kCmdInertia: spinUpSeconds_ = clampDouble(a, 0, 10); spinDownSeconds_ = clampDouble(b, 0, 10); break;
        case kCmdRecordRpm: if (a >= 10 && a <= 100) recordRpm_ = a; break;
        case kCmdStylus: stylus_ = a != 0; break;
        case kCmdKeepPitch: keepPitch_ = a != 0; grainLive_[0] = grainLive_[1] = false; grainClock_ = 0; break;
        case kCmdReset:
            position_ = 0; rate_ = 0; turns_ = 0; motor_ = false; paused_ = false; pausePending_ = false;
            touching_ = false; recoupling_ = false; seekPending_ = false; endLatch_ = startLatch_ = false; gate_ = 0;
            grainLive_[0] = grainLive_[1] = false; grainClock_ = 0;
            break;
        default: break;
    }
}

void Engine::configure(double outputRate) {
    configuredRate_ = outputRate;
    gateStep_ = 1.0 / (kDeclickSeconds * outputRate);
    touchCoefficient_ = 1.0 - exp(-1.0 / (kTouchSmoothSeconds * outputRate));
    recoupleCoefficient_ = 1.0 - exp(-1.0 / (kRecoupleSeconds * outputRate));
    extrapolationFrames_ = static_cast<int32_t>(kExtrapolateSeconds * outputRate);
    declickFrames_ = static_cast<int32_t>(kDeclickSeconds * outputRate) + 1;
    grainFrames_ = static_cast<int32_t>(kGrainSeconds * outputRate) & ~1;
    if (grainFrames_ < 64) grainFrames_ = 64;
}

inline bool Engine::frameAt(const Track* track, int64_t total, int64_t index, float* left, float* right) const {
    if (index < 0 || index >= total) { *left = 0; *right = 0; return true; }  // Off the record is silence, not a miss.
    const int32_t slot = track->slot[index >> kChunkShift].load(std::memory_order_seq_cst);
    if (slot < 0) { *left = 0; *right = 0; return false; }
    const int16_t* frame = pool_ + (static_cast<int64_t>(slot) << (kChunkShift + 1)) + ((index & kChunkMask) << 1);
    *left = static_cast<float>(frame[0]) * kToFloat;
    *right = static_cast<float>(frame[1]) * kToFloat;
    return true;
}

/** Catmull-Rom through the four frames around `position`; each channel is interpolated on its own. */
inline bool Engine::sampleAt(const Track* track, int64_t total, double position, float* left, float* right) const {
    const double base = floor(position);
    const auto index = static_cast<int64_t>(base);
    const auto t = static_cast<float>(position - base);
    float l1, r1;
    bool hit = frameAt(track, total, index, &l1, &r1);
    if (t == 0.0f) { *left = l1; *right = r1; return hit; }  // An exact frame is returned untouched.
    float l0, r0, l2, r2, l3, r3;
    hit &= frameAt(track, total, index - 1, &l0, &r0);
    hit &= frameAt(track, total, index + 1, &l2, &r2);
    hit &= frameAt(track, total, index + 2, &l3, &r3);
    *left = catmullRom(l0, l1, l2, l3, t);
    *right = catmullRom(r0, r1, r2, r3, t);
    return hit;
}

/** Mechanical samples and procedural surface noise. Independent of the music cursor. */
void Engine::effects(float* left, float* right, double outputRate, double speed) {
    float l = 0, r = 0;
    for (auto& voice : voices_) {
        const SfxSample* sample = voice.sample;
        if (!sample) continue;
        const auto index = static_cast<int32_t>(voice.cursor);
        if (index >= sample->frames - 1) { voice.sample = nullptr; continue; }
        const auto t = static_cast<float>(voice.cursor - index);
        if (sample->channels == 2) {
            const int16_t* p = sample->data + index * 2;
            l += voice.gain * kToFloat * (static_cast<float>(p[0]) + t * static_cast<float>(p[2] - p[0]));
            r += voice.gain * kToFloat * (static_cast<float>(p[1]) + t * static_cast<float>(p[3] - p[1]));
        } else {
            const int16_t* p = sample->data + index;
            const float value = voice.gain * kToFloat * (static_cast<float>(p[0]) + t * static_cast<float>(p[1] - p[0]));
            l += value; r += value;
        }
        voice.cursor += sample->sampleRate / outputRate;
    }
    // Surface noise exists only where a stylus rides a moving groove.
    if (crackle_ > 0 && stylus_ && speed > kStallRate) {
        const float density = 14.0f * crackle_ * static_cast<float>(speed < 2.0 ? speed : 2.0);
        if (randomUnit(&random_) * static_cast<float>(outputRate) < density) {
            const float amplitude = crackle_ * (0.02f + 0.20f * randomUnit(&random_) * randomUnit(&random_));
            const float pan = randomUnit(&random_);
            const float sign = (nextRandom(&random_) & 1u) ? 1.0f : -1.0f;
            clickLeft_ += sign * amplitude * (1.0f - 0.6f * pan);
            clickRight_ += sign * amplitude * (0.4f + 0.6f * pan);
        }
        hissLeft_ += 0.12f * ((randomUnit(&random_) - 0.5f) - hissLeft_);
        hissRight_ += 0.12f * ((randomUnit(&random_) - 0.5f) - hissRight_);
        l += clickLeft_ + 0.012f * crackle_ * hissLeft_;
        r += clickRight_ + 0.012f * crackle_ * hissRight_;
    }
    clickLeft_ *= -0.55f;
    clickRight_ *= -0.55f;
    if (fabsf(clickLeft_) < 1e-6f) clickLeft_ = 0;
    if (fabsf(clickRight_) < 1e-6f) clickRight_ = 0;
    *left = l * effectsGain_;
    *right = r * effectsGain_;
}

void Engine::render(float* out, int32_t frames, double outputRate) {
    const int64_t started = nowNanos();
    epoch_.fetch_add(1, std::memory_order_seq_cst);
    drainCommands();
    if (outputRate != configuredRate_) configure(outputRate);
    const Track* track = track_.load(std::memory_order_seq_cst);
    const int64_t total = track ? track->totalFrames.load(std::memory_order_relaxed) : 0;
    const double last = total > 0 ? static_cast<double>(total - 1) : 0.0;
    const double sourcePerOutput = track ? track->sampleRate / outputRate : 1.0;
    const double servo = track ? 1.0 / (kServoSeconds * track->sampleRate) : 0.0;
    const double upStep = spinUpSeconds_ > 0 ? 1.0 / (spinUpSeconds_ * outputRate) : 1e9;
    const double downStep = spinDownSeconds_ > 0 ? 1.0 / (spinDownSeconds_ * outputRate) : 1e9;
    const double turnsPerFrame = recordRpm_ / 60.0 / outputRate;
    double squaresLeft = 0, squaresRight = 0;
    float peakLeft = 0, peakRight = 0;
    bool starved = false;

    for (int32_t n = 0; n < frames; ++n) {
        // Transitions that would click are deferred until the declick gate has closed.
        if (gate_ <= 0.0f) {
            if (seekPending_) {
                position_ = clampDouble(seekFrame_, 0.0, last);
                seekPending_ = false; endLatch_ = startLatch_ = false;
                if (touching_) touchTarget_ = position_;
                grainLive_[0] = grainLive_[1] = false; grainClock_ = 0;
            }
            if (pausePending_) { paused_ = true; pausePending_ = false; }
        }

        // ---- Platter speed: hand, motor with inertia, or frozen. ----
        if (paused_ || !track) {
            rate_ = 0;
        } else if (touching_) {
            double velocity = 0;
            if (touchAge_ < extrapolationFrames_) {
                velocity = touchVelocity_;
                touchTarget_ = clampDouble(touchTarget_ + velocity * sourcePerOutput, 0.0, last);
                ++touchAge_;
            }
            const double wanted = clampDouble(velocity + (touchTarget_ - position_) * servo, -kMaxScratchRate, kMaxScratchRate);
            rate_ += (wanted - rate_) * touchCoefficient_;
            if (wanted == 0.0 && fabs(rate_) < 1e-7) rate_ = 0;
        } else {
            double target = motor_ ? baseRate_ : 0.0;
            if ((endLatch_ && target > 0) || (startLatch_ && target < 0)) target = 0;
            const double difference = target - rate_;
            if (recoupling_ && motor_ && spinUpSeconds_ > 0 && fabs(difference) > 0.002) {
                // The platter never stopped turning under the hand; the light record slips back onto it quickly.
                rate_ += difference * recoupleCoefficient_;
            } else {
                recoupling_ = false;
                const bool speedingUp = target * rate_ >= 0 && fabs(target) > fabs(rate_);
                const double limit = speedingUp ? upStep : downStep;
                rate_ = fabs(difference) <= limit ? target : rate_ + (difference > 0 ? limit : -limit);
            }
        }

        double step = rate_ * sourcePerOutput;
        const double speed = fabs(rate_);

        // ---- Look ahead of the stylus: fade before an undecoded region instead of clicking into it. ----
        bool missAhead = false;
        if (track && step != 0.0) {
            const double reach = 2.0 + fabs(step) * declickFrames_;
            const double ahead = position_ + (step > 0 ? reach : -reach);
            if (ahead >= 0.0 && ahead <= last) {
                const auto chunk = static_cast<int64_t>(ahead) >> kChunkShift;
                missAhead = track->slot[chunk].load(std::memory_order_seq_cst) < 0;
            }
        }
        // A record that is all but stationary gives a stylus no signal, only a held DC level; the same 5 ms gate
        // that covers seeks closes over it. A hand flicking through zero is back above the threshold long before
        // the gate has moved, so a scratch reversal is not chopped.
        const bool silent = !track || paused_ || pausePending_ || seekPending_ || !stylus_ || missAhead || speed < kStallRate;
        if (silent) { gate_ -= static_cast<float>(gateStep_); if (gate_ < 0) gate_ = 0; }
        else { gate_ += static_cast<float>(gateStep_); if (gate_ > 1) gate_ = 1; }
        // Under the motor an undecoded region stalls the cursor so no audio is skipped; a hand keeps moving.
        if (missAhead && !touching_ && gate_ <= 0.0f) { step = 0; starved = true; }

        // ---- Read the groove. ----
        float left = 0, right = 0;
        if (track && gate_ > 0.0f && speed > 0.0) {
            bool hit = true;
            if (keepPitch_ && !touching_) {
                // Pitch-preserving tempo: overlapping Hann grains read at 1.0x from a cursor moving at `rate_`.
                const int32_t half = grainFrames_ / 2;
                if (grainClock_ % half == 0) {
                    const int which = (grainClock_ / half) & 1;
                    grainStart_[which] = position_; grainAge_[which] = 0; grainLive_[which] = true;
                }
                ++grainClock_;
                const double grainStep = (rate_ >= 0 ? sourcePerOutput : -sourcePerOutput);
                for (int g = 0; g < 2; ++g) {
                    if (!grainLive_[g]) continue;
                    float gl, gr;
                    hit &= sampleAt(track, total, grainStart_[g] + grainAge_[g] * grainStep, &gl, &gr);
                    const auto window = static_cast<float>(0.5 - 0.5 * cos(2.0 * M_PI * grainAge_[g] / grainFrames_));
                    left += gl * window; right += gr * window;
                    if (++grainAge_[g] >= grainFrames_) grainLive_[g] = false;
                }
            } else {
                // Above 1.0x the span covered by one output frame is averaged, which keeps the content
                // above the output Nyquist limit from folding back as loudly as point sampling would.
                const double magnitude = fabs(step);
                int taps = magnitude <= 1.0 ? 1 : static_cast<int>(ceil(magnitude));
                if (taps > 8) taps = 8;
                for (int j = 0; j < taps; ++j) {
                    float tl, tr;
                    hit &= sampleAt(track, total, position_ + step * j / taps, &tl, &tr);
                    left += tl; right += tr;
                }
                if (taps > 1) { left /= static_cast<float>(taps); right /= static_cast<float>(taps); }
            }
            if (!hit) ++missFrames_;
            const float gain = gate_ * musicGain_;
            if (gain != 1.0f) { left *= gain; right *= gain; }
        }

        // ---- Advance the authoritative cursor and clamp it to the record. ----
        const double beforePos = position_;
        position_ += step;
        if (position_ <= 0.0 && step < 0) {
            position_ = 0;
            if (!touching_) { rate_ = 0; startLatch_ = true; }
        } else if (position_ >= last && step > 0) {
            position_ = last;
            if (!touching_) { rate_ = 0; endLatch_ = true; }
        }
        if (position_ != beforePos || touching_) turns_ += rate_ * turnsPerFrame;

        // ---- Effects channel and output. ----
        float effectLeft, effectRight;
        effects(&effectLeft, &effectRight, outputRate, speed);
        left += effectLeft;
        right += effectRight;
        // Always guard output bounds: Catmull-Rom interpolation can overshoot +-1.0 on 0 dBFS peaks even at 1.0x gain.
        if (left > 1.0f) { left = 1.0f; ++clipped_; } else if (left < -1.0f) { left = -1.0f; ++clipped_; }
        if (right > 1.0f) { right = 1.0f; ++clipped_; } else if (right < -1.0f) { right = -1.0f; ++clipped_; }
        out[2 * n] = left;
        out[2 * n + 1] = right;
        squaresLeft += static_cast<double>(left) * left;
        squaresRight += static_cast<double>(right) * right;
        const float absLeft = fabsf(left), absRight = fabsf(right);
        if (absLeft > peakLeft) peakLeft = absLeft;
        if (absRight > peakRight) peakRight = absRight;
    }
    publish(squaresLeft, squaresRight, peakLeft, peakRight, frames, outputRate, starved, track != nullptr, started);
    epoch_.fetch_add(1, std::memory_order_seq_cst);
}

void Engine::publish(double squaresLeft, double squaresRight, float blockPeakLeft, float blockPeakRight,
                     int32_t frames, double outputRate, bool starved, bool hasTrack, int64_t startedNanos) {
    if (frames > 0) {
        const double seconds = frames / outputRate;
        double blend = seconds / kVuSeconds;
        if (blend > 1) blend = 1;
        vuSquaresLeft_ += (squaresLeft / frames - vuSquaresLeft_) * blend;
        vuSquaresRight_ += (squaresRight / frames - vuSquaresRight_) * blend;
        if (vuSquaresLeft_ < 1e-12) vuSquaresLeft_ = 0;  // Silence reads exactly zero; no needle twitch.
        if (vuSquaresRight_ < 1e-12) vuSquaresRight_ = 0;
        const auto decay = static_cast<float>(exp(-seconds / 0.6));
        peakLeft_ = blockPeakLeft > peakLeft_ * decay ? blockPeakLeft : peakLeft_ * decay;
        peakRight_ = blockPeakRight > peakRight_ * decay ? blockPeakRight : peakRight_ * decay;
        if (peakLeft_ < 1e-6f) peakLeft_ = 0;
        if (peakRight_ < 1e-6f) peakRight_ = 0;
    }
    rendered_ += frames;
    ++callbacks_;
    const int64_t finished = nowNanos();
    if (finished - startedNanos > maxNanos_) maxNanos_ = finished - startedNanos;
    const int64_t flags = (motor_ ? kFlagMotor : 0) | (touching_ ? kFlagTouching : 0) | (paused_ ? kFlagPaused : 0)
        | (startLatch_ ? kFlagAtStart : 0) | (endLatch_ ? kFlagAtEnd : 0) | (starved ? kFlagStarved : 0)
        | (stylus_ ? kFlagStylusDown : 0) | (hasTrack ? kFlagTrack : 0);
    outPosition_.store(position_, std::memory_order_relaxed);
    outRate_.store(rate_, std::memory_order_relaxed);
    outTurns_.store(turns_, std::memory_order_relaxed);
    outVuLeft_.store(sqrt(vuSquaresLeft_), std::memory_order_relaxed);
    outVuRight_.store(sqrt(vuSquaresRight_), std::memory_order_relaxed);
    outPeakLeft_.store(peakLeft_, std::memory_order_relaxed);
    outPeakRight_.store(peakRight_, std::memory_order_relaxed);
    outFlags_.store(flags, std::memory_order_relaxed);
    outMiss_.store(missFrames_, std::memory_order_relaxed);
    outClipped_.store(clipped_, std::memory_order_relaxed);
    outCallbacks_.store(callbacks_, std::memory_order_relaxed);
    outMaxNanos_.store(maxNanos_, std::memory_order_relaxed);
    outRendered_.store(rendered_, std::memory_order_relaxed);
    outPositionNanos_.store(finished, std::memory_order_relaxed);
}

}  // namespace gave
