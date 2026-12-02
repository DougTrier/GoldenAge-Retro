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
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.BuildConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
    data class Ready(val release: ReleaseFeed.Release, val file: File, val admitted: Admission.Admitted) : UpdateState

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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The Updates page opened: a fresh process removes any download an earlier one left behind. */
    fun opened(context: Context) {
        if (mutable.value != UpdateState.Idle) return
        val directory = UpdateDownloader.directory(context.applicationContext)
        scope.launch { if (mutable.value == UpdateState.Idle) UpdateDownloader(directory).clear() }
    }

    /** The user pressed Check for updates. */
    fun check(context: Context) {
        val source = UpdateFeed.source ?: return
        val app = context.applicationContext
        if (!move(setOf(UpdateState.Idle::class, UpdateState.UpToDate::class, UpdateState.Available::class,
                UpdateState.Failed::class, UpdateState.Installed::class), UpdateState.Checking)) return
        scope.launch {
            val installed = ApkInspector.installed(app) ?: return@launch finish(UpdateState.Failed(UpdateFailure.SELF_UNKNOWN))
            val downloader = UpdateDownloader(UpdateDownloader.directory(app), AppProviderPauses.client(app))
            downloader.clear()
            finish(when (val answer = downloader.latest(source)) {
                is Fetched.Failed -> UpdateState.Failed(answer.reason)
                is Fetched.Ok -> if (UpdateAdmission.newer(installed, answer.value.version)) {
                    UpdateState.Available(answer.value, BuildConfig.VERSION_NAME)
                } else UpdateState.UpToDate(BuildConfig.VERSION_NAME)
            })
        }
    }

    /** Explicit Update on the header notice starts the same bounded download;
        Android still requires installation consent. */
    fun fromNotice(context: Context, release: ReleaseFeed.Release) {
        if (release.version.code <= BuildConfig.VERSION_CODE) return
        if (move(setOf(UpdateState.Idle::class, UpdateState.UpToDate::class, UpdateState.Available::class,
                UpdateState.Failed::class, UpdateState.Installed::class),
                UpdateState.Available(release, BuildConfig.VERSION_NAME))) download(context)
    }

    /** The user pressed Download update for the release on screen. */
    fun download(context: Context) {
        val offered = mutable.value as? UpdateState.Available ?: return
        val app = context.applicationContext
        if (!mutable.compareAndSet(offered, UpdateState.Downloading(offered.release, 0))) return
        val release = offered.release
        scope.launch {
            val installed = ApkInspector.installed(app) ?: return@launch finish(UpdateState.Failed(UpdateFailure.SELF_UNKNOWN))
            val downloader = UpdateDownloader(UpdateDownloader.directory(app), AppProviderPauses.client(app))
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
    fun install(context: Context) {
        val ready = mutable.value as? UpdateState.Ready ?: return
        val app = context.applicationContext
        if (!mutable.compareAndSet(ready, UpdateState.Verifying(ready.release))) return
        scope.launch {
            finish(when (val started = UpdateInstaller.start(app, ready.file, ready.admitted)) {
                is UpdateInstaller.Started.Committed -> UpdateState.Confirming(ready.release, started.session, null)
                is UpdateInstaller.Started.Failed -> {
                    UpdateDownloader(UpdateDownloader.directory(app)).clear()
                    UpdateState.Failed(started.reason)
                }
            })
        }
    }

    /** The Updates page opened Android's confirmation screen for [prompt]; it is shown once. */
    fun promptShown(prompt: Intent) {
        val confirming = mutable.value as? UpdateState.Confirming ?: return
        if (confirming.prompt === prompt) mutable.compareAndSet(confirming, confirming.copy(prompt = null))
    }

    /** The confirmation screen could not be opened. */
    fun promptFailed() {
        val confirming = mutable.value as? UpdateState.Confirming ?: return
        mutable.compareAndSet(confirming, UpdateState.Failed(UpdateFailure.INSTALL_FAILED))
    }

    /** Android's installer answered for [session]; an answer for any other session is not ours to act on. */
    internal fun installerAnswered(session: Int, status: Int, confirmation: Intent?) {
        val confirming = mutable.value as? UpdateState.Confirming ?: return
        if (confirming.session != session) return
        val next = when {
            status == PackageInstaller.STATUS_PENDING_USER_ACTION ->
                if (confirmation != null) confirming.copy(prompt = confirmation) else UpdateState.Failed(UpdateFailure.INSTALL_FAILED)
            status == PackageInstaller.STATUS_SUCCESS -> UpdateState.Installed(confirming.release)
            else -> UpdateState.Failed(UpdateFailure.ofInstallerStatus(status) ?: UpdateFailure.INSTALL_FAILED)
        }
        mutable.compareAndSet(confirming, next)
    }

    private fun move(from: Set<kotlin.reflect.KClass<out UpdateState>>, to: UpdateState): Boolean {
        val current = mutable.value
        return current::class in from && mutable.compareAndSet(current, to)
    }

    private fun finish(state: UpdateState) {
        mutable.value = state
    }
}
