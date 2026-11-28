/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import org.junit.Assume.assumeTrue
import java.io.File
import java.net.Socket

/**
 * The disposable Samba the SMB tests run against (local-only/test-workspaces/smb/start-samba.sh): 127.0.0.1:4445, user
 * gatest, with a login generated on this machine and kept only in its Git-ignored credentials file. A test that needs it
 * is skipped, never passed, where it is absent.
 */
internal object TestSamba {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val login = File(root, "local-only/test-workspaces/smb/credentials.txt")
    private const val FIELD = "password"

    /** Skips the calling test unless the server is running and its login is on this machine. */
    fun assumeUp() {
        assumeTrue("no test login", login.isFile)
        assumeTrue("test Samba not running", try { Socket("127.0.0.1", 4445).use { true } } catch (_: Exception) { false })
    }

    /** The generated login's value; call only after [assumeUp]. */
    fun secret(): String = login.readLines().first { it.substringBefore('=') == FIELD }.substringAfter('=')
}
