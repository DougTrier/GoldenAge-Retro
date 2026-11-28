/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Content inside the existing owned, scrollable Play with dialog; all actions keep its exact rendering token. */
@Composable
internal fun ProviderPlayWithBody(theme: Theme, state: ProviderPlayWithState, rendered: Any,
    onPick: (Any, ProviderPlayOption) -> Unit, onAsk: (Any) -> Unit, onConfirm: (Any) -> Unit,
    onRead: (Any) -> Unit, onResolve: (Any) -> Unit) {
    when (state) {
        ProviderPlayWithState.Loading -> Copy(stringResource(R.string.play_with_loading), theme)
        is ProviderPlayWithState.Ready -> ProviderReady(theme, state, rendered, onPick)
        is ProviderPlayWithState.Review -> ProviderReview(theme, state, rendered, onAsk, onConfirm)
        is ProviderPlayWithState.Saving -> Copy(stringResource(R.string.play_with_saving, state.option.label), theme)
        is ProviderPlayWithState.Failed -> {
            Copy(stringResource(R.string.provider847_unknown), theme, color = ColorRole.ACCENT)
            OwnedAction(stringResource(R.string.provider847_resolve), theme, rendered) { onResolve(it) }
            OwnedAction(stringResource(R.string.play_with_retry), theme, rendered) { onRead(it) }
        }
        else -> {
            val text = when (state) {
                ProviderPlayWithState.Changed -> R.string.provider847_changed
                is ProviderPlayWithState.SavedNotSent -> R.string.provider847_saved
                else -> R.string.provider847_unreadable
            }
            Copy(stringResource(text), theme, color = ColorRole.ACCENT)
            if (state is ProviderPlayWithState.SavedNotSent) state.refusal?.let {
                Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            }
            OwnedAction(stringResource(R.string.play_with_retry), theme, rendered) { onRead(it) }
        }
    }
}

@Composable
private fun ProviderReady(theme: Theme, state: ProviderPlayWithState.Ready, rendered: Any,
    onPick: (Any, ProviderPlayOption) -> Unit) {
            Copy(stringResource(R.string.provider847_choose), theme, color = ColorRole.ACCENT)
            if (state.choices.options.isEmpty()) Copy(stringResource(R.string.launch_needs_system), theme)
            state.choices.options.filterNot { state.hideLocal &&
                it.view.target.locator is com.goldenageretro.persistence.providers.LocalGameLocator }.forEach { option ->
                if (option.available) OwnedAction(option.label, theme, rendered) { onPick(it, option) }
                else {
                    Copy(option.label, theme)
                    val reason = if (option.view.target.locator is com.goldenageretro.persistence.providers.LocalGameLocator)
                        R.string.mixed855_local_unavailable else if (option.choice == null)
                        R.string.provider847_elsewhere else R.string.provider847_missing
                    Copy(stringResource(reason), theme, MetricRole.CAPTION, ColorRole.MUTED)
                }
            }
}

@Composable
private fun ProviderReview(theme: Theme, state: ProviderPlayWithState.Review, rendered: Any,
    onAsk: (Any) -> Unit, onConfirm: (Any) -> Unit) {
            Copy(state.option.label, theme, color = ColorRole.ACCENT, weight = 600)
            Copy(stringResource(R.string.provider847_game), theme)
            OwnedAction(stringResource(if (state.ask) R.string.provider847_ask_on else R.string.provider847_ask_off),
                theme, rendered) { onAsk(it) }
            Copy(stringResource(R.string.provider847_note), theme, MetricRole.CAPTION, ColorRole.MUTED)
            OwnedAction(stringResource(R.string.provider847_confirm), theme, rendered, primary = true) { onConfirm(it) }
}
