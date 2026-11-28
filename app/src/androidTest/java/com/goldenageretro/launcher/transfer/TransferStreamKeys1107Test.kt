/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.capture.StreamDestinations
import com.goldenageretro.launcher.capture.StreamEdit
import com.goldenageretro.launcher.capture.StreamService
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A stream key sent from the computer's File Transfer page (IMP-24.07, INV-767, INV-768). Asked for by Doug on the
 * Thor, 2026-11-03, after typing a long key on the handheld. The keys here are made-up test values, never real ones; the
 * device's own destinations are put back after each test.
 */
@RunWith(AndroidJUnit4::class)
class TransferStreamKeys1107Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = StreamDestinations(context)
    private val keys = TransferStreamKeys(context)
    private lateinit var before: List<com.goldenageretro.launcher.capture.StreamDestination>

    @Before fun remember() { before = store.read() }

    @After fun putBack() = runBlocking {
        // What the test added goes, key and entry together (INV-855); what was there before is never touched.
        store.read().filter { d -> before.none { it.id == d.id } }
            .forEach { assertTrue(store.remove(it) == StreamEdit.SAVED) }
        assertTrue(store.read().map { it.id }.containsAll(before.map { it.id }))
    }

    private fun added(): List<com.goldenageretro.launcher.capture.StreamDestination> =
        store.read().filter { d -> before.none { it.id == d.id } }

    @Test fun aKeyFromTheComputerIsKeptInTheVaultAndReadyToChoose() = runBlocking {
        val outcome = keys.add("Twitch", "", "live_test_1107_aaaa")
        assertEquals(TransferStreamKeys.Outcome.Added(StreamService.Twitch), outcome)
        val destination = added().single()
        assertEquals(StreamService.Twitch, destination.service)
        assertEquals(StreamService.Twitch.server, destination.server)
        assertFalse("a new PC destination requires handheld selection", destination.selected)
        assertEquals("live_test_1107_aaaa", store.withKey(destination) { it })
    }

    @Test fun aKeySentAgainReplacesTheOldOneInsteadOfAddingADestination() = runBlocking {
        keys.add("Twitch", "", "live_test_1107_old")
        val original = added().single()
        assertEquals(StreamEdit.SAVED, store.choose(original.id, selected = true))
        val outcome = keys.add("Twitch", "", "live_test_1107_new")
        assertEquals(TransferStreamKeys.Outcome.Replaced(StreamService.Twitch), outcome)
        val destination = added().single()
        assertEquals(original.copy(selected = true), destination)
        assertEquals("live_test_1107_new", store.withKey(destination) { it })
    }

    @Test fun simultaneousKeysForOneServerKeepOneUnselectedDestination() = runBlocking {
        val server = "rtmps://fixture.example.invalid/${UUID.randomUUID()}"
        val start = CompletableDeferred<Unit>()
        val first = async(Dispatchers.IO) {
            start.await()
            keys.add("Custom", server, "first_test_key")
        }
        val second = async(Dispatchers.IO) {
            start.await()
            TransferStreamKeys(context).add("Custom", server, "second_test_key")
        }
        start.complete(Unit)

        val firstOutcome = first.await()
        val secondOutcome = second.await()
        assertEquals(setOf(TransferStreamKeys.Outcome.Added(StreamService.Custom),
            TransferStreamKeys.Outcome.Replaced(StreamService.Custom)), setOf(firstOutcome, secondOutcome))
        val destination = added().single()
        assertEquals(server, destination.server)
        assertFalse(destination.selected)
        val expected = if (firstOutcome is TransferStreamKeys.Outcome.Replaced) "first_test_key" else "second_test_key"
        assertEquals(expected, store.withKey(destination) { it })
    }

    @Test fun aDifferentServerKeepsItsOwnUnselectedDestination() = runBlocking {
        val firstServer = "rtmps://first.example.invalid/live"
        val secondServer = "rtmps://second.example.invalid/live"
        assertEquals(TransferStreamKeys.Outcome.Added(StreamService.Custom),
            keys.add("Custom", firstServer, "first_test_key"))
        val first = added().single()
        assertEquals(StreamEdit.SAVED, store.choose(first.id, selected = true))
        assertEquals(TransferStreamKeys.Outcome.Added(StreamService.Custom),
            keys.add("Custom", secondServer, "second_test_key"))

        val eligible = added().filter { it.selected && it.usable }
        assertEquals(listOf(first.copy(selected = true)), eligible)
        val second = added().single { it.server == secondServer }
        assertFalse(second.selected)
        assertEquals("first_test_key", store.withKey(first) { it })
        assertEquals("second_test_key", store.withKey(second) { it })
    }

    @Test fun anythingElseIsRefusedAndNothingIsStored() = runBlocking {
        assertEquals(TransferStreamKeys.Outcome.Refused(TransferStreamKeys.SERVER), keys.add("Custom", "rtmp://example.com/live", "abc123"))
        assertEquals(TransferStreamKeys.Outcome.Refused(TransferStreamKeys.SERVER), keys.add("Kick", "", "abc123"))
        assertEquals(TransferStreamKeys.Outcome.Refused(TransferStreamKeys.KEY), keys.add("YouTube", "", "two words"))
        assertEquals(TransferStreamKeys.Outcome.Refused(TransferStreamKeys.KEY), keys.add("YouTube", "", "   "))
        assertEquals(TransferStreamKeys.Outcome.Refused(TransferStreamKeys.KEY), keys.add("YouTube", "", "x".repeat(513)))
        assertEquals(TransferStreamKeys.Outcome.Refused(TransferStreamKeys.SERVICE), keys.add("Nowhere", "", "abc123"))
        assertTrue("nothing was added", added().isEmpty())
    }

    @Test fun theAnswerNeverCarriesTheKey() {
        val secret = "live_test_1107_secret_value"
        val out = ByteArrayOutputStream()
        keys.receive(JSONObject().put("service", "YouTube").put("key", secret)).write(out)
        val answer = out.toString(Charsets.UTF_8.name())
        assertTrue(answer.contains("\"added\":\"YouTube\""))
        assertFalse("the key is never sent back", answer.contains(secret))
        assertNull("not a key for anyone else", runBlocking { added().singleOrNull()?.let { d -> store.withKey(d) { it.takeIf { k -> k != secret } } } })
    }
}
