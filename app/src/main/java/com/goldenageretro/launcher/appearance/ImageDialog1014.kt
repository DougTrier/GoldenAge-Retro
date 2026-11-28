/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.themedSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.CompanionDialog
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.DialogPress
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.focusIfPossible
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

@Composable
internal fun ImageDialog1014(theme: Theme, control: ImageControl1014) {
    val view = control.owner.view
    if (view === ImageClosed1013) return
    key(view) { ImageFrame1014(theme, control, view) }
}

@Composable
private fun ImageFrame1014(theme: Theme, control: ImageControl1014, view: ImageView1013) {
    val density = LocalDensity.current
    val back = remember { FocusRequester() }
    val press = remember { DialogPress { view } }
    DisposableEffect(view) { onDispose { press.ended() } }
    CompanionDialog(onDismissRequest = {
        if (press.token(view) === view) control.back()
    }, dismissOnClickOutside = false) {
        CompositionLocalProvider(LocalDensity provides density) {
            LibraryDialogInput(press)
            BoxWithConstraints(Modifier.widthIn(max = (theme.metric(MetricRole.ACTION) * WIDTH_ACTIONS1014).dp)
                .fillMaxWidth().padding(theme.metric(MetricRole.GAP).dp)) {
                Column(Modifier.fillMaxWidth().heightIn(max = maxHeight)
                    .themedSurface(theme)
                    .padding(theme.metric(MetricRole.GAP).dp),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Copy(stringResource(if (view is ImageReview1013 || view is ImagePreparing1013)
                        R.string.image1014_review else R.string.image1014_history), theme,
                        MetricRole.HEAD, ColorRole.ACCENT)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                        ImageDetails1014(theme, view, control)
                    }
                    AppearanceButtons872(theme) {
                        ImageAction1014(theme, view, R.string.image1014_back, Modifier.focusRequester(back)) {
                            control.back()
                        }
                        if (view is ImageReview1013) ImageAction1014(theme, view,
                            R.string.image1014_confirm, primary = true) { control.confirm(view) }
                    }
                }
            }
            LaunchedEffect(back) { focusIfPossible(back) }
        }
    }
}

@Composable
private fun ImageDetails1014(theme: Theme, view: ImageView1013, control: ImageControl1014) {
    when (view) {
        is ImageReview1013 -> ImageReviewDetails1014(theme, view, control)
        is ImageStatus1013 -> ImageStatusDetails1014(theme, view, control)
        is ImagePreparing1013 -> Copy(stringResource(R.string.image1014_preparing), theme)
        is ImageInspecting1013 -> Copy(stringResource(R.string.image1014_checking), theme)
        is ImageWorking1013 -> Copy(stringResource(R.string.image1014_working), theme)
        is ImageRefusal1013 -> Copy(stringResource(R.string.image1014_refused), theme)
        ImageClosed1013 -> Unit
    }
}

@Composable
private fun ImageReviewDetails1014(theme: Theme, view: ImageReview1013, control: ImageControl1014) {
    val ready = view.prepared
    Copy(view.ticket.input.name, theme, color = ColorRole.ACCENT)
    AppearanceButtons872(theme) {
        for (mode in ImageMode1006.entries) ImageAction1014(theme, view,
            if (mode == ImageMode1006.Original) R.string.image1014_original else R.string.image1014_png,
            primary = ready.output.mode == mode) { control.mode(view, mode) }
    }
    val description = ready.output.description
    Copy(stringResource(R.string.image1014_dimensions, description.width, description.height, description.mime),
        theme, MetricRole.CAPTION)
    ImageStill1014(theme, ready)
    Copy(stringResource(R.string.look900_credits), theme, color = ColorRole.ACCENT)
    if (ready.attribution.author.isNotBlank()) Copy(ready.attribution.author, theme, MetricRole.CAPTION)
    Copy(ready.attribution.credits.ifBlank { stringResource(R.string.look900_no_credits) }, theme,
        MetricRole.CAPTION)
    Copy(stringResource(R.string.image1014_destination), theme, MetricRole.CAPTION, ColorRole.MUTED)
}

@Composable
private fun ImageStatusDetails1014(theme: Theme, view: ImageStatus1013, control: ImageControl1014) {
    val snapshot = view.snapshot
    ImageStatusCopy1014(theme, view)
    ImageStatusFiles1015(theme, snapshot)
    ImageOutcome1014(theme, view.outcome)
    ImageArchives1014(theme, snapshot.archives)
    ImageArchiveHistory1016(theme, view, control)
    ImageFullHistory1022(theme, view, control)
    AppearanceButtons872(theme) {
        for ((operation, label) in imageActions1014) {
            if (snapshot.permits(operation)) ImageAction1014(theme, view, label) { control.operate(view, operation) }
        }
    }
}

@Composable
private fun ImageStatusCopy1014(theme: Theme, view: ImageStatus1013) {
    val tone = imageStatusTone1015(view)
    val title = when (tone) {
        ImageStatusTone1015.Blocked -> R.string.image1014_blocked
        ImageStatusTone1015.Saved -> R.string.image1014_saved
        ImageStatusTone1015.History -> R.string.image1015_completed_record
        ImageStatusTone1015.Pending -> R.string.image1014_pending
        ImageStatusTone1015.Empty -> R.string.image1014_empty
    }
    Copy(stringResource(title), theme, color = ColorRole.ACCENT)
    val explanation = when (tone) {
        ImageStatusTone1015.Blocked -> R.string.image1014_blocked_detail
        ImageStatusTone1015.Saved -> R.string.image1014_saved_detail
        ImageStatusTone1015.History -> R.string.image1015_historical_detail
        ImageStatusTone1015.Pending -> R.string.image1014_pending_detail
        ImageStatusTone1015.Empty -> null
    }
    explanation?.let { Copy(stringResource(it), theme, MetricRole.CAPTION) }
}

@Composable
private fun ImageStatusFiles1015(theme: Theme, snapshot: ImageOwnerSnapshot1013) {
    (snapshot.read as? ImageJournalLoaded1007)?.record?.let {
        Copy(stringResource(R.string.image1015_image_file, it.plan.image.name), theme, MetricRole.CAPTION)
        Copy(stringResource(R.string.image1015_credits_file, it.plan.credits.name), theme, MetricRole.CAPTION)
    }
}

@Composable
private fun ImageOutcome1014(theme: Theme, outcome: ImagePublication1008?) {
    val message = when (outcome) {
        ImageFailed1008, ImageBusy1008, is ImagePending1008 -> R.string.image1014_failed
        is ImageDiscarded1011 -> R.string.image1014_removed
        ImageRecoveryPreserved1009 -> R.string.image1014_preserved
        ImageRetired1009 -> R.string.image1014_retired
        ImageReclaimed1010 -> R.string.image1018_removed
        ImageKeptRemoved1029 -> R.string.image1029_removed
        ImageKeptUnfinished1029 -> R.string.image1029_unfinished
        ImageReclaimUnfinished1018 -> R.string.image1018_unfinished
          ImageRestored1024 -> R.string.image1024_restored
          ImageNamespaceRestored1026 -> R.string.image1026_restored
        else -> null
    }
    message?.let { Copy(stringResource(it), theme, MetricRole.CAPTION) }
}

@Composable
private fun ImageArchives1014(theme: Theme, archives: ImageRecoveryArchives1009?) {
    archives?.let {
        Copy(stringResource(R.string.image1014_archives, it.names.size + it.namespaces.size + it.discarded.size),
            theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (it.truncated) Copy(stringResource(R.string.image1014_more), theme, MetricRole.CAPTION)
    }
}

@Composable
internal fun ImageAction1014(theme: Theme, view: ImageView1013, label: Int, modifier: Modifier = Modifier,
    primary: Boolean = false, action: () -> Unit) {
    val host = LocalView.current
    OwnedAction(stringResource(label), theme, view, primary = primary, modifier = modifier) {
        if (it === view && host.isAttachedToWindow && host.hasWindowFocus()) action()
    }
}

private const val WIDTH_ACTIONS1014 = 14
private val imageActions1014 = listOf(
    ImageOperation1013.Continue to R.string.image1014_continue,
    ImageOperation1013.Remove to R.string.image1014_remove,
    ImageOperation1013.ResumeRemoval to R.string.image1014_resume_remove,
    ImageOperation1013.Recover to R.string.image1014_recover,
    ImageOperation1013.ResumeRecovery to R.string.image1014_resume_recovery,
    ImageOperation1013.Preserve to R.string.image1014_preserve,
    ImageOperation1013.Retire to R.string.image1014_retire,
    ImageOperation1013.Refresh to R.string.image1014_refresh,
)
