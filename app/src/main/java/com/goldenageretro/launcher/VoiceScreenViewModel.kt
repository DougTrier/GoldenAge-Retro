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
import com.goldenageretro.hardware.ShownResults
import com.goldenageretro.hardware.VoiceChoice
import com.goldenageretro.hardware.VoiceChoiceState
import com.goldenageretro.persistence.SearchGame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Immutable UI state for [VoiceScreen], isolated in [VoiceScreenViewModel] for deterministic JVM testing. */
internal data class VoiceScreenUiState(
    val outcome: VoiceOutcome? = null,
    val games: List<SearchGame> = emptyList(),
    val voiceOn: Boolean = true,
    val holding: Boolean = false,
    val choice: VoiceChoiceState = VoiceChoiceState(),
    val restoring: Int = 0,
    val playWith: VoicePlayWith? = null,
    val coreAccess: VoiceCoreAccess? = null,
    val launchMessage: String? = null,
    val refusedFor: LocalOccurrence? = null,
    val focusReturn: VoiceFocusReturn? = null,
    val restoreTaken: LocalReturn? = null,
)

/**
 * State holder for [VoiceScreen].
 *
 * Keeps voice search results, spoken-choice capture state, modal sheet authority, and lifecycle cleanup transitions
 * out of Compose so they can be exercised cleanly in JVM unit tests.
 */
internal class VoiceScreenViewModel(initialVoiceOn: Boolean = true) : ViewModel() {
    private val mutable = MutableStateFlow(VoiceScreenUiState(voiceOn = initialVoiceOn))
    private var entryInitialized = true
    val state: StateFlow<VoiceScreenUiState> = mutable.asStateFlow()

    val current: VoiceScreenUiState get() = mutable.value

    fun syncEntryIfNeeded(voiceOn: Boolean) {
        if (entryInitialized) return
        entryInitialized = true
        mutable.value = VoiceScreenUiState(voiceOn = voiceOn)
    }

    fun resetForExit() {
        entryInitialized = false
        mutable.value = VoiceScreenUiState()
    }

    fun setVoiceOn(enabled: Boolean) {
        mutable.update { it.copy(voiceOn = enabled) }
    }

    fun setHolding(holding: Boolean) {
        mutable.update { it.copy(holding = holding) }
    }

    fun beginChoice(session: Long, shown: ShownResults?) {
        mutable.update { it.copy(choice = VoiceChoice.begin(it.choice, session, shown)) }
    }

    fun setChoice(next: VoiceChoiceState) {
        mutable.update { it.copy(choice = next) }
    }

    fun revokeChoice() {
        mutable.update { it.copy(choice = VoiceChoice.revoke(it.choice)) }
    }

    fun disconnectMicrophone() {
        mutable.update { it.copy(choice = VoiceChoice.revoke(it.choice), holding = false) }
    }

    fun bumpRestoring(): Int {
        var next = 0
        mutable.update {
            next = it.restoring + 1
            it.copy(restoring = next)
        }
        return next
    }

    fun onStopped() {
        mutable.update {
            it.copy(
                playWith = null,
                holding = false,
                choice = VoiceChoice.revoke(it.choice),
                restoring = it.restoring + 1,
            )
        }
    }

    fun onDisposed() {
        mutable.update { it.copy(coreAccess = null, playWith = null, holding = false) }
    }

    fun onRestoreApplied(origin: LocalReturn) {
        mutable.update {
            it.copy(
                holding = false,
                choice = VoiceChoice.revoke(it.choice),
                playWith = null,
                outcome = null,
                launchMessage = null,
                restoring = it.restoring + 1,
                restoreTaken = origin,
            )
        }
    }

    fun clearOutcomeForNonGameScope() {
        mutable.update { it.copy(outcome = null, launchMessage = null) }
    }

    fun publishSearch(newGames: List<SearchGame>, found: VoiceOutcome) {
        mutable.update {
            val clearLaunch = it.outcome != found
            it.copy(
                playWith = null,
                games = newGames,
                outcome = found,
                launchMessage = if (clearLaunch) null else it.launchMessage,
            )
        }
    }

    fun publishRestored(newGames: List<SearchGame>, found: VoiceOutcome) {
        mutable.update { it.copy(games = newGames, outcome = found, launchMessage = null) }
    }

    fun onScopeChanged() {
        mutable.update {
            it.copy(
                holding = false,
                choice = VoiceChoice.revoke(it.choice),
                outcome = null,
                playWith = null,
                launchMessage = null,
                restoring = it.restoring + 1,
            )
        }
    }

    fun onHeardSearch() {
        mutable.update { it.copy(playWith = null, restoring = it.restoring + 1) }
    }

    fun onHeardClose() {
        mutable.update { it.copy(playWith = null, outcome = null, launchMessage = null, restoring = it.restoring + 1) }
    }

    fun setPlayWith(sheet: VoicePlayWith?) {
        mutable.update { it.copy(playWith = sheet) }
    }

    fun openRoutesSheet(sheet: VoicePlayWith) {
        mutable.update { it.copy(holding = false, choice = VoiceChoice.revoke(it.choice), playWith = sheet) }
    }

    fun setCoreAccess(access: VoiceCoreAccess?) {
        mutable.update { it.copy(coreAccess = access) }
    }

    fun startCoreAccess(access: VoiceCoreAccess) {
        mutable.update { it.copy(playWith = null, coreAccess = access) }
    }

    fun clearPlayWithAndCoreAccess() {
        mutable.update { it.copy(coreAccess = null, playWith = null) }
    }

    fun setLaunchMessage(message: String?) {
        mutable.update { it.copy(launchMessage = message) }
    }

    fun setRefusedFor(occurrence: LocalOccurrence?) {
        mutable.update { it.copy(refusedFor = occurrence) }
    }

    fun setFocusReturn(request: VoiceFocusReturn?) {
        mutable.update { it.copy(focusReturn = request) }
    }

    fun inList(game: SearchGame): Boolean =
        (mutable.value.outcome as? VoiceOutcome.Results)?.all?.any { it.game.gameId == game.gameId } == true

    companion object {
        fun factory(initialVoiceOn: Boolean = true): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                requireNotNull(modelClass.cast(VoiceScreenViewModel(initialVoiceOn))) {
                    "Unsupported ViewModel class: ${modelClass.name}"
                }
        }
    }
}
