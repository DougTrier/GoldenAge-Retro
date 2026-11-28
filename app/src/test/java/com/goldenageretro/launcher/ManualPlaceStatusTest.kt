/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualRefusal
import com.goldenageretro.persistence.ManualRestoreIssue
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the reader is told about the remembered place (baseline 178; INV-89/90/91/92/41): Pending until the latest keep
 * is durable, Kept only for that keep, never changed by an older keep's completion, a bounded number of rebases, one
 * exact retry, distinct refusals, and distinct restore notices. Every expected status and step is written out.
 */
class ManualPlaceStatusTest {
    private val older = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val newer = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val pendingNewer = ManualKeepState().submitted(older).submitted(newer)

    private fun after(result: ManualKeepResult, rebases: Int = 2, retried: Boolean = false, op: UUID = newer) =
        pendingNewer.finished(op, result, rebases, retried)

    // 01
    @Test fun aSubmittedKeepIsPendingUntilItsResult() =
        assertEquals(ManualKeepState(newer, ManualKeepStatus.Pending), pendingNewer)

    // 02
    @Test fun onlyTheLatestKeepsDurableResultIsKept() =
        assertEquals(ManualKeepState(newer, ManualKeepStatus.Kept) to ManualKeepStep.Done,
            after(ManualKeepResult.Kept(9)))

    // 03
    @Test fun anOlderKeepsCompletionChangesNothing() {
        for (result in listOf(ManualKeepResult.Kept(3), ManualKeepResult.Refused(ManualRefusal.Capacity),
            ManualKeepResult.Unknown(false))) {
            assertEquals("$result from the older keep", pendingNewer to ManualKeepStep.Stop, after(result, op = older))
        }
    }

    // 04
    @Test fun aKeepReplacedByANewerOneIsNotAFailure() =
        assertEquals(pendingNewer to ManualKeepStep.Stop, after(ManualKeepResult.Superseded(UUID.randomUUID())))

    // 05
    @Test fun aConflictRebasesTheCurrentIntent() =
        assertEquals(pendingNewer to ManualKeepStep.Rebase, after(ManualKeepResult.Conflict(7)))

    // 06
    @Test fun anExpiredEpochOrFailedPredecessorAlsoRebases() {
        assertEquals(pendingNewer to ManualKeepStep.Rebase, after(ManualKeepResult.Expired))
        assertEquals(pendingNewer to ManualKeepStep.Rebase, after(ManualKeepResult.PredecessorFailed(older)))
    }

    // 07
    @Test fun rebasesAreBoundedThenTheKeepFails() =
        assertEquals(ManualKeepState(newer, ManualKeepStatus.Failed) to ManualKeepStep.Stop,
            after(ManualKeepResult.Conflict(7), rebases = 0))

    // 08
    @Test fun anUnknownOutcomeWithItsCommandIsRetriedOnce() {
        assertEquals(pendingNewer to ManualKeepStep.Retry, after(ManualKeepResult.Unknown(true)))
        assertEquals("a second unknown stays unknown",
            ManualKeepState(newer, ManualKeepStatus.Unknown) to ManualKeepStep.Stop,
            after(ManualKeepResult.Unknown(true), retried = true))
    }

    // 09
    @Test fun anUnknownOutcomeWithoutACommandStaysUnknown() =
        assertEquals(ManualKeepState(newer, ManualKeepStatus.Unknown) to ManualKeepStep.Stop,
            after(ManualKeepResult.Unknown(false)))

    // 10
    @Test fun aQueryTheStoreCannotHoldIsNotKeepableNotFailed() =
        assertEquals(ManualKeepState(newer, ManualKeepStatus.NotKeepable),
            pendingNewer.refused(ManualRefusal.NotRepresentable))

    // 11
    @Test fun aNewerVersionsPlaceMakesKeepingReadOnlyAndStaysSo() {
        val readOnly = pendingNewer.refused(ManualRefusal.NewerCheckpoint)
        assertEquals(ManualKeepState(newer, ManualKeepStatus.ReadOnly), readOnly)
        assertEquals("a later submission does not pretend to be pending", ManualKeepStatus.ReadOnly,
            readOnly.submitted(UUID.randomUUID()).status)
    }

    // 12
    @Test fun otherRefusalsAreAVisibleFailure() {
        val reasons = listOf(ManualRefusal.Busy, ManualRefusal.Capacity, ManualRefusal.Closed,
            ManualRefusal.RecoveryRequired, ManualRefusal.Invalid)
        for (reason in reasons) {
            assertEquals("$reason", ManualKeepStatus.Failed, pendingNewer.refused(reason).status)
            assertEquals("$reason as a result", ManualKeepStatus.Failed,
                after(ManualKeepResult.Refused(reason)).first.status)
        }
    }

    // 13
    @Test fun restoreNoticesAreDistinctAndNewerComesFirst() {
        assertEquals(ManualRestoreNotice.None, restoreNotice(emptySet()))
        assertEquals(ManualRestoreNotice.Unread, restoreNotice(setOf(ManualRestoreIssue.InvalidCheckpoint)))
        assertEquals(ManualRestoreNotice.Newer, restoreNotice(setOf(ManualRestoreIssue.NewerCheckpoint,
            ManualRestoreIssue.InvalidCheckpoint)))
        assertEquals(ManualRestoreNotice.DataMismatch, restoreNotice(setOf(ManualRestoreIssue.LookupFailed)))
    }

    // 15 (178C1)
    @Test fun aNewerPlaceIsQueuedAtOnceAndNoEarlierKeepCanChangeIt() {
        val queued = pendingNewer.queued()
        assertEquals(ManualKeepState(null, ManualKeepStatus.Queued), queued)
        for (operation in listOf(older, newer)) {
            assertEquals("$operation finishing after a newer place leaves it queued", queued to ManualKeepStep.Stop,
                queued.finished(operation, ManualKeepResult.Kept(4), 2, false))
        }
    }

    // 16 (178C1)
    @Test fun aReadOnlySlotStaysReadOnlyWhenANewerPlaceIsQueued() =
        assertEquals(ManualKeepState(null, ManualKeepStatus.ReadOnly),
            pendingNewer.refused(ManualRefusal.NewerCheckpoint).queued())

    // 17 (178C1)
    @Test fun queuedAndPendingBothReadAsStillKeepingAndOnlyKeptReadsAsKept() {
        val none = ManualRestoreNotice.None
        assertEquals(R.string.manual_place_pending, statusText(ManualKeepStatus.Queued, none))
        assertEquals(R.string.manual_place_pending, statusText(ManualKeepStatus.Pending, none))
        assertEquals("kept says nothing more aloud", null, statusText(ManualKeepStatus.Kept, none))
        assertEquals(R.string.manual_place_not_kept, statusText(ManualKeepStatus.Failed, none))
        assertEquals("newer is said once, by the notice", null,
            statusText(ManualKeepStatus.ReadOnly, ManualRestoreNotice.Newer))
        assertEquals(R.string.manual_place_newer, statusText(ManualKeepStatus.ReadOnly, none))
        assertEquals(R.string.manual_topic_gone, noticeText(ManualRestoreNotice.TopicGone))
        assertEquals(R.string.manual1229_content_updated, noticeText(ManualRestoreNotice.Updated))
    }

    // 14
    @Test fun aChangedOrMissingTopicSaysSo() {
        assertEquals("updated text does not mean an existing topic is missing", ManualRestoreNotice.Updated,
            restoreNotice(setOf(ManualRestoreIssue.ContentUpdated)))
        assertEquals("a genuinely missing topic keeps its specific reason", ManualRestoreNotice.TopicGone,
            restoreNotice(setOf(ManualRestoreIssue.ContentUpdated, ManualRestoreIssue.TopicMissing)))
        val issues = listOf(ManualRestoreIssue.TopicMissing,
            ManualRestoreIssue.AnchorMissing, ManualRestoreIssue.SelectionMissing, ManualRestoreIssue.ArticleFallback)
        for (issue in issues) {
            assertEquals("$issue", ManualRestoreNotice.TopicGone, restoreNotice(setOf(issue)))
        }
    }
}
