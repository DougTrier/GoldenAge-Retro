/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.storage.OwnedDownloads
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** One share activity owns one selection and at most one copy batch. The worker also observes Stop. */
internal class ShareReceiveSession {
    enum class Phase { OFFERED, PICKING, SAVING, STOPPING, CLOSED }

    private val phase = MutableStateFlow(Phase.OFFERED)
    val state = phase.asStateFlow()
    fun pick() = phase.compareAndSet(Phase.OFFERED, Phase.PICKING)
    fun save(fromPicker: Boolean) =
        phase.compareAndSet(if (fromPicker) Phase.PICKING else Phase.OFFERED, Phase.SAVING)

    fun stopOrDismiss(): Boolean {
        if (phase.compareAndSet(Phase.SAVING, Phase.STOPPING)) return false
        return phase.compareAndSet(Phase.OFFERED, Phase.CLOSED)
    }
}

/**
 * Files shared to Goldenage from another app (IMP-16.06: Android's system sharing, where it is available): each one is
 * copied as a new file into Download/Goldenage/Received, kept pending until whole, and the source is only read. The
 * guards: only `content:` streams from another app's provider, never one of Goldenage's own (INV-589), nothing else of
 * the Intent is read (no text, no paths), at most [MAX_FILES] files of [MAX_BYTES] each, names cleaned, and free space
 * checked again while each stream is copied, so a full device stops before it is filled whatever size the sender
 * reported (INV-590). It handles display and rotation changes itself, so its result is never detached (INV-591).
 * Files are never opened in another app or installed. Android 11–14 require a new user choice in the system picker.
 * Android 15 and newer verify the share sender's access. Saved files appear in File Transfer's folder.
 */
internal class ShareReceiveActivity : ComponentActivity() {
    private val session = ShareReceiveSession()
    private val pickerOpen get() = session.state.value == ShareReceiveSession.Phase.PICKING
    private val pickDocuments = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!pickerOpen) return@registerForActivityResult
        val selection = result.data
        if (result.resultCode != RESULT_OK || selection == null) {
            finish()
        } else {
            val picked = selection.clipData?.let(::streams) ?: listOfNotNull(selection.data)
            val granted = if (selection.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) {
                admissible(picked).filter { uri ->
                    ShareAdmission.senderCanRead {
                        checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                            PackageManager.PERMISSION_GRANTED
                    }
                }
            } else emptyList()
            save(granted, picked.size, fromPicker = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharing = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE
        if (savedInstanceState != null || !sharing) {
            if (sharing && savedInstanceState?.getBoolean(PICKER_WAS_OPEN) == true) {
                Toast.makeText(applicationContext, R.string.share_picker_interrupted, Toast.LENGTH_LONG).show()
            }
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val offered = streams(intent)
            val granted = offered.filter(::launchCallerCanRead)
            if (granted.isEmpty()) {
                save(emptyList(), offered.size)
                return
            }
            prompt(resources.getQuantityString(R.plurals.share_confirm_message, granted.size, granted.size),
                R.string.share_confirm_save) {
                save(granted, offered.size)
            }
        } else {
            // Android 11–14 cannot check the sender's access (initialCaller is API 35), and a URI Goldenage can read
            // itself passes Android's own grant check. Only a fresh user selection authorizes this read: never inspect
            // or open the sender's URIs here (P3-006; the direct path GA-FA-03 asked for is unverifiable, U-004).
            // The prompt uses the theme renderer (GA-FA-10).
            prompt(getString(R.string.share_choose_message), R.string.share_choose_files) {
                openDocumentPicker()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(PICKER_WAS_OPEN, pickerOpen)
    }

    private fun openDocumentPicker() {
        if (!session.pick()) return
        val request = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val component = systemDocumentPicker(request)
        if (component != null) {
            try {
                pickDocuments.launch(request.setComponent(component))
                return
            } catch (_: ActivityNotFoundException) { /* report below */ }
            catch (_: SecurityException) { /* report below */ }
        }
        Toast.makeText(applicationContext, R.string.share_picker_unavailable, Toast.LENGTH_LONG).show()
        finish()
    }

    @Suppress("DEPRECATION") // The ResolveInfoFlags overload is API 33. The legacy path also runs on API 30–32.
    private fun systemDocumentPicker(request: Intent): ComponentName? {
        val flags = PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY
        val candidates = packageManager.queryIntentActivities(request, flags).mapNotNull {
            it.activityInfo?.let { info -> ComponentName(info.packageName, info.name) }
        }.distinct()
        val preferred = packageManager.resolveActivity(request, flags)?.activityInfo?.let {
            ComponentName(it.packageName, it.name)
        }
        return ShareAdmission.selectSystemDocumentPicker(
            preferred = preferred,
            candidates = candidates,
            packageOf = { it.packageName },
            sortKey = { "${it.packageName}/${it.className}" },
        )
    }

    private fun stopOrDismiss() {
        if (session.stopOrDismiss()) finish()
    }

    private fun prompt(message: String, confirm: Int, onConfirm: () -> Unit) {
        val base = ThemeResolver.bundled().resolve(emptyMap()).theme
        setContent {
            val look by Appearance.shown.collectAsState()
            val theme = remember(look) { Appearance.theme(base, look) }
            val phase by session.state.collectAsState()
            BackHandler { stopOrDismiss() }
            Box(
                Modifier.fillMaxSize().background(Color(theme.color(ColorRole.BACKGROUND)).copy(alpha = 0.88f))
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                    Panel(theme) {
                        Copy(stringResource(R.string.share_label), theme, MetricRole.HEAD, ColorRole.ACCENT)
                        when (phase) {
                            ShareReceiveSession.Phase.OFFERED -> {
                                Copy(message, theme)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.metric(MetricRole.GAP).dp)) {
                                    Action(stringResource(confirm), theme, primary = true, action = onConfirm)
                                    Action(stringResource(android.R.string.cancel), theme, action = ::stopOrDismiss)
                                }
                            }
                            ShareReceiveSession.Phase.SAVING -> {
                                Copy(stringResource(R.string.share_saving), theme)
                                // Keep Stop away from the leading Save button when a second tap lands.
                                Action(stringResource(R.string.transfer_stop), theme,
                                    modifier = Modifier.align(Alignment.End), action = ::stopOrDismiss)
                            }
                            ShareReceiveSession.Phase.STOPPING -> Copy(stringResource(R.string.share_stopping), theme)
                            ShareReceiveSession.Phase.PICKING, ShareReceiveSession.Phase.CLOSED -> Unit
                        }
                    }
                }
            }
        }
    }

    private fun save(admitted: List<Uri>, offeredCount: Int, fromPicker: Boolean = false) {
        if (!session.save(fromPicker)) return
        lifecycleScope.launch {
            val kept = withContext(Dispatchers.IO) {
                sweepStalePending(applicationContext)
                fun running() = isActive && session.state.value == ShareReceiveSession.Phase.SAVING
                admitted.asSequence().takeWhile { running() }.count { copy(applicationContext, it, ::running) }
            }
            val message = when {
                kept == offeredCount && kept > 0 -> getString(R.string.share_received, kept)
                session.state.value == ShareReceiveSession.Phase.STOPPING -> getString(R.string.share_stopped, kept)
                else -> getString(R.string.share_partly, kept, offeredCount)
            }
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun launchCallerCanRead(uri: Uri): Boolean = ShareAdmission.senderCanRead {
        initialCaller.checkContentUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun streams(intent: Intent): List<Uri> {
        val found = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_SEND_MULTIPLE -> streams(intent.clipData)
            else -> emptyList()
        }
        return admissible(found)
    }

    private fun admissible(uris: List<Uri>): List<Uri> =
        uris.filter { ShareAdmission.admits(it.scheme, it.authority, ::ownAuthority) }.distinct().take(MAX_FILES)

    /** Whether [authority] is one of this app's own providers; true when Android cannot say, so it is refused. */
    @Suppress("DEPRECATION") // The flags overload of resolveContentProvider is API 33; the minimum is 30.
    private fun ownAuthority(authority: String): Boolean {
        val host = authority.substringAfterLast('@')
        if (authority.contains('@') || host.startsWith("$packageName.")) return true
        return runCatching {
            val provider = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveContentProvider(host, android.content.pm.PackageManager.ComponentInfoFlags.of(0))
            } else {
                packageManager.resolveContentProvider(host, 0)
            }
            provider?.packageName == packageName
        }.getOrDefault(true)
    }

    @Suppress("DEPRECATION") // The typed getParcelableExtra is API 33; the minimum is 30.
    private fun stream(intent: Intent): Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri ?: intent.clipData?.getItemAt(0)?.uri

    private fun streams(clip: android.content.ClipData?): List<Uri> =
        if (clip == null) emptyList() else (0 until minOf(clip.itemCount, MAX_FILES)).mapNotNull { clip.getItemAt(it).uri }

    companion object {
        private const val PICKER_WAS_OPEN = "goldenage.share.picker_open"
        const val MAX_FILES = 200
        const val MAX_BYTES = 8L * 1024 * 1024 * 1024
        private const val HEADROOM = 512L * 1024 * 1024
        /** Free space is checked again after at most this many copied bytes (INV-590). */
        private const val ROOM_CHECK = 64L * 1024 * 1024

        /** Sweeps only stale `IS_PENDING = 1` rows that [ShareReceiveActivity] itself created and abandoned (DSH-AUDIT-N4). */
        fun sweepStalePending(context: Context): Int {
            return OwnedDownloads.sweep(context, SharePendingLedger.forContext(context))
        }

        /** Copies one shared stream as a new Received file; true once it is whole and published. */
        private fun copy(context: Context, source: Uri, running: () -> Boolean): Boolean {
            val resolver = context.contentResolver
            val (name, size) = try {
                resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
                    if (!row.moveToFirst()) null else (row.getString(0) ?: "shared") to (if (row.isNull(1)) -1L else row.getLong(1))
                }
            } catch (_: RuntimeException) { null } ?: return false
            if (!running() || size > MAX_BYTES) return false
            fun free() = runCatching { android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)
            if (free() - maxOf(size, 0L) < HEADROOM) return false
            val room = ShareRoom(HEADROOM, ROOM_CHECK, ::free)
            val clean = TransferNames.clean(name.substringAfterLast('/')) ?: "shared-file"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, clean)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Received")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val ledger = SharePendingLedger.forContext(context)
            val target = OwnedDownloads.insertRecorded(context, values, ledger) ?: return false
            // Where our new file stands at the end: its ledger record is kept until it is published or gone, so a
            // cleanup refused now is still owed to the stale sweep (Codex release re-audit 18, finding 18-06).
            var end = OwnedDownloads.State.UNKNOWN
            return try {
                var copied = 0L
                resolver.openInputStream(source)?.use { input ->
                    resolver.openOutputStream(target, "w")?.use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            if (!running()) throw IOException("stopped")
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) throw IOException("no progress")
                            copied += n
                            if (copied > MAX_BYTES) throw IOException("too large")
                            output.write(buffer, 0, n)
                            if (!room.wrote(n)) throw IOException("no room")
                        }
                    } ?: throw IOException("no output")
                } ?: throw IOException("no input")
                if (size >= 0 && copied != size) throw IOException("length")
                // Not published is not received: the catch below settles our own file (the inventory sweep after
                // Codex's seventeenth re-audit).
                check(running() && OwnedDownloads.publish(resolver, target))
                end = OwnedDownloads.State.VISIBLE
                true
            } catch (_: Exception) {
                // Our own unfinished new file is removed while it is still pending; one already published whole is
                // received, never deleted. The sharing app's file was only read.
                end = OwnedDownloads.settle(resolver, target)
                end == OwnedDownloads.State.VISIBLE
            } finally {
                if (end == OwnedDownloads.State.VISIBLE || end == OwnedDownloads.State.ABSENT) {
                    ledger.finish(target.toString())
                } else {
                    ledger.release(target.toString())
                }
            }
        }
    }
}

/**
 * Private ledger of `IS_PENDING = 1` MediaStore URIs created exclusively by [ShareReceiveActivity] (DSH-AUDIT-N4).
 *
 * Isolating cleanup to this ledger guarantees [TransferStore]'s resumable transfers, active concurrent copies, and
 * finalized `IS_PENDING = 0` user files in `Download/Goldenage/Received` are never touched.
 */
internal class SharePendingLedger(
    private val file: java.io.File,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val active = HashSet<String>()

    /**
     * Records [uri] as owed a cleanup until it is published or gone; whether the record is kept. A ledger that cannot
     * be read is never written over, so no other owed record is lost (Codex release re-audit 18, the review after
     * 18-06); a pending file left unrecorded then is still removed by Android once its expiry passes.
     */
    fun begin(uri: String): Boolean = synchronized(ledgerLock) {
        val entries = readLocked()?.toMutableMap() ?: return@synchronized false
        if (uri !in entries && entries.size >= MAX_ENTRIES) return@synchronized false
        entries[uri] = nowMs()
        writeLocked(entries).also { if (it) active.add(uri) }
    }

    /** Transfer the durable cleanup obligation to the provider's returned URI before the temporary name changes. */
    fun identify(reservation: String, uri: String): Boolean = synchronized(ledgerLock) {
        val entries = readLocked()?.toMutableMap() ?: return@synchronized false
        val created = entries.remove(reservation) ?: return@synchronized false
        entries[uri] = created
        writeLocked(entries).also { saved ->
            if (saved) { active.remove(reservation); active.add(uri) }
        }
    }

    fun finish(uri: String) = synchronized(ledgerLock) {
        active.remove(uri)
        val entries = readLocked()?.toMutableMap() ?: return@synchronized
        if (entries.remove(uri) != null) writeLocked(entries)
    }

    /**
     * Ends [uri]'s own operation but keeps its record: its cleanup is still owed, and the stale sweep may take it now
     * (Codex release re-audit 18, finding 18-06).
     */
    fun release(uri: String) = synchronized(ledgerLock) { active.remove(uri) }

    fun sweepStale(
        staleAfterMs: Long = STALE_AFTER_MS,
        isPending: (String) -> Boolean?,
        deletePending: (String) -> Boolean,
    ): Int = synchronized(ledgerLock) {
        val entries = readLocked()?.toMutableMap() ?: return 0
        if (entries.isEmpty()) return 0
        val now = nowMs()
        var swept = 0
        var changed = false
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (uri, createdAt) = iterator.next()
            if (uri in active) continue
            if (now - createdAt < staleAfterMs) continue
            when (isPending(uri)) {
                true -> {
                    if (deletePending(uri)) {
                        swept++
                        iterator.remove()
                        changed = true
                    }
                }
                false -> {
                    // Already finalized (IS_PENDING = 0) or gone: never delete the file, just drop ledger record.
                    iterator.remove()
                    changed = true
                }
                // Its row cannot be read now: the record stays until it is known gone or published (18-06).
                null -> Unit
            }
        }
        if (changed) writeLocked(entries)
        swept
    }

    /**
     * Every line must identify a cleanup. Preserve an unreadable ledger for a later retry.
     */
    private fun readLocked(): Map<String, Long>? {
        if (!file.exists()) return emptyMap()
        val out = LinkedHashMap<String, Long>()
        try {
            file.forEachLine(Charsets.UTF_8) { line ->
                val tab = line.lastIndexOf('\t')
                if (tab > 0) {
                    val uri = line.substring(0, tab)
                    val stamp = line.substring(tab + 1).toLongOrNull()
                    if (uri.isEmpty() || stamp == null || out.put(uri, stamp) != null) {
                        throw IOException("Invalid pending record")
                    }
                } else throw IOException("Invalid pending record")
            }
        } catch (_: java.io.IOException) {
            return null
        }
        return out
    }

    /**
     * Replaces the ledger whole by an atomic rename, never by writing over it in place, so a stop part way leaves the
     * earlier ledger or the new one (18-06); whether the new one is kept.
     */
    private fun writeLocked(entries: Map<String, Long>): Boolean {
        val tmp = java.io.File(file.parentFile, "${file.name}.tmp")
        return try {
            if (entries.isEmpty()) return file.delete() || !file.exists()
            file.parentFile?.mkdirs()
            java.io.FileOutputStream(tmp).use { out ->
                out.write(entries.entries.joinToString("\n") { "${it.key}\t${it.value}" }.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: java.io.IOException) {
            tmp.delete()
            false
        } catch (_: SecurityException) {
            tmp.delete()
            false
        }
    }

    companion object {
        const val STALE_AFTER_MS = 10L * 60 * 1000
        private const val MAX_ENTRIES = 512
        private val ledgerLock = Any()
        private val instances = HashMap<String, SharePendingLedger>()

        fun forContext(context: Context, name: String = "share-receive-pending.tsv"): SharePendingLedger {
            val file = java.io.File(context.applicationContext.filesDir, name)
            return synchronized(ledgerLock) {
                instances.getOrPut(file.absolutePath) { SharePendingLedger(file) }
            }
        }
    }
}

/**
 * Which shared streams the receiver may copy (audit A-01, INV-589). A `content:` stream from another app's provider is
 * read through the grant that app gave; one naming a provider of this app is refused before it is opened, because
 * Goldenage itself can read its own non-exported providers and would otherwise copy its private files into shared
 * storage for whoever asked. [ownAuthority] decides ownership. On Android 15 and newer [senderCanRead] also checks the
 * sender's authority at launch before the receiver makes a provider request.
 */
internal object ShareAdmission {
    private val PREFERRED_SYSTEM_PICKER_PACKAGES = listOf(
        "com.google.android.documentsui",
        "com.android.documentsui",
    )

    fun admits(scheme: String?, authority: String?, ownAuthority: (String) -> Boolean): Boolean =
        scheme == "content" && !authority.isNullOrEmpty() && !authority.contains('@') && !ownAuthority(authority)

    /**
     * Chooses one system-only document picker even when multiple system pickers are installed and `resolveActivity`
     * returns Android's chooser/resolver outside [candidates] (GA-FA-03).
     */
    fun <T> selectSystemDocumentPicker(
        preferred: T?,
        candidates: List<T>,
        packageOf: (T) -> String,
        sortKey: (T) -> String,
    ): T? {
        if (candidates.isEmpty()) return null
        if (preferred != null && preferred in candidates) return preferred
        if (candidates.size == 1) return candidates.single()
        for (pkg in PREFERRED_SYSTEM_PICKER_PACKAGES) {
            val match = candidates.filter { packageOf(it) == pkg }.minByOrNull(sortKey)
            if (match != null) return match
        }
        return candidates.minByOrNull(sortKey)
    }

    /** Android denies a URI when the sender lacks access and throws for inaccessible or unrecorded URIs. */
    fun senderCanRead(check: () -> Boolean): Boolean = try {
        check()
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}

/**
 * Free space kept while a shared stream is copied (audit A-02, INV-590): checked again every [every] bytes, so a stream
 * whose size the sender did not report, or reported wrongly, stops before the device falls below [headroom].
 */
internal class ShareRoom(private val headroom: Long, private val every: Long, private val free: () -> Long) {
    private var since = 0L

    /** False once the copy must stop: [count] more bytes were written and free space is now below the headroom. */
    fun wrote(count: Int): Boolean {
        since += count
        if (since < every) return true
        since = 0
        return free() >= headroom
    }
}

/**
 * Goldenage's own sound asks Android for audio focus while it plays and gives it back at once (IMP-16.06): it ducks
 * other audio rather than talking over it, never holds focus while silent or paused, and stops when another app takes
 * focus, so a game or Bluetooth music is never held up by the launcher.
 */
internal class LauncherAudioFocus(context: Context, private val onLost: () -> Unit) {
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                held = false
                onLost()
            }
        }.build()
    @Volatile private var held = false

    /** True when Goldenage may play now. */
    fun take(): Boolean {
        if (held) return true
        held = manager?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return held
    }

    fun release() {
        if (!held) return
        manager?.abandonAudioFocusRequest(request)
        held = false
    }
}
