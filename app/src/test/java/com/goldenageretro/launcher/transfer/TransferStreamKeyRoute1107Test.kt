/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-767: a stream key is taken only by a paired session with its CSRF header, never by an unpaired request; the page
 * sends it once in a POST body, as a password field it clears, and never puts it in an address. A JVM source check, as
 * [TransferConnection1095Test]'s is. Lesson from CVE-2026-9215 (a router admin page with no per-session anti-forgery
 * token let other pages change its settings).
 */
class TransferStreamKeyRoute1107Test {
    private val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

    private fun source(name: String) = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/transfer/$name").readText()

    @Test fun theKeyRouteIsBehindPairingAndItsCsrfHeader() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val server = source("TransferServer.kt")
        val open = server.substringAfter("private fun route(").substringBefore("private fun authorized(")
        val paired = server.substringAfter("private fun authorized(").substringBefore("private fun pair(")
        assertFalse("an unpaired request never reaches the key route", "/stream-key" in open)
        assertTrue("the paired route takes it", "\"POST /stream-key\" -> streamKeys.receive(request.json())" in paired)
        assertTrue("after the CSRF check", paired.indexOf("gate.authorized(") < paired.indexOf("/stream-key"))
    }

    @Test fun theComputerLeavesNewDestinationsForTheHandheldToChoose() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val keys = source("TransferStreamKeys.kt")
        val store = java.io.File(root,
            "app/src/main/java/com/goldenageretro/launcher/capture/StreamDestinations.kt").readText()
        val update = store.substringAfter("suspend fun saveFromComputer(").substringBefore("private suspend fun addLocked(")
        assertTrue("the paired route uses the store's complete request", "store.saveFromComputer(service, server, key)" in keys)
        assertTrue("new PC destination defaults off",
            "StreamDestination(UUID.randomUUID(), service, server, selected = false)" in update)
        assertTrue("lookup and either key write share the destination command lock",
            update.indexOf("COMMANDS.withLock {") in 0 until update.indexOf("val current = stored()") &&
                "saveKey(existing, secret)" in update && "addLocked(current, destination, secret)" in update)
    }

    @Test fun thePageSendsTheKeyOnceInABodyAndClearsIt() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val page = TransferPage.HTML + TransferPage.SCRIPT
        assertTrue("a password field", "id=\"streamKey\" type=\"password\"" in page)
        assertTrue("sent in a POST body", "json('POST', '/stream-key', value)" in page)
        assertFalse("never in an address", "/stream-key?" in page)
        assertTrue("cleared once kept", "el('streamKey').value = ''" in page)
    }
}
