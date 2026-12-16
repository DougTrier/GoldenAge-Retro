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
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.appearance.LookDropdown872
import com.goldenageretro.launcher.appearance.LookOption872
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.rebuilding
import com.goldenageretro.launcher.tight
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import java.io.File
import java.io.IOException
import java.util.UUID

/** The person's capture choices, kept as soon as they change: frame rate and whether game audio is included. */
internal class CaptureSettings(context: Context) {
    private val file = KeptAtomicFile(File(context.applicationContext.filesDir, "capture-settings"))

    fun read(): Pair<Int, Boolean> = try {
        String(file.readFully(), Charsets.UTF_8).split(',').let { (it[0].toIntOrNull()?.takeIf { fps -> fps in RATES } ?: DEFAULT_FPS) to (it.getOrNull(1) == "1") }
    } catch (_: IOException) { DEFAULT_FPS to false } catch (_: IndexOutOfBoundsException) { DEFAULT_FPS to false }

    fun save(fps: Int, audio: Boolean): Boolean {
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try { stream.write("$fps,${if (audio) 1 else 0}".toByteArray(Charsets.UTF_8)); file.finishWrite(stream); true }
        catch (_: IOException) { file.failWrite(stream); false }
    }

    companion object {
        val RATES = listOf(15, 24, 30, 60)
        /** 30 by default; 60 is never chosen automatically (CAP-16). */
        const val DEFAULT_FPS = 30

        /** The rates this device's H.264 encoder supports at the game display's size (CAP-16). */
        fun supported(context: Context): Set<Int> {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                ?: return setOf(DEFAULT_FPS)
            val long = maxOf(display.mode.physicalWidth, display.mode.physicalHeight)
            val scale = minOf(1f, 1920f / long)
            val w = ((display.mode.physicalWidth * scale).toInt() / 2) * 2
            val h = ((display.mode.physicalHeight * scale).toInt() / 2) * 2
            val encoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
            }
            return RATES.filter { fps ->
                encoders.any { info: MediaCodecInfo ->
                    runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                        ?.areSizeAndRateSupported(w, h, fps.toDouble()) == true }.getOrDefault(false)
                }
            }.toSet()
        }
    }
}

/** One finished clip in Movies/Goldenage. */
internal data class Clip(val uri: Uri, val name: String, val bytes: Long, val millis: Long)

/** The finished clips Goldenage made (CAP-11): only published ones; unfinished ones are never listed. */
internal object Clips {
    fun list(context: Context): List<Clip> {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val columns = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION)
        return runCatching {
            context.contentResolver.query(collection, columns, "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("Movies/Goldenage%"), "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { row ->
                buildList {
                    while (row.moveToNext() && size < MAX_LISTED) {
                        add(Clip(ContentUris.withAppendedId(collection, row.getLong(0)), row.getString(1) ?: "",
                            row.getLong(2), row.getLong(3)))
                    }
                }
            }
        }.getOrNull().orEmpty()
    }

    /** Android's player for the clip, with read access to it alone. */
    fun play(context: Context, clip: Clip): Boolean = send(context, Intent(Intent.ACTION_VIEW).setDataAndType(clip.uri, "video/mp4"))

    /** Android's standard Share for one finished clip, with read access to it alone (CAP-15). */
    fun share(context: Context, clip: Clip): Boolean = send(context, Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, clip.uri), null))

    /**
     * Android's own delete confirmation for one clip (baseline 657, INV-560): the person approves it in Android's prompt,
     * which deletes it before answering. Never a silent delete; it works for a clip an earlier install made as well.
     */
    fun deleteRequest(context: Context, clip: Clip): android.content.IntentSender? = try {
        MediaStore.createDeleteRequest(context.contentResolver, listOf(clip.uri)).intentSender
    } catch (_: IllegalArgumentException) { null } catch (_: SecurityException) { null }

    private fun send(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: android.content.ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    private const val MAX_LISTED = 200
}

/**
 * Settings, Recordings (IMP-24.01, IMP-24.03, IMP-24.04, IMP-24.05): Record asks Android's consent for this session
 * each time and records the game's display; Stop ends it, as does the notification's Stop. Frame rate (15, 24, 30, 60,
 * only those the encoder supports here) and game audio are kept at once. Finished clips are listed with Play and Share.
 */
@Composable
internal fun RecordingsPage(theme: Theme) {
    val context = LocalContext.current
    val app = context.applicationContext
    val settings = remember { CaptureSettings(app) }
    var chosen by remember { mutableStateOf(settings.read()) }
    val supported = remember { CaptureSettings.supported(app) }
    val state by Capture.now.collectAsState()
    val recovery by CaptureRecovery.notice.collectAsState()
    val recoveryScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycle = lifecycleOwner.lifecycle
    var recoveryAttempt by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) recoveryAttempt?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            recoveryAttempt?.cancel()
        }
    }
    var clips by remember { mutableStateOf<List<Clip>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<Int?>(null) }
    // Save only a callback identity. A live Activity can keep the output across rotation without saving its keys.
    val consentOwner = rememberSaveable { UUID.randomUUID().toString() }
    var consentInFlight by rememberSaveable { mutableStateOf(false) }
    val storeOwner = lifecycleOwner as? ViewModelStoreOwner
    val outputMemory = remember(storeOwner) {
        if (storeOwner == null) CaptureConsentMemory()
        else ViewModelProvider(storeOwner, CaptureConsentMemory.factory)[CaptureConsentMemory::class.java]
    }
    val isRebuilding = rebuilding()
    DisposableEffect(outputMemory, consentOwner) {
        onDispose {
            if (!isRebuilding()) outputMemory.take(consentOwner)
        }
    }
    LaunchedEffect(refresh, state) { clips = withContext(Dispatchers.IO) { Clips.list(app) } }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val output = outputMemory.take(consentOwner)
        consentInFlight = false
        if (result.resultCode == Activity.RESULT_OK && data != null && output != null) {
            Capture.start(app, result.resultCode, data, chosen.first, chosen.second, output)
        } else status = if (result.resultCode == Activity.RESULT_OK) R.string.capture_request_expired
            else R.string.capture_declined
    }
    // Android answers after the clip is deleted (or the person kept it): the list is read again either way.
    val deleting = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) status = R.string.capture_deleted
        refresh++
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val next = chosen.first to granted
        if (settings.save(next.first, next.second)) chosen = next
        if (!granted) status = R.string.capture_audio_denied
    }
    // Every Record and Go live here asks Android only after checking the games screen can be recorded (INV-748).
    val askScope = rememberCoroutineScope()
    fun askConsent(output: CaptureOutput) {
        askScope.launch {
            if (!CaptureControl.recordable(com.goldenageretro.launcher.launch.GameScreens.arranged(app))) {
                status = R.string.capture1105_other_screen
                return@launch
            }
            if (consentInFlight || Capture.busy) return@launch
            val manager = app.getSystemService(MediaProjectionManager::class.java)
            if (manager == null) {
                status = R.string.capture_unavailable
                return@launch
            }
            if (!outputMemory.offer(consentOwner, output)) return@launch
            consentInFlight = true
            try {
                consent.launch(manager.createScreenCaptureIntent())
            } catch (failure: Throwable) {
                outputMemory.take(consentOwner)
                consentInFlight = false
                throw failure
            }
        }
    }
    var area by remember { mutableStateOf(RecordingArea874.Recording) }
    val shortcut = rememberShortcut874(theme, area == RecordingArea874.Shortcut)
    val control = rememberCaptureControl874(theme)
    val streaming = rememberStreamingContent874(theme, onGoLive = ::askConsent)
    var selectedClip by remember { mutableStateOf<String?>(null) }
    val clip = clips.firstOrNull { it.uri.toString() == selectedClip } ?: clips.firstOrNull()
    RecordingShell874(theme, area, { area = it }, information = {
        Copy(stateLine(state), theme, color = if (state is CaptureState.Recording) ColorRole.ACCENT else ColorRole.TEXT)
        listOfNotNull(status, streaming.notice, control.notice).distinct().forEach {
            Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
        if (recovery != null && area != RecordingArea874.Recovery) {
            Action(stringResource(R.string.recordings874_recovery), theme, compact = true) { area = RecordingArea874.Recovery }
        }
        when (area) {
            RecordingArea874.Recording -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                if (Capture.busy) Action(stringResource(R.string.capture_stop), theme, primary = true) { Capture.stop(app) }
                else Action(stringResource(R.string.capture_record), theme, primary = true) {
                    status = null
                    askConsent(CaptureOutput(record = true))
                }
            }
                Copy(stringResource(R.string.capture_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
                Copy(stringResource(R.string.capture_rate_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                Copy(stringResource(R.string.capture_audio_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            RecordingArea874.Setup, RecordingArea874.Destinations -> streaming.information(area == RecordingArea874.Destinations)
            RecordingArea874.Control -> {
                Copy(stringResource(R.string.capture_control_title), theme, MetricRole.HEAD)
                Copy(stringResource(R.string.capture_control_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            RecordingArea874.Clips -> {
                Copy(stringResource(R.string.capture_clips), theme, MetricRole.HEAD)
                clip?.let { Copy(stringResource(R.string.capture_clip_line, it.name, DateUtils.formatElapsedTime(it.millis / 1000),
                    Formatter.formatShortFileSize(app, it.bytes)), theme, MetricRole.CAPTION) }
            }
            RecordingArea874.Shortcut -> Copy(stringResource(R.string.recordings874_shortcut), theme, MetricRole.HEAD)
            RecordingArea874.Recovery -> Copy(stringResource(R.string.recordings874_recovery), theme, MetricRole.HEAD)
        }
    }) {
        when (area) {
            RecordingArea874.Recording -> {
                val rateLabel = "${stringResource(R.string.capture_frame_rate)}: " +
                    stringResource(R.string.capture_fps, chosen.first)
                LookDropdown872(theme, rateLabel,
                    CaptureSettings.RATES.map { LookOption872(it.toString(), stringResource(R.string.capture_fps, it)) },
                    chosen.first.toString(), listOf(chosen, supported)) {
                    val fps = it.toInt()
                    if (fps !in supported) status = R.string.capture_rate_unsupported
                    else if (settings.save(fps, chosen.second)) chosen = fps to chosen.second
                }
            val audioState = stringResource(if (chosen.second) R.string.panels_on else R.string.panels_off)
            Action("${stringResource(R.string.capture_audio)}: $audioState", theme) {
                if (chosen.second) { if (settings.save(chosen.first, false)) chosen = chosen.first to false }
                else if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    if (settings.save(chosen.first, true)) chosen = chosen.first to true
                } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            }
            RecordingArea874.Shortcut -> shortcut()
            RecordingArea874.Control -> control.content()
            RecordingArea874.Setup -> streaming.setup()
            RecordingArea874.Destinations -> streaming.destinations()
            RecordingArea874.Recovery -> RecordingsRecoverySection(
                theme = theme, app = app, recovery = recovery, recoveryScope = recoveryScope,
                onCancelAttempt = { recoveryAttempt?.cancel() },
                onSetAttempt = { recoveryAttempt = it },
            )
            RecordingArea874.Clips -> RecordingsClipsSection(
                theme = theme, context = context, clips = clips, clip = clip,
                onSelectClip = { selectedClip = it }, onStatus = { status = it },
                onLaunchDelete = { deleting.launch(it) }, onRefresh = { refresh++ },
            )
        }
    }
}

@Composable
private fun RecordingsRecoverySection(
    theme: Theme,
    app: Context,
    recovery: CaptureRecoveryNotice?,
    recoveryScope: CoroutineScope,
    onCancelAttempt: () -> Unit,
    onSetAttempt: (Job) -> Unit,
) {
    if (recovery == null) {
        Copy(stringResource(R.string.recordings874_no_recovery), theme, MetricRole.CAPTION, ColorRole.MUTED)
        return
    }
    val message = when {
        recovery.empty -> stringResource(R.string.capture_nothing)
        !recovery.recovered -> stringResource(R.string.capture_recovery_failed)
        recovery.millis > 0 -> stringResource(
            R.string.capture_recovered_extent, DateUtils.formatElapsedTime(recovery.millis / 1000),
        )
        else -> stringResource(R.string.capture_recovered)
    }
    Copy(message, theme, color = ColorRole.ACCENT)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
        if (!recovery.recovered && !recovery.empty) {
            Action(stringResource(R.string.capture_recovery_retry), theme, compact = true) {
                if (Capture.busy) return@Action
                onCancelAttempt()
                onSetAttempt(
                    recoveryScope.launch {
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            runCatching { CaptureRecovery.recover(app) { job.ensureActive() } }
                                .onFailure { if (it is CancellationException) throw it }
                        }
                    },
                )
            }
        }
        Action(stringResource(R.string.capture_recovery_dismiss), theme, compact = true) {
            recoveryScope.launch(Dispatchers.IO) { runCatching { CaptureRecovery.dismiss(app) } }
        }
    }
}

@Composable
private fun RecordingsClipsSection(
    theme: Theme,
    context: Context,
    clips: List<Clip>,
    clip: Clip?,
    onSelectClip: (String) -> Unit,
    onStatus: (Int) -> Unit,
    onLaunchDelete: (IntentSenderRequest) -> Unit,
    onRefresh: () -> Unit,
) {
    if (clip == null) {
        Copy(stringResource(R.string.capture_no_clips), theme, MetricRole.CAPTION, ColorRole.MUTED)
    } else {
        LookDropdown872(
            theme, clip.name, clips.map { LookOption872(it.uri.toString(), it.name) },
            clip.uri.toString(), clips, onPick = onSelectClip,
        )
        key(clip.uri, clip) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Action(stringResource(R.string.capture_play), theme, compact = true) {
                    if (!Clips.play(context, clip)) onStatus(R.string.capture_no_player)
                }
                Action(stringResource(R.string.capture_share), theme, compact = true) {
                    if (!Clips.share(context, clip)) onStatus(R.string.capture_no_share)
                }
                // Delete is last, so it is never the first choice pressed (INV-558, INV-560).
                Action(stringResource(R.string.capture_delete), theme, compact = true) {
                    val ask = Clips.deleteRequest(context, clip)
                    if (ask == null) onStatus(R.string.capture_delete_failed)
                    else onLaunchDelete(IntentSenderRequest.Builder(ask).build())
                }
            }
        }
    }
    Action(stringResource(R.string.capture_refresh), theme, compact = true, action = onRefresh)
}

/** The recording shortcut: none by default; Assign takes the next button pressed, refusing the launcher's own (INV-EX-11). */
@Composable
private fun rememberShortcut874(theme: Theme, active: Boolean): @Composable () -> Unit {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { CaptureShortcut(app) }
    val current by store.flow.collectAsState()
    LaunchedEffect(store) { withContext(Dispatchers.IO) { store.sync() } }
    var listening by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    LaunchedEffect(active) { if (!active) { listening = false; refused = false; saveFailed = false } }
    return {
    val name = current?.let { android.view.KeyEvent.keyCodeToString(it).removePrefix("KEYCODE_BUTTON_").removePrefix("KEYCODE_") }
    Copy(stringResource(R.string.capture_shortcut_line, name ?: stringResource(R.string.capture_shortcut_none)), theme, MetricRole.CAPTION)
    FlowRow(Modifier.onPreviewKeyEvent { event ->
        if (!active || !listening || event.nativeKeyEvent.action != android.view.KeyEvent.ACTION_UP) return@onPreviewKeyEvent false
        val code = event.nativeKeyEvent.keyCode
        if (code in CaptureShortcut.ASSIGNABLE) {
            saveFailed = !store.save(code)
            listening = false; refused = false
        } else {
            refused = true; saveFailed = false
        }
        true
    }, horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
        Action(stringResource(if (listening) R.string.capture_shortcut_press else R.string.capture_shortcut_assign), theme,
            compact = true) { listening = !listening; refused = false; saveFailed = false }
        if (current != null) Action(stringResource(R.string.capture_shortcut_remove), theme, compact = true) {
            refused = false
            saveFailed = !store.save(null)
        }
    }
    if (refused) Copy(stringResource(R.string.capture_shortcut_refused), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    if (saveFailed) Copy(stringResource(R.string.capture_shortcut_save_failed), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

@Composable
private fun stateLine(state: CaptureState): String = when (state) {
    CaptureState.Idle -> stringResource(R.string.capture_idle)
    is CaptureState.Starting -> stringResource(R.string.capture_starting)
    is CaptureState.Recording -> stringResource(if (state.audio) R.string.capture_recording_audio else R.string.capture_recording)
    CaptureState.Finishing -> stringResource(R.string.capture_finishing)
    CaptureState.Recovering -> stringResource(R.string.capture_recovering)
    is CaptureState.Ended -> stringResource(when (state.end) {
        CaptureEnd.Saved -> R.string.capture_saved
        CaptureEnd.StoppedNoSpace -> R.string.capture_no_space
        CaptureEnd.Revoked -> R.string.capture_revoked
        CaptureEnd.EncoderFailed -> R.string.capture_encoder_failed
        CaptureEnd.StorageFailed -> R.string.capture_storage_failed
        CaptureEnd.NothingRecorded -> R.string.capture_nothing
        CaptureEnd.Streamed -> R.string.capture_streamed
        CaptureEnd.Recovered -> R.string.capture_recovered
    })
}
