/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.decoded
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.fields
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.literal
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.literalManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Byte ownership (baseline 241): the decoder never depends on the caller's array after it returns, each encoding is a
 * fresh array, and a decoded manifest's member list is immutable.
 */
class CacheTransferIntentOwnershipTest {
    @Test fun mutatingTheInputAfterDecodingChangesNothing() {
        val bytes = literal()
        val manifest = decoded(bytes)
        bytes.fill(0)
        assertEquals("a decoded intent does not depend on the caller's buffer", fields(literalManifest()),
            fields(manifest))
    }

    @Test fun mutatingAnEncodedBufferNeverAffectsALaterEncoding() {
        val manifest = literalManifest()
        val first = CacheTransferIntentCodec.encode(manifest)
        first.fill(0)
        assertEquals("a later encoding is unaffected by changes to an earlier buffer", literal().toList(),
            CacheTransferIntentCodec.encode(manifest).toList())
    }

    @Test fun decodedMembersCannotBeChanged() {
        val manifest = requireNotNull(decoded(literal())) { "prerequisite: the literal decodes" }
        assertTrue("the decoded member list cannot be changed",
            runCatching { (manifest.members as MutableList<CacheTransferMember>).clear() }.isFailure)
        assertEquals("the decoded members are intact", literalManifest().members, manifest.members)
    }

    @Test fun theDecodedManifestReEncodesToTheSameBytes() {
        val manifest = requireNotNull(decoded(literal())) { "prerequisite: the literal decodes" }
        assertEquals("a decoded intent re-encodes to exactly the literal bytes", literal().toList(),
            CacheTransferIntentCodec.encode(manifest).toList())
    }
}
