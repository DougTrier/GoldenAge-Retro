/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure native Android game catalog (baseline 293; INV-02/07/09/17/27/191). Each case writes the launcher entries
 * one observation would supply and states, independently of the implementation, the exact package/profile groups,
 * their sorted targets, the presentation title and the rejected count. Pure JVM fixtures, not device proof.
 */
class AndroidGameCatalogTest {
    /** One expected group: exact key, presentation title and target activities in their required order. */
    private data class Seen(val packageName: String, val userSerial: Long, val title: String,
        val activities: List<String>)

    private fun game(packageName: String, activity: String, title: String, serial: Long = 0) =
        AndroidGameCandidate(AndroidGameLocator(packageName, activity, serial), title)

    /** The result as plain values, checking every target belongs to its group's exact package and profile. */
    private fun seen(result: AndroidGameCatalogResult): List<Seen> = result.groups.map { group ->
        group.targets.forEach {
            assertEquals(group.packageName, it.packageName)
            assertEquals(group.userSerial, it.userSerial)
        }
        Seen(group.packageName, group.userSerial, group.observedTitle, group.targets.map { it.activityName })
    }

    @Test
    fun `one package and profile keeps every launcher target in one game`() {
        val result = AndroidGameCatalog.collect(listOf(
            game("com.studio.racer", "com.studio.racer.Main", "Racer"),
            game("com.studio.racer", "com.studio.racer.Arcade", "Racer Arcade"),
            game("com.studio.racer", "com.studio.racer.Zen", "Racer Zen"),
        ))
        assertEquals(listOf(Seen("com.studio.racer", 0, "Racer Arcade",
            listOf("com.studio.racer.Arcade", "com.studio.racer.Main", "com.studio.racer.Zen"))), seen(result))
        assertEquals(0, result.rejected)
    }

    @Test
    fun `equal titles stay separate packages and profiles`() {
        val result = AndroidGameCatalog.collect(listOf(
            game("com.b.racer", "com.b.racer.Main", "Racer"),
            game("com.a.racer", "com.a.racer.Main", "Racer", serial = 10),
            game("com.a.racer", "com.a.racer.Main", "Racer"),
        ))
        assertEquals(listOf(
            Seen("com.a.racer", 0, "Racer", listOf("com.a.racer.Main")),
            Seen("com.b.racer", 0, "Racer", listOf("com.b.racer.Main")),
            Seen("com.a.racer", 10, "Racer", listOf("com.a.racer.Main")),
        ), seen(result))
        assertEquals(0, result.rejected)
    }

    @Test
    fun `exact repeated records count once and are not rejected`() {
        val record = game("com.studio.puzzle", "com.studio.puzzle.Main", "Puzzle")
        val result = AndroidGameCatalog.collect(listOf(record, record, record.copy(), record))
        assertEquals(listOf(Seen("com.studio.puzzle", 0, "Puzzle", listOf("com.studio.puzzle.Main"))), seen(result))
        assertEquals(0, result.rejected)
    }

    @Test
    fun `a target seen with contradictory titles is excluded and every record rejected`() {
        val result = AndroidGameCatalog.collect(listOf(
            game("com.studio.racer", "com.studio.racer.Main", "Racer"),
            game("com.studio.racer", "com.studio.racer.Main", "Racer HD"),
            game("com.studio.racer", "com.studio.racer.Main", "Racer"),
            game("com.studio.racer", "com.studio.racer.Bonus", "Racer Bonus"),
            game("com.studio.solo", "com.studio.solo.Main", "Solo"),
            game("com.studio.solo", "com.studio.solo.Main", "Solo!"),
        ))
        // No winner is picked: the contradicted target is gone, its sibling stays, a package left empty disappears.
        assertEquals(listOf(Seen("com.studio.racer", 0, "Racer Bonus", listOf("com.studio.racer.Bonus"))),
            seen(result))
        assertEquals(5, result.rejected)
    }

    @Test
    fun `ordering is independent of input order`() {
        val records = listOf(
            game("com.z.game", "com.z.game.Main", "Zed", serial = 0),
            game("com.a.game", "com.a.game.Main", "Ace", serial = 10),
            game("com.a.game", "com.a.game.Alt", "Ace Alt", serial = 10),
            game("com.m.game", "com.m.game.Main", "Mid", serial = 0),
            game("com.a.game", "com.a.game.Main", "Ace", serial = 0),
            game("com.z.game", "com.z.game.Main", "Zed", serial = 0),
        )
        val expected = listOf(
            Seen("com.a.game", 0, "Ace", listOf("com.a.game.Main")),
            Seen("com.m.game", 0, "Mid", listOf("com.m.game.Main")),
            Seen("com.z.game", 0, "Zed", listOf("com.z.game.Main")),
            Seen("com.a.game", 10, "Ace Alt", listOf("com.a.game.Alt", "com.a.game.Main")),
        )
        val orders = records.indices.map { shift -> records.drop(shift) + records.take(shift) } +
            listOf(records.reversed())
        for (order in orders) {
            val result = AndroidGameCatalog.collect(order)
            assertEquals("$order", expected, seen(result))
            assertEquals(0, result.rejected)
        }
    }

    @Test
    fun `a replaced launcher component keeps its package and profile key`() {
        val before = AndroidGameCatalog.collect(listOf(game("com.studio.racer", "com.studio.racer.OldMain", "Racer")))
        val after = AndroidGameCatalog.collect(listOf(game("com.studio.racer", "com.studio.racer.NewMain", "Racer")))
        val (old) = before.groups
        val (new) = after.groups
        assertEquals("the package/profile key is unchanged", old.packageName to old.userSerial,
            new.packageName to new.userSerial)
        assertEquals(listOf("com.studio.racer.OldMain"), old.targets.map { it.activityName })
        assertEquals(listOf("com.studio.racer.NewMain"), new.targets.map { it.activityName })
    }

    @Test
    fun `blank, control-bearing and overlong values are rejected and admitted strings are exact`() {
        val rejected = listOf(
            game("com.bad\npkg", "com.bad.Main", "Bad package"),
            game("com.bad.act", "com.bad.\u0000Main", "Bad activity"),
            game("com.bad.c1", "com.bad.c1.\u0085Main", "C1 control"),
            game("com.bad.blank", "com.bad.blank.Main", "   "),
            game("com.bad.tab", "com.bad.tab.Main", "Tab\tTitle"),
            game("com.bad.delete", "com.bad.delete.Main", "Del\u007F"),
            game("com.bad.long", "com.bad.long.Main", "x".repeat(257)),
        )
        val longPackage = "p".repeat(256)
        val longActivity = "a".repeat(512)
        val admitted = listOf(
            game("com.ok.spaced", "com.ok.spaced.Main", "  Spaced  Title  "),
            game("com.ok.unicode", "com.ok.unicode.Main", "ゼルダの伝説 — Ⅱ"),
            game(longPackage, longActivity, "t".repeat(256)),
        )
        val result = AndroidGameCatalog.collect(rejected + admitted)
        assertEquals(rejected.size, result.rejected)
        assertEquals(listOf(
            Seen("com.ok.spaced", 0, "  Spaced  Title  ", listOf("com.ok.spaced.Main")),
            Seen("com.ok.unicode", 0, "ゼルダの伝説 — Ⅱ", listOf("com.ok.unicode.Main")),
            Seen(longPackage, 0, "t".repeat(256), listOf(longActivity)),
        ), seen(result))
    }

    @Test
    fun `empty and all-rejected observations never assert absence`() {
        val empty = AndroidGameCatalog.collect(emptyList())
        assertTrue(empty.groups.isEmpty())
        assertEquals(0, empty.rejected)
        assertFalse("complete-empty still cannot delete anything", empty.absenceAuthoritative)
        val refused = AndroidGameCatalog.collect(listOf(game("com.bad", "com.bad.Main", "\t"),
            game("com.bad", "com.bad.Main", " ")))
        assertTrue(refused.groups.isEmpty())
        assertEquals(2, refused.rejected)
        assertFalse(refused.absenceAuthoritative)
        val present = AndroidGameCatalog.collect(listOf(game("com.ok", "com.ok.Main", "Ok")))
        assertFalse(present.absenceAuthoritative)
    }

    @Test
    fun `at most 8192 records are accepted, counted before deduplication`() {
        val bound = (0 until 8192).map { game("com.many.g$it", "com.many.g$it.Main", "Game $it") }
        val result = AndroidGameCatalog.collect(bound)
        assertEquals(8192, result.groups.size)
        assertEquals(0, result.rejected)
        val over = bound + game("com.many.extra", "com.many.extra.Main", "Extra")
        assertTrue(runCatching { AndroidGameCatalog.collect(over) }.exceptionOrNull() is IllegalArgumentException)
        val repeated = List(8193) { game("com.same", "com.same.Main", "Same") }
        assertTrue("repeats still count toward the bound",
            runCatching { AndroidGameCatalog.collect(repeated) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `later changes to the caller's list do not alter the result`() {
        val buffer = mutableListOf(
            game("com.studio.racer", "com.studio.racer.Main", "Racer"),
            game("com.studio.racer", "com.studio.racer.Arcade", "Racer Arcade"),
        )
        val result = AndroidGameCatalog.collect(buffer)
        val expected = listOf(Seen("com.studio.racer", 0, "Racer Arcade",
            listOf("com.studio.racer.Arcade", "com.studio.racer.Main")))
        buffer.clear()
        buffer += game("com.other", "com.other.Main", "Other")
        assertEquals(expected, seen(result))
        assertEquals(0, result.rejected)
    }
}
