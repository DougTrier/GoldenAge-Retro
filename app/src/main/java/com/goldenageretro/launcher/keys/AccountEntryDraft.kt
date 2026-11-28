/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import androidx.compose.runtime.mutableStateOf

/** Page-owned transient entry. Its opaque cleanup ticket grants no credential, network or session authority. */
internal class AccountEntryDraft {
    private val name = AccountNameDraft()
    private val enteredSecret = mutableStateOf("")
    private var edit = Any()

    var user: String
        get() = name.value
        set(value) { edit = Any(); name.edit(value) }
    var secret: String
        get() = enteredSecret.value
        set(value) { edit = Any(); enteredSecret.value = value }

    fun restoreName(value: String) = name.restoreIfUntouched(value)

    fun canCheckStored(signedIn: Boolean): Boolean = name.canCheckStored(signedIn, secret.isNotEmpty())

    fun storedName(observedName: String?): String = observedName.orEmpty()

    fun requestedName(observedName: String?, useStored: Boolean): String =
        if (useStored) observedName.orEmpty() else user.trim()

    private class Cleanup(val edit: Any, var consumed: Boolean = false)

    fun captureEntry(): Any = Cleanup(edit)

    private fun consume(ticket: Any): Boolean {
        val pending = ticket as? Cleanup ?: return false
        val current = pending.edit === edit && !pending.consumed
        if (current) pending.consumed = true
        return current
    }

    fun acceptedEntry(ticket: Any): Boolean {
        if (!consume(ticket)) return false
        enteredSecret.value = ""
        return true
    }

    fun forgottenEntry(ticket: Any): Boolean {
        if (!consume(ticket)) return false
        name.edit("")
        enteredSecret.value = ""
        return true
    }
}
