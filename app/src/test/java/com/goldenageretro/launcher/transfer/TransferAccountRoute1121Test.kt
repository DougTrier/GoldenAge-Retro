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
 * INV-795: an account is taken only by a paired session with its CSRF header, never by an unpaired request; the page
 * sends it once in a POST body from a password field it clears, and never puts it in an address. A JVM source check, as
 * [TransferStreamKeyRoute1107Test]'s is (CVE-2026-9215: a router admin page with no per-session anti-forgery token let
 * other pages change its settings).
 */
class TransferAccountRoute1121Test {
    private val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

    private fun source(name: String) = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/transfer/$name").readText()

    @Test fun theAccountRouteIsBehindPairingAndItsCsrfHeader1121() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val server = source("TransferServer.kt")
        val open = server.substringAfter("private fun route(").substringBefore("private fun authorized(")
        val paired = server.substringAfter("private fun authorized(").substringBefore("private fun pair(")
        assertFalse("an unpaired request never reaches the account route", "/account" in open)
        assertTrue("the paired route takes it", "\"POST /account\" -> accounts.receive(request.json())" in paired)
        assertTrue("after the CSRF check", paired.indexOf("gate.authorized(") < paired.indexOf("/account"))
    }

    @Test fun thePageSendsTheAccountOnceInABodyAndClearsIt1121() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val page = TransferPage.HTML + TransferPage.SCRIPT
        assertTrue("a password field", "id=\"accountSecret\" type=\"password\"" in page)
        assertTrue("no autofill", "id=\"accountSecret\" type=\"password\" maxlength=\"512\" placeholder=\"Web API key\" aria-label=\"Web API key\" autocomplete=\"off\"" in page)
        assertTrue("sent in a POST body", "json('POST', '/account', value)" in page)
        assertFalse("never in an address", "/account?" in page)
        assertTrue("cleared once kept", "el('accountSecret').value = ''" in page)
        assertTrue("shown only when the person asks", "el('accountSecret').type = hidden ? 'text' : 'password'" in page)
    }
}
