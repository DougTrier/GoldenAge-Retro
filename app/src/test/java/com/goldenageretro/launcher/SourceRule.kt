/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.io.File

/**
 * The one way a test reads the project's own files instead of running code (INV-860), and it says which of the two
 * allowed kinds it is. A behaviour is proved by running it; a file's text proves only what the file says.
 *
 * - [structural]: a rule about what the code or resources are made of, which reading them proves: no wall clock in a
 *   timer, every Android settings launch through one helper, the words a screen uses, a manifest attribute.
 * - [wiring]: a check of how a screen or service is put together that cannot yet run in a JVM test. It names the change
 *   that will let a behaviour test replace it, and stays only until then.
 *
 * `SourceRulesTest` fails on any test that reads the project's source another way.
 */
internal object SourceRule {
    /** [path]'s text, for a structural [rule]. */
    fun structural(path: String, rule: String): String = read(path, rule)

    /** [path]'s text, for a wiring check kept [until] a behaviour test can replace it. */
    fun wiring(path: String, until: String): String = read(path, until)

    /** The folder at [path], for a structural [rule] over the files in it. */
    fun directory(path: String, rule: String): File {
        require(rule.isNotBlank()) { "a source rule says what it checks" }
        return File(path)
    }

    private fun read(path: String, why: String): String {
        require(why.isNotBlank()) { "a source rule says what it checks" }
        return File(path).readText()
    }
}
