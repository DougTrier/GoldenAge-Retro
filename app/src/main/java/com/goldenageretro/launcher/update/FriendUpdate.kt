/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/** Where an update a friend sent stands. Every move forward is the person's press; nothing moves by itself. */
internal sealed interface FriendUpdateState {
    data object Idle : FriendUpdateState
    data object Checking : FriendUpdateState
    /** It is this app, newer, and signed like this copy: [file] holds exactly the admitted bytes. */
    data class Ready(val versionName: String, val file: File, val admitted: Admission.Admitted) : FriendUpdateState
    /** Android's installer has it; [prompt] is its confirmation screen, not yet shown when non-null. */
    data class Confirming(val session: Int, val prompt: Intent?) : FriendUpdateState
    data object Installed : FriendUpdateState
    data class Failed(val reason: UpdateFailure) : FriendUpdateState
}

/**
 * An update a friend sent (IMP-32.17, baseline 1071, INV-680, INV-681): Goldenage received over the BBS, or any other
 * way, is installed only through the updater's own checks. The chosen file is copied into this app's private no-backup
 * folder while its SHA-256 is taken, and only those exact bytes are checked and handed to Android's installer, never the
 * file where it was (Android "installer hijacking", Unit 42 2015: a file on shared storage was swapped between the check
 * and the install). It must be this app, strictly newer, signed by exactly this copy's own signer, and not a test build
 * in a release ([UpdateAdmission.admitFile]); Android's installer verifies the whole-file signature again and the person
 * confirms there (CVE-2017-13156 "Janus" passed a v1-only check; Android 11+ verifies v2 and later).
 */
internal object FriendUpdate {
    private val mutable = MutableStateFlow<FriendUpdateState>(FriendUpdateState.Idle)
    val state: StateFlow<FriendUpdateState> = mutable
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val CHUNK = 64 * 1024

    /** Its own folder, apart from Check for updates' download, so neither clears the other's file. */
    fun directory(context: Context): File = File(context.noBackupFilesDir, "update-friend")

    /** The person chose [uri]: copy, check, and say whether it can be installed. */
    fun choose(context: Context, uri: Uri) {
        val now = mutable.value
        if (now is FriendUpdateState.Checking || now is FriendUpdateState.Confirming) return
        if (!mutable.compareAndSet(now, FriendUpdateState.Checking)) return
        val app = context.applicationContext
        scope.launch {
            val installed = ApkInspector.installed(app) ?: return@launch fail(UpdateFailure.SELF_UNKNOWN)
            val staged = when (val copied = copy(app, uri)) {
                is Staging.Staged -> copied
                is Staging.Failed -> return@launch fail(UpdateFailure.of(copied.reason))
            }
            val facts = ApkInspector.inspect(app, staged.file)
            mutable.value = when (val admission = UpdateAdmission.admitFile(installed, staged.apk, facts)) {
                is Admission.Admitted -> FriendUpdateState.Ready(versionName(app, staged.file), staged.file, admission)
                is Admission.Refused -> { UpdateStaging.clear(directory(app)); FriendUpdateState.Failed(UpdateFailure.of(admission.reason)) }
            }
        }
    }

    /** The person pressed Install: the admitted bytes go to Android's installer, which asks them to confirm. */
    fun install(context: Context) {
        val ready = mutable.value as? FriendUpdateState.Ready ?: return
        if (!mutable.compareAndSet(ready, FriendUpdateState.Checking)) return
        val app = context.applicationContext
        scope.launch {
            mutable.value = when (val started = UpdateInstaller.start(app, ready.file, ready.admitted)) {
                is UpdateInstaller.Started.Committed -> FriendUpdateState.Confirming(started.session, null)
                is UpdateInstaller.Started.Failed -> { UpdateStaging.clear(directory(app)); FriendUpdateState.Failed(started.reason) }
            }
        }
    }

    /** Back to the start: the person chose another file or closed the result. Any staged copy is removed. */
    fun reset(context: Context) {
        val now = mutable.value
        if (now is FriendUpdateState.Checking || now is FriendUpdateState.Confirming) return
        if (mutable.compareAndSet(now, FriendUpdateState.Idle)) scope.launch { UpdateStaging.clear(directory(context.applicationContext)) }
    }

    fun promptShown(prompt: Intent) {
        val confirming = mutable.value as? FriendUpdateState.Confirming ?: return
        if (confirming.prompt === prompt) mutable.compareAndSet(confirming, confirming.copy(prompt = null))
    }

    fun promptFailed() {
        val confirming = mutable.value as? FriendUpdateState.Confirming ?: return
        mutable.compareAndSet(confirming, FriendUpdateState.Failed(UpdateFailure.INSTALL_FAILED))
    }

    /** Android's installer answered for [session]; any other session is not this one's (UpdateResultReceiver). */
    internal fun installerAnswered(session: Int, status: Int, confirmation: Intent?) {
        val confirming = mutable.value as? FriendUpdateState.Confirming ?: return
        if (confirming.session != session) return
        val next = when {
            status == PackageInstaller.STATUS_PENDING_USER_ACTION ->
                if (confirmation != null) confirming.copy(prompt = confirmation) else FriendUpdateState.Failed(UpdateFailure.INSTALL_FAILED)
            status == PackageInstaller.STATUS_SUCCESS -> FriendUpdateState.Installed
            else -> FriendUpdateState.Failed(UpdateFailure.ofInstallerStatus(status) ?: UpdateFailure.INSTALL_FAILED)
        }
        mutable.compareAndSet(confirming, next)
    }

    /** The chosen file into the private folder, its SHA-256 taken on the way; bounded by the updater's own cap. */
    internal fun copy(context: Context, uri: Uri): Staging {
        val resolver = context.contentResolver
        val size = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull() ?: runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()
            ?: return Staging.Failed(StagingFailure.INCOMPLETE)
        val writer = when (val opened = UpdateStaging.open(size, ReleaseFeed.MAX_APK_BYTES, directory(context))) {
            is Opened.Writing -> opened.writer
            is Opened.Failed -> return Staging.Failed(opened.reason)
        }
        writer.use {
            try {
                val input = resolver.openInputStream(uri) ?: return Staging.Failed(StagingFailure.INTERRUPTED)
                input.use { stream ->
                    val buffer = ByteArray(CHUNK)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        writer.write(buffer, read)
                    }
                }
            } catch (_: StagingStoppedException) {
                return Staging.Failed(writer.failure ?: StagingFailure.INTERRUPTED)
            } catch (_: IOException) {
                return Staging.Failed(StagingFailure.INTERRUPTED)
            } catch (_: SecurityException) {
                return Staging.Failed(StagingFailure.INTERRUPTED)
            }
            return writer.finish()
        }
    }

    private fun versionName(context: Context, file: File): String = runCatching {
        // Below Android 13 (API 33) only the int-flags form exists; API 33+ uses PackageInfoFlags.
        val archiveInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(
                file.path,
                android.content.pm.PackageManager.PackageInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION") // PackageInfoFlags overload was added in API 33; minSdk is 30.
            context.packageManager.getPackageArchiveInfo(file.path, 0)
        }
        archiveInfo?.versionName
    }.getOrNull().orEmpty()

    private fun fail(reason: UpdateFailure) { mutable.value = FriendUpdateState.Failed(reason) }
}
