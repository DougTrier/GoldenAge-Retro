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
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

/** Where an update a friend sent stands. Every move forward is the person's press; nothing moves by itself. */
internal sealed interface FriendUpdateState {
    data object Idle : FriendUpdateState
    data object Checking : FriendUpdateState
    /** It is this app, newer, and signed like this copy: [file] holds exactly the admitted bytes. */
    class Ready(val versionName: String, val file: File, val admitted: Admission.Admitted) : FriendUpdateState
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
    private val staging = UpdateStagingQueue()
    private const val CHUNK = 64 * 1024

    /** Its own folder, apart from Check for updates' download, so neither clears the other's file. */
    fun directory(context: Context): File = File(context.noBackupFilesDir, "update-friend")

    /** A fresh process never treats a private file left by a previous visit as admitted. */
    fun opened(context: Context) {
        val app = context.applicationContext
        staging.clearIfIdle({ mutable.value == FriendUpdateState.Idle }) { UpdateStaging.clear(directory(app)) }
    }

    /** Opening or cancelling the picker does not retire a file that is still ready to install. */
    internal fun openPicker(
        shown: FriendUpdateState,
        state: StateFlow<FriendUpdateState> = mutable,
        open: () -> Unit,
    ): Boolean {
        if (shown != state.value || shown is FriendUpdateState.Checking || shown is FriendUpdateState.Confirming) {
            return false
        }
        return tryOpenUpdateScreen(open)
    }

    /** The person chose [uri]: copy, check, and say whether it can be installed. */
    fun choose(context: Context, uri: Uri) {
        val now = mutable.value
        if (now is FriendUpdateState.Checking || now is FriendUpdateState.Confirming) return
        if (!mutable.compareAndSet(now, FriendUpdateState.Checking)) return
        val app = context.applicationContext
        staging.launch {
            if (now is FriendUpdateState.Ready) UpdateStaging.clear(directory(app))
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
    fun install(context: Context, ready: FriendUpdateState.Ready) {
        if (!claimInstall(ready)) return
        val app = context.applicationContext
        staging.launch {
            handoff().submit(clear = { UpdateStaging.clear(directory(app)) }) { claim ->
                UpdateInstaller.start(app, ready.file, ready.admitted, claim)
            }
        }
    }

    internal fun claimInstall(
        ready: FriendUpdateState.Ready,
        state: MutableStateFlow<FriendUpdateState> = mutable,
    ) = state.compareAndSet(ready, FriendUpdateState.Checking)

    internal fun handoff(state: MutableStateFlow<FriendUpdateState> = mutable) = UpdateInstaller.Handoff(
        state, FriendUpdateState.Checking, { FriendUpdateState.Confirming(it, null) }, { FriendUpdateState.Failed(it) },
    )

    /** Explicit reset. Keep delayed cleanup from deleting a subsequent choice. */
    fun reset(context: Context) {
        val now = mutable.value
        if (now is FriendUpdateState.Checking || now is FriendUpdateState.Confirming) return
        if (mutable.compareAndSet(now, FriendUpdateState.Idle)) opened(context)
    }

    internal suspend fun showPrompt(
        lifecycle: Lifecycle,
        offered: FriendUpdateState.Confirming,
        state: MutableStateFlow<FriendUpdateState> = mutable,
        launch: (Intent) -> Unit,
    ) {
        val prompt = offered.prompt ?: return
        state.launchInstallPrompt(
            lifecycle, offered, offered.copy(prompt = null), FriendUpdateState.Failed(UpdateFailure.INSTALL_FAILED),
        ) { launch(prompt) }
    }

    /** Android's installer answered for [session]; any other session is not this one's (UpdateResultReceiver). */
    internal fun installerAnswered(
        session: Int,
        status: Int,
        confirmation: Intent?,
        state: MutableStateFlow<FriendUpdateState> = mutable,
    ) {
        state.update { confirming ->
            if (confirming !is FriendUpdateState.Confirming || confirming.session != session) return@update confirming
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> confirmation?.let { confirming.copy(prompt = it) }
                    ?: FriendUpdateState.Failed(UpdateFailure.INSTALL_FAILED)
                PackageInstaller.STATUS_SUCCESS -> FriendUpdateState.Installed
                else -> FriendUpdateState.Failed(
                    UpdateFailure.ofInstallerStatus(status) ?: UpdateFailure.INSTALL_FAILED,
                )
            }
        }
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
