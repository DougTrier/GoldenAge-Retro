/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

/** Pure native metadata plan; only Appearance owns the lock, journal and atomic publication. */
internal object ThemeLookNaming {
    const val MAX_NAME_LENGTH = 48
    const val MAX_NAMED = 20

    fun acceptedName(value: String?): String? = value?.takeIf {
        it.isNotBlank() && it == it.trim() && it.length <= MAX_NAME_LENGTH && it.none(Char::isISOControl) &&
            completeText(it)
    }

    /** Retains native trimming/truncation, but never publishes half of a supplementary character. */
    fun nativeName(value: String): String? {
        val clean = value.trim()
        var end = minOf(clean.length, MAX_NAME_LENGTH)
        if (end in 1 until clean.length && Character.isHighSurrogate(clean[end - 1]) &&
            Character.isLowSurrogate(clean[end])) end--
        return clean.substring(0, end).takeIf { it.isNotEmpty() && completeText(it) }
    }

    private fun completeText(value: String): Boolean = value.codePoints().noneMatch {
        it in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code
    }

    fun plan(command: ThemeWorkspaceCommand, state: ThemeWorkspaceState,
        choice: ThemeLookChoice?): ThemeNamePlan {
        val name = acceptedName(command.value)
        val existing = state.named.firstOrNull { it.name == name }
        val refusal = when {
            command.action != "name" || name == null -> "refused"
            !state.savedLooksAvailable -> "namesUnavailable"
            command.key == "look" && existing != null -> "nameExists"
            command.key == "look" && state.named.size >= MAX_NAMED -> "namesFull"
            command.key != "look" && (choice !is ThemeLookChoice.Saved ||
                choice.snapshot != existing || choice.snapshot.name != name) -> "conflict"
            else -> null
        }
        return if (refusal != null) ThemeNamePlan(null, refusal) else {
            val snapshot = NamedLook(checkNotNull(name), state.revision, state.look)
            ThemeNamePlan(listOf(snapshot) + state.named.filterNot { it.name == name }, "")
        }
    }
}

internal data class ThemeNamePlan(val names: List<NamedLook>?, val refusal: String)
