/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Manifest admission: bounds, identity, checked totals and owned members. No stream content is allocated here. */
class CacheTransferManifestTest {
    private val fixtures = TransferFixtures
    private val gib = 1L shl 30
    private val max = Long.MAX_VALUE

    private fun capture(members: List<CacheTransferMember>) = CacheTransferManifest.capture(
        fixtures.id(700), TransferFixtures.source, TransferFixtures.volume, TransferFixtures.setSha, members,
    )

    private fun member(number: Long, length: Long = 1) = fixtures.member(number, length, TransferFixtures.ABC_SHA)

    private fun refused(reason: CacheTransferAdmission.Reason) = CacheTransferAdmission.Refused(reason)

    private fun admitted(members: List<CacheTransferMember>): CacheTransferManifest {
        val result = capture(members)
        assertTrue("expected admission, got $result", result is CacheTransferAdmission.Admitted)
        return (result as CacheTransferAdmission.Admitted).manifest
    }

    @Test fun memberCountIsBoundedFromOneTo1024() {
        assertEquals("an empty set is refused", refused(CacheTransferAdmission.Reason.NoMembers), capture(emptyList()))
        assertEquals("1025 members refuse instead of truncating", refused(CacheTransferAdmission.Reason.TooManyMembers),
            capture((1L..1025L).map { member(it) }))
        assertEquals("one member is admitted", 1, admitted(listOf(member(1))).members.size)
        val full = admitted((1L..1024L).map { member(it) })
        assertEquals("1024 members are admitted", 1024, full.members.size)
        assertEquals("their total is exact", 1024L, full.totalBytes)
    }

    @Test fun duplicateMembersRefuse() {
        assertEquals("one member twice refuses", refused(CacheTransferAdmission.Reason.DuplicateMember),
            capture(listOf(member(1), member(2), member(1))))
        assertEquals("the same ID with another length still refuses",
            refused(CacheTransferAdmission.Reason.DuplicateMember), capture(listOf(member(1, 5), member(1, 6))))
        assertEquals("duplication is reported before overflow", refused(CacheTransferAdmission.Reason.DuplicateMember),
            capture(listOf(member(1, max), member(1, max))))
        assertTrue("equal digests on different members are allowed",
            capture(listOf(member(1), member(2))) is CacheTransferAdmission.Admitted)
    }

    @Test fun theTotalIsCheckedAndMayExceedFourGibibytesWithoutAllocatingContent() {
        assertEquals("three 2 GiB members total 6 GiB", 6 * gib,
            admitted(listOf(member(1, 2 * gib), member(2, 2 * gib), member(3, 2 * gib))).totalBytes)
        assertEquals("Long.MAX_VALUE itself is representable", max,
            admitted(listOf(member(1, max), member(2, 0))).totalBytes)
        assertEquals("one byte past Long.MAX_VALUE is refused", refused(CacheTransferAdmission.Reason.TotalOverflow),
            capture(listOf(member(1, max), member(2, 1))))
        assertEquals("a doubled maximum is refused, not wrapped", refused(CacheTransferAdmission.Reason.TotalOverflow),
            capture(listOf(member(1, max), member(2, max), member(3, 0))))
    }

    @Test fun membersAreOwnedInOrderAndUnmodifiable() {
        val members = mutableListOf(member(3), member(1), member(2))
        val manifest = admitted(members)
        members.clear()
        assertEquals("caller order is kept and later changes are ignored", listOf(member(3), member(1), member(2)),
            manifest.members)
        val exposed = manifest.members as MutableList<CacheTransferMember>
        assertThrows(UnsupportedOperationException::class.java) { exposed.add(member(4)) }
    }

    @Test fun fencesAndIdentityAreKeptExactly() {
        val manifest = admitted(listOf(member(1)))
        assertEquals(fixtures.id(700), manifest.operationId)
        assertEquals(CacheTransferSourceFence(fixtures.id(500), 3, 4), manifest.source)
        assertEquals(CacheTransferVolumeFence(fixtures.id(600), 2), manifest.volume)
        assertEquals(TransferFixtures.setSha, manifest.contentSetSha256)
    }

    @Test fun intrinsicValuesAreValidatedAtConstruction() {
        val illegal = listOf<() -> Any>(
            { CacheTransferSha256(TransferFixtures.ABC_SHA.uppercase()) },
            { CacheTransferSha256(TransferFixtures.ABC_SHA.drop(1)) },
            { CacheTransferSha256(TransferFixtures.ABC_SHA + "0") },
            { CacheTransferSha256("g" + TransferFixtures.ABC_SHA.drop(1)) },
            { CacheTransferSourceFence(fixtures.id(1), 0, 1) },
            { CacheTransferSourceFence(fixtures.id(1), 1, 0) },
            { CacheTransferVolumeFence(fixtures.id(1), 0) },
            { CacheTransferMember(fixtures.id(1), -1, CacheTransferSha256(TransferFixtures.EMPTY_SHA)) },
        )
        illegal.forEachIndexed { index, build ->
            assertThrows("illegal value $index", IllegalArgumentException::class.java) { build() }
        }
        assertEquals("a zero-length member is legal", 0L,
            CacheTransferMember(fixtures.id(1), 0, CacheTransferSha256(TransferFixtures.EMPTY_SHA)).length)
    }

    @Test fun aRefusedManifestOpensNoStream() {
        val streams = RecordingStreams(emptyMap())
        val admission = capture(listOf(member(1), member(1)))
        val result = (admission as? CacheTransferAdmission.Admitted)?.manifest?.let {
            CacheTransferEngine.transfer(it, streams, TransferFlag())
        }
        assertNull("there is no manifest and no result", result)
        assertEquals("no factory was called", emptyList<String>(), streams.events)
        assertEquals("nothing reached a factory", emptyList<UUID>(), streams.membersSeen.map { it.memberId })
    }
}
