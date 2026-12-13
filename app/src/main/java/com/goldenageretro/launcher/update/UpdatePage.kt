/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * The Updates page (IMP-17.04, IMPLEMENTATION-BASELINE-495): present only in a build made with a release source.
 * Opening it checks nothing; each step is a button the user presses, and Android's confirmation screen is opened from
 * here, while the user is on this page (INV-138).
 */
@Composable
internal fun UpdatePage(theme: Theme) {
    if (!UpdateFeed.available) return
    val context = LocalContext.current
    LaunchedEffect(Unit) { UpdateController.opened(context) }
    val state by UpdateController.state.collectAsState()
    val current = state
    if (current is UpdateState.Confirming && current.prompt != null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle, context, current) {
            UpdateController.showPrompt(lifecycle, current) { context.startActivity(it) }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Panel(theme) {
            Copy(stringResource(R.string.update495_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            Copy(stringResource(R.string.update495_intro), theme, MetricRole.CAPTION, ColorRole.MUTED)
            UpdateNoticePreference(theme)
            when (current) {
                UpdateState.Idle -> Action(stringResource(R.string.update495_check), theme, primary = true) {
                    UpdateController.check(context, current)
                }
                UpdateState.Checking -> Copy(stringResource(R.string.update495_checking), theme, color = ColorRole.ACCENT)
                is UpdateState.UpToDate -> {
                    Copy(stringResource(R.string.update495_up_to_date, current.installed), theme)
                    CheckAgain(theme, current)
                }
                is UpdateState.Available -> {
                    val version = current.release.version
                    Copy(stringResource(R.string.update495_feed_available, version.name, version.code,
                        current.installed), theme, color = ColorRole.ACCENT)
                    Copy(stringResource(R.string.update495_size, Formatter.formatShortFileSize(context, current.release.apk.size)),
                        theme, MetricRole.CAPTION, ColorRole.MUTED)
                    UpdateChoiceAction(current, stringResource(R.string.update495_download), theme, primary = true) {
                        UpdateController.download(context, it)
                    }
                    CheckAgain(theme, current)
                }
                is UpdateState.Downloading -> Copy(stringResource(R.string.update495_downloading, current.release.version.name,
                    (current.received * 100 / current.release.apk.size).toInt()), theme, color = ColorRole.ACCENT)
                is UpdateState.Verifying -> Copy(stringResource(R.string.update495_verifying), theme, color = ColorRole.ACCENT)
                is UpdateState.Ready -> {
                    val version = current.release.version
                    Copy(stringResource(R.string.update495_ready, version.name, version.code), theme,
                        color = ColorRole.ACCENT)
                    UpdateChoiceAction(current, stringResource(R.string.update495_install), theme, primary = true) {
                        UpdateController.install(context, it)
                    }
                    UpdateChoiceAction(current, stringResource(R.string.update495_discard_and_check), theme) {
                        UpdateController.check(context, it)
                    }
                }
                is UpdateState.Confirming -> Copy(stringResource(R.string.update495_confirming), theme, color = ColorRole.ACCENT)
                is UpdateState.Installed -> Copy(stringResource(R.string.update495_installed, current.release.version.name), theme)
                is UpdateState.Failed -> {
                    Copy(stringResource(R.string.update495_failed, stringResource(updateFailureReason(current.reason))), theme, color = ColorRole.ACCENT)
                    Copy(stringResource(R.string.update495_unchanged), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    CheckAgain(theme, current)
                }
            }
        }
    }
}

/** A new check is always another press; a failure or an answer never starts one by itself. */
@Composable
private fun CheckAgain(theme: Theme, shown: UpdateState) {
    val context = LocalContext.current
    UpdateChoiceAction(shown, stringResource(R.string.update495_check_again), theme,
        primary = shown !is UpdateState.Available) {
        UpdateController.check(context, it)
    }
}

/** Cancel a held press if its file or version changes mid-gesture, even if the button label stays the same. */
@Composable
internal fun <T : Any> UpdateChoiceAction(shown: T, label: String, theme: Theme, primary: Boolean = false,
    choose: (T) -> Unit) {
    key(shown) { Action(label, theme, primary = primary) { choose(shown) } }
}

/** Why an update stopped, in the person's words; also Share Goldenage's Update from a friend (baseline 1071). */
internal fun updateFailureReason(failure: UpdateFailure): Int = when (failure) {
    UpdateFailure.SELF_UNKNOWN -> R.string.update495_reason_self_unknown
    UpdateFailure.OFFLINE -> R.string.update495_reason_offline
    UpdateFailure.RATE_LIMITED -> R.string.update495_reason_rate_limited
    UpdateFailure.SOURCE_MOVED -> R.string.update495_reason_source_moved
    UpdateFailure.NO_RELEASE -> R.string.update495_reason_no_release
    UpdateFailure.SERVICE -> R.string.update495_reason_service
    UpdateFailure.FEED_UNREADABLE -> R.string.update495_reason_feed_unreadable
    UpdateFailure.NOT_THIS_SOURCE -> R.string.update495_reason_not_this_source
    UpdateFailure.NO_DIGEST -> R.string.update495_reason_no_digest
    UpdateFailure.REDIRECT_REFUSED -> R.string.update495_reason_redirect_refused
    UpdateFailure.DOWNLOAD_REFUSED -> R.string.update495_reason_download_refused
    UpdateFailure.TOO_LARGE -> R.string.update495_reason_too_large
    UpdateFailure.INCOMPLETE -> R.string.update495_reason_incomplete
    UpdateFailure.INTERRUPTED -> R.string.update495_reason_interrupted
    UpdateFailure.STORAGE -> R.string.update495_reason_storage
    UpdateFailure.DIGEST_MISMATCH -> R.string.update495_reason_digest_mismatch
    UpdateFailure.NOT_AN_APP -> R.string.update495_reason_not_an_app
    UpdateFailure.WRONG_APP -> R.string.update495_reason_wrong_app
    UpdateFailure.RELEASE_MISMATCH -> R.string.update495_reason_release_mismatch
    UpdateFailure.NOT_NEWER -> R.string.update495_reason_not_newer
    UpdateFailure.SIGNATURE_UNREADABLE -> R.string.update495_reason_signature_unreadable
    UpdateFailure.WRONG_SIGNER -> R.string.update495_reason_wrong_signer
    UpdateFailure.TEST_BUILD -> R.string.update495_reason_test_build
    UpdateFailure.ALTERED -> R.string.update495_reason_altered
    UpdateFailure.CANCELLED -> R.string.update495_reason_cancelled
    UpdateFailure.INSTALL_BLOCKED -> R.string.update495_reason_install_blocked
    UpdateFailure.INSTALL_CONFLICT -> R.string.update495_reason_install_conflict
    UpdateFailure.INSTALL_INCOMPATIBLE -> R.string.update495_reason_install_incompatible
    UpdateFailure.INSTALL_INVALID -> R.string.update495_reason_install_invalid
    UpdateFailure.INSTALL_STORAGE -> R.string.update495_reason_install_storage
    UpdateFailure.INSTALL_FAILED -> R.string.update495_reason_install_failed
}
