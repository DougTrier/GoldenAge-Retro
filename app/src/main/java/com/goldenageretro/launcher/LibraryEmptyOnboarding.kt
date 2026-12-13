/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.launch.countInstalledEmulators
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Optional shell callback to launch the guided 5-step device setup wizard (INV-912). */
internal val LocalOpenDeviceSetup = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Guided 3-step first-run checklist displayed when the Library has no game folders yet.
 * Renders all 3 steps on both handheld landscape and narrow phone screens, dynamically surfaces
 * detected emulator counts, and keeps Step 1's [R.string.browser_add_folders] primary button
 * so navigation, focus, and accessibility contracts remain intact.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryEmptyOnboarding(
    theme: Theme,
    onOpenFolders: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenEmulators: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenDeviceSetup: (() -> Unit)? = LocalOpenDeviceSetup.current,
) {
    val context = LocalContext.current
    var detectedEmulators by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(context) {
        detectedEmulators = withContext(Dispatchers.IO) { countInstalledEmulators(context.applicationContext) }
    }
    val stepShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    // Allow for both the chosen caption size and Android's font scaling in the actual library pane.
    val captionScale = with(LocalDensity.current) { theme.metric(MetricRole.CAPTION).sp.toDp() / 15.dp }
    val emuBadge = detectedEmulators?.takeIf { it > 0 }?.let { count ->
        pluralStringResource(R.plurals.onboarding_emulators_detected, count, count)
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val wide = maxWidth >= 560.dp * captionScale.coerceAtLeast(1f)
        ManualGlassCard(theme, Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    ManualGlassBadge(
                        theme, stringResource(R.string.onboarding_badge), accent = true, maxLines = Int.MAX_VALUE,
                    )
                    Copy(stringResource(R.string.onboarding_title), theme, MetricRole.CAPTION, ColorRole.TEXT,
                        weight = 700)
                    if (onOpenDeviceSetup != null) {
                        Action(
                            stringResource(R.string.device_setup_title),
                            theme, primary = false, compact = true, action = onOpenDeviceSetup,
                        )
                    }
                }
                Copy(
                    stringResource(R.string.browser_empty), theme, MetricRole.CAPTION, ColorRole.MUTED,
                    scale = if (wide) 0.86f else 0.88f,
                )
                FlowRow(
                    Modifier.fillMaxWidth(),
                    maxItemsInEachRow = if (wide) 3 else 1,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OnboardingStepCard(theme, stepShape,
                        stringResource(R.string.onboarding_step1_title),
                        stringResource(R.string.onboarding_step1_body),
                        stringResource(R.string.browser_add_folders),
                        primary = true, modifier = Modifier.weight(1f), onAction = onOpenFolders)
                    OnboardingStepCard(theme, stepShape,
                        stringResource(R.string.onboarding_step2_title),
                        stringResource(R.string.onboarding_step2_body),
                        stringResource(R.string.onboarding_step2_action),
                        primary = false, badge = emuBadge, modifier = Modifier.weight(1f),
                        onAction = onOpenEmulators)
                    OnboardingStepCard(theme, stepShape,
                        stringResource(R.string.onboarding_step3_title),
                        stringResource(R.string.onboarding_step3_body),
                        stringResource(R.string.onboarding_step3_action),
                        primary = false, modifier = Modifier.weight(1f),
                        onAction = onOpenSettings)
                }
            }
        }
    }
}

@Composable
private fun OnboardingStepCard(
    theme: Theme,
    shape: androidx.compose.ui.graphics.Shape,
    title: String,
    body: String,
    actionLabel: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    badge: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val edge = theme.ink(if (primary) ColorRole.ACCENT else ColorRole.MUTED)
        .copy(alpha = if (primary) 0.55f else 0.28f)
    Column(modifier
        .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
        .border(1.dp, edge, shape)
        .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Copy(title, theme, MetricRole.CAPTION, if (primary) ColorRole.ACCENT else ColorRole.FOCUS, weight = 700)
            if (badge != null) {
                Copy(badge, theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700, scale = 0.80f)
            }
        }
        if (onAction != null) {
            Action(actionLabel, theme, primary = primary, compact = true, action = onAction)
        }
        Copy(body, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.84f)
    }
}
