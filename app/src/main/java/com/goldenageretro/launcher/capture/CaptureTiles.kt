/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.KeyEvent
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.KeptAtomicFile
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Outcome of the system MediaProjection consent activity result (GA-IND-009, Claude N7). */
internal enum class CaptureConsentOutcome { START, EXPIRED, CANCELLED }

internal fun captureConsentOutcome(resultCode: Int, hasData: Boolean, output: CaptureOutput?): CaptureConsentOutcome = when {
    resultCode != Activity.RESULT_OK || !hasData -> CaptureConsentOutcome.CANCELLED
    output != null -> CaptureConsentOutcome.START
    else -> CaptureConsentOutcome.EXPIRED
}

/** Remembers one pending prompt across rotation in its Activity. A new process has no pending output. */
internal class CaptureConsentMemory : ViewModel() {
    private var request: Pair<String, CaptureOutput>? = null

    fun offer(owner: String, output: CaptureOutput): Boolean {
        if (request != null) return false
        request = owner to output
        return true
    }

    fun take(owner: String): CaptureOutput? {
        val pending = request?.takeIf { it.first == owner } ?: return null
        request = null
        return pending.second
    }

    override fun onCleared() { request = null }

    companion object {
        val factory = viewModelFactory { initializer { CaptureConsentMemory() } }
    }
}

/**
 * Asks Android's consent for a recording or a stream started from a Quick Settings tile (IMP-24.03; Doug, September 25:
 * the Record and Go live tiles are the mid-game routes). Not exported: only the tiles' own immutable PendingIntents open
 * it. It shows nothing of its own and closes once Android answers.
 */
internal class CaptureConsentActivity : ComponentActivity() {
    private val outputMemory by lazy { ViewModelProvider(this, CaptureConsentMemory.factory)[CaptureConsentMemory::class.java] }
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val output = outputMemory.take(OUTPUT_OWNER)
        when (captureConsentOutcome(result.resultCode, data != null, output)) {
            CaptureConsentOutcome.START -> {
                val consentData = checkNotNull(data) { "START consent requires non-null projection data" }
                val pendingOutput = checkNotNull(output) { "START consent requires non-null capture output" }
                val resultCode = result.resultCode
                lifecycleScope.launch {
                    val (fps, audio) = withContext(Dispatchers.IO) { CaptureSettings(applicationContext).read() }
                    Capture.start(applicationContext, resultCode, consentData, fps, audio, pendingOutput)
                    finish()
                }
                return@registerForActivityResult
            }
            CaptureConsentOutcome.EXPIRED -> {
                // Process death dropped the in-memory pending request; inform the person clearly (GA-IND-009, Claude N7).
                android.widget.Toast.makeText(applicationContext, R.string.capture_request_expired, android.widget.Toast.LENGTH_LONG).show()
            }
            CaptureConsentOutcome.CANCELLED -> Unit
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val manager = getSystemService(MediaProjectionManager::class.java) ?: run { finish(); return }
        lifecycleScope.launch {
            // Games on a screen Android cannot record: said, and nothing is asked or started (INV-748).
            val games = com.goldenageretro.launcher.launch.GameScreens.arranged(applicationContext)
            if (!CaptureControl.recordable(games)) {
                android.widget.Toast.makeText(applicationContext, R.string.capture1105_other_screen, android.widget.Toast.LENGTH_LONG).show()
                finish(); return@launch
            }
            if (!intent.getBooleanExtra(EXTRA_LIVE, false)) {
                ask(manager, CaptureOutput(record = true))
                return@launch
            }
            // Go live: the chosen destinations' keys, into memory for this stream only (INV-113).
            val store = StreamDestinations(applicationContext)
            val ready = withContext(Dispatchers.IO) {
                store.read().filter { it.selected && it.usable }
                    .mapNotNull { d -> d.url?.let { url -> store.withKey(d) { key -> Triple(d.id, url, key) } } }
            }
            if (ready.isEmpty()) {
                // Nothing chosen yet: Recordings is where destinations are set up.
                startActivity(packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish(); return@launch
            }
            ask(manager, CaptureOutput(record = false, destinations = ready))
        }
    }

    private fun ask(manager: MediaProjectionManager, output: CaptureOutput) {
        if (!outputMemory.offer(OUTPUT_OWNER, output)) return
        try {
            consent.launch(manager.createScreenCaptureIntent())
        } catch (failure: Throwable) {
            outputMemory.take(OUTPUT_OWNER)
            throw failure
        }
    }

    companion object {
        const val EXTRA_LIVE = "live"
        private const val OUTPUT_OWNER = "capture-consent-activity"

        fun pending(context: Context, live: Boolean): PendingIntent = PendingIntent.getActivity(context, if (live) 1 else 0,
            Intent(context, CaptureConsentActivity::class.java).putExtra(EXTRA_LIVE, live).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** The shared behaviour of the two tiles: start through consent, or Stop while a capture runs. */
internal abstract class CaptureTile(private val live: Boolean) : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (Capture.busy) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    // Before Android 14 the Intent form is the only one; the PendingIntent form is used from 14 on.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (Capture.busy) { Capture.stop(applicationContext); onStartListening(); return }
        val open = CaptureConsentActivity.pending(this, live)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startActivityAndCollapse(open)
        else @Suppress("DEPRECATION") startActivityAndCollapse( // below Android 14 only the Intent form exists
            Intent(this, CaptureConsentActivity::class.java).putExtra(CaptureConsentActivity.EXTRA_LIVE, live)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** The Record tile (IMP-24.03). */
internal class RecordTileService : CaptureTile(live = false)

/** The Go live tile (IMP-24.03), streaming to the destinations chosen in Recordings. */
internal class GoLiveTileService : CaptureTile(live = true)

/**
 * The person's own controller shortcut for recording (IMP-24.03, CAP-14, INV-EX-11): none until they assign one, kept
 * at once. Buttons the launcher already uses are refused with a reason, never silently taken; it works only while
 * Goldenage is in front, so a game's buttons are never intercepted. Every page sharing the same backing file observes
 * one shared [StateFlow] updated only after persistence succeeds, so removing or reassigning immediately updates the
 * active shell key handler without leaving the page.
 */
internal class CaptureShortcut internal constructor(
    private val storeKey: String,
    private val readBytes: () -> ByteArray?,
    private val writeBytes: (ByteArray) -> Boolean,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "capture-shortcut"))

    private constructor(file: File) : this(
        storeKey = try { file.canonicalPath } catch (_: IOException) { file.absolutePath },
        readBytes = atomicReader(file),
        writeBytes = atomicWriter(file),
    )

    private val slot: Slot get() = slotFor(storeKey)

    /** Live binding observed by both `FoundationShell` and `RecordingsPage` (INV-EX-11). */
    val flow: StateFlow<Int?> get() = slot.state.asStateFlow()

    fun read(): Int? = parseKeyCode(readBytes())

    /**
     * Synchronizes [flow] from storage without letting an older disk read overwrite a newer committed [save]
     * (INV-EX-11).
     */
    fun sync(): Int? {
        val currentSlot = slot
        val revBefore = synchronized(currentSlot) { currentSlot.writeRevision }
        val disk = read()
        return synchronized(currentSlot) {
            if (currentSlot.writeRevision == revBefore) {
                currentSlot.state.value = disk
            }
            currentSlot.state.value
        }
    }

    fun save(keyCode: Int?): Boolean {
        if (keyCode != null && keyCode !in ASSIGNABLE) return false
        val currentSlot = slot
        return synchronized(currentSlot) {
            val saved = writeBytes((keyCode?.toString() ?: "").toByteArray(Charsets.UTF_8))
            if (saved) {
                currentSlot.writeRevision++
                currentSlot.state.value = keyCode
            }
            saved
        }
    }

    private class Slot {
        val state = MutableStateFlow<Int?>(null)
        var writeRevision = 0L
    }

    companion object {
        private val slotsLock = Any()
        private val slots = HashMap<String, Slot>()

        private fun slotFor(key: String): Slot = synchronized(slotsLock) {
            slots.getOrPut(key) { Slot() }
        }

        private fun atomicReader(file: File): () -> ByteArray? {
            val atomic = KeptAtomicFile(file)
            return { try { atomic.readFully() } catch (_: IOException) { null } }
        }

        private fun atomicWriter(file: File): (ByteArray) -> Boolean {
            val atomic = KeptAtomicFile(file)
            return { bytes ->
                val stream = try { atomic.startWrite() } catch (_: IOException) { null }
                if (stream == null) false
                else try { stream.write(bytes); atomic.finishWrite(stream); true }
                catch (_: IOException) { atomic.failWrite(stream); false }
            }
        }

        private fun parseKeyCode(bytes: ByteArray?): Int? = bytes?.let {
            String(it, Charsets.UTF_8).trim().toIntOrNull()?.takeIf { code -> code in ASSIGNABLE }
        }

        /** Buttons free for this shortcut: the launcher uses A, B, X, Y, the bumpers, Start, Select, Menu and the pad. */
        val ASSIGNABLE = setOf(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_THUMBL,
            KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_Z)
    }
}
