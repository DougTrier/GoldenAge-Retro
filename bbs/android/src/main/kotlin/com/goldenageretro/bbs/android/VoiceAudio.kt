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

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaPlayer
import android.media.MediaRecorder
import com.goldenageretro.bbs.VoiceCheck
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where recorded sound comes from: the microphone for real, a generated tone in tests (so no test on a real device ever
 * opens its microphone). [read] fills [into] with 16-bit mono samples at 48 kHz and returns how many, or -1 when closed.
 */
interface PcmSource : AutoCloseable {
    fun read(into: ShortArray): Int
}

/** The microphone, open only from [open] to [close] (INV-295, INV-FA-20). */
class MicrophoneSource private constructor(private val record: AudioRecord) : PcmSource {
    override fun read(into: ShortArray): Int = record.read(into, 0, into.size)
    override fun close() {
        try { runCatching { record.stop() } } finally { runCatching { record.release() } }
    }

    companion object {
        /** Needs RECORD_AUDIO granted (already approved for push-to-talk); null if Android refuses the microphone. */
        @SuppressLint("MissingPermission")
        fun open(): MicrophoneSource? {
            val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 5 * 2)
            val record = try { AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }
                catch (_: RuntimeException) { return null }
            if (record.state != AudioRecord.STATE_INITIALIZED) { runCatching { record.release() }; return null }
            return try {
                record.startRecording()
                MicrophoneSource(record)
            } catch (_: RuntimeException) {
                runCatching { record.release() }
                null
            }
        }
    }
}

const val RATE = 48_000

/** A greeting or message is at most 30 seconds (INV-212). */
const val MAX_RECORD_MS = 30_000

/**
 * The files a recording and a play keep in the cache only while they run (INV-162, INV-212, INV-323). Android can end
 * the process mid-recording or mid-play (low memory, a battery manager, a permission revoked in Settings, an update)
 * without [VoiceRecorder.record]'s or [VoicePlayer.stop]'s clean-up, which would leave a cut recording of the person's
 * voice, or a copy of a greeting or message, behind (IMPLEMENTATION-BASELINE-540).
 */
object VoiceLeftovers {
    const val RECORDING = "voice-recording.ogg"
    const val PLAYING = "voice-play.ogg"
    const val RECORDING_PREFIX = "voice-recording-"
    const val PLAYING_PREFIX = "voice-play-"
    private const val OGG_SUFFIX = ".ogg"

    /** Allocates a unique per-run cache file so overlapping voice players/recorders never collide (INV-5D-10). */
    fun createRunFile(cache: File, prefix: String): File {
        cache.mkdirs()
        return try {
            File.createTempFile(prefix, OGG_SUFFIX, cache)
        } catch (_: Exception) {
            File(cache, "$prefix${java.util.UUID.randomUUID()}$OGG_SUFFIX")
        }
    }

    /**
     * Removes what an ended process left in [cache] (both legacy fixed names and per-run temp files). Call once per
     * process before any recorder or player of that process exists. Never throws; true when no leftovers remain.
     */
    fun discard(cache: File): Boolean {
        var clean = listOf(RECORDING, PLAYING).fold(true) { ok, name ->
            val gone = try { File(cache, name).let { !it.exists() || it.delete() } } catch (_: RuntimeException) { false }
            ok && gone
        }
        val extra = try {
            cache.listFiles { _, name ->
                name.endsWith(OGG_SUFFIX) && (name.startsWith(RECORDING_PREFIX) || name.startsWith(PLAYING_PREFIX))
            }.orEmpty()
        } catch (_: RuntimeException) {
            return false
        }
        for (f in extra) {
            val gone = try { !f.exists() || f.delete() } catch (_: RuntimeException) { false }
            clean = clean && gone
        }
        return clean
    }
}

/**
 * Records up to [maxMs] of voice from a [PcmSource] as Opus in Ogg (the phone's own encoder and writer), then Goldenage's
 * repack and check (INV-270; IMPLEMENTATION-BASELINE-81). [stop] ends it early; the source is closed when recording ends,
 * however it ends (INV-295). [cancel] ends it and keeps nothing of it. [elapsedMs] is for the time-left display.
 */
class VoiceRecorder(private val cache: File, private val maxMs: Int = MAX_RECORD_MS) {
    private val stopping = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile var elapsedMs = 0L
        private set

    /** Ends the recording early; what was recorded is checked and returned (the person's own Stop). */
    fun stop() = stopping.set(true)

    /**
     * Ends the recording and keeps nothing of it (IMPLEMENTATION-BASELINE-548; INV-161, INV-295): Goldenage was hidden, so
     * the microphone closes at once and [record] returns [Result.Cancelled], never audio. Android 11 and later hand a hidden
     * app silence, so a recording that went on would end in silence; one cut short is never kept as a greeting or sent.
     */
    fun cancel() { cancelled.set(true); stopping.set(true) }

    /** Whether [cancel] was called; nothing is opened for a recording already cancelled. */
    val isCancelled: Boolean get() = cancelled.get()

    sealed interface Result {
        class Recorded(val audio: ByteArray, val durationMs: Long) : Result
        object Refused : Result
        /** Ended by [cancel]: nothing heard is returned or kept. */
        object Cancelled : Result
    }

    /** Blocking: call off the main thread. */
    fun record(source: PcmSource): Result {
        val file = VoiceLeftovers.createRunFile(cache, VoiceLeftovers.RECORDING_PREFIX)
        try {
            val wroteAudio = source.use { if (!cancelled.get()) encode(it, file) else false }
            if (cancelled.get()) return Result.Cancelled
            if (!wroteAudio || !file.isFile) return Result.Refused
            val repacked = VoiceCheck.repack(file.readBytes())
            if (repacked !is VoiceCheck.Repack.Done) return Result.Refused
            val checked = VoiceCheck.check(repacked.bytes) as? VoiceCheck.Result.Accepted ?: return Result.Refused
            return Result.Recorded(repacked.bytes, checked.durationMs)
        } catch (_: RuntimeException) {
            return if (cancelled.get()) Result.Cancelled else Result.Refused
        } catch (_: java.io.IOException) {
            return if (cancelled.get()) Result.Cancelled else Result.Refused
        } finally {
            file.delete()
        }
    }

    private fun encode(source: PcmSource, file: File): Boolean {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 12_000)
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        }
        val chunk = ShortArray(RATE / 50)
        val muxerGuard = VoiceMuxerGuard(file)
        var codec: MediaCodec? = null
        var codecStarted = false
        var muxer: MediaMuxer? = null
        try {
            val createdCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec = createdCodec
            val createdMuxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            muxer = createdMuxer
            createdCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            createdCodec.start()
            codecStarted = true
            // A little under the limit, so the encoder's own padding never takes the file over it.
            val total = RATE.toLong() * (maxMs - 200) / 1000
            var fed = 0L
            var track = -1
            var inputDone = false
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (!inputDone) {
                    val index = createdCodec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = createdCodec.getInputBuffer(index)
                        if (buffer == null) {
                            inputDone = true
                            createdCodec.queueInputBuffer(index, 0, 0, fed * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val want = minOf(chunk.size.toLong(), buffer.remaining() / 2L, total - fed).toInt()
                            // Exactly as many samples as the encoder takes now, so none read are dropped.
                            val part = if (want == chunk.size) chunk else ShortArray(maxOf(want, 0))
                            val n = if (want > 0 && !stopping.get()) minOf(source.read(part), want) else -1
                            if (n > 0) for (i in 0 until n) { buffer.put((part[i].toInt() and 0xFF).toByte()); buffer.put((part[i].toInt() shr 8).toByte()) }
                            val timeUs = fed * 1_000_000L / RATE
                            fed += maxOf(n, 0)
                            elapsedMs = fed * 1000 / RATE
                            inputDone = n <= 0 || fed >= total || stopping.get()
                            createdCodec.queueInputBuffer(index, 0, maxOf(n, 0) * 2, timeUs, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        }
                    }
                }
                val out = createdCodec.dequeueOutputBuffer(info, 10_000)
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerGuard.started) {
                            track = createdMuxer.addTrack(createdCodec.outputFormat)
                            createdMuxer.start()
                            muxerGuard.onStarted()
                        }
                    }
                    out >= 0 -> {
                        try {
                            val data = createdCodec.getOutputBuffer(out)
                            if (data != null && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 &&
                                info.size > 0 && track >= 0 && muxerGuard.started) {
                                createdMuxer.writeSampleData(track, data, info)
                                muxerGuard.onSampleWritten()
                            }
                        } finally {
                            createdCodec.releaseOutputBuffer(out, false)
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            return muxerGuard.finish(createdMuxer::stop)
        } finally {
            // INV-FA-20: Every acquired encoder or muxer handle is released even on partial init failure.
            if (codecStarted) runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { muxer?.release() }
            if (!muxerGuard.committed) file.delete()
        }
    }
}

/**
 * Guards [MediaMuxer.stop] against unstarted or zero-sample stop crashes (`IllegalStateException`) and cleans up
 * empty/partial output files when no sample was muxed (GA-IND-012).
 */
internal class VoiceMuxerGuard(private val file: File) {
    var started: Boolean = false
        private set
    var wroteSample: Boolean = false
        private set
    var committed: Boolean = false
        private set

    fun onStarted() { started = true }
    fun onSampleWritten() { if (started) wroteSample = true }

    fun finish(stopMuxer: () -> Unit): Boolean {
        if (!started || !wroteSample) {
            if (started) runCatching { stopMuxer() }
            file.delete()
            return false
        }
        stopMuxer()
        committed = true
        return true
    }
}

/**
 * Plays voice audio, only after Goldenage's own check accepts it at that moment (INV-294): a refused file never reaches
 * the platform player. Each playback run uses an exclusive process-wide active-player coordinator and a unique per-run
 * cache staging file so independent [VoicePlayer] instances never overwrite or delete each other's audio (INV-5D-10).
 */
class VoicePlayer(private val cache: File) {
    private val lock = Any()
    private var player: MediaPlayer? = null
    private var file: File? = null
    private var generation = 0L

    /** How many times audio was handed to the platform player (for tests of INV-294). */
    @Volatile var started = 0
        private set

    /** False, nothing played, when the check refuses [audio] or the platform cannot play it. */
    fun play(audio: ByteArray, onDone: () -> Unit = {}): Boolean {
        if (VoiceCheck.check(audio) !is VoiceCheck.Result.Accepted) {
            stop()
            return false
        }
        claimExclusive(this)
        return synchronized(lock) {
            stopLocked()
            val runId = ++generation
            val f = VoiceLeftovers.createRunFile(cache, VoiceLeftovers.PLAYING_PREFIX)
            file = f
            var created: MediaPlayer? = null
            try {
                f.writeBytes(audio)
                val nextPlayer = MediaPlayer()
                created = nextPlayer
                nextPlayer.setDataSource(f.path)
                nextPlayer.setOnCompletionListener {
                    if (stopIfCurrent(runId)) onDone()
                }
                nextPlayer.prepare()
                nextPlayer.start()
                // Transfer ownership only once prepare() and start() have both succeeded (INV-FA-20).
                player = nextPlayer
                created = null
                started++
                true
            } catch (_: Exception) {
                created?.let { runCatching { it.stop() }; runCatching { it.release() } }
                stopLocked()
                releaseExclusive(this)
                false
            }
        }
    }

    val isPlaying: Boolean
        get() = synchronized(lock) { runCatching { player?.isPlaying == true }.getOrDefault(false) }

    fun stop() {
        releaseExclusive(this)
        synchronized(lock) { stopLocked() }
    }

    private fun stopIfCurrent(runId: Long): Boolean {
        val stopped = synchronized(lock) {
            if (generation != runId) return@synchronized false
            stopLocked()
            true
        }
        if (stopped) releaseExclusive(this)
        return stopped
    }

    private fun stopLocked() {
        generation++
        player?.let { runCatching { it.stop() }; runCatching { it.release() } }
        player = null
        file?.delete()
        file = null
    }

    companion object {
        private val activeLock = Any()
        private var activePlayer: VoicePlayer? = null

        private fun claimExclusive(next: VoicePlayer) {
            val previous = synchronized(activeLock) {
                val prev = activePlayer
                activePlayer = next
                prev
            }
            if (previous != null && previous !== next) {
                previous.stop()
            }
        }

        private fun releaseExclusive(owner: VoicePlayer) {
            synchronized(activeLock) {
                if (activePlayer === owner) activePlayer = null
            }
        }
    }
}
