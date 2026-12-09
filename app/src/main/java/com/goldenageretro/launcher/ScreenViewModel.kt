/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner

/**
 * Obtains a [ViewModel] backed by the host [ViewModelStoreOwner] (surviving configuration changes and receiving
 * [ViewModel.onCleared] on host destruction), with a safe fallback when rendered outside an Activity/store owner.
 *
 * [onAttach] runs synchronously when the ViewModel is first obtained for `(owner, key)` (for example, to bind
 * frame-1 entry flags after a prior non-configuration exit). When [resetOnExit] is supplied and the composable
 * leaves composition while the host Activity is NOT undergoing a configuration change, [resetOnExit] resets
 * ephemeral screen state so reopening the screen starts fresh while rotation and fold/unfold preserve state.
 */
@Composable
internal fun <T : ViewModel> rememberScreenViewModel(
    modelClass: Class<T>,
    factory: () -> ViewModelProvider.Factory,
    key: String? = null,
    attachKey: Any? = null,
    onAttach: ((T) -> Unit)? = null,
    resetOnExit: ((T) -> Unit)? = null,
): T {
    val activity = LocalActivity.current
    val owner = activity as? ViewModelStoreOwner
    val vm = remember(owner, key, attachKey) {
        val built = if (owner != null) {
            val provider = ViewModelProvider(owner, factory())
            if (key != null) provider.get(key, modelClass) else provider[modelClass]
        } else {
            factory().create(modelClass)
        }
        onAttach?.invoke(built)
        built
    }
    DisposableEffect(owner, vm) {
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                resetOnExit?.invoke(vm)
            }
        }
    }
    return vm
}
