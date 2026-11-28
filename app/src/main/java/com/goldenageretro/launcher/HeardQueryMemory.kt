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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

/**
 * Library395, INV-21/162: only the heard presentation query survives configuration recreation, in memory.
 * No saved-state handle, Context, recognizer session, pending action or result list is retained. A finished owner
 * clears the words; process death cannot restore them. Explicit Clear writes the same state to null.
 */
internal class HeardQueryMemory : ViewModel() {
    val words = mutableStateOf<String?>(null)

    override fun onCleared() { words.value = null }
}

/** The real Library's Activity owner, independent of a storage ContextWrapper; other hosts remain composition-local. */
@Composable
internal fun rememberHeardQueryMemory(): HeardQueryMemory {
    val owner = LocalLifecycleOwner.current as? ViewModelStoreOwner
    return remember(owner) {
        if (owner == null) HeardQueryMemory()
        else ViewModelProvider(owner, viewModelFactory { initializer { HeardQueryMemory() } })[HeardQueryMemory::class.java]
    }
}
