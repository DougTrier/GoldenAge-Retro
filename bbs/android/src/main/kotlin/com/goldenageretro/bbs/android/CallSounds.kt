/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.goldenageretro.bbs.BbsSounds
import com.goldenageretro.bbs.ConnectPacing.Phase
import java.nio.ByteOrder

/**
 * The caller's call sounds (IMPLEMENTATION-BASELINE-87; INV-213, INV-273, INV-303). The dial tone with its keypad and
 * the dial-up connection are a real 1990s-style call: William Termini's public-domain recording of a modem calling a
 * local ISP (Wikimedia Commons, "Dial up modem noises.ogg"; provenance in the baseline), cut, levelled to a quarter of
 * full scale and faded at the edges. The far phone ringing and the busy signal are the exact standard tones made by
 * [BbsSounds].
 *
 * One sound at a time, for the phase the page is in; [stop] ends and releases it, and [release] is called whenever the
 * page stops being in front, so nothing ever plays over a game (INV-213). Audio focus is never requested: the sounds are
 * short and quiet and never take another app's sound away (IMPLEMENTATION-BASELINE-72).
 */
class CallSounds(private val context: Context) {
    private class Pcm(val samples: ShortArray, val rate: Int)

    private var dial: Pcm? = null
    private var handshake: Pcm? = null
    private var track: AudioTrack? = null
    private var trackSampleRate: Int = BbsSounds.RATE
    private var trackStartedElapsedMs: Long = 0L
    private var incomingTrack: AudioTrack? = null
    private var oneShotTrack: AudioTrack? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val playbackLock = Any()
    @Volatile private var foreground = true
    @Volatile private var volumeGain = 1.0f
    @Volatile private var muted = false
    private var released = false
    @Volatile private var localPlaying: Phase? = null

    /** The phase whose sound is playing now, or null (for tests of INV-213 and INV-303). */
    var playing: Phase?
        get() = localPlaying
        private set(value) {
            val prev = localPlaying
            localPlaying = value
            if (value != null) {
                nowPlaying = value
            } else if (prev != null && nowPlaying == prev) {
                nowPlaying = null
            }
        }

    /** How long the recorded dial and connection sounds are, for [com.goldenageretro.bbs.ConnectPacing]. Decodes once. */
    val dialMs: Long get() = durationMs(recorded(Phase.DIALING))
    val handshakeMs: Long get() = durationMs(recorded(Phase.HANDSHAKE))

    /** Plays [phase]'s sound, replacing whatever played; ringing loops until the phase changes. DONE plays nothing. */
    fun play(phase: Phase) = play(phase, reduced = false)

    /** Plays [phase]'s sound with optional reduced-handshake/dial synthesis and position tracking. */
    fun play(phase: Phase, reduced: Boolean) {
        if (!foreground || phase == playing) return
        val pcm = when (phase) {
            Phase.DIALING -> {
                val base = recorded(Phase.DIALING)
                if (reduced) {
                    val maxSamples = ((base.rate.toLong() * 1_400L) / 1_000L).toInt().coerceIn(1, base.samples.size)
                    Pcm(base.samples.copyOf(maxSamples), base.rate)
                } else base
            }
            Phase.HANDSHAKE -> if (reduced) Pcm(BbsSounds.handshake(), BbsSounds.RATE) else recorded(Phase.HANDSHAKE)
            Phase.RINGING -> Pcm(BbsSounds.ringback(1), BbsSounds.RATE)
            Phase.BUSY -> Pcm(BbsSounds.busy(4), BbsSounds.RATE)
            Phase.DONE -> { if (playing != null) stop(includeOneShot = false); return }
        }
        // Decoding stays off the lifecycle lock. A stop that happened while decoding wins before any track starts.
        synchronized(playbackLock) {
            if (!foreground || released || phase == playing) return
            stop(includeOneShot = false)
            val t = AudioTrack.Builder()
                .setAudioAttributes(attributes())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(pcm.rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.samples.size * 2).build()
            try {
                t.write(pcm.samples, 0, pcm.samples.size)
                t.setVolume(if (muted) 0f else volumeGain)
                if (phase == Phase.RINGING) t.setLoopPoints(0, pcm.samples.size, -1)
                t.play()
            } catch (e: Exception) {
                t.release()
                throw e
            }
            track = t
            trackSampleRate = pcm.rate
            trackStartedElapsedMs = android.os.SystemClock.elapsedRealtime()
            playing = phase
        }
    }

    /** Returns live playback position in ms for [expectedPhase], or 0 while another phase or decode is active. */
    fun playbackPositionMs(expectedPhase: Phase? = null): Long = synchronized(playbackLock) {
        if (expectedPhase != null && playing != expectedPhase) return@synchronized 0L
        val t = track ?: return@synchronized 0L
        val frames = runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
        val audioMs = if (trackSampleRate > 0) (frames * 1000L) / trackSampleRate else 0L
        val wallMs = (android.os.SystemClock.elapsedRealtime() - trackStartedElapsedMs).coerceAtLeast(0L)
        if (audioMs > 0L) audioMs else wallMs
    }

    /** Updates playback volume immediately without breaking timeline sync. */
    fun setVolume(volume: Float) = synchronized(playbackLock) {
        volumeGain = volume.coerceIn(0f, 1f)
        val effective = if (muted) 0f else volumeGain
        track?.let { runCatching { it.setVolume(effective) } }
        incomingTrack?.let { runCatching { it.setVolume(effective) } }
        oneShotTrack?.let { runCatching { it.setVolume(effective) } }
    }

    /** Mutes or unmutes audio without stopping the underlying synchronized visual timeline. */
    fun setMuted(mute: Boolean) = synchronized(playbackLock) {
        muted = mute
        val effective = if (muted) 0f else volumeGain
        track?.let { runCatching { it.setVolume(effective) } }
        incomingTrack?.let { runCatching { it.setVolume(effective) } }
        oneShotTrack?.let { runCatching { it.setVolume(effective) } }
    }

    /** Plays a short one-shot off-hook relay click or carrier-drop disconnect cue when audible. */
    fun playOneShot(samples: ShortArray) {
        if (!foreground || released || muted || volumeGain <= 0.01f) return
        synchronized(playbackLock) {
            if (!foreground || released || muted) return
            oneShotTrack?.let { prev ->
                runCatching { prev.setPlaybackPositionUpdateListener(null) }
                runCatching { prev.stop() }
                runCatching { prev.release() }
            }
            oneShotTrack = null
            val t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(attributes())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(BbsSounds.RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
            }.getOrNull() ?: return
            runCatching {
                t.write(samples, 0, samples.size)
                t.setVolume(volumeGain)
                t.setNotificationMarkerPosition(samples.size)
                t.setPlaybackPositionUpdateListener(
                    object : AudioTrack.OnPlaybackPositionUpdateListener {
                        override fun onMarkerReached(finished: AudioTrack?) {
                            synchronized(playbackLock) {
                                if (oneShotTrack === finished) oneShotTrack = null
                            }
                            runCatching { finished?.release() }
                        }
                        override fun onPeriodicNotification(track: AudioTrack?) = Unit
                    },
                    mainHandler,
                )
                oneShotTrack = t
                t.play()
            }.onFailure {
                if (oneShotTrack === t) oneShotTrack = null
                runCatching { t.release() }
            }
        }
    }

    /** Starts or stops foreground-only incoming telephone ring (INV-146: never used in background notices). */
    fun setIncomingRinging(active: Boolean) = synchronized(playbackLock) {
        if (!active || !foreground || released) {
            incomingTrack?.let { runCatching { it.stop() }; it.release() }
            incomingTrack = null
            return@synchronized
        }
        if (incomingTrack != null) return@synchronized
        val samples = BbsSounds.incomingRing(1)
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attributes())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(BbsSounds.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        }.getOrNull() ?: return@synchronized
        runCatching {
            t.write(samples, 0, samples.size)
            t.setVolume(if (muted) 0f else volumeGain)
            t.setLoopPoints(0, samples.size, -1)
            t.play()
            incomingTrack = t
        }.onFailure { runCatching { t.release() } }
    }

    /** Revokes playback synchronously; queued IO work cannot start a sound after this returns (INV-213). */
    fun setForeground(value: Boolean) = synchronized(playbackLock) {
        foreground = value && !released
        if (!foreground) stop(includeOneShot = true)
    }

    /** Stops continuous phase sound; preserves one-shot cues unless [includeOneShot] is true. */
    fun stop(includeOneShot: Boolean = false) = synchronized(playbackLock) {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
        incomingTrack?.let { runCatching { it.stop() }; it.release() }
        incomingTrack = null
        if (includeOneShot) {
            oneShotTrack?.let { prev ->
                runCatching { prev.setPlaybackPositionUpdateListener(null) }
                runCatching { prev.stop() }
                runCatching { prev.release() }
            }
            oneShotTrack = null
        }
        playing = null
    }

    /** Stops everything; the decoded recordings are dropped too. The page calls this when it leaves the front. */
    fun release() = synchronized(playbackLock) {
        released = true
        foreground = false
        stop(includeOneShot = true)
        dial = null
        handshake = null
    }

    private fun recorded(phase: Phase): Pcm = when (phase) {
        Phase.DIALING -> dial ?: decode(R.raw.bbs_dial).also { dial = it }
        else -> handshake ?: decode(R.raw.bbs_handshake).also { handshake = it }
    }

    /** The loudest sample of [phase]'s sound as a fraction of full scale (INV-273), as Android decodes it. */
    fun peak(phase: Phase): Double {
        val pcm = when (phase) {
            Phase.DIALING, Phase.HANDSHAKE -> recorded(phase)
            Phase.RINGING -> Pcm(BbsSounds.ringback(1), BbsSounds.RATE)
            Phase.BUSY -> Pcm(BbsSounds.busy(4), BbsSounds.RATE)
            Phase.DONE -> return 0.0
        }
        return pcm.samples.maxOf { kotlin.math.abs(it.toInt()) } / 32_768.0
    }

    /**
     * How loud [phase]'s sound is where it is loudest: the RMS of its loudest two seconds, as a fraction of full scale, so a
     * call's sounds can be matched to one another (INV-308).
     */
    fun loudness(phase: Phase): Double {
        val pcm = when (phase) {
            Phase.DIALING, Phase.HANDSHAKE -> recorded(phase)
            Phase.RINGING -> Pcm(BbsSounds.ringback(1), BbsSounds.RATE)
            Phase.BUSY -> Pcm(BbsSounds.busy(4), BbsSounds.RATE)
            Phase.DONE -> return 0.0
        }
        val window = minOf(pcm.samples.size, pcm.rate * 2)
        var best = 0.0
        var start = 0
        while (start + window <= pcm.samples.size) {
            var sum = 0.0
            for (i in start until start + window) { val v = pcm.samples[i] / 32_768.0; sum += v * v }
            best = maxOf(best, kotlin.math.sqrt(sum / window))
            start += pcm.rate / 4
        }
        return best
    }

    private fun durationMs(pcm: Pcm) = pcm.samples.size * 1000L / pcm.rate

    /** Android's own decoder, the raw Ogg Vorbis resource to 16-bit mono samples. */
    private fun decode(id: Int): Pcm {
        val extractor = MediaExtractor()
        context.resources.openRawResourceFd(id).use { extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        try {
            extractor.selectTrack(0)
            val format = extractor.getTrackFormat(0)
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            var out = ShortArray(rate * 30)
            var count = 0
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                while (true) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val n = extractor.readSampleData(requireNotNull(codec.getInputBuffer(i)), 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (o >= 0) {
                        val shorts = requireNotNull(codec.getOutputBuffer(o)).order(ByteOrder.nativeOrder()).asShortBuffer()
                        val frames = info.size / 2 / channels
                        if (count + frames > out.size) out = out.copyOf(maxOf(out.size * 2, count + frames))
                        shorts.position(info.offset / 2)
                        if (channels == 1) {
                            // One channel: copied in bulk (sample by sample took seconds on the Odin).
                            shorts.get(out, count, frames)
                            count += frames
                        } else for (f in 0 until frames) {
                            var sum = 0
                            for (c in 0 until channels) sum += shorts.get()
                            out[count++] = (sum / channels).toShort()
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            return Pcm(out.copyOf(count), rate)
        } finally {
            extractor.release()
        }
    }

    /** Decodes both recordings now, off the main thread, so a call's first sound is ready when Dial is pressed. */
    fun prepare() { recorded(Phase.DIALING); recorded(Phase.HANDSHAKE) }

    companion object {
        private const val TIMEOUT_US = 10_000L

        /**
         * How every call sound is played (INV-555): as game audio, which follows the media volume a player turns up. System
         * sonification follows the system and ringer volume, which handhelds commonly keep at 0 or on vibrate, and silenced
         * the call on the Odin and the Thor (found October 14, 2026).
         */
        fun attributes(): AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

        /**
         * How long the bundled dial and connection recordings are, for pacing without waiting for a decode (found on the
         * Odin: decoding at Dial took seconds). `CallSoundsTest` checks the decoded files against these.
         */
        const val DIAL_MS = 3_150L
        const val HANDSHAKE_MS = 20_220L

        /** What any call screen in this process is playing now, or null: how a test hears the page (INV-213). */
        @Volatile var nowPlaying: Phase? = null
            private set
    }
}
