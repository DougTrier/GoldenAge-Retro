/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.EMPTY_SHA256
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.LITERAL_BODY_SHA256
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.LITERAL_LINES
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.LITERAL_RECORD_BYTES
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.OVER_FOUR_GIB
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.body
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.decoded
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.fields
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.literal
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.literalManifest
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.manifest
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.member
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.sha256
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The GARCACHE1 intent codec against independently authored known bytes (baseline 241): exact ordered fields and
 * members, deterministic fresh encodings, zero-length and over-4-GiB members, the largest admitted record within the
 * bound, and field sensitivity. A decoded intent grants no durability, source, filesystem or launch authority.
 */
class CacheTransferIntentCodecTest {
    private fun encode(manifest: CacheTransferManifest) = CacheTransferIntentCodec.encode(manifest)

    @Test fun literalRecordDecodesToEveryOrderedFieldAndMember() {
        assertEquals("prerequisite: the literal has its independently computed length", LITERAL_RECORD_BYTES,
            literal().size)
        assertEquals("the literal record decodes to exactly its known fields and ordered members",
            fields(literalManifest()), fields(decoded(literal())))
    }

    @Test fun encodingTheLiteralManifestReproducesTheLiteralBytes() {
        assertEquals("prerequisite: an independent digest of the literal body is the recorded constant",
            LITERAL_BODY_SHA256, sha256(body(LITERAL_LINES)))
        assertEquals("the encoder writes exactly the independently authored bytes", literal().toList(),
            encode(literalManifest()).toList())
    }

    @Test fun encodingIsDeterministicAndFreshEachCall() {
        val manifest = literalManifest()
        val first = encode(manifest)
        val second = encode(manifest)
        assertEquals("encoding is deterministic", first.toList(), second.toList())
        assertNotSame("each encoding is a fresh array", first, second)
    }

    @Test fun zeroLengthAndOverFourGibMembersRoundTrip() {
        val large = Long.MAX_VALUE / 2
        val manifest = manifest(listOf(member(1, 0, EMPTY_SHA256), member(2, large), member(3, 6 * OVER_FOUR_GIB)))
        val decoded = decoded(encode(manifest))
        assertEquals("zero-length and over-4-GiB members round-trip exactly", fields(manifest), fields(decoded))
        assertEquals("the checked total is the exact sum", large + 6 * OVER_FOUR_GIB, decoded?.totalBytes)
    }

    @Test fun largestThousandTwentyFourMemberRecordStaysWithinTheBoundAndRoundTrips() {
        val members = List(CacheTransferManifest.MAX_MEMBERS) {
            member(it + 1L, Long.MAX_VALUE / CacheTransferManifest.MAX_MEMBERS)
        }
        val manifest = manifest(members, source = CacheTransferSourceFence(UUID(1, 2), Long.MAX_VALUE, Long.MAX_VALUE),
            volume = CacheTransferVolumeFence(UUID(1, 3), Long.MAX_VALUE))
        val bytes = encode(manifest)
        assertTrue("the largest admitted record stays within the bound (${bytes.size})",
            bytes.size <= CacheTransferIntentCodec.MAX_RECORD_BYTES)
        assertEquals("the largest record round-trips exactly", fields(manifest), fields(decoded(bytes)))
    }

    @Test fun everyFieldIsBoundIntoTheRecord() {
        val base = literalManifest()
        val members = base.members
        val variants = mapOf(
            "operation" to manifest(members, operation = UUID(9, 1), source = base.source, volume = base.volume),
            "source" to manifest(members, operation = base.operationId,
                source = base.source.copy(sourceId = UUID(9, 2)), volume = base.volume),
            "configuration" to manifest(members, operation = base.operationId,
                source = base.source.copy(configurationRevision = 8), volume = base.volume),
            "observation" to manifest(members, operation = base.operationId,
                source = base.source.copy(observationRevision = 20), volume = base.volume),
            "volume" to manifest(members, operation = base.operationId, source = base.source,
                volume = base.volume.copy(volumeId = UUID(9, 3))),
            "generation" to manifest(members, operation = base.operationId, source = base.source,
                volume = base.volume.copy(generation = 4)),
            "set" to manifest(members, operation = base.operationId, source = base.source, volume = base.volume,
                set = CacheTransferSha256("6".repeat(64))),
            "member id" to manifest(members.mapIndexed { i, m -> if (i == 0) m.copy(memberId = UUID(9, 4)) else m },
                operation = base.operationId, source = base.source, volume = base.volume),
            "member length" to manifest(members.mapIndexed { i, m -> if (i == 2) m.copy(length = 6) else m },
                operation = base.operationId, source = base.source, volume = base.volume),
            "member digest" to manifest(members.mapIndexed { i, m ->
                if (i == 1) m.copy(sha256 = CacheTransferSha256("d".repeat(64))) else m
            }, operation = base.operationId, source = base.source, volume = base.volume),
        )
        val encoded = encode(base).toList()
        assertEquals("every field changes the record", variants.keys.toList(),
            variants.filterValues { encode(it).toList() != encoded }.keys.toList())
        assertEquals("every changed field decodes back exactly", variants.mapValues { fields(it.value) },
            variants.mapValues { fields(decoded(encode(it.value))) })
    }

    @Test fun memberOrderIsPreserved() {
        val members = listOf(member(1, 1), member(2, 2), member(3, 3))
        val forward = manifest(members)
        val reverse = manifest(members.reversed())
        assertNotEquals("member order is part of the record", encode(forward).toList(), encode(reverse).toList())
        assertEquals("decoding keeps the manifest's member order", members.reversed(),
            decoded(encode(reverse))?.members)
    }
}
