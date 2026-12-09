/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Immutable screen state for [RandomGamePanel], isolating exclusion read/write readiness,
 * recovery modal selection, and picked-game preview state from the cabinet Compose tree.
 */
internal data class RandomGameUiState(
    val pendingExclusionWrites: Int = 0,
    val recovery: ReelGame? = null,
    val viewing: LibraryGamePreview? = null,
    val exclusionsReady: Boolean = false,
    val exclusionsWarning: Boolean = false,
    val exclusionsAttempt: Int = 0,
) {
    val canSpinExclusions: Boolean get() = exclusionsReady && pendingExclusionWrites == 0
}

/**
 * State holder for [RandomGamePanel].
 *
 * Manages exclusion read/write tracking and recovery/preview modal state behind immutable [RandomGameUiState]
 * snapshots so random-game screen transitions can be unit-tested directly on the JVM.
 */
internal class RandomGameViewModel : ViewModel() {
    private val mutable = MutableStateFlow(RandomGameUiState())
    val state: StateFlow<RandomGameUiState> = mutable.asStateFlow()
    val current: RandomGameUiState get() = mutable.value

    fun onExclusionsLoaded(readable: Boolean) {
        mutable.update { it.copy(exclusionsWarning = !readable, exclusionsReady = true) }
    }

    fun recheckExclusions() {
        mutable.update { it.copy(exclusionsAttempt = it.exclusionsAttempt + 1) }
    }

    fun beginExclusionWrite() {
        mutable.update { it.copy(pendingExclusionWrites = it.pendingExclusionWrites + 1) }
    }

    fun finishExclusionWrite(saved: Boolean) {
        mutable.update {
            it.copy(
                pendingExclusionWrites = (it.pendingExclusionWrites - 1).coerceAtLeast(0),
                exclusionsWarning = !saved,
            )
        }
    }

    fun onSpinBegun() {
        mutable.update { it.copy(recovery = null) }
    }

    fun showRecovery(game: ReelGame?) {
        mutable.update { it.copy(recovery = game) }
    }

    fun openViewing(preview: LibraryGamePreview) {
        mutable.update { it.copy(recovery = null, viewing = preview) }
    }

    fun closeViewing() {
        mutable.update { it.copy(viewing = null) }
    }

    fun onReattachHostState() {
        mutable.update { it.copy(exclusionsReady = false) }
    }

    fun resetForExit() {
        mutable.value = RandomGameUiState()
    }

    companion object {
        val factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                requireNotNull(modelClass.cast(RandomGameViewModel())) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
        }
    }
}
