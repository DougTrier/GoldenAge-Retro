/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

/** A foreground preview only; none of these selections writes the native wall preference. */
internal enum class ThemeCompanionScene(val key: String) {
    DEFAULT("default"), RESTING("resting"), WALL("wall");

    fun wall(saved: Boolean): Boolean = when (this) {
        DEFAULT -> saved
        RESTING -> false
        WALL -> true
    }
}

internal data class ThemeCompanionCommand(val source: String, val turn: Long, val scene: ThemeCompanionScene)

/** Main-thread native presence, independently of whether the wall's current content may be recorded. */
internal class ThemeCompanionPreview(private val snapshot: () -> ThemeContextSnapshot?,
    private val publish: (ThemeContextSnapshot) -> Unit) {
    private var owner: Any? = null
    var scene by mutableStateOf(ThemeCompanionScene.DEFAULT)
        private set
    var epoch by mutableLongStateOf(0)
        private set
    var present by mutableStateOf(false)
        private set

    fun reset() { owner = null; scene = ThemeCompanionScene.DEFAULT; present = false; epoch++ }

    fun producer(): Producer {
        val next = Any()
        owner = next
        presence(next, false)
        return Producer(next)
    }

    fun select(before: ThemeContextSnapshot, next: ThemeCompanionScene): Boolean {
        if (!before.companionAvailable) return false
        if (before.companion != next) change(before, next, true)
        return true
    }

    private fun presence(candidate: Any, available: Boolean) {
        if (owner !== candidate) return
        val before = snapshot() ?: return
        if (before.companionAvailable != available) {
            change(before, if (available) before.companion else ThemeCompanionScene.DEFAULT, available)
        }
    }

    private fun change(before: ThemeContextSnapshot, next: ThemeCompanionScene, available: Boolean) {
        if (before.companion != next) {
            ThemeViewSources.registry.retire(ScreenScope.COMPANION)
            epoch++
        }
        publish(before.copy(turn = before.turn + 1, companion = next, companionAvailable = available))
        scene = next
        present = available
    }

    inner class Producer internal constructor(private val identity: Any) : AutoCloseable {
        fun publish(available: Boolean) { presence(identity, available) }
        override fun close() {
            if (owner === identity) { presence(identity, false); owner = null }
        }
    }
}
