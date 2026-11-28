/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.NARROW
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.Pane
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.WrapRow
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.primaryFocus
import com.goldenageretro.launcher.tight
import com.goldenageretro.launcher.storage.StorageColumns873
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme

/** Page state belongs to the caller, so selecting a compact view never disposes an unfinished account entry. */
@Composable
internal fun AccountPageLayout(theme: Theme, title: String, detailsTitle: String,
    entry: AccountEntry875, actions: @Composable () -> Unit,
    details: @Composable ColumnScope.() -> Unit) {
    var showingDetails by rememberSaveable { mutableStateOf(false) }
    val gap = theme.metric(MetricRole.GAP).dp
    val fields: @Composable ColumnScope.() -> Unit = { entry.fields() }
    val account: @Composable ColumnScope.() -> Unit = { entry.information(); fields(); entry.feedback() }
    val (shownTitle, shownContent, switchLabel) = if (showingDetails) {
        Triple(detailsTitle, details, stringResource(R.string.account_view_account))
    } else Triple(title, account, detailsTitle)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= (theme.metric(MetricRole.ACTION) * WIDE_ACTIONS875).dp &&
            LocalDensity.current.fontScale <= NORMAL_TEXT875) {
            WideAccount875(theme, title, detailsTitle, entry, actions, details)
        } else if (maxWidth >= NARROW) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Pane(theme, title, Modifier.weight(1f).fillMaxSize(), scroll = false) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight()), content = account)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(theme.tight())) { actions() }
                }
                Pane(theme, detailsTitle, Modifier.weight(1f).fillMaxSize(), content = details)
            }
        } else {
            val headingEntry = Modifier.accountHeadingEntry(theme)
            CompositionLocalProvider(LocalPrimary provides null) {
                Column(Modifier.fillMaxSize().focusGroup(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    // The heading scrolls too: a short viewport must still reveal a whole input field.
                    Pane(theme, shownTitle, Modifier.weight(1f).fillMaxWidth(), scrollTitle = true,
                        titleModifier = headingEntry, content = shownContent)
                    WrapRow(theme.tight(), theme.tight(), Modifier.fillMaxWidth()) {
                        if (!showingDetails) actions()
                        Action(switchLabel, theme) {
                            showingDetails = !showingDetails
                        }
                    }
                }
            }
        }
    }
}

private const val WIDE_ACTIONS875 = 12
private const val NORMAL_TEXT875 = 1.1f

/** The existing compact primary-entry protocol reveals the heading before a user traverses its fields. */
@Composable
private fun Modifier.accountHeadingEntry(theme: Theme): Modifier {
    var focused by remember { mutableStateOf(false) }
    val outline = theme.metric(MetricRole.OUTLINE).dp
    return this.primaryFocus(LocalPrimary.current).onFocusChanged { focused = it.isFocused }
        .focusable().semantics(mergeDescendants = true) { }
        .then(if (focused) Modifier.border(outline, theme.ink(ColorRole.FOCUS),
            RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)) else Modifier)
        .padding(outline)
}

/** Ordinary wide pages use the full control height; the compact branch above keeps its original ordering. */
@Composable
private fun WideAccount875(theme: Theme, title: String, detailsTitle: String, entry: AccountEntry875,
    actions: @Composable () -> Unit, details: @Composable ColumnScope.() -> Unit) {
    val fields: @Composable ColumnScope.() -> Unit = { entry.fields() }
    StorageColumns873(theme, glass = true, information = {
        Column(verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            Copy(title, theme, MetricRole.TITLE, ColorRole.ACCENT)
            entry.information()
            entry.feedback()
            Copy(detailsTitle, theme, MetricRole.HEAD)
            details()
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(theme.tight()), content = fields)
        WrapRow(theme.tight(), theme.tight(), Modifier.fillMaxWidth()) { actions() }
    }
}
