/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionEditorEdit
import com.goldenageretro.persistence.CollectionEditorOpen
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionMemberEditorOpen
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.CollectionOutcome
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionEditors
import com.goldenageretro.persistence.LibraryCollectionMemberEditors
import com.goldenageretro.persistence.LibraryCollections
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual public shared-store outcomes feed pure status bindings; no owner data or simulated writes. */
@RunWith(AndroidJUnit4::class)
class CollectionStatusStoreWiringTest {
    private lateinit var fixture: GenreEditorFixture
    private lateinit var collections: LibraryCollections

    @Before fun prepare() = runBlocking {
        fixture = GenreEditorFixture()
        collections = LibraryCollections.open(fixture.context)
    }

    @After fun close() {
        if (::fixture.isInitialized) fixture.close()
    }

    private suspend fun create(name: String = "Controller collection"): UUID {
        val id = UUID.randomUUID()
        val admission = LibraryCollectionCreate.submit(fixture.context, name, 0, collectionId = id)
        assertTrue("Actual store admission: $admission", admission is CollectionCreateAdmission.Accepted)
        val handle = (admission as CollectionCreateAdmission.Accepted).handle
        val outcome = withTimeout(20_000) { handle.await() }
        assertTrue(outcome is CollectionCreateOutcome.Written)
        val write = (outcome as CollectionCreateOutcome.Written).write
        assertTrue(write is CollectionWrite.Durable)
        val durable = write as CollectionWrite.Durable
        assertEquals(CollectionOutcome.APPLIED, durable.outcome)
        assertTrue(durable.revision > 0)
        assertEquals(handle.request.operationId, durable.operationId)
        assertEquals(CollectionStatusNotice(CollectionNoticePhase.KEPT),
            CollectionStatusProjection.creation(handle.state.value))
        return id
    }

    @Test fun exactCreateReceiptFeedsKeptAndReopeningDoesNotCreateAgain() = runBlocking {
        val id = create()
        val before = (collections.get(id) as CollectionOneRead.Ready).view
        val opened = LibraryCollectionEditors.open(fixture.context, id)
        assertTrue(opened is CollectionEditorOpen.Opened)
        val editor = (opened as CollectionEditorOpen.Opened).editor
        try {
            assertEquals(CollectionNoticePhase.KEPT, CollectionStatusProjection.name(editor.state.value.name).phase)
            assertEquals(CollectionNoticePhase.KEPT,
                CollectionStatusProjection.position(editor.state.value.position).phase)
            assertEquals(CollectionNoticePhase.KEPT,
                CollectionStatusProjection.active(editor.state.value.active).phase)
        } finally { editor.close() }
        val after = (collections.get(id) as CollectionOneRead.Ready).view
        assertEquals(before, after)
        assertEquals(9, fixture.games.size)
    }

    @Test fun realRetainedDraftAndIndependentFieldsKeepDistinctDurableMeaning() = runBlocking {
        val id = create()
        val before = (collections.get(id) as CollectionOneRead.Ready).view
        val editor = (LibraryCollectionEditors.open(fixture.context, id) as CollectionEditorOpen.Opened).editor
        try {
            assertEquals(CollectionEditorEdit.Accepted, editor.rename(""))
            val draft = withTimeout(20_000) { editor.state.first {
                it.name.desired == "" && it.name.status == CollectionEditorStatus.KEPT &&
                    it.name.draftRevision > before.draftRevision
            } }
            val notice = CollectionStatusProjection.name(draft.name)
            assertEquals(CollectionNoticePhase.DRAFT_KEPT, notice.phase)
            assertNull(notice.failure)
            assertEquals("", draft.name.durableDraft)
            assertEquals(before.name, draft.name.durableName)
            assertEquals(before.nameRevision, draft.name.nameRevision)
            assertEquals(CollectionEditorEdit.Accepted, editor.reposition(17))
            assertEquals(CollectionEditorEdit.Accepted, editor.setActive(false))
            val settled = withTimeout(20_000) { editor.state.first {
                it.position.status == CollectionEditorStatus.KEPT && it.position.durable == 17L &&
                    it.active.status == CollectionEditorStatus.KEPT && !it.active.durable
            } }
            assertEquals(CollectionNoticePhase.KEPT, CollectionStatusProjection.position(settled.position).phase)
            assertEquals(CollectionNoticePhase.KEPT, CollectionStatusProjection.active(settled.active).phase)
            assertEquals(CollectionNoticePhase.DRAFT_KEPT, CollectionStatusProjection.name(settled.name).phase)
            val actual = (collections.get(id) as CollectionOneRead.Ready).view
            assertEquals("", actual.draftName)
            assertEquals(before.name, actual.name)
            assertEquals(17L, actual.position)
            assertFalse(actual.active)
            assertEquals(before.memberCount, actual.memberCount)
        } finally { editor.close() }
    }

    @Test fun realAbsentMembershipAndRetainedAbsentRevisionBothProjectKept() = runBlocking {
        val id = create()
        val game = fixture.games[0]
        val editor = (LibraryCollectionMemberEditors.open(fixture.context, id, game.gameId,
            game.identityLinkRevision) as CollectionMemberEditorOpen.Opened).editor
        try {
            val initial = editor.state.value
            assertEquals(0L, initial.pairRevision)
            assertFalse(initial.durable)
            assertEquals(CollectionNoticePhase.KEPT, CollectionStatusProjection.member(initial).phase)
            assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(true))
            val present = withTimeout(20_000) { editor.state.first {
                it.status == CollectionEditorStatus.KEPT && it.desired && it.durable && it.pairRevision > 0
            } }
            assertEquals(CollectionNoticePhase.KEPT, CollectionStatusProjection.member(present).phase)
            assertEquals(CollectionEditorEdit.Accepted, editor.setPresent(false))
            val absent = withTimeout(20_000) { editor.state.first {
                it.status == CollectionEditorStatus.KEPT && !it.desired && !it.durable &&
                    it.pairRevision > present.pairRevision
            } }
            assertEquals(CollectionNoticePhase.KEPT, CollectionStatusProjection.member(absent).phase)
            val reopened = (LibraryCollectionMemberEditors.open(fixture.context, id, game.gameId,
                game.identityLinkRevision) as CollectionMemberEditorOpen.Opened).editor
            try {
                assertEquals(absent.pairRevision, reopened.state.value.pairRevision)
                assertFalse(reopened.state.value.durable)
                assertEquals(CollectionNoticePhase.KEPT,
                    CollectionStatusProjection.member(reopened.state.value).phase)
            } finally { reopened.close() }
        } finally { editor.close() }
    }
}
