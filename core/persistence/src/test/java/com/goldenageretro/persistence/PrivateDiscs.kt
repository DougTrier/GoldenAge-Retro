/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import java.util.Properties
import org.junit.Assume.assumeTrue

/**
 * The owner's own disc files a few tests read, read only, named only in a properties file outside Git (Doug,
 * 2026-11-26: "Hide the paths"), so the public source names no drive, folder or game. Gradle passes that file's place
 * as the `goldenage.privateDiscs` system property (`test-fixtures-private/private-discs.properties`, ignored by Git);
 * where it is missing, or a key is, the test is skipped as it always was on a machine without those files. Values
 * use forward slashes: a properties file reads a backslash as an escape.
 */
internal object PrivateDiscs {
    private val named: Properties? by lazy {
        System.getProperty("goldenage.privateDiscs")?.let(::File)?.takeIf { it.isFile }?.let { file ->
            Properties().also { properties -> file.reader(Charsets.UTF_8).use(properties::load) }
        }
    }

    /** The value named [key], skipping the test when it is not named on this machine. */
    fun value(key: String): String {
        val value = named?.getProperty(key)?.trim()
        assumeTrue("the owner's disc files are not named on this machine", !value.isNullOrEmpty())
        return checkNotNull(value)
    }

    /** The file named [key], skipping the test when it is not on this machine. */
    fun file(key: String): File = File(value(key)).also {
        assumeTrue("the owner's disc files are not on this machine", it.isFile)
    }
}
