/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import java.io.File

/**
 * This module's copy of the app's test helper of the same name (INV-860): the one way a test reads the project's own
 * files, for a structural rule about what the code is made of. Modules do not share test sources, so each that needs
 * it keeps this small copy; `SourceRulesTest` in the app checks every module.
 */
internal object SourceRule {
    /** The folder at [path], for a structural [rule] over the files in it. */
    fun directory(path: String, rule: String): File {
        require(rule.isNotBlank()) { "a source rule says what it checks" }
        return File(path)
    }
}
