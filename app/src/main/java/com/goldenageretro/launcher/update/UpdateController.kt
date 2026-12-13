/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.withResumed
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.BuildConfig
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** The release source this build was made with, or null: then the update feature is not in the build at all. */
internal object UpdateFeed {
    val source: ReleaseFeed.Source? by lazy { ReleaseFeed.source(BuildConfig.UPDATE_FEED) }
    val available: Boolean get() = source != null
}

/** Where Check for updates stands. Every move forward is a press by the user; nothing here moves by itself. */
internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val installed: String) : UpdateState
    data class Available(val release: ReleaseFeed.Release, val installed: String) : UpdateState
    data class Downloading(val release: ReleaseFeed.Release, val received: Long) : UpdateState
    data class Verifying(val release: ReleaseFeed.Release) : UpdateState
    // Admission is per download. A second copy of the same release must receive its own Install click.
    class Ready(val release: ReleaseFeed.Release, val file: File, val admitted: Admission.Admitted) : UpdateState

    /** Android's installer has the update; [prompt] is its confirmation screen, not yet shown when non-null. */
    data class Confirming(val release: ReleaseFeed.Release, val session: Int, val prompt: Intent?) : UpdateState
    data class Installed(val release: ReleaseFeed.Release) : UpdateState
    data class Failed(val reason: UpdateFailure) : UpdateState
}

/**
 * Explicit download and install (INV-138/139). Manual checking remains available. Owner direction, December 1,
 * adds a separate foreground availability notice; selecting its Update action starts this same download path.
 * No availability result starts a download or install. Failures preserve the installed app and require a new choice.
 */
internal object UpdateController {
    private val mutable = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = mutable
    private val staging = UpdateStagingQueue()

    /** The Updates page opened: a fresh process removes any download an earlier one left behind. */
    fun opened(context: Context) {
        if (mutable.value != UpdateState.Idle) return
        val app = context.applicationContext
        staging.clearIfIdle({ mutable.value == UpdateState.Idle }) {
            UpdateDownloader(UpdateDownloader.directory(app)).clear()
        }
    }

    internal fun claimCheck(shown: UpdateState, state: MutableStateFlow<UpdateState> = mutable): Boolean =
        when (shown) {
            UpdateState.Idle, is UpdateState.Available, is UpdateState.UpToDate, is UpdateState.Failed,
            is UpdateState.Installed, is UpdateState.Ready -> state.compareAndSet(shown, UpdateState.Checking)
            else -> false
        }

    /** The person explicitly requested another check, discarding a download if one was shown. */
    fun check(context: Context, shown: UpdateState) {
        val source = UpdateFeed.source ?: return
        val app = context.applicationContext
        if (!claimCheck(shown)) return
        staging.launch {
            val downloader = UpdateDownloader(UpdateDownloader.directory(app), AppProviderPauses.client(app))
            downloader.clear()
            val installed = ApkInspector.installed(app)
                ?: return@launch finish(UpdateState.Failed(UpdateFailure.SELF_UNKNOWN))
            finish(when (val answer = downloader.latest(source)) {
                is Fetched.Failed -> UpdateState.Failed(answer.reason)
                is Fetched.Ok -> if (UpdateAdmission.newer(installed, answer.value.version)) {
                    UpdateState.Available(answer.value, BuildConfig.VERSION_NAME)
                } else UpdateState.UpToDate(BuildConfig.VERSION_NAME)
            })
        }
    }

    /** A foreground notice can arrive an hour after the last manual check, in either version order. */
    internal fun claimDownload(
        shown: UpdateState,
        release: ReleaseFeed.Release,
        installedCode: Long,
        state: MutableStateFlow<UpdateState> = mutable,
    ): Boolean {
        val code = release.version.code
        if (code <= installedCode) return false
        val allowed = when (shown) {
            is UpdateState.Available -> release == shown.release || code > shown.release.version.code
            is UpdateState.Ready -> code > shown.release.version.code
            is UpdateState.Installed -> code > shown.release.version.code
            UpdateState.Idle, is UpdateState.UpToDate, is UpdateState.Failed -> true
            else -> false
        }
        return allowed && state.compareAndSet(shown, UpdateState.Downloading(release, 0))
    }

    /** Claim the chosen release directly. A concurrent page action must never redirect this download. */
    fun fromNotice(context: Context, release: ReleaseFeed.Release) {
        startDownload(context, mutable.value, release)
    }

    /** The user pressed Download update for the release on screen. */
    fun download(context: Context, offered: UpdateState.Available) = startDownload(context, offered, offered.release)

    private fun startDownload(context: Context, shown: UpdateState, release: ReleaseFeed.Release) {
        if (!claimDownload(shown, release, BuildConfig.VERSION_CODE.toLong())) return
        val app = context.applicationContext
        staging.launch {
            val downloader = UpdateDownloader(UpdateDownloader.directory(app), AppProviderPauses.client(app))
            if (shown is UpdateState.Ready) downloader.clear()
            val installed = ApkInspector.installed(app)
                ?: return@launch finish(UpdateState.Failed(UpdateFailure.SELF_UNKNOWN))
            val digest = when (val answer = downloader.digest(release)) {
                is Fetched.Failed -> return@launch finish(UpdateState.Failed(answer.reason))
                is Fetched.Ok -> answer.value
            }
            // The page hears each whole percent, not every chunk.
            var shown = 0L
            val staged = when (val answer = downloader.download(release) { received ->
                val percent = received * 100 / release.apk.size
                val now = mutable.value
                if (percent != shown && now is UpdateState.Downloading) {
                    shown = percent
                    mutable.compareAndSet(now, UpdateState.Downloading(release, received))
                }
            }) {
                is Fetched.Failed -> return@launch finish(UpdateState.Failed(answer.reason))
                is Fetched.Ok -> answer.value
            }
            mutable.value = UpdateState.Verifying(release)
            val facts = ApkInspector.inspect(app, staged.file)
            finish(when (val admission = UpdateAdmission.admit(installed, release, digest, staged.apk, facts)) {
                is Admission.Admitted -> UpdateState.Ready(release, staged.file, admission)
                is Admission.Refused -> {
                    downloader.clear()
                    UpdateState.Failed(UpdateFailure.of(admission.reason))
                }
            })
        }
    }

    /** The user pressed Install: the admitted bytes go to Android's installer, which asks them to confirm. */
    fun install(context: Context, ready: UpdateState.Ready) {
        val verifying = claimInstall(ready) ?: return
        val app = context.applicationContext
        staging.launch {
            handoff(verifying).submit(clear = { UpdateDownloader(UpdateDownloader.directory(app)).clear() }) { claim ->
                UpdateInstaller.start(app, ready.file, ready.admitted, claim)
            }
        }
    }

    internal fun claimInstall(
        ready: UpdateState.Ready,
        state: MutableStateFlow<UpdateState> = mutable,
    ) = UpdateState.Verifying(ready.release).takeIf { state.compareAndSet(ready, it) }

    internal fun handoff(
        verifying: UpdateState.Verifying,
        state: MutableStateFlow<UpdateState> = mutable,
    ) = UpdateInstaller.Handoff(
        state, verifying, { UpdateState.Confirming(verifying.release, it, null) }, { UpdateState.Failed(it) },
    )

    internal suspend fun showPrompt(
        lifecycle: Lifecycle,
        offered: UpdateState.Confirming,
        state: MutableStateFlow<UpdateState> = mutable,
        launch: (Intent) -> Unit,
    ) {
        val prompt = offered.prompt ?: return
        state.launchInstallPrompt(
            lifecycle, offered, offered.copy(prompt = null), UpdateState.Failed(UpdateFailure.INSTALL_FAILED),
        ) { launch(prompt) }
    }

    /** Android's installer answered for [session]; an answer for any other session is not ours to act on. */
    internal fun installerAnswered(
        session: Int,
        status: Int,
        confirmation: Intent?,
        state: MutableStateFlow<UpdateState> = mutable,
    ) {
        state.update { confirming ->
            if (confirming !is UpdateState.Confirming || confirming.session != session) return@update confirming
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> confirmation?.let { confirming.copy(prompt = it) }
                    ?: UpdateState.Failed(UpdateFailure.INSTALL_FAILED)
                PackageInstaller.STATUS_SUCCESS -> UpdateState.Installed(confirming.release)
                else -> UpdateState.Failed(
                    UpdateFailure.ofInstallerStatus(status) ?: UpdateFailure.INSTALL_FAILED,
                )
            }
        }
    }

    private fun finish(state: UpdateState) {
        mutable.value = state
    }
}

/** Claim only the reviewed session and prompt while resumed. A newer callback takes priority over launch failure. */
internal suspend fun <S : Any> MutableStateFlow<S>.launchInstallPrompt(
    lifecycle: Lifecycle,
    offered: S,
    claimed: S,
    failed: S,
    launch: () -> Unit,
) {
    lifecycle.withResumed {
        if (!compareAndSet(offered, claimed)) return@withResumed
        if (!tryOpenUpdateScreen(launch)) compareAndSet(claimed, failed)
    }
}

/** Android may have no picker or installer available, or the current profile may restrict it. */
internal fun tryOpenUpdateScreen(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
