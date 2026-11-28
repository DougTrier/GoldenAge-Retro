/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionCreateState
import com.goldenageretro.persistence.CollectionEditorFailure
import com.goldenageretro.persistence.CollectionEditorIdentity
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionNameView
import com.goldenageretro.persistence.CollectionPositionView
import com.goldenageretro.persistence.CollectionActiveView
import com.goldenageretro.persistence.CollectionMemberEditorIdentity
import com.goldenageretro.persistence.CollectionMemberEditorView
import com.goldenageretro.persistence.CollectionOutcome
import com.goldenageretro.persistence.CollectionWrite
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class CollectionStatusProjectionTest {

    @Test
    fun testCreationPending() {
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Pending)
        assertEquals(CollectionNoticePhase.PENDING, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testCreationUnknown() {
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Finished(CollectionCreateOutcome.Unknown))
        assertEquals(CollectionNoticePhase.UNCERTAIN, notice.phase)
        assertEquals(CollectionEditorFailure.UNKNOWN, notice.failure)
    }

    @Test
    fun testCreationApplied() {
        val write = CollectionWrite.Durable(UUID.randomUUID(), 1L, CollectionOutcome.APPLIED)
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Finished(CollectionCreateOutcome.Written(write)))
        assertEquals(CollectionNoticePhase.KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testCreationDraftRetainedRefused() {
        val write = CollectionWrite.Durable(UUID.randomUUID(), 1L, CollectionOutcome.DRAFT_RETAINED)
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Finished(CollectionCreateOutcome.Written(write)))
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testCreationNegativeRevision() {
        val write = CollectionWrite.Durable(UUID.randomUUID(), -1L, CollectionOutcome.APPLIED)
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Finished(CollectionCreateOutcome.Written(write)))
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testCreationRefusedCapacity() {
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Finished(CollectionCreateOutcome.Written(CollectionWrite.Capacity)))
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.CAPACITY, notice.failure)
    }

    @Test
    fun testNameKept() {
        val view = CollectionNameView("Test", "Test", "Test", 1L, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testNameDraftKept() {
        val view = CollectionNameView("Desired", "Desired", "Normalized", 2L, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.DRAFT_KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testNameContradictory() {
        val view = CollectionNameView("Desired", "Other", "Normalized", 1L, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testNameNegativeRevision() {
        val view = CollectionNameView("Test", "Test", "Test", -1L, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testNameFailedUnknown() {
        val view = CollectionNameView("Test", "Test", "Test", 1L, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.UNCERTAIN, notice.phase)
        assertEquals(CollectionEditorFailure.UNKNOWN, notice.failure)
    }

    @Test
    fun testPositionMismatch() {
        val view = CollectionPositionView(1L, 2L, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.position(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testActiveKept() {
        val view = CollectionActiveView(true, true, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.active(view)
        assertEquals(CollectionNoticePhase.KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testMemberPresent() {
        val id = CollectionMemberEditorIdentity(UUID.randomUUID(), 1L, UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID())
        val view = CollectionMemberEditorView(id, true, true, 1L, CollectionEditorStatus.KEPT, null, 1L)
        val notice = CollectionStatusProjection.member(view)
        assertEquals(CollectionNoticePhase.KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testMemberAbsentPositiveRevision() {
        val id = CollectionMemberEditorIdentity(UUID.randomUUID(), 1L, UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID())
        val view = CollectionMemberEditorView(id, false, false, 1L, CollectionEditorStatus.KEPT, null, 1L)
        val notice = CollectionStatusProjection.member(view)
        assertEquals(CollectionNoticePhase.KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testMemberAbsentZeroRevision() {
        val id = CollectionMemberEditorIdentity(UUID.randomUUID(), 1L, UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID())
        val view = CollectionMemberEditorView(id, false, false, 0L, CollectionEditorStatus.KEPT, null, 1L)
        val notice = CollectionStatusProjection.member(view)
        assertEquals(CollectionNoticePhase.KEPT, notice.phase)
        assertEquals(null, notice.failure)
    }

    @Test
    fun testMemberPresentZeroRevisionInvalid() {
        val id = CollectionMemberEditorIdentity(UUID.randomUUID(), 1L, UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID())
        val view = CollectionMemberEditorView(id, true, true, 0L, CollectionEditorStatus.KEPT, null, 1L)
        val notice = CollectionStatusProjection.member(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testCreationNotPublished() {
        val notice = CollectionStatusProjection.creation(CollectionCreateState.Finished(CollectionCreateOutcome.Written(CollectionWrite.NotPublished)))
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID, notice.failure)
    }

    @Test
    fun testNameKeptFailureNotNull() {
        val view = CollectionNameView("Test", "Test", "Test", 1L, 1L, CollectionEditorStatus.KEPT, CollectionEditorFailure.CONFLICT)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testNameFailedNullFailure() {
        val view = CollectionNameView("Test", "Test", "Test", 1L, 1L, CollectionEditorStatus.FAILED, null)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testNameEffectiveMatchRawMismatch() {
        val view = CollectionNameView("Normalized", "Raw", "Normalized", 1L, 1L, CollectionEditorStatus.KEPT, null)
        val notice = CollectionStatusProjection.name(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testPositionKeptFailureNotNull() {
        val view = CollectionPositionView(1L, 1L, 1L, CollectionEditorStatus.KEPT, CollectionEditorFailure.INVALID)
        val notice = CollectionStatusProjection.position(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testActiveFailedNullFailure() {
        val view = CollectionActiveView(true, true, 1L, CollectionEditorStatus.FAILED, null)
        val notice = CollectionStatusProjection.active(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }

    @Test
    fun testMemberKeptFailureNotNull() {
        val id = CollectionMemberEditorIdentity(UUID.randomUUID(), 1L, UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID())
        val view = CollectionMemberEditorView(id, true, true, 1L, CollectionEditorStatus.KEPT, CollectionEditorFailure.BUSY, 1L)
        val notice = CollectionStatusProjection.member(view)
        assertEquals(CollectionNoticePhase.FAILED, notice.phase)
        assertEquals(CollectionEditorFailure.INVALID_ACKNOWLEDGMENT, notice.failure)
    }
    @Test
    fun testCreationTypedRefusalsTable() {
        val cases = listOf(
            CollectionWrite.Conflict(1L) to CollectionEditorFailure.CONFLICT,
            CollectionWrite.Changed to CollectionEditorFailure.CONFLICT,
            CollectionWrite.InvalidCommand to CollectionEditorFailure.INVALID,
            CollectionWrite.IdentityChanged to CollectionEditorFailure.INVALID,
            CollectionWrite.NotPublished to CollectionEditorFailure.INVALID,
            CollectionWrite.OperationIdReused to CollectionEditorFailure.OPERATION_REUSED,
            CollectionWrite.WrongGeneration to CollectionEditorFailure.WRONG_GENERATION,
            CollectionWrite.OutcomeExpired to CollectionEditorFailure.EXPIRED,
            CollectionWrite.Capacity to CollectionEditorFailure.CAPACITY,
            CollectionWrite.RevisionExhausted to CollectionEditorFailure.REVISION_EXHAUSTED,
            CollectionWrite.NotFound to CollectionEditorFailure.NOT_FOUND,
            CollectionWrite.Inactive to CollectionEditorFailure.INACTIVE
        )

        for ((write, expectedFailure) in cases) {
            val state = CollectionCreateState.Finished(CollectionCreateOutcome.Written(write))
            val notice = CollectionStatusProjection.creation(state)
            assertEquals(CollectionNoticePhase.FAILED, notice.phase)
            assertEquals(expectedFailure, notice.failure)
        }
    }

    @Test
    fun testEditorLatestIntentPrecedence() {
        // Name
        val pendingName = CollectionNameView("Desired", "Durable", "Durable", 1L, 1L, CollectionEditorStatus.PENDING, null)
        assertEquals(CollectionNoticePhase.PENDING, CollectionStatusProjection.name(pendingName).phase)

        val failedName = CollectionNameView("Durable", "Durable", "Durable", 1L, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.CONFLICT)
        val noticeFailedName = CollectionStatusProjection.name(failedName)
        assertEquals(CollectionNoticePhase.FAILED, noticeFailedName.phase)
        assertEquals(CollectionEditorFailure.CONFLICT, noticeFailedName.failure)

        val unknownName = CollectionNameView("Durable", "Durable", "Durable", 1L, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN)
        val noticeUnknownName = CollectionStatusProjection.name(unknownName)
        assertEquals(CollectionNoticePhase.UNCERTAIN, noticeUnknownName.phase)
        assertEquals(CollectionEditorFailure.UNKNOWN, noticeUnknownName.failure)

        // Position
        val pendingPos = CollectionPositionView(2L, 1L, 1L, CollectionEditorStatus.PENDING, null)
        assertEquals(CollectionNoticePhase.PENDING, CollectionStatusProjection.position(pendingPos).phase)

        val failedPos = CollectionPositionView(1L, 1L, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.CONFLICT)
        assertEquals(CollectionNoticePhase.FAILED, CollectionStatusProjection.position(failedPos).phase)

        val unknownPos = CollectionPositionView(1L, 1L, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN)
        assertEquals(CollectionNoticePhase.UNCERTAIN, CollectionStatusProjection.position(unknownPos).phase)

        // Active
        val pendingActive = CollectionActiveView(true, false, 1L, CollectionEditorStatus.PENDING, null)
        assertEquals(CollectionNoticePhase.PENDING, CollectionStatusProjection.active(pendingActive).phase)

        val failedActive = CollectionActiveView(true, true, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.CONFLICT)
        assertEquals(CollectionNoticePhase.FAILED, CollectionStatusProjection.active(failedActive).phase)

        val unknownActive = CollectionActiveView(true, true, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN)
        assertEquals(CollectionNoticePhase.UNCERTAIN, CollectionStatusProjection.active(unknownActive).phase)

        // Member
        val id = CollectionMemberEditorIdentity(UUID.randomUUID(), 1L, UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID())
        val pendingMember = CollectionMemberEditorView(id, true, false, 1L, CollectionEditorStatus.PENDING, null, 1L)
        assertEquals(CollectionNoticePhase.PENDING, CollectionStatusProjection.member(pendingMember).phase)

        val failedMember = CollectionMemberEditorView(id, true, true, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.CONFLICT, 1L)
        assertEquals(CollectionNoticePhase.FAILED, CollectionStatusProjection.member(failedMember).phase)

        val unknownMember = CollectionMemberEditorView(id, true, true, 1L, CollectionEditorStatus.FAILED, CollectionEditorFailure.UNKNOWN, 1L)
        assertEquals(CollectionNoticePhase.UNCERTAIN, CollectionStatusProjection.member(unknownMember).phase)
    }
}
