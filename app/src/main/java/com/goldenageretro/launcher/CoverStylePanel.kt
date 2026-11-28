/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.CoverStyleFailure
import com.goldenageretro.persistence.CoverStyleStatus
import com.goldenageretro.persistence.CoverStyleView
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/**
 * Settings panel for choosing the global cover artwork style (baseline 283).
 *
 * Offers Flat cover (bundled default), 3D box, and Cartridge / disc media options.
 * Accurately conveys desired vs durable style during pending and failed persistence states.
 * When [view] is null, renders unavailable guidance with a Retry action only.
 * Reuses the shared [OwnedAction] from LibraryPlayWith in this package, binding all actions
 * to a stable token for the EXACT rendered view instance (referential equality `===`).
 * Equal-valued replacement instances, state transitions, and null transitions retire the token
 * immediately so that stale in-flight key holds and touch gestures cannot act.
 */
@Composable
internal fun CoverStylePanel(
    theme: Theme,
    view: CoverStyleView?,
    onSelect: (CoverStyle) -> Unit,
    onRetry: () -> Unit,
    onUseCurrent: () -> Unit
) = Panel(theme) {
    val occurrence = remember { ViewOccurrenceToken() }
    val currentToken = occurrence.currentToken(view)

    fun onAction(actionToken: Any, act: () -> Unit) {
        if (actionToken === occurrence.token && occurrence.lastInstance === view) {
            act()
        }
    }

    Copy(stringResource(R.string.cover283_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
    Copy(stringResource(R.string.cover283_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)

    if (view == null) {
        Copy(stringResource(R.string.cover283_unavailable), theme, color = ColorRole.ACCENT)
        Copy(stringResource(R.string.cover283_unavailable_detail), theme, MetricRole.CAPTION, ColorRole.MUTED)
        OwnedAction(
            label = stringResource(R.string.cover283_retry),
            theme = theme,
            occurrence = currentToken,
            primary = true
        ) { onAction(it) { onRetry() } }
        return@Panel
    }

    // Whole choices precede explanations, so normal Settings does not hide an action below the fold.
    WrapRow(theme.tight(), theme.tight()) {
        COVER_STYLES.forEach { style ->
            val name = styleName(style)
            val desc = styleDescription(style)
            OwnedAction(
                label = name,
                theme = theme,
                occurrence = currentToken,
                primary = style == view.desired,
                description = "$name. $desc"
            ) { onAction(it) { onSelect(style) } }
        }
        if (view.status == CoverStyleStatus.Failed) {
            OwnedAction(
                label = stringResource(R.string.cover283_retry),
                theme = theme,
                occurrence = currentToken,
                primary = true
            ) { onAction(it) { onRetry() } }
            OwnedAction(
                label = stringResource(R.string.cover283_use_current, styleName(view.durable)),
                theme = theme,
                occurrence = currentToken
            ) { onAction(it) { onUseCurrent() } }
        }
    }
    CoverStyleStatusCopy(theme, view)
    COVER_STYLES.forEach { style ->
        Copy(styleDescription(style), theme, MetricRole.CAPTION, ColorRole.MUTED)
    }
}

/** The actual Settings viewport scrolls at large text and short heights; Panel remains usable in scroll owners. */
@Composable
internal fun CoverStyleViewport(
    theme: Theme,
    view: CoverStyleView?,
    onSelect: (CoverStyle) -> Unit,
    onRetry: () -> Unit,
    onUseCurrent: () -> Unit
) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        CoverStylePanel(theme, view, onSelect, onRetry, onUseCurrent)
    }
}

@Composable
private fun CoverStyleStatusCopy(theme: Theme, view: CoverStyleView) {
    when (view.status) {
        CoverStyleStatus.Kept -> {
            Copy(
                stringResource(R.string.cover283_current_style, styleName(view.durable)),
                theme,
                color = ColorRole.TEXT
            )
            Copy(
                stringResource(R.string.cover283_fallback_note),
                theme,
                MetricRole.CAPTION,
                ColorRole.MUTED
            )
        }
        CoverStyleStatus.Pending -> {
            Copy(
                stringResource(R.string.cover283_saving, styleName(view.desired), styleName(view.durable)),
                theme,
                color = ColorRole.ACCENT
            )
            Copy(
                stringResource(R.string.cover283_saving_note),
                theme,
                MetricRole.CAPTION,
                ColorRole.MUTED
            )
        }
        CoverStyleStatus.Failed -> {
            Copy(
                stringResource(R.string.cover283_failed, styleName(view.desired), styleName(view.durable)),
                theme,
                color = ColorRole.ACCENT
            )
            Copy(
                failureMessage(view.failure),
                theme,
                MetricRole.CAPTION,
                ColorRole.MUTED
            )
        }
    }
}

/**
 * Tracks the stable token for the EXACT rendered view instance (referential equality `===`).
 * When [view] instance changes (including an equal-valued data class replacement),
 * [token] is updated to a fresh identity, immediately retiring all prior arms and gestures.
 */
private class ViewOccurrenceToken {
    private var initialized = false
    var lastInstance: CoverStyleView? = null
    var token: Any = Any()

    fun currentToken(view: CoverStyleView?): Any {
        if (!initialized || lastInstance !== view) {
            initialized = true
            lastInstance = view
            token = Any()
        }
        return token
    }
}

private val COVER_STYLES = listOf(CoverStyle.Flat, CoverStyle.Box3d, CoverStyle.Physical)

@Composable
private fun styleName(style: CoverStyle): String = when (style) {
    CoverStyle.Flat -> stringResource(R.string.cover283_style_flat)
    CoverStyle.Box3d -> stringResource(R.string.cover283_style_box3d)
    CoverStyle.Physical -> stringResource(R.string.cover283_style_physical)
}

@Composable
private fun styleDescription(style: CoverStyle): String = when (style) {
    CoverStyle.Flat -> stringResource(R.string.cover283_style_flat_desc)
    CoverStyle.Box3d -> stringResource(R.string.cover283_style_box3d_desc)
    CoverStyle.Physical -> stringResource(R.string.cover283_style_physical_desc)
}

@Composable
private fun failureMessage(failure: CoverStyleFailure?): String = when (failure) {
    CoverStyleFailure.Unavailable -> stringResource(R.string.cover283_failure_unavailable)
    CoverStyleFailure.Conflict -> stringResource(R.string.cover283_failure_conflict)
    CoverStyleFailure.Busy -> stringResource(R.string.cover283_failure_busy)
    CoverStyleFailure.Closed -> stringResource(R.string.cover283_failure_closed)
    CoverStyleFailure.Invalid -> stringResource(R.string.cover283_failure_invalid)
    CoverStyleFailure.Unknown, null -> stringResource(R.string.cover283_failure_unknown)
}
