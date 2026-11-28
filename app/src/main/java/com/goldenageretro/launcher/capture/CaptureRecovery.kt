/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import com.goldenageretro.persistence.KeptAtomicFile

/** Persistent outcome, separate from the live authorization/state that must never survive process death. */
internal data class CaptureRecoveryNotice(val recovered: Boolean, val millis: Long, val empty: Boolean = false)

/** Normal Stop's prepared output or independently verified empty rollback. */
internal data class StoppedCapture(val prepared: PreparedCapture?, val empty: Boolean)

/** Foreground, cooperatively cancellable recovery; this never requests projection, starts a codec or opens a stream. */
internal object CaptureRecovery {
    private const val LEGACY_MAGIC = 0x47434e31
    private const val MAGIC = 0x47434e32
    private const val NOTICE = "notice"
    private val noticeLock = Any()
    private val state = MutableStateFlow<CaptureRecoveryNotice?>(null)
    val notice: StateFlow<CaptureRecoveryNotice?> get() = state.asStateFlow()

    fun remember(context: Context, recovered: Boolean, millis: Long = 0,
        empty: Boolean = false) = synchronized(noticeLock) {
        require(!empty || (!recovered && millis == 0L))
        val root = checkedCaptureRoot(context)
        val value = CaptureRecoveryNotice(recovered, millis.coerceAtLeast(0), empty)
        state.value = value
        CaptureRecoveryFiles.write(File(root, NOTICE)) {
            it.writeInt(MAGIC)
            it.writeInt(if (value.empty) 2 else if (value.recovered) 1 else 0)
            it.writeLong(value.millis)
        }
        state.value = value
    }

    private fun load(context: Context) {
        state.value = noticeFromDisk(context)
    }

    fun noticeFromDisk(context: Context): CaptureRecoveryNotice? = synchronized(noticeLock) {
        val file = File(checkedCaptureRoot(context), NOTICE)
        if (!file.exists()) return@synchronized null
        CaptureRecoveryFiles.read(file) {
            val magic = it.readInt()
            val kind = if (magic == LEGACY_MAGIC) { if (it.readBoolean()) 1 else 0 }
                else { require(magic == MAGIC); it.readInt().also { kind -> require(kind in 0..2) } }
            val value = CaptureRecoveryNotice(kind == 1, it.readLong(), kind == 2)
            require(value.millis >= 0)
            require(!value.empty || value.millis == 0L)
            value
        }
    }

    /** Dismissing a message never removes pending media or its journal. */
    fun dismiss(context: Context) = synchronized(noticeLock) {
        val root = try { checkedCaptureRoot(context) } catch (_: android.system.ErrnoException) {
            return@synchronized
        } catch (error: IllegalStateException) {
            if (error is CancellationException) throw error
            return@synchronized
        } catch (_: SecurityException) {
            return@synchronized
        }
        val file = File(root, NOTICE)
        val receipts = listOf(file, File(file.path + ".new"), File(file.path + ".bak"))
        if (receipts.any { it.exists() }) {
            KeptAtomicFile(file).delete()
            check(receipts.none { it.exists() })
            CaptureRecoveryFiles.syncDirectory(checkNotNull(file.parentFile))
        }
        state.value = null
    }

    fun recover(context: Context, checkActive: () -> Unit) {
        // Do not let a receipt/parser/provider failure take down ordinary launcher startup.
        val inspected = runCatching {
            load(context)
            val sessions = CaptureRecoveryFiles.sessions(context)
            val pending = CaptureEmpty.pendingSession(context)
            if (pending == null) sessions else listOf(pending) + sessions.filterNot { it == pending }
        }
        val sessions = inspected.getOrNull()
        if (sessions == null) {
            state.value = CaptureRecoveryNotice(false, 0)
        } else if (sessions.isNotEmpty() && Capture.tryRecovery()) {
            recoverAll(context, sessions, checkActive)
        }
    }

    private fun recoverAll(context: Context, sessions: List<File>, checkActive: () -> Unit) {
        try {
            var last: Uri? = null
            var lastNotice: CaptureRecoveryNotice? = null
            var failed = false
            for (session in sessions) {
                checkActive()
                // Persist the interruption before any attempt to rebuild or publish its output.
                remember(context, false)
                val result = runCatching { recoverSession(context, session, failed, checkActive) }
                val failure = result.exceptionOrNull()
                if (failure is CancellationException) throw failure
                if (failure != null) {
                    failed = true
                    remember(context, false)
                } else result.getOrThrow()?.let { last = it; lastNotice = notice.value }
            }
            if (!failed) remember(context, last != null, lastNotice?.millis ?: 0, empty = last == null)
            Capture.set(if (failed) CaptureState.Ended(CaptureEnd.StorageFailed, null)
                else CaptureState.Ended(if (last == null) CaptureEnd.NothingRecorded else CaptureEnd.Recovered, last))
        } finally {
            Capture.finishRecovery()
        }
    }

    fun prepareStopped(context: Context, session: File?, committed: Boolean, samples: Long): StoppedCapture {
        val prepared = if (committed && session != null) {
            runCatching { CaptureRemux.prepare(context, session) { } }.getOrNull()
        } else null
        val empty = samples == 0L && session != null && runCatching { abortEmpty(context, session) }.getOrDefault(false)
        return StoppedCapture(prepared, empty)
    }

    fun afterStopped(context: Context, session: File?, stopped: StoppedCapture, result: CaptureState.Ended) {
        val prepared = stopped.prepared
        if (prepared != null && result.clip != null && session != null) {
            runCatching { CaptureRemux.published(context, session, prepared) { } }
        } else if (!stopped.empty && session != null) {
            runCatching { remember(context, false) }
        }
    }

    /** Roll back only an empty newly owned pending output; encoded material is never erased on failure. */
    fun abortEmpty(context: Context, session: File): Boolean {
        val samples = File(session, "journal/samples")
        if (samples.exists() && samples.length() != 0L) return false
        val owner = CaptureMediaOwner.read(session)
        check(owner.inspect(context).pending)
        checkNotNull(context.contentResolver.openFileDescriptor(owner.uri, "r")).use {
            check(it.statSize == 0L)
        }
        check(context.contentResolver.delete(owner.uri, null, null) == 1)
        CaptureRecoveryFiles.retire(context, session)
        return true
    }

    private fun recoverSession(context: Context, session: File, failed: Boolean, checkActive: () -> Unit): Uri? {
        if (CaptureEmpty.finish(context, session, failed, checkActive)) return null
        val prepared = CaptureRemux.prepare(context, session, checkActive)
        checkActive()
        val outcome = if (prepared.alreadyPublished) CaptureState.Ended(CaptureEnd.Recovered, prepared.owner.uri)
        else publishCaptureClip(context.contentResolver, prepared.owner.uri, CaptureEnd.Recovered)
        val clip = checkNotNull(outcome.clip) { "recovered clip publication was not acknowledged" }
        // The notice is durable before retirement; a crash here can inspect the complete, hash-bound target again.
        // A recovered neighbor must not hide an unresolved failure, even across publication/retirement cuts.
        remember(context, !failed, if (failed) 0 else prepared.millis)
        CaptureRemux.published(context, session, prepared, checkActive)
        return clip
    }
}
