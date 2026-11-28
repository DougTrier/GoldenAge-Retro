/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.AndroidBbs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-17.03, baseline 493: whatever another app attaches to an explicit start of the exported MainActivity, it becomes
 * one of three navigation results and nothing else. The extras stand in for an Intent's: [read] answers a key the way
 * Intent.getStringExtra does (a value of any other type reads as null) and records every key asked for.
 */
class IncomingNavigationTest {
    private val main = "android.intent.action.MAIN"
    private val launcher = setOf("android.intent.category.LAUNCHER")
    private val home = setOf("android.intent.category.HOME", "android.intent.category.DEFAULT")

    private class Extras(private val values: Map<String, Any?>) {
        val asked = mutableListOf<String>()
        fun read(key: String): String? {
            asked += key
            return values[key] as? String
        }
    }

    private fun navigate(extras: Extras, action: String? = main, categories: Set<String> = launcher,
        roleHeld: Boolean = false) = incomingNavigation(roleHeld, action, categories, extras::read)

    /** Every key a hostile caller might hope is read, with every type it might hope confuses the reader. */
    private val hostile: Map<String, Any?> = mapOf(
        "command" to "wipe", "turn_on" to true, "dial" to "friend", "vault_unlock" to true,
        "android.intent.extra.TEXT" to "../../../etc/passwd", "android.intent.extra.STREAM" to "content://evil/x",
        "android.intent.extra.INTENT" to "#Intent;component=com.goldenageretro.launcher/.ScanService;end",
        "com.goldenageretro.bbs.TURN_ON" to "bbs", "com.goldenageretro.bbs.DIAL" to "bbs",
        "huge" to "x".repeat(1_000_000), "bytes" to ByteArray(4096), "number" to 7, "nested" to mapOf("a" to "b"),
        "" to "bbs", "null" to null,
    )

    @Test fun theBbsNoticeOpensTheBbsPageAndNothingElse() {
        val extras = Extras(mapOf(AndroidBbs.EXTRA_OPEN to AndroidBbs.OPEN_BBS))
        assertEquals(IncomingNavigation.OpenBbsPage(ordinaryStart = true), navigate(extras))
        assertEquals("only the notice's own key is ever read", listOf(AndroidBbs.EXTRA_OPEN), extras.asked)
    }

    @Test fun hostileExtrasWithoutTheNoticeKeyNavigateNowhere() {
        val extras = Extras(hostile)
        assertEquals(IncomingNavigation.Ordinary(ordinaryStart = true, iconStart = true), navigate(extras))
        assertEquals("no unknown key is ever asked for", listOf(AndroidBbs.EXTRA_OPEN), extras.asked)
    }

    @Test fun hostileExtrasBesideTheNoticeKeyStillOnlyOpenThePage() {
        val extras = Extras(hostile + (AndroidBbs.EXTRA_OPEN to AndroidBbs.OPEN_BBS))
        assertEquals(IncomingNavigation.OpenBbsPage(ordinaryStart = true), navigate(extras))
        assertEquals(listOf(AndroidBbs.EXTRA_OPEN), extras.asked)
    }

    @Test fun theNoticeKeyCarryingAnythingButItsOneValueIsNoNavigation() {
        val junk: List<Any?> = listOf(null, "", "BBS", " bbs", "bbs ", "bbs\u0000", "bbs;turn_on", "turn_on", "dial",
            "library", "home", "bbs\u200B", "\uFF42\uFF42\uFF53", "x".repeat(1_000_000), 1, true,
            ByteArray(3) { 'b'.code.toByte() }, charArrayOf('b', 'b', 's'), listOf("bbs"))
        for (value in junk) {
            val extras = Extras(hostile + (AndroidBbs.EXTRA_OPEN to value))
            assertEquals("EXTRA_OPEN = ${value?.let { it::class.simpleName }}", IncomingNavigation.Ordinary(true, true),
                navigate(extras))
        }
    }

    @Test fun anUnreadableBundleIsNoNavigationRatherThanACrash() {
        val result = incomingNavigation(false, main, launcher) { throw IllegalStateException("BadParcelableException") }
        assertEquals(IncomingNavigation.Ordinary(ordinaryStart = true, iconStart = true), result)
    }

    @Test fun onlyNoActionOrMainMayPlaceTheMainDisplay() {
        assertEquals(IncomingNavigation.Ordinary(true), navigate(Extras(hostile), action = null, categories = emptySet()))
        for (action in listOf("android.intent.action.VIEW", "android.intent.action.SEND", "", "MAIN",
            "com.goldenageretro.launcher.action.RESTORE", "android.intent.action.MAIN ")) {
            assertEquals(action, IncomingNavigation.Ordinary(false), navigate(Extras(hostile), action = action))
            assertEquals(action, IncomingNavigation.OpenBbsPage(false),
                navigate(Extras(mapOf(AndroidBbs.EXTRA_OPEN to AndroidBbs.OPEN_BBS)), action = action))
        }
    }

    @Test fun homeNeedsTheActualRoleAndThenReadsNoExtraAtAll() {
        val held = Extras(hostile + (AndroidBbs.EXTRA_OPEN to AndroidBbs.OPEN_BBS))
        assertEquals(IncomingNavigation.Home, navigate(held, categories = home, roleHeld = true))
        assertTrue("a Home return reads no extra", held.asked.isEmpty())
        // Headers alone never confer Home; without the role the same arrival is at most the notice's page.
        val notHeld = Extras(hostile + (AndroidBbs.EXTRA_OPEN to AndroidBbs.OPEN_BBS))
        assertEquals(IncomingNavigation.OpenBbsPage(true), navigate(notHeld, categories = home, roleHeld = false))
        assertEquals(IncomingNavigation.Ordinary(false),
            navigate(Extras(hostile), action = "android.intent.action.VIEW", categories = home, roleHeld = true))
    }

    @Test fun theResultSetIsClosed() {
        // An exhaustive `when` with no else: a fourth kind of result (an action) stops this test compiling until it is
        // reviewed here.
        fun kind(result: IncomingNavigation): String = when (result) {
            IncomingNavigation.Home -> "Home"
            is IncomingNavigation.OpenBbsPage -> "BbsPage"
            is IncomingNavigation.Ordinary -> "Ordinary"
        }
        assertEquals(listOf("Home", "BbsPage", "Ordinary"), listOf(IncomingNavigation.Home,
            IncomingNavigation.OpenBbsPage(true), IncomingNavigation.Ordinary(true)).map(::kind))
    }
}
