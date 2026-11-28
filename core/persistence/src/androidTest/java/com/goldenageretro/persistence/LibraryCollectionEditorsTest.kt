/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Production editor opening reads the real store without creating or executing recovered choices. */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionEditorsTest {
    @Test fun openingUnknownIdentityWritesNothing() = runBlocking {
        withLibraryScanFixture { fixture ->
            val before = fixture.store.snapshot()
            assertEquals(CollectionEditorOpen.Unavailable(CollectionEditorUnavailable.NOT_FOUND),
                LibraryCollectionEditors.forTesting(fixture.store, UUID.randomUUID()))
            assertEquals(before, fixture.store.snapshot())
        }
    }

    @Test fun retainedRawDraftAndIdentityOpenWithoutMutationOrReplay() = runBlocking {
        withLibraryScanFixture { fixture ->
            val store = fixture.store
            val id = UUID.randomUUID()
            val editorId = UUID.randomUUID()
            val created = create(store, id)
            val snapshot = store.snapshot()
            val raw = " unfinished "
            val draft = LibraryCollections.forTesting(store).execute(CollectionCommand(snapshot.generation,
                snapshot.epoch, UUID.randomUUID(), id, CollectionAction.NAME, created.revision, 20,
                name = raw)) as CollectionWrite.Durable
            assertEquals(CollectionOutcome.DRAFT_RETAINED, draft.outcome)
            val before = store.snapshot()
            val editor = (LibraryCollectionEditors.forTesting(store, id, editorId) as CollectionEditorOpen.Opened).editor
            assertEquals(CollectionEditorIdentity(before.generation, before.epoch, id, editorId), editor.identity)
            assertEquals(raw, editor.state.value.name.desired)
            assertEquals(raw, editor.state.value.name.durableDraft)
            assertEquals("TV classics", editor.state.value.name.durableName)
            assertEquals(CollectionEditorStatus.KEPT, editor.state.value.name.status)
            assertEquals(draft.revision, editor.state.value.name.draftRevision)
            assertEquals(before, store.snapshot())
            editor.close()
        }
    }

    @Test fun inactiveCollectionOpensForExplicitRestoreButOpeningDoesNotRestoreIt() = runBlocking {
        withLibraryScanFixture { fixture ->
            val store = fixture.store
            val id = UUID.randomUUID()
            val created = create(store, id)
            val snapshot = store.snapshot()
            LibraryCollections.forTesting(store).execute(CollectionCommand(snapshot.generation, snapshot.epoch,
                UUID.randomUUID(), id, CollectionAction.ACTIVE, created.revision, 20, active = false))
            val before = store.snapshot()
            val editor = (LibraryCollectionEditors.forTesting(store, id) as CollectionEditorOpen.Opened).editor
            assertFalse(editor.state.value.active.desired)
            assertFalse(editor.state.value.active.durable)
            assertEquals(before, store.snapshot())
            editor.close()
        }
    }

    @Test fun cancelledOpeningDoesNotPublishAnEditorOrWrite() = runBlocking {
        withLibraryScanFixture { fixture ->
            val before = fixture.store.snapshot()
            val cancelled = Job().also { it.cancel() }
            var observed = false
            val waiter = launch(cancelled, start = CoroutineStart.UNDISPATCHED) {
                try {
                    LibraryCollectionEditors.forTesting(fixture.store, UUID.randomUUID())
                } catch (_: CancellationException) {
                    observed = true
                }
            }
            waiter.join()
            assertTrue(observed)
            assertEquals(before, fixture.store.snapshot())
        }
    }

    private suspend fun create(store: DurableStore, id: UUID): CollectionWrite.Durable {
        val snapshot = store.snapshot()
        return LibraryCollections.forTesting(store).execute(CollectionCommand(snapshot.generation, snapshot.epoch,
            UUID.randomUUID(), id, CollectionAction.CREATE, 0, 10, name = "TV classics", position = 0))
            as CollectionWrite.Durable
    }
}
