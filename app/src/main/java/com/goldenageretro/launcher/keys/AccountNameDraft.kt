/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Nonsecret name, serialized by its page owner; unrelated to the protected account key. */
internal class AccountNameDraft {
    private var edited = false
    var value by mutableStateOf("")
        private set

    /** An explicit clear or equal-value edit also supersedes the initial read. */
    fun edit(value: String) {
        edited = true
        this.value = value
    }

    /** A late read can initialize an untouched name, never erase this page's unfinished entry. */
    fun restoreIfUntouched(value: String) {
        if (!edited) this.value = value
    }

    /** Startup may check an existing account, never submit unfinished replacement fields. */
    fun canCheckStored(signedIn: Boolean, hasTypedKey: Boolean): Boolean = signedIn && !edited && !hasTypedKey
}
