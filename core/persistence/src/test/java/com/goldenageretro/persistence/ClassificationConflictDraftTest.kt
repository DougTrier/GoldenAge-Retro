/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.AutomaticClassification.Evidence
import com.goldenageretro.persistence.AutomaticClassification.ExplicitMapping
import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every draft is checked against the store's own [recordable], so these cannot pass while it would refuse. */
class ClassificationConflictDraftTest {

    private val conflictId = UUID.fromString("00000000-0000-4000-8000-00000000000a")
    private val gameId = UUID.fromString("00000000-0000-4000-8000-00000000000b")
    private val mappingId = UUID.fromString("00000000-0000-4000-8000-00000000000c")
    private val fingerprint = "b".repeat(64)

    private fun reader(id: String, vararg platforms: String) =
        ValidatedEvidence(id, "3", platforms.toList(), ValidatedEvidence.Status.Validated)

    private fun draft(evidence: Evidence, mapping: UUID? = null) =
        ClassificationConflictDraft.from(
            decision = AutomaticClassification.classify(evidence),
            evidence = evidence,
            conflictId = conflictId,
            candidateGameId = gameId,
            outcomeRevision = 9,
            outcomeFingerprint = fingerprint,
            mappingId = mapping)

    private val mappingContradicted = Evidence("game.bin",
        explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.Ancestor, 6),
        validated = listOf(reader("a.reader", "playstation")))

    private val readersDisagree = Evidence("game.chd",
        validated = listOf(reader("b.reader", "saturn"), reader("a.reader", "playstation")))

    @Test
    fun `a contradicted mapping records both sides with the mapping the proposal could not carry`() {
        val value = draft(mappingContradicted, mapping = mappingId)
        assertNotNull(value)
        assertEquals(ClassificationConflictReason.ManualValidated, value!!.reason)
        assertEquals(ConflictEvidenceSource.ExplicitMapping, value.firstSource)
        assertEquals(listOf("saturn"), value.firstPlatforms)
        assertEquals(ConflictEvidenceSource.ValidatedReader, value.secondSource)
        assertEquals(listOf("playstation"), value.secondPlatforms)
        // The mapping is not lost between the two records; it moves to the one that can hold it.
        assertEquals(mappingId, value.mappingId)
        assertEquals(ClassificationMappingScope.Ancestor, value.mappingScope)
        assertEquals(6L, value.mappingRevision)
        assertTrue(value.recordable())
    }

    @Test
    fun `disagreeing readers record two differing sides and no mapping`() {
        val value = draft(readersDisagree)
        assertNotNull(value)
        assertEquals(ClassificationConflictReason.ValidatedValidated, value!!.reason)
        assertNull("no user choice is involved when two readers disagree", value.mappingId)
        assertNull(value.mappingScope)
        assertNull(value.mappingRevision)
        assertNotEquals("the store refuses two sides that do not differ",
            value.firstPlatforms, value.secondPlatforms)
        assertTrue(value.recordable())
    }

    @Test
    fun `the same disagreement drafts identically however the readers are ordered`() {
        // A repeated scan must update one issue rather than append a duplicate, which requires
        // the record to be a function of the evidence and not of iteration order.
        val forward = draft(readersDisagree)!!
        val reversed = draft(readersDisagree.copy(
            validated = readersDisagree.validated.reversed()))!!
        assertEquals(forward.firstPlatforms, reversed.firstPlatforms)
        assertEquals(forward.secondPlatforms, reversed.secondPlatforms)
        assertEquals(forward.firstDigest, reversed.firstDigest)
        assertEquals(forward.secondDigest, reversed.secondDigest)
    }

    @Test
    fun `a mapping conflict without its id is refused rather than drafted`() {
        assertNull("ManualValidated requires the mapping id, scope and revision",
            draft(mappingContradicted))
    }

    @Test
    fun `a reader disagreement offered a mapping id is refused, not quietly stripped`() {
        // A readers-disagreement can only arise where no explicit mapping exists: the classifier
        // consults a mapping first, and a mapping plus validated evidence is either Resolved or a
        // MappingContradictedByReader conflict. A caller offering an id here contradicts its own
        // evidence, and dropping it silently would hide the caller's bug.
        assertNull(draft(readersDisagree, mapping = mappingId))
        assertNotNull("without the spurious id it drafts normally", draft(readersDisagree))
    }

    @Test
    fun `nothing that is not a conflict produces a conflict record`() {
        for (evidence in listOf(
            Evidence("game.nes"),
            Evidence("readme.txt"),
            Evidence("game.md", validated = listOf(reader("a.reader", "mega-drive", "genesis"))),
            Evidence("game.bin", validated = listOf(reader("a.reader", "saturn"))),
            Evidence("game.bin",
                explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.Root, 1),
                validated = listOf(reader("a.reader", "saturn"))),
        )) {
            assertNull(evidence.originalName, draft(evidence, mapping = mappingId))
        }
    }

    @Test
    fun `both sides carry distinct digests the store accepts as hex`() {
        val value = draft(readersDisagree)!!
        assertTrue(hexDigest(value.firstDigest))
        assertTrue(hexDigest(value.secondDigest))
        assertNotEquals("two sides of one conflict must be distinguishable",
            value.firstDigest, value.secondDigest)
    }

    @Test
    fun `the explicit mapping side names the revision that identifies the edit`() {
        // Flagged as a judgment call in the source: a reader has a version, a user's mapping has
        // a revision, and the field means "which version of this evidence" on both sides.
        val value = draft(mappingContradicted, mapping = mappingId)!!
        assertEquals(ClassificationConflictDraft.mappingVersion(6), value.firstVersion)
        assertTrue(value.firstVersion.isNotBlank())
        assertEquals("3", value.secondVersion)
    }
}
