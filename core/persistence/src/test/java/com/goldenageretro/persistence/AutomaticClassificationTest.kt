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
import com.goldenageretro.persistence.AutomaticClassification.LocalIdentity
import com.goldenageretro.persistence.AutomaticClassification.Reason
import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The classifier's refusals, which are the part worth testing.
 *
 * Almost every test here asserts that something is **not** concluded. That is the shape of the
 * DOC-18.03 contract: a filename is untrusted text, so the failure that matters is not "we could
 * not identify this file" but "we identified it from a string somebody chose".
 */
class AutomaticClassificationTest {

    private fun validated(vararg platforms: String) = ValidatedEvidence(
        readerId = "test.reader", readerVersion = "1",
        platformIds = platforms.toList(), status = ValidatedEvidence.Status.Validated)

    // --- The central refusal -------------------------------------------------------------

    @Test
    fun `a suffix with exactly one candidate still needs a platform`() {
        // The case a reasonable implementation gets wrong. ".nes" lists one candidate, and
        // resolving it would mean the file's NAME decided how its bytes are read.
        val decision = AutomaticClassification.classify(Evidence(originalName = "game.nes"))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
        assertNull(decision.selectedPlatformId)
        assertEquals(listOf("nes"), decision.candidatePlatformIds)
        assertEquals(Reason.SuffixSuggestsOnly, decision.reason)
        assertEquals(ClassificationEvidenceSource.RuleHint, decision.source)
    }

    @Test
    fun `a misleading name cannot override what a reader proved`() {
        val decision = AutomaticClassification.classify(
            Evidence(originalName = "definitely.gba", validated = listOf(validated("nes"))))
        assertEquals(ClassificationProposalOutcome.Resolved, decision.outcome)
        assertEquals("nes", decision.selectedPlatformId)
    }

    @Test
    fun `folder and title hints neither resolve nor conflict`() {
        // DOC-18.03: hints may not conflict with a validated header as though authoritative.
        val hinted = Evidence(
            originalName = "disc.bin",
            folderHints = listOf("PlayStation", "Sega Saturn"),
            titleHints = listOf("Some Title (USA)"))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform,
            AutomaticClassification.classify(hinted).outcome)

        val withReader = hinted.copy(validated = listOf(validated("saturn")))
        val decision = AutomaticClassification.classify(withReader)
        assertEquals("a hint must not turn a proven platform into a conflict",
            ClassificationProposalOutcome.Resolved, decision.outcome)
        assertEquals("saturn", decision.selectedPlatformId)
    }

    @Test
    fun `an unknown suffix stays a discoverable observation`() {
        val decision = AutomaticClassification.classify(Evidence(originalName = "notes.txt"))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
        assertEquals(Reason.UnknownSuffix, decision.reason)
        assertNull("an unknown file is not attributed to a rule", decision.ruleId)
    }


    // --- Hostile names (INV-09) -----------------------------------------------------------

    @Test
    fun `hostile names are classified as text, never interpreted`() {
        // The module's hostile-source fixtures use exactly these shapes. A name is data: it is
        // never a path to walk, a statement to run, or a format string to expand. The classifier
        // only ever asks what it ends with, which is why none of these can do anything -- but
        // the cases are pinned so a future matcher that parses names fails here first.
        val hostile = listOf(
            "..\\..\\windows\\system32\\config.nes",
            "/absolute/root/game.nes",
            "'; DROP TABLE game_identity;--.nes",
            "%s%n%d%08x.nes",
            "game\u0000name.nes",
            "\u202Eexe.nes",
        )
        for (name in hostile) {
            val decision = AutomaticClassification.classify(Evidence(originalName = name))
            assertEquals(name, ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
            assertNull(name, decision.selectedPlatformId)
            assertEquals(name, listOf("nes"), decision.candidatePlatformIds)
        }
    }

    @Test
    fun `an unbounded name is refused rather than matched`() {
        // INV-09: work stays bounded for hostile names. A name longer than the comparison bound
        // matches no rule at all, which is an observation, not a crash and not a guess.
        val long = "a".repeat(ClassificationRules.MAX_COMPARISON_LENGTH) + ".nes"
        val decision = AutomaticClassification.classify(Evidence(originalName = long))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
        assertEquals(Reason.UnknownSuffix, decision.reason)
        assertTrue(decision.candidatePlatformIds.isEmpty())
    }

    @Test
    fun `suffix matching is case-insensitive and prefers the longest known suffix`() {
        assertEquals(listOf("nes"),
            AutomaticClassification.classify(Evidence("GAME.NES")).candidatePlatformIds)
        // ".m3u8" also ends with the known ".m3u"; resolving the shorter rule would read a
        // strict-UTF-8 playlist under the looser reader.
        assertEquals("playlist.m3u8", ClassificationRules.match("disc.m3u8")?.ruleId)
        assertEquals("playlist.m3u", ClassificationRules.match("disc.m3u")?.ruleId)
    }

    // --- Precedence ----------------------------------------------------------------------

    @Test
    fun `an explicit mapping resolves when nothing contradicts it`() {
        val decision = AutomaticClassification.classify(Evidence(
            originalName = "game.bin",
            explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.ContentSet, 4)))
        assertEquals(ClassificationProposalOutcome.Resolved, decision.outcome)
        assertEquals("saturn", decision.selectedPlatformId)
        assertEquals(ClassificationEvidenceSource.ExplicitMapping, decision.source)
    }

    @Test
    fun `a reader contradicting the user's mapping is a visible conflict, not an override`() {
        val decision = AutomaticClassification.classify(Evidence(
            originalName = "game.bin",
            explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.Root, 1),
            validated = listOf(validated("playstation"))))
        assertEquals(ClassificationProposalOutcome.Conflict, decision.outcome)
        assertNull("a conflict selects nothing; silently picking either side is the bug",
            decision.selectedPlatformId)
        assertTrue(decision.candidatePlatformIds.containsAll(listOf("saturn", "playstation")))
        assertEquals(Reason.MappingContradictedByReader, decision.reason)
    }

    @Test
    fun `a mapping agreeing with the reader resolves rather than conflicting`() {
        val decision = AutomaticClassification.classify(Evidence(
            originalName = "game.bin",
            explicitMapping = ExplicitMapping("playstation", ClassificationMappingScope.Ancestor, 2),
            validated = listOf(validated("playstation"))))
        assertEquals(ClassificationProposalOutcome.Resolved, decision.outcome)
        assertEquals("playstation", decision.selectedPlatformId)
    }

    @Test
    fun `two readers that disagree are a conflict, never a majority vote`() {
        val decision = AutomaticClassification.classify(Evidence(
            originalName = "game.chd",
            validated = listOf(validated("playstation"), validated("saturn"))))
        assertEquals(ClassificationProposalOutcome.Conflict, decision.outcome)
        assertEquals(Reason.ReadersDisagree, decision.reason)
        assertNull(decision.selectedPlatformId)
    }

    @Test
    fun `one reader proving two platforms needs a platform rather than conflicting`() {
        // Not a contradiction: nothing disagrees, the evidence simply does not narrow.
        // DOC-18.03 -- "Multiple valid candidates remain Needs platform." The conflict store
        // agrees by omission: its reasons are ManualValidated and ValidatedValidated, and a
        // single reader's several candidates fits neither, so a Conflict would be unrecordable.
        val decision = AutomaticClassification.classify(Evidence(
            originalName = "game.md", validated = listOf(validated("mega-drive", "genesis"))))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
        assertEquals(Reason.SeveralCandidates, decision.reason)
        assertEquals(listOf("mega-drive", "genesis"), decision.candidatePlatformIds)
        assertNull(decision.selectedPlatformId)
    }

    @Test
    fun `a genesis or mega drive suffix suggests the one platform both names share and never resolves it`() {
        // Rule set 1 still lists both regional names; the owner chose one platform with both names.
        for (name in listOf("game.md", "game.gen", "GAME.GEN")) {
            val decision = AutomaticClassification.classify(Evidence(originalName = name))
            assertEquals(name, ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
            assertEquals(name, Reason.SuffixSuggestsOnly, decision.reason)
            assertEquals(name, listOf("mega-drive"), decision.candidatePlatformIds)
            assertNull(name, decision.selectedPlatformId)
        }
    }

    @Test
    fun `every conflict the classifier produces maps to a reason the store can record`() {
        // The store carries exactly two: ManualValidated and ValidatedValidated. A Conflict the
        // classifier can produce but the store cannot name would be unrecordable evidence.
        val conflicts = listOf(
            Evidence("game.bin",
                explicitMapping = ExplicitMapping("saturn", ClassificationMappingScope.Root, 1),
                validated = listOf(validated("playstation"))) to Reason.MappingContradictedByReader,
            Evidence("game.chd",
                validated = listOf(validated("playstation"), validated("saturn")))
                to Reason.ReadersDisagree)
        for ((evidence, expected) in conflicts) {
            val decision = AutomaticClassification.classify(evidence)
            assertEquals(ClassificationProposalOutcome.Conflict, decision.outcome)
            assertEquals(expected, decision.reason)
            val recordable = when (decision.reason) {
                Reason.MappingContradictedByReader -> ClassificationConflictReason.ManualValidated
                Reason.ReadersDisagree -> ClassificationConflictReason.ValidatedValidated
                else -> null
            }
            assertNotNull("no conflict reason for " + decision.reason, recordable)
        }
    }

    // --- Identity evidence ---------------------------------------------------------------

    @Test
    fun `an exact local identity match may settle an ambiguity`() {
        val decision = AutomaticClassification.classify(Evidence(
            originalName = "game.md",
            localIdentity = LocalIdentity("sha256", "1", "mega-drive", exactMatch = true)))
        assertEquals(ClassificationProposalOutcome.Resolved, decision.outcome)
        assertEquals("mega-drive", decision.selectedPlatformId)
        assertEquals(ClassificationEvidenceSource.LocalIdentity, decision.source)
    }

    @Test
    fun `a weak or unnamed fingerprint cannot resolve anything`() {
        val partial = LocalIdentity("sha256", "1", "mega-drive", exactMatch = false)
        val unnamed = LocalIdentity("", "", "mega-drive", exactMatch = true)
        for (identity in listOf(partial, unnamed)) {
            val decision = AutomaticClassification.classify(
                Evidence(originalName = "game.md", localIdentity = identity))
            assertEquals(ClassificationProposalOutcome.NeedsPlatform, decision.outcome)
            assertNull(decision.selectedPlatformId)
        }
    }

    // --- Failure states preserve the user's library ---------------------------------------

    @Test
    fun `a failed recheck retains the previous assignment instead of erasing it`() {
        // INV-02 and DOC-18.03 together: an unreadable source is not an empty one, and a read
        // error must never clear a choice. The retained value travels beside the outcome so a
        // reader cannot mistake it for current evidence.
        for (evidence in listOf(
            Evidence(originalName = "game.bin", previousAssignment = "saturn", boundExceeded = true),
            Evidence(originalName = "game.bin", previousAssignment = "saturn",
                validated = listOf(validated("saturn").copy(
                    status = ValidatedEvidence.Status.InvalidStructure))),
            Evidence(originalName = "game.bin", previousAssignment = "saturn",
                validated = listOf(validated("saturn").copy(
                    status = ValidatedEvidence.Status.UnsupportedVersion))),
        )) {
            val decision = AutomaticClassification.classify(evidence)
            assertEquals("saturn", decision.retainedAssignment)
            assertNull("a retained choice is not a current conclusion", decision.selectedPlatformId)
        }
    }

    @Test
    fun `outcomes distinguish invalid, unsupported and bounded`() {
        fun outcomeFor(status: ValidatedEvidence.Status) = AutomaticClassification.classify(
            Evidence(originalName = "game.cue",
                validated = listOf(validated("x").copy(status = status)))).outcome

        assertEquals(ClassificationProposalOutcome.Invalid,
            outcomeFor(ValidatedEvidence.Status.InvalidStructure))
        assertEquals(ClassificationProposalOutcome.Unsupported,
            outcomeFor(ValidatedEvidence.Status.UnsupportedVersion))
        assertEquals(ClassificationProposalOutcome.NeedsPlatform,
            outcomeFor(ValidatedEvidence.Status.Deferred))
        assertEquals(ClassificationProposalOutcome.LimitReached, AutomaticClassification.classify(
            Evidence(originalName = "game.cue", boundExceeded = true)).outcome)
    }

    @Test
    fun `every decision records the rule set version it was made under`() {
        // A later rule version schedules bounded re-evaluation of affected observations, which
        // is only possible if each decision says which version produced it.
        for (name in listOf("game.nes", "game.unknown", "game.cue")) {
            assertEquals(ClassificationRules.RULE_SET_VERSION,
                AutomaticClassification.classify(Evidence(originalName = name)).ruleSetVersion)
        }
    }
}
