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

/**
 * The bridge between the classifier and the evidence store.
 *
 * Every draft these produce is checked against [structurallyValid] — the store's own rule — so
 * these tests cannot pass while the store would refuse the result. That is the point of sharing
 * the rule rather than restating it.
 */
class ClassificationProposalDraftTest {

    private val proposalId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val gameId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val fingerprint = "a".repeat(64)

    private fun draft(evidence: Evidence, mappingId: UUID? = null) =
        ClassificationProposalDraft.from(
            decision = AutomaticClassification.classify(evidence),
            evidence = evidence,
            proposalId = proposalId,
            candidateGameId = gameId,
            outcomeRevision = 7,
            outcomeFingerprint = fingerprint,
            mappingId = mappingId)

    private fun validated(vararg platforms: String) = ValidatedEvidence(
        "test.reader", "1", platforms.toList(), ValidatedEvidence.Status.Validated)

    @Test
    fun `a resolved proposal carries exactly the conclusion, not the wider candidate list`() {
        // The store refuses anything else, and it is easy to get wrong: ".md" lists two
        // candidates, and the reader proved one of them.
        val value = draft(Evidence("game.md", validated = listOf(validated("mega-drive"))))
        assertNotNull(value)
        assertEquals(listOf("mega-drive"), value!!.platformIds)
        assertEquals("mega-drive", value.selectedPlatformId)
        assertTrue(value.structurallyValid())
    }

    @Test
    fun `an unresolved proposal carries sorted distinct candidates and selects nothing`() {
        val value = draft(Evidence("game.bin", validated = listOf(validated("saturn", "playstation", "saturn"))))
        assertNotNull(value)
        assertEquals(listOf("playstation", "saturn"), value!!.platformIds)
        assertNull(value.selectedPlatformId)
        assertTrue(value.structurallyValid())
        // Rule set 1's two regional names for one console arrive as the one platform (PLATFORM-EVIDENCE Part E).
        assertEquals(listOf("mega-drive"), draft(Evidence("game.md"))!!.platformIds)
    }

    @Test
    fun `a candidate with no candidate platforms yields no proposal at all`() {
        // An unknown suffix is a discoverable observation, not a proposal about platforms.
        // Inventing a placeholder to satisfy the contract would put a guess in the evidence store.
        assertNull(draft(Evidence("readme.txt")))
        assertNull(draft(Evidence("disc.bin")))
    }

    @Test
    fun `every outcome the classifier can produce is either a valid draft or no draft`() {
        // The property that matters: never a draft the store would refuse.
        val cases = listOf(
            Evidence("game.nes"),
            Evidence("game.md"),
            Evidence("readme.txt"),
            Evidence("game.cue", validated = listOf(
                validated("x").copy(status = ValidatedEvidence.Status.InvalidStructure))),
            Evidence("game.gba", validated = listOf(
                validated("x").copy(status = ValidatedEvidence.Status.UnsupportedVersion))),
            Evidence("game.chd", validated = listOf(validated("playstation"), validated("saturn"))),
            Evidence("game.nes", boundExceeded = true),
            Evidence("game.nes", previousAssignment = "nes", boundExceeded = true),
        )
        for (evidence in cases) {
            val value = draft(evidence)
            if (value != null) {
                assertTrue("draft for ${evidence.originalName} would be refused by the store",
                    value.structurallyValid())
            }
        }
    }

    @Test
    fun `a mapping id without a mapping, or the reverse, is refused rather than drafted`() {
        // The store treats scope and id as one fact in two fields and refuses either alone.
        assertNull("an id with no mapping evidence is a caller bug, not a draft",
            draft(Evidence("game.nes"), mappingId = UUID.randomUUID()))
        val mapped = Evidence("game.bin",
            explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.Root, 3))
        assertNull("a mapping with no id cannot be recorded", draft(mapped))
    }

    @Test
    fun `a mapping drafted with its id records the scope and revision the store checks`() {
        val mappingId = UUID.fromString("00000000-0000-4000-8000-000000000003")
        val mapped = Evidence("game.bin",
            explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.Ancestor, 5))
        val value = draft(mapped, mappingId = mappingId)
        assertNotNull(value)
        assertEquals(ClassificationMappingScope.Ancestor, value!!.mappingScope)
        assertEquals(5L, value.expectedMappingRevision)
        assertEquals(mappingId, value.mappingId)
        assertTrue(value.structurallyValid())
    }

    // --- The digest ----------------------------------------------------------------------

    @Test
    fun `the evidence digest is stable across runs and is hex the store accepts`() {
        val evidence = Evidence("game.md",
            validated = listOf(validated("mega-drive")), folderHints = listOf("Sega"))
        val once = ClassificationProposalDraft.evidenceDigest(evidence)
        assertEquals(once, ClassificationProposalDraft.evidenceDigest(evidence))
        assertTrue(hexDigest(once))
    }

    @Test
    fun `reader order does not change the digest, but reader content does`() {
        val a = validated("mega-drive").copy(readerId = "a.reader")
        val b = validated("genesis").copy(readerId = "b.reader")
        val forward = Evidence("game.md", validated = listOf(a, b))
        val reversed = Evidence("game.md", validated = listOf(b, a))
        assertEquals("the same observations in another order are the same observation",
            ClassificationProposalDraft.evidenceDigest(forward),
            ClassificationProposalDraft.evidenceDigest(reversed))
        assertNotEquals(ClassificationProposalDraft.evidenceDigest(forward),
            ClassificationProposalDraft.evidenceDigest(
                Evidence("game.md", validated = listOf(a, b.copy(readerVersion = "2")))))
    }

    @Test
    fun `no rearrangement of hint text can collide with another evidence set`() {
        // Length-prefixed fields exist for exactly this: without them a folder hint ending in a
        // separator and a title hint beginning with one would digest identically.
        val first = Evidence("game.md", folderHints = listOf("Sega", "Mega"))
        val second = Evidence("game.md", folderHints = listOf("SegaMega"))
        assertNotEquals(ClassificationProposalDraft.evidenceDigest(first),
            ClassificationProposalDraft.evidenceDigest(second))

        val third = Evidence("game.md", folderHints = listOf("Sega"), titleHints = listOf("Mega"))
        assertNotEquals(ClassificationProposalDraft.evidenceDigest(first),
            ClassificationProposalDraft.evidenceDigest(third))
    }

    @Test
    fun `a hint change is a different observation even though it changes no outcome`() {
        val plain = Evidence("game.md")
        val hinted = Evidence("game.md", folderHints = listOf("Sega"))
        assertEquals("hints must not change the outcome",
            AutomaticClassification.classify(plain).outcome,
            AutomaticClassification.classify(hinted).outcome)
        assertNotEquals("but they are part of what was observed",
            ClassificationProposalDraft.evidenceDigest(plain),
            ClassificationProposalDraft.evidenceDigest(hinted))
    }
}
