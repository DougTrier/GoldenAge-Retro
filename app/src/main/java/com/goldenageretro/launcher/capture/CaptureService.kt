/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.storage.StorageCare
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Why a recording ended, said plainly (CAP-03): never "saved" unless the clip was finished and published. */
internal enum class CaptureEnd {
    Saved, StoppedNoSpace, Revoked, EncoderFailed, StorageFailed, NothingRecorded, Streamed, Recovered
}

/** A finalized clip is reported only after its publication acknowledgment (CAP-03/05). */
internal fun publishCaptureClip(
    resolver: android.content.ContentResolver,
    target: Uri,
    reason: CaptureEnd,
): CaptureState.Ended {
    val published = runCatching {
        resolver.update(target, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    }.getOrNull() == 1
    return if (published) CaptureState.Ended(reason, target) else CaptureState.Ended(CaptureEnd.StorageFailed, null)
}

/** The one capture's state, process-wide; one live owner at a time (CAP-01). */
/** What a press on the header's record dot does (baselines 656 and 658, INV-559). */
internal enum class DotPress { CHOOSE, STOP }

/** Stop while a recording or stream is starting or running; otherwise offer Record and Go live. */
internal fun dotPress(busy: Boolean): DotPress = if (busy) DotPress.STOP else DotPress.CHOOSE

/** What the dot's Go live does: start through Android's consent when a service is chosen, else open Recordings to set one up. */
internal enum class LiveChoice { START, SET_UP }

internal fun liveChoice(serviceReady: Boolean): LiveChoice = if (serviceReady) LiveChoice.START else LiveChoice.SET_UP

internal typealias CaptureDestination = Triple<java.util.UUID, RtmpUrl, String>

/** Output requested by one consent prompt. Its keys never enter an Intent or saved state. */
internal class CaptureOutput(val record: Boolean, val destinations: List<CaptureDestination> = emptyList())

internal sealed interface CaptureState {
    data object Idle : CaptureState
    class Starting(output: CaptureOutput = CaptureOutput(record = true)) : CaptureState {
        val token: String = java.util.UUID.randomUUID().toString()
        private val output = AtomicReference<CaptureOutput?>(output)
        fun takeOutput(): CaptureOutput? = output.getAndSet(null)
    }
    data class Recording(val startedAt: Long, val audio: Boolean) : CaptureState
    data object Finishing : CaptureState
    data object Recovering : CaptureState
    data class Ended(val end: CaptureEnd, val clip: Uri?) : CaptureState
}

/** The capture's state and its one owner. */
internal object Capture {
    private val state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val now: StateFlow<CaptureState> get() = state.asStateFlow()
    internal fun set(value: CaptureState) { state.value = value }

    /** Resolve only the admission carried by this internal service delivery, never a later Starting. */
    internal fun starting(token: String?): CaptureState.Starting? =
        (state.value as? CaptureState.Starting)?.takeIf { it.token == token }

    /** Finishing or a newer start wins over an old setup completion, including an ABA transition. */
    internal fun recording(expected: CaptureState.Starting, startedAt: Long, audio: Boolean): Boolean =
        state.compareAndSet(expected, CaptureState.Recording(startedAt, audio))
    private val streamStates = MutableStateFlow<Map<java.util.UUID, StreamStatus>>(emptyMap())
    /** Each stream destination's state while live, said as it is (CAP-09). */
    val streams: StateFlow<Map<java.util.UUID, StreamStatus>> get() = streamStates.asStateFlow()
    internal fun streamStatus(id: java.util.UUID, status: StreamStatus) = synchronized(this) {
        streamStates.value = streamStates.value + (id to status)
    }
    internal fun resetStreams() = synchronized(this) { streamStates.value = emptyMap() }
    val busy: Boolean get() = isOccupied(state.value)

    private fun isOccupied(current: CaptureState): Boolean = current is CaptureState.Starting ||
        current is CaptureState.Recording || current is CaptureState.Finishing || current is CaptureState.Recovering

    internal fun tryRecovery(): Boolean {
        while (true) {
            val current = state.value
            if (isOccupied(current)) return false
            if (state.compareAndSet(current, CaptureState.Recovering)) return true
        }
    }

    internal fun finishRecovery() {
        state.compareAndSet(CaptureState.Recovering, CaptureState.Idle)
    }

    /** Starts recording with the consent [result] Android just gave; nothing starts without it (CAP-01). */
    fun start(
        context: Context, resultCode: Int, result: Intent, fps: Int, audio: Boolean,
        output: CaptureOutput = CaptureOutput(record = true),
    ) {
        val previous: CaptureState
        val attempt = CaptureState.Starting(output)
        while (true) {
            val current = state.value
            if (isOccupied(current)) return
            if (state.compareAndSet(current, attempt)) {
                previous = current
                break
            }
        }
        try {
            val intent = Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_START)
                .putExtra(CaptureService.EXTRA_CODE, resultCode).putExtra(CaptureService.EXTRA_DATA, result)
                .putExtra(CaptureService.EXTRA_FPS, fps).putExtra(CaptureService.EXTRA_AUDIO, audio)
                .putExtra(CaptureService.EXTRA_ATTEMPT, attempt.token)
            context.startForegroundService(intent)
        } catch (failure: Throwable) {
            attempt.takeOutput()
            // Each Starting has identity: an obsolete refusal cannot undo a newer request after an ABA transition.
            state.compareAndSet(attempt, previous)
            throw failure
        }
    }

    fun stop(context: Context) {
        if (state.value !is CaptureState.Starting && state.value !is CaptureState.Recording) return
        context.startService(Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
    }
}

/**
 * Local recording through the one engine (IMP-24.01, IMP-24.05; CAPTURE-AND-STREAMING-PROPOSAL.md CAP-01, 03, 05, 16
 * to 18). A foreground service of the media-projection type, started only with the consent Android gives for this
 * session; it captures the game's display (Android's default display: the second screen is never included, CAP-18),
 * encodes H.264 in hardware at the chosen frame rate and, when allowed, the game's audio as AAC, and writes an MP4
 * into a private durable journal, remuxed to a pending Movies/Goldenage entry and published only when finished
 * (CAP-05). Every end is truthful, and every
 * resource is released at once; nothing relaunches a game.
 */
internal class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var video: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var recorder: AudioRecord? = null
    private var journal: CaptureJournal? = null
    private var session: File? = null
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var clip: Uri? = null
    private var worker: HandlerThread? = null
    private var audioThread: Thread? = null
    private val muxLock = Any()
    private var videoTrack = -1
    private var audioTrack = -1
    private var expectAudio = false
    /**
     * A silent sound track for the streams while game sound is off or refused (INV-764): YouTube showed "No data" for a
     * stream with no sound track at all (the Thor, 2026-11-03). It goes only to the streams, never into a recording.
     */
    @Volatile private var silent = false
    private var started = false
    private var samples = 0L
    private val stopping = AtomicBoolean(false)
    private var record = true
    private var destroyed = false
    private var finalResult: CaptureState.Ended? = null
    /** Main-thread binding: a rejected delivery never owns or tears down another admission. */
    private var admission: CaptureState.Starting? = null
    /** The live destinations, fed from the one encode (CAP-15); one failing never stops the others (CAP-10). */
    private var publishers: List<RtmpPublisher> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> finish(CaptureEnd.Saved)
            ACTION_START -> begin(intent, startId)
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent, startId: Int) {
        val starting = Capture.starting(intent.getStringExtra(EXTRA_ATTEMPT))
        if (starting == null) {
            // A newer accepted session on this instance is untouched. Android also protects newer queued start IDs.
            if (admission == null) stopSelfResult(startId)
            return
        }
        if (admission != null) return
        admission = starting
        val output = starting.takeOutput()
        // The notification and its Stop come first: Android requires the foreground service before the projection.
        startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (output == null) { finish(CaptureEnd.Revoked); return }
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION") // getParcelableExtra(String, Class) is API 33; the minimum is 30.
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        val manager = getSystemService(MediaProjectionManager::class.java)
        val granted = data?.let { runCatching { manager?.getMediaProjection(code, it) }.getOrNull() }
        if (granted == null) { finish(CaptureEnd.Revoked); return }
        if (!StorageCare.roomFor(this, MIN_FREE)) { granted.stop(); finish(CaptureEnd.StoppedNoSpace); return }
        projection = granted
        record = output.record
        Capture.resetStreams()
        publishers = output.destinations.map { (id, url, key) ->
            Capture.streamStatus(id, StreamStatus.Connecting)
            RtmpPublisher(url, key) { status -> Capture.streamStatus(id, status) }.also { it.start() }
        }
        if (!record && publishers.isEmpty()) { finish(CaptureEnd.NothingRecorded); return }
        // The game keeps priority over capture (CAP-17): capture's own threads run at background priority.
        val thread = HandlerThread("goldenage-capture", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        // Android 14 requires the callback before the display; a revoked projection ends the recording truthfully.
        granted.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { finish(CaptureEnd.Revoked) }
        }, handler)
        // Setup and revocation/codec teardown share one looper, so no resource is allocated after its cleanup.
        if (!handler.post {
            if (stopping.get()) return@post
            try {
                prepare(intent.getIntExtra(EXTRA_FPS, 30), intent.getBooleanExtra(EXTRA_AUDIO, false),
                    handler, starting)
            } catch (_: Exception) {
                finish(if (clip == null) CaptureEnd.StorageFailed else CaptureEnd.EncoderFailed)
            }
        }) finish(CaptureEnd.EncoderFailed)
    }

    private fun prepare(fps: Int, wantAudio: Boolean, handler: Handler, starting: CaptureState.Starting) {
        // The game's display: Android's default display, at its current orientation.
        val screen = checkNotNull(getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY))
        val turned = screen.rotation == android.view.Surface.ROTATION_90 || screen.rotation == android.view.Surface.ROTATION_270
        val naturalW = screen.mode.physicalWidth; val naturalH = screen.mode.physicalHeight
        val shownW = if (turned) naturalH else naturalW
        val shownH = if (turned) naturalW else naturalH
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(shownW, shownH))
        val width = ((shownW * scale).toInt() / 2) * 2
        val height = ((shownH * scale).toInt() / 2) * 2
        if (record) {
            val directory = CaptureRecoveryFiles.createSession(this)
            session = directory
            clip = CaptureMediaOwner.create(this, directory).uri
        }
        expectAudio = wantAudio && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            // One encode feeds every output; while streaming it stays within what an ordinary upload carries.
            val most = if (publishers.isEmpty()) 12_000_000L else 6_000_000L
            setInteger(MediaFormat.KEY_BIT_RATE, (width.toLong() * height * fps / 10).coerceIn(2_000_000, most).toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            // The screen feeds the encoder at its own refresh; frames above the chosen rate are dropped before encoding
            // (INV-752, CAP-16): KEY_FRAME_RATE alone made a 30 fps choice a 46.5 fps clip on the Thor.
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            if (record) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // Android draws a new frame only when the screen changes; a live stream needs a steady picture, so the last
            // frame is repeated at the chosen rate (INV-765: a still screen streamed at 204 Kbps and YouTube stalled).
            if (publishers.isNotEmpty()) setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        // A steady bitrate for streams where the encoder offers it, as the services ask (INV-765).
        val modes = runCatching { encoder.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).encoderCapabilities }.getOrNull()
        if (publishers.isNotEmpty() && modes?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true) {
            format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        video = encoder
        encoder.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                write(codec, index, info, video = true)
            }
            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { finish(CaptureEnd.EncoderFailed) }
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                runCatching { addTrack(format, video = true) }.onFailure { finish(CaptureEnd.StorageFailed) }
            }
        }, handler)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()
        display = checkNotNull(projection).createVirtualDisplay("goldenage-capture", width, height,
            resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler)
        if (expectAudio) startAudio()
        if (!expectAudio && publishers.isNotEmpty()) startSilence()
        // A key frame at least every two seconds while live, whatever the screen does: YouTube asks for four or less and
        // measured nine on a still screen (INV-765, the Thor, 2026-11-03).
        if (publishers.isNotEmpty()) handler.postDelayed(object : Runnable {
            override fun run() {
                if (stopping.get()) return
                runCatching { video?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
                handler.postDelayed(this, KEY_FRAME_MS)
            }
        }, KEY_FRAME_MS)
        synchronized(muxLock) { startJournalIfReady() }
        Capture.recording(starting, System.currentTimeMillis(), expectAudio)
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (stopping.get()) return
                // Storage running low ends the recording and keeps what was made (CAP-05).
                val staged = session?.let { File(it, "journal/samples").length() } ?: 0L
                if (!StorageCare.roomFor(this@CaptureService, Math.addExact(staged, LOW_FREE))) {
                    finish(CaptureEnd.StoppedNoSpace)
                    return
                }
                handler.postDelayed(this, SPACE_CHECK_MS)
            }
        }, SPACE_CHECK_MS)
    }

    /**
     * Sound that Android lets other apps capture, by usage (game, media, unknown), from every app that allows it, not
     * the game alone: narrowing it to the game's own app is IMP-24.05's (baseline 1096). The microphone is never used (CAP-06).
     */
    private fun startAudio() {
        val config = AudioPlaybackCaptureConfiguration.Builder(checkNotNull(projection))
            .addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val pcm = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(AUDIO_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val size = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2
        val record = try {
            AudioRecord.Builder().setAudioFormat(pcm).setBufferSizeInBytes(size).setAudioPlaybackCaptureConfig(config).build()
        } catch (_: SecurityException) { expectAudio = false; return } catch (_: UnsupportedOperationException) { expectAudio = false; return }
        recorder = record
        val aac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        aac.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        aac.start()
        audioCodec = aac
        record.startRecording()
        audioThread = Thread({ pumpAudio(record, aac) }, "goldenage-capture-audio").also { it.start() }
    }

    /** The silent track (INV-764): AAC of silence at real-time pace, on the screen's clock. */
    private fun startSilence() {
        val aac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        aac.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        aac.start()
        silent = true
        audioCodec = aac
        audioThread = Thread({ pumpSilence(aac) }, "goldenage-capture-silence").also { it.start() }
    }

    private fun pumpSilence(aac: MediaCodec) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        val info = MediaCodec.BufferInfo()
        val zeros = ByteArray(SILENCE_FRAME * 4)
        val startUs = System.nanoTime() / 1000
        var frames = 0L
        try {
            while (!stopping.get()) {
                // One AAC frame of 16-bit stereo silence for each frame's worth of time, never ahead of the clock.
                val dueUs = startUs + frames * SILENCE_FRAME * 1_000_000L / AUDIO_RATE
                val waitMs = (dueUs - System.nanoTime() / 1000) / 1000
                if (waitMs > 0) Thread.sleep(waitMs)
                val input = aac.dequeueInputBuffer(TIMEOUT_US)
                if (input >= 0) {
                    val buffer = checkNotNull(aac.getInputBuffer(input))
                    val n = minOf(zeros.size, buffer.remaining())
                    buffer.put(zeros, 0, n)
                    aac.queueInputBuffer(input, 0, n, dueUs, 0)
                    frames++
                }
                drainAudio(aac, info)
            }
        } catch (_: IllegalStateException) {
            // The codec was released by a stop that won the race; the stream ends through finish.
        } catch (_: InterruptedException) {
            // Stopping.
        }
    }

    private fun pumpAudio(record: AudioRecord, aac: MediaCodec) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        val info = MediaCodec.BufferInfo()
        try {
            while (!stopping.get()) {
                val input = aac.dequeueInputBuffer(TIMEOUT_US)
                if (input >= 0) {
                    val buffer = checkNotNull(aac.getInputBuffer(input))
                    val read = record.read(buffer, buffer.remaining())
                    // The same clock as the screen's frames, so sound and picture stay together.
                    aac.queueInputBuffer(input, 0, read.coerceAtLeast(0), System.nanoTime() / 1000, 0)
                }
                drainAudio(aac, info)
            }
            val input = aac.dequeueInputBuffer(TIMEOUT_US)
            if (input >= 0) aac.queueInputBuffer(input, 0, 0, System.nanoTime() / 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drainAudio(aac, info)
        } catch (_: IllegalStateException) {
            // The codec was released by a stop that won the race; the recording ends through finish.
        }
    }

    private fun drainAudio(aac: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val out = aac.dequeueOutputBuffer(info, 0)
            when {
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val added = runCatching { addTrack(aac.outputFormat, video = false) }
                    if (added.isFailure) { finish(CaptureEnd.StorageFailed); return }
                }
                out >= 0 -> write(aac, out, info, video = false)
                else -> return
            }
        }
    }

    private fun addTrack(format: MediaFormat, video: Boolean): Unit = synchronized(muxLock) {
        // Each destination gets the codec configuration first (SPS and PPS, or the AAC configuration).
        fun bytes(name: String): ByteArray? = format.getByteBuffer(name)?.let { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } }
        if (video) { val sps = bytes("csd-0"); val pps = bytes("csd-1"); if (sps != null && pps != null) publishers.forEach { it.videoConfig(sps, pps) } }
        else bytes("csd-0")?.let { asc -> publishers.forEach { it.audioConfig(asc) } }
        // The silent track is the streams' alone: a recording never gains a sound track it was not given (INV-764).
        if (!video && silent) return
        if (!record) { if (video && !started) { started = true; this.video?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }; return }
        if (video) { videoFormat = format; videoTrack = 0 } else { audioFormat = format; audioTrack = 1 }
        startJournalIfReady()
    }

    private fun startJournalIfReady() {
        if (!record || started) return
        val picture = videoFormat ?: return
        if (!expectAudio || audioFormat != null) {
            val formats = listOfNotNull(picture, audioFormat.takeIf { expectAudio })
            journal = CaptureJournal(File(checkNotNull(session), "journal"), checkNotNull(clip).toString(), formats)
            started = true
            // A key frame now, so the clip opens on a whole picture.
            this.video?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    private fun write(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo, video: Boolean) {
        try {
            val data = codec.getOutputBuffer(index)
            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (publishers.isNotEmpty() && data != null && info.size > 0 && !config) {
                val sample = ByteArray(info.size)
                data.duplicate().apply { position(info.offset); limit(info.offset + info.size) }.get(sample)
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                publishers.forEach { if (video) it.video(sample, info.presentationTimeUs, key) else it.audio(sample, info.presentationTimeUs) }
                if (video && !record) samples++
            }
            if (!(silent && !video) && !recordPacket(data, info, video, config)) finish(CaptureEnd.StoppedNoSpace)
        } catch (_: IllegalStateException) {
            if (!stopping.get()) finish(CaptureEnd.EncoderFailed)
        } catch (_: IOException) {
            finish(CaptureEnd.StorageFailed)
        } catch (_: android.system.ErrnoException) {
            finish(CaptureEnd.StorageFailed)
        } catch (_: IllegalArgumentException) {
            finish(CaptureEnd.EncoderFailed)
        } finally {
            runCatching { codec.releaseOutputBuffer(index, false) }
        }
    }

    /** Reserve the finished copy before accepting more encoded material; false is preflight refusal, not ENOSPC. */
    private fun recordPacket(
        data: java.nio.ByteBuffer?,
        info: MediaCodec.BufferInfo,
        video: Boolean,
        config: Boolean,
    ): Boolean = synchronized(muxLock) { recordPacketLocked(data, info, video, config) }

    private fun recordPacketLocked(
        data: java.nio.ByteBuffer?,
        info: MediaCodec.BufferInfo,
        video: Boolean,
        config: Boolean,
    ): Boolean {
            val track = if (video) videoTrack else audioTrack
            val inactive = stopping.get() || !record || !started
            val noPacket = data == null || info.size <= 0 || config
            if (inactive || noPacket || track < 0) {
                return true
            }
            val staged = File(checkNotNull(session), "journal/samples").length()
            val needed = Math.addExact(staged, info.size.toLong() * 2 + LOW_FREE)
            return if (StorageCare.roomFor(this, needed)) {
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (!video || samples > 0 || key) {
                    checkNotNull(journal).append(track, checkNotNull(data), info)
                    if (video) samples++
                }
                true
            } else false
        }

    /** Ends the recording once, releases everything, and publishes the clip only when it is whole (CAP-03, CAP-05). */
    private fun finish(reason: CaptureEnd) {
        if (!stopping.compareAndSet(false, true)) return
        Capture.set(CaptureState.Finishing)
        // The encoder's callbacks run on the capture thread, so its teardown runs there too, after any callback already
        // writing a frame: no buffer of a released codec is ever touched (audit A-19, INV-604).
        val capture = worker?.looper
        if (capture != null && capture.thread !== Thread.currentThread() && capture.thread.isAlive &&
            Handler(capture).post { teardown(reason) }) return
        teardown(reason)
    }

    private fun teardown(reason: CaptureEnd) {
        runCatching { display?.release() }
        runCatching { video?.signalEndOfInputStream() }
        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val pendingAudio = audioThread
        val ownedRecorder = recorder
        val ownedAudioCodec = audioCodec
        if (!onMain) {
            if (pendingAudio !== Thread.currentThread()) runCatching { pendingAudio?.join(JOIN_MS) }
            runCatching { ownedRecorder?.stop() }; runCatching { ownedRecorder?.release() }
            runCatching { ownedAudioCodec?.stop() }; runCatching { ownedAudioCodec?.release() }
        }
        runCatching { video?.stop() }; runCatching { video?.release() }
        val finishedJournal = synchronized(muxLock) {
            val owned = journal
            journal = null
            owned
        }
        runCatching { projection?.stop() }
        publishers.forEach { it.stop() }
        worker?.quitSafely()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(finishing = true))
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            if (onMain) {
                if (pendingAudio !== Thread.currentThread()) runCatching { pendingAudio?.join(JOIN_MS) }
                runCatching { ownedRecorder?.stop() }; runCatching { ownedRecorder?.release() }
                runCatching { ownedAudioCodec?.stop() }; runCatching { ownedAudioCodec?.release() }
            }
            val result = runCatching {
                val committed = started && samples > 0 &&
                    runCatching { checkNotNull(finishedJournal).commit() }.isSuccess
                runCatching { finishedJournal?.close() }
                finishOutput(reason, committed)
            }.getOrElse { CaptureState.Ended(CaptureEnd.StorageFailed, null) }
            Handler(mainLooper).post {
                finalResult = result
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (destroyed) Capture.set(result) else stopSelf()
            }
        }, "goldenage-capture-finish").start()
    }

    private fun finishOutput(reason: CaptureEnd, committed: Boolean): CaptureState.Ended {
        if (!record) return CaptureState.Ended(if (reason == CaptureEnd.Saved) CaptureEnd.Streamed else reason, null)
        val target = clip
        val directory = session
        val stopped = CaptureRecovery.prepareStopped(this, directory, committed, samples)
        val prepared = stopped.prepared
        val result = when {
            stopped.empty ->
                CaptureState.Ended(if (reason == CaptureEnd.Saved) CaptureEnd.NothingRecorded else reason, null)
            target == null || prepared == null ->
                CaptureState.Ended(if (reason == CaptureEnd.Saved) CaptureEnd.StorageFailed else reason, null)
            prepared.alreadyPublished -> CaptureState.Ended(reason, target)
            else -> publishCaptureClip(contentResolver, target, reason)
        }
        CaptureRecovery.afterStopped(this, directory, stopped, result)
        return result
    }

    private fun notification(finishing: Boolean = false): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(if (finishing) R.string.capture_finishing else R.string.capture_recording))
            .setOngoing(true)
        if (!finishing) {
            builder.addAction(Notification.Action.Builder(null, getString(R.string.capture_stop), stop).build())
        }
        return builder.build()
    }

    override fun onDestroy() {
        destroyed = true
        if (admission != null && !stopping.get()) finish(CaptureEnd.Revoked)
        finalResult?.let { Capture.set(it) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.goldenageretro.launcher.capture.START"
        const val ACTION_STOP = "com.goldenageretro.launcher.capture.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_FPS = "fps"
        const val EXTRA_AUDIO = "audio"
        internal const val EXTRA_ATTEMPT = "attempt"
        private const val NOTIFICATION = 2401
        private const val CHANNEL = "capture"
        private const val MAX_SIDE = 1920
        private const val AUDIO_RATE = 44_100
        /** Samples per channel in one AAC frame of the silent track (INV-764). */
        private const val SILENCE_FRAME = 1024
        /** How often a live stream asks for a key frame (INV-765). */
        private const val KEY_FRAME_MS = 2_000L
        private const val TIMEOUT_US = 10_000L
        private const val JOIN_MS = 2_000L
        private const val SPACE_CHECK_MS = 5_000L
        private const val MIN_FREE = 512L * 1024 * 1024
        private const val LOW_FREE = 64L * 1024 * 1024
    }
}
