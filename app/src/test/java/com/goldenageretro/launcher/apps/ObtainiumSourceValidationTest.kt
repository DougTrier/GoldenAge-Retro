/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The user-supplied source handed to another app (baseline 257's deferred forced-red cases; IMP-17.03, baseline 493).
 * [ObtainiumBridge.validSource] is the only gate between a typed or pasted address and Obtainium's Add action, so every
 * hostile shape is refused here, and the ordinary addresses it exists for still pass.
 */
class ObtainiumSourceValidationTest {
    private fun refused(source: String, why: String) =
        assertFalse("$why must be refused: ${source.take(80)}", ObtainiumBridge.validSource(source))

    private fun accepted(source: String) =
        assertTrue("an ordinary HTTPS source must pass: $source", ObtainiumBridge.validSource(source))

    @Test fun ordinaryHttpsSourcesPass() {
        accepted("https://github.com/ImranR98/Obtainium")
        accepted("https://f-droid.org/packages/org.ppsspp.ppsspp/")
        accepted("HTTPS://GitLab.com/group/project/-/releases?per_page=5&sort=desc")
        accepted("https://example.com/path%20with%20spaces/%E6%97%A5")
        accepted("https://example.com:8443/a")
    }

    @Test fun emptyAndOversizedSourcesAreRefused() {
        refused("", "an empty source")
        val longest = "https://example.com/" + "a".repeat(ObtainiumBridge.MAX_URL_LENGTH - "https://example.com/".length)
        accepted(longest)
        refused(longest + "a", "a source over ${ObtainiumBridge.MAX_URL_LENGTH} characters")
        refused("https://example.com/" + "a".repeat(100_000), "a very long source")
    }

    @Test fun anythingButHttpsIsRefused() {
        for (source in listOf("http://example.com/app", "ftp://example.com/app", "file:///sdcard/app.apk",
            "content://com.goldenageretro.launcher.ownedfolders/x", "javascript:alert(1)", "intent://x#Intent;end",
            "//example.com/app", "example.com/app", "https:example.com/app", "https:/example.com", "https:///path",
            "httpss://example.com", "https ://example.com")) {
            refused(source, "a non-HTTPS or hostless source")
        }
    }

    @Test fun userInfoIsRefusedInEveryShape() {
        // A two-letter password keeps the shape (user:password@) without resembling a credential to check_secrets.
        for (source in listOf("https://user@example.com/", "https://user:pw@example.com/",
            "https://github.com@evil.example/", "https://:@example.com/", "https://%40@example.com/")) {
            refused(source, "user-info")
        }
    }

    @Test fun fragmentsAreRefusedEvenEmptyOnes() {
        refused("https://example.com/#frag", "a fragment")
        refused("https://example.com/#", "an empty fragment")
        refused("https://example.com/a?b=c#obtainium", "a fragment after a query")
    }

    @Test fun controlWhitespaceAndBackslashAreRefused() {
        for (c in listOf('\r', '\n', '\t', ' ', '\u0000', '\u0007', '\u001b', '\u007f', '\u0085', '\u00a0', '\u2028',
            '\u2029', '\u3000', '\\')) {
            refused("https://example.com/a${c}b", "character U+%04X".format(c.code))
        }
        refused("https://example.com/\r\nX-Injected: 1", "a CR/LF header injection")
        refused(" https://example.com/", "a leading space (never trimmed)")
        refused("https://example.com/ ", "a trailing space (never trimmed)")
        refused("https://evil.example\\@github.com/", "a backslash authority trick")
    }

    @Test fun nestedObtainiumActionsAreRefusedHoweverEncoded() {
        for (source in listOf(
            "https://example.com/?u=obtainium://add?url=https://evil.example",
            "https://example.com/?u=OBTAINIUM://app/%7B%22id%22%7D",
            "https://example.com/?u=obtainium%3a%2f%2fadd",
            "https://example.com/?u=obtainium%3A%2F%2Fadd",
            "https://example.com/?u=obtainium%253a%252f%252fadd",
            "https://example.com/?u=obtainium%25253A",
            "https://example.com/?u=obt%61inium%3a",
            "https://example.com/?u=%6F%62%74%61%69%6E%69%75%6D%3A",
            "https://example.com/?u=%256Fbtainium%253A",
            "https://example.com/obtainium:",
        )) {
            refused(source, "a nested Obtainium action")
        }
        // Naming the project is not an action.
        accepted("https://github.com/ImranR98/Obtainium/releases")
        accepted("https://example.com/?q=obtainium")
        accepted("https://example.com/?q=obtainium%2Fdocs")
    }

    @Test fun malformedEscapesAreRefusedWithoutThrowing() {
        for (source in listOf("https://example.com/%", "https://example.com/%zz", "https://example.com/a%2",
            "https://example.com/?u=obtainium%3", "https://example.com/?u=obtainium%%3a", "https://example.com/%%%%")) {
            refused(source, "a malformed percent escape")
        }
    }

    @Test fun nonAsciiLookalikesAndInvisibleCharactersAreRefused() {
        for (source in listOf(
            "https://g\u0456thub.com/ImranR98/Obtainium",          // Cyrillic \u0456 in the host
            "https://github.com/ImranR98/\u041Ebtainium",          // Cyrillic \u041E in the path
            "htt\u0440s://github.com/ImranR98/Obtainium",          // Cyrillic \u0440 in the scheme
            "https://github.com/ImranR98/Obtainium\u200B",
            "https://example.com/\u202Ekpa.exe",
            "https://example.com/\u2066x\u2069",
            "https://example.com/\uFEFF",
            "https://example.com/obtainium\uFF1A",              // fullwidth colon
            "https://exam\u00ADple.com/",                       // soft hyphen
            "https://example.com/\u65E5\u672C",
            "https://xn--80ak6aa92e.com/\u0430",
        )) {
            refused(source, "a non-ASCII or invisible character")
        }
        accepted("https://xn--80ak6aa92e.com/")
    }
}
