/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Baseline710: persistence and delayed-edit ownership only; no actor/socket/Android qualification. */
class BbsRelayPolicyTest {
    @get:Rule val temp = TemporaryFolder()
    private val clock = { 1_800_000_000_000L }
    private val first = "wss://first.invalid/files?r=1"
    private val second = "wss://second.invalid/files?r=2"
    private fun store(dir: File = temp.root) = BbsStateStore(dir, syncFolder = {})
    private fun open(dir: File = temp.root) = BbsState.open(store(dir), clock)
    private fun form(dir: File = temp.root) = (store(dir).load() as BbsStateStore.Load.Loaded).state
    private fun putForm(dir: File, value: Map<String, Any?>) {
        store(dir).apply { load(); save(value) }
    }
    private fun reserve(state: BbsState, draft: String,
        consent: BbsState.RelayConsent = BbsState.RelayConsent.KEEP): BbsState.RelayEdit =
        (state.reserveRelayEdit(draft, consent) as? BbsState.RelayEditRequest.Reserved)?.edit
            ?: throw AssertionError("bounded fixture policy must reserve")
    private fun save(state: BbsState, draft: String,
        consent: BbsState.RelayConsent = BbsState.RelayConsent.KEEP) {
        assertTrue(state.applyRelayEdit(reserve(state, draft, consent)))
        state.persist()
    }
    private fun endpoint(state: BbsState) = state.relayEndpointForNewActor()?.uri?.toASCIIString()
    private fun slots(dir: File = temp.root) = BbsStateStore.SLOTS.mapNotNull { name ->
        File(dir, name).takeIf { it.isFile }?.let { name to it.readBytes() }
    }.toMap()
    private fun sameSlots(before: Map<String, ByteArray>, after: Map<String, ByteArray>) {
        assertEquals(before.keys, after.keys)
        before.forEach { (name, bytes) -> assertArrayEquals(bytes, after.getValue(name)) }
    }
    private fun digests(values: Collection<ByteArray>) = values.map {
        MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { b -> "%02x".format(b.toInt() and 255) }
    }.sorted()
    private fun obstructNextWrite(body: () -> Unit) {
        val obstruction = File(temp.root, "state-a")
        assertTrue("next owned slot is a directory", obstruction.mkdir())
        val sentinel = File(obstruction, "owned-obstruction").apply { writeText("fixture") }
        try { body() }
        finally {
            assertTrue("remove only introduced sentinel", sentinel.delete())
            assertTrue("remove only now-empty owned obstruction", obstruction.delete())
        }
    }

    @Test fun oldStateWithoutOptionalPolicyStaysDisabledAndIsNotRewritten() {
        val original = open().apply { name = "Original"; folder = "owned-folder"; persist() }
        putForm(temp.root, form() - setOf("relayEndpoint", "relayPermission"))
        val before = slots()
        val restored = open()
        assertEquals(original.name, restored.name)
        assertEquals(original.folder, restored.folder)
        assertEquals("", restored.relayPolicy().draft)
        assertFalse(restored.relayPolicy().permitted)
        assertEquals(BbsState.RelayWrite.DURABLE, restored.relayPolicy().write)
        assertNull(endpoint(restored))
        restored.persist()
        sameSlots(before, slots())
    }

    @Test fun canonicalConsentRoundTripsWithoutEditOrLiveSessionState() {
        val state = open()
        save(state, "WSS://FIRST.invalid:443/path/../files?r=1", BbsState.RelayConsent.PERMIT)
        assertEquals(first, endpoint(state))
        val saved = form()
        assertEquals("WSS://FIRST.invalid:443/path/../files?r=1", saved["relayEndpoint"])
        assertEquals(first, saved["relayPermission"])
        assertEquals(setOf("relayEndpoint", "relayPermission"), saved.keys.filter { it.startsWith("relay") }.toSet())
        val restored = open()
        assertEquals(BbsState.RelayWrite.DURABLE, restored.relayPolicy().write)
        assertTrue(restored.relayPolicy().permitted)
        assertEquals(first, endpoint(restored))
        assertFalse("snapshot must not stringify the owner's endpoint", restored.relayPolicy().toString().contains("first.invalid"))
    }

    @Test fun canonicalEquivalentDraftRetainsConsentButChangedEndpointDoesNot() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        save(state, "WSS://FIRST.invalid:443/files?r=1")
        assertEquals(first, endpoint(state))
        save(state, "wss://first.invalid/files?r=2")
        assertTrue(state.relayPolicy().valid)
        assertFalse(state.relayPolicy().permitted)
        assertNull(endpoint(state))
        save(state, "wss://first.invalid/files?r=2", BbsState.RelayConsent.PERMIT)
        assertEquals("wss://first.invalid/files?r=2", endpoint(state))
        save(state, "wss://first.invalid/files?r=2", BbsState.RelayConsent.DISABLE)
        assertNull(endpoint(state))
        assertFalse(open().relayPolicy().permitted)
    }

    @Test fun invalidDraftCanBeSavedButCannotInheritOrCreatePermission() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        save(state, "not a WSS address")
        assertFalse(state.relayPolicy().valid)
        assertFalse(state.relayPolicy().permitted)
        assertEquals(BbsState.RelayWrite.DURABLE, state.relayPolicy().write)
        assertEquals("not a WSS address", open().relayPolicy().draft)
        assertNull(endpoint(state))
        val before = slots()
        listOf("ws://127.0.0.1/files", "wss://user@first.invalid/", "wss://first.invalid/#fragment", "mailto:person").forEach {
            assertSame(BbsState.RelayEditRequest.InvalidPermission,
                state.reserveRelayEdit(it, BbsState.RelayConsent.PERMIT))
        }
        assertEquals("not a WSS address", state.relayPolicy().draft)
        state.persist()
        sameSlots(before, slots())
    }

    @Test fun utf8LimitRefusesWholeEditWithoutInvalidatingItsPredecessor() {
        val state = open()
        val pending = reserve(state, first, BbsState.RelayConsent.PERMIT)
        assertSame(BbsState.RelayEditRequest.TooLarge, state.reserveRelayEdit("é".repeat(1024) + "x"))
        assertEquals(first, state.relayPolicy().draft)
        assertTrue("oversize refusal leaves accepted predecessor intact", state.applyRelayEdit(pending))
        state.persist()
        assertEquals(first, endpoint(state))
        val exact = "é".repeat(1024)
        save(state, exact)
        assertEquals(2048, state.relayPolicy().draft.toByteArray(Charsets.UTF_8).size)
        assertEquals(exact, open().relayPolicy().draft)
        val before = slots()
        assertSame(BbsState.RelayEditRequest.TooLarge, state.reserveRelayEdit("x".repeat(2049)))
        state.persist()
        sameSlots(before, slots())
    }

    @Test fun actualFailedRenameKeepsDesiredAndBlocksNewActorsUntilRetry() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        assertTrue(state.applyRelayEdit(reserve(state, second, BbsState.RelayConsent.PERMIT)))
        obstructNextWrite {
            try { state.persist(); throw AssertionError("owned obstruction must fail") }
            catch (failure: IOException) {
                assertSame(failure, state.writeProblem)
                assertSame(failure, state.relayPolicy().problem)
            }
            assertEquals(second, state.relayPolicy().draft)
            assertEquals(BbsState.RelayWrite.FAILED, state.relayPolicy().write)
            assertNull(endpoint(state))
            assertEquals(first, endpoint(open()))
        }
        state.persist()
        assertNull(state.writeProblem)
        assertNull(state.relayPolicy().problem)
        assertEquals(BbsState.RelayWrite.DURABLE, state.relayPolicy().write)
        assertEquals(second, endpoint(state))
        assertEquals(second, endpoint(open()))
    }

    @Test fun unrelatedFailedWriteDoesNotRevokeAcknowledgedPolicy() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        state.name = "Unrelated pending name"
        obstructNextWrite {
            try { state.persist(); throw AssertionError("owned obstruction must fail") }
            catch (failure: IOException) { assertSame(failure, state.writeProblem) }
            assertEquals(BbsState.RelayWrite.DURABLE, state.relayPolicy().write)
            assertNull(state.relayPolicy().problem)
            assertEquals(first, endpoint(state))
        }
        state.persist()
        assertEquals("Unrelated pending name", open().name)
        assertEquals(first, endpoint(state))
    }

    @Test fun staleAndForeignEditsCannotOverwriteTheLatestReservation() {
        val state = open()
        val stale = reserve(state, first, BbsState.RelayConsent.PERMIT)
        val latest = reserve(state, second, BbsState.RelayConsent.PERMIT)
        val foreign = reserve(open(temp.newFolder("foreign")), first, BbsState.RelayConsent.PERMIT)
        assertFalse(state.applyRelayEdit(stale))
        assertFalse(state.applyRelayEdit(foreign))
        state.persist()
        assertEquals(second, state.relayPolicy().draft)
        assertEquals(BbsState.RelayWrite.PENDING, state.relayPolicy().write)
        assertNull(endpoint(state))
        assertTrue(state.applyRelayEdit(latest))
        state.persist()
        assertFalse(state.applyRelayEdit(stale))
        assertEquals(second, endpoint(state))
    }

    @Test fun reservationDuringActualWriteCannotBeAcknowledgedByOlderCompletion() {
        var atSync: (() -> Unit)? = null
        val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { atSync?.invoke() }), clock)
        val initial = reserve(state, first, BbsState.RelayConsent.PERMIT)
        assertTrue(state.applyRelayEdit(initial))
        var newer: BbsState.RelayEdit? = null
        atSync = { atSync = null; newer = reserve(state, second, BbsState.RelayConsent.PERMIT) }
        state.persist()
        assertNotNull("new edit really arrived at the durable write boundary", newer)
        assertEquals(first, endpoint(open()))
        assertEquals(second, state.relayPolicy().draft)
        assertEquals(BbsState.RelayWrite.PENDING, state.relayPolicy().write)
        assertNull(endpoint(state))
        assertFalse(state.applyRelayEdit(initial))
        assertTrue(state.applyRelayEdit(newer!!))
        state.persist()
        assertEquals(second, endpoint(state))
    }

    @Test fun newerReservationDuringFailedOldWriteStaysPendingRatherThanFalselyFailed() {
        val expected = IOException("owned old-revision sync failure")
        var atSync: (() -> Unit)? = null
        val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { atSync?.invoke() }), clock)
        assertTrue(state.applyRelayEdit(reserve(state, first, BbsState.RelayConsent.PERMIT)))
        var newer: BbsState.RelayEdit? = null
        atSync = {
            atSync = null
            newer = reserve(state, second, BbsState.RelayConsent.PERMIT)
            throw expected
        }
        try { state.persist(); throw AssertionError("actual owned folder sync must fail") }
        catch (failure: IOException) { assertSame(expected, failure) }
        assertNotNull(newer)
        assertSame(expected, state.writeProblem)
        assertEquals(second, state.relayPolicy().draft)
        assertEquals(BbsState.RelayWrite.PENDING, state.relayPolicy().write)
        assertNull("old error is not attributed to the newer editor", state.relayPolicy().problem)
        assertNull(endpoint(state))
        assertTrue(state.applyRelayEdit(newer!!))
        state.persist()
        assertEquals(second, endpoint(state))
        assertNull(state.relayPolicy().problem)
    }

    @Test fun equalTupleNewRevisionStillNeedsActorAdmissionAndMatchingAcknowledgment() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        val same = reserve(state, first)
        assertEquals(BbsState.RelayWrite.PENDING, state.relayPolicy().write)
        assertNull(endpoint(state))
        val before = slots()
        state.persist()
        assertEquals("a general write cannot admit a delayed editor", BbsState.RelayWrite.PENDING, state.relayPolicy().write)
        assertNull(endpoint(state))
        assertTrue(state.applyRelayEdit(same))
        assertEquals("admission is not acknowledgment", BbsState.RelayWrite.PENDING, state.relayPolicy().write)
        assertNull(endpoint(state))
        state.persist()
        assertEquals(BbsState.RelayWrite.DURABLE, state.relayPolicy().write)
        assertEquals(first, endpoint(state))
        sameSlots(before, slots())
    }

    @Test fun malformedPresentFieldsAreKeptAsideWithoutGrantingConsent() {
        val bad = listOf(
            mapOf("relayEndpoint" to 7L), mapOf("relayEndpoint" to "x".repeat(2049)),
            mapOf("relayPermission" to true),
            mapOf("relayEndpoint" to first, "relayPermission" to second),
            mapOf("relayEndpoint" to first, "relayPermission" to "WSS://FIRST.invalid:443/files?r=1"),
        )
        bad.forEachIndexed { index, extra ->
            val dir = temp.newFolder("bad-$index")
            open(dir).apply { name = "Preserved fixture"; persist() }
            putForm(dir, form(dir) + extra)
            val before = digests(slots(dir).values)
            val restored = open(dir)
            assertTrue("malformed present policy is recovery, never permission", restored.notice is BbsState.Notice.Unreadable)
            assertNull(endpoint(restored))
            val retained = dir.listFiles()!!.filter { it.name.startsWith("unreadable-") }.map { it.readBytes() }
            assertEquals(before, digests(retained))
            restored.persist()
            assertEquals(before, digests(dir.listFiles()!!.filter { it.name.startsWith("unreadable-") }.map { it.readBytes() }))
        }
    }

    @Test fun corruptNewestCopyRestoresPreviousAcknowledgedPolicy() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        val before = File(temp.root, "state-b").readBytes()
        save(state, second, BbsState.RelayConsent.PERMIT)
        File(temp.root, "state-a").writeText("interrupted owned newer copy")
        val restored = open()
        assertEquals(first, endpoint(restored))
        assertEquals(BbsState.RelayWrite.DURABLE, restored.relayPolicy().write)
        assertArrayEquals(before, File(temp.root, "state-b").readBytes())
    }

    @Test fun capturedEndpointValueDoesNotRetargetWhenNextPolicyChanges() {
        val state = open()
        save(state, first, BbsState.RelayConsent.PERMIT)
        val captured = state.relayEndpointForNewActor()!!
        save(state, second, BbsState.RelayConsent.PERMIT)
        assertEquals(first, captured.uri.toASCIIString())
        assertEquals(second, endpoint(state))
        save(state, "", BbsState.RelayConsent.DISABLE)
        assertEquals(first, captured.uri.toASCIIString())
        assertNull(endpoint(state))
    }

    @Test fun failedFolderSyncCanAlreadyLeaveANewValidCopyWithoutInProcessAcknowledgment() {
        val expected = IOException("owned folder sync failure")
        var fail = false
        val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { if (fail) throw expected }), clock)
        save(state, first, BbsState.RelayConsent.PERMIT)
        assertTrue(state.applyRelayEdit(reserve(state, second, BbsState.RelayConsent.PERMIT)))
        fail = true
        try { state.persist(); throw AssertionError("actual folder sync must fail") }
        catch (failure: IOException) { assertSame(expected, failure) }
        assertEquals(BbsState.RelayWrite.FAILED, state.relayPolicy().write)
        assertNull(endpoint(state))
        val restored = open()
        assertEquals("restart validates actual newest bytes, not the old process's error", second, endpoint(restored))
        assertEquals(BbsState.RelayWrite.DURABLE, restored.relayPolicy().write)
        assertNull(restored.writeProblem)
    }

    @Test fun malformedUtf16IsRefusedWholeWithoutReplacingTheLatestEdit() {
        val state = open()
        val pending = reserve(state, first, BbsState.RelayConsent.PERMIT)
        val malformed = listOf("wss://first.invalid/" + '\uD800',
            "wss://first.invalid/?q=" + '\uDC00', "\uDC00\uD800")
        for (draft in malformed) {
            var request: BbsState.RelayEditRequest? = null
            var problem: Exception? = null
            try { request = state.reserveRelayEdit(draft) }
            catch (failure: Exception) { problem = failure }
            assertNull("malformed text must return a typed refusal without throwing", problem)
            assertEquals("InvalidText", request!!.javaClass.simpleName)
            assertEquals(first, state.relayPolicy().draft)
        }
        assertTrue("invalid text cannot displace an already accepted edit", state.applyRelayEdit(pending))
        state.persist()
        assertEquals(first, endpoint(state))
        val paired = "wss://first.invalid/\uD83C\uDFAE"
        save(state, paired, BbsState.RelayConsent.PERMIT)
        assertEquals("wss://first.invalid/%F0%9F%8E%AE", endpoint(state))
        assertEquals(paired, open().relayPolicy().draft)
    }
}
