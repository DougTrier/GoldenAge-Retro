/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-715 (baseline 1095): whatever one File Transfer connection meets ends that connection only. A pool thread has no
 * handler, so an error escaping it would end the launcher while File Transfer is open.
 */
class TransferConnection1095Test {
    private fun contained(failure: Throwable) {
        var ended = false
        connection({ throw failure }) { ended = true }
        assertTrue("the connection was ended after ${failure.javaClass.simpleName}", ended)
    }

    @Test fun aStackOverflowEndsOnlyItsConnection() = contained(StackOverflowError("deep"))

    @Test fun runningOutOfMemoryEndsOnlyItsConnection() = contained(OutOfMemoryError("large"))

    @Test fun aStoreFaultEndsOnlyItsConnection() = contained(IllegalStateException("store"))

    @Test fun bothLocalNetworkServersRunTheirConnectionsThroughIt() {
        val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        for (server in listOf("transfer/TransferServer.kt", "share/NearbyServer.kt")) {
            val text = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/$server").readText()
            assertTrue("$server runs each connection through connection()", "pool.execute { connection({ serve(client) })" in text)
        }
    }

    @Test fun aNormalConnectionIsEndedToo() {
        var served = false
        var ended = false
        connection({ served = true }) { ended = true }
        assertTrue(served && ended)
    }
}
