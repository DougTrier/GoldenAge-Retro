/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals

/*
 * Test-only orchestration for UserGenreQueueTest and LibraryGenreEditorTest (baseline 134): published synthetic
 * libraries in uniquely named disposable stores, plans built from the store's actual generation and epoch, and the
 * store's own writer gate. Nothing here decides an expected outcome. Every name is QueueGenre-prefixed; the frozen
 * baseline 132 Flow helpers are reused, never changed.
 */

/** The fixed editor and time these journeys use. */
internal val QUEUE_GENRE_EDITOR: UUID = UUID.fromString("7d2e4f6a-8b0c-4d1e-9f3a-5b7c9d1e3f50")
internal const val QUEUE_GENRE_AT: Long = 9_000

/** Fixed operation [n] of a journey. */
internal fun queueGenreOp(n: Int): UUID = UUID.fromString("c3c3c3c3-0000-4000-8000-%012d".format(n))

/** A published fixture library and its games in browse order. */
internal class QueueGenreLibrary(val fixture: LibraryScanFixture, val games: List<FlowGame>) {
    val store: DurableStore get() = fixture.store
}

/** One game's authority, captured from the store once, so plans can be built while its writer is held. */
internal data class QueueGenreScope(val generation: UUID, val epoch: Long, val game: FlowGame) {
    fun plan(operation: UUID, expected: GenreRevisionCondition, ids: Collection<String>?, link: Long = game.link,
        editor: UUID = QUEUE_GENRE_EDITOR, catalog: Int = GenreWords.VERSION): UserGenrePlan =
        UserGenrePlan(generation, epoch, operation, game.id, link, editor, expected, catalog, ids, QUEUE_GENRE_AT)
}

/** A one-root library with [extra] ordinary documents, scanned and published, then [test]. */
internal fun withQueueGenreLibrary(extra: Int = 2, test: suspend QueueGenreLibrary.() -> Unit) = runBlocking {
    withLibraryScanFixture { fixture ->
        try {
            fixture.extraOrdinaryDocuments = extra
            fixture.roots(1)
            publishLibrary(fixture)
            QueueGenreLibrary(fixture, flowGames(fixture.store)).test()
        } finally { flowResetProbe() }
    }
}

internal suspend fun queueGenreScope(store: DurableStore, game: FlowGame): QueueGenreScope {
    val snapshot = store.snapshot()
    return QueueGenreScope(snapshot.generation, snapshot.epoch, game)
}

internal suspend fun queueGenrePlan(store: DurableStore, game: FlowGame, operation: UUID,
    expected: GenreRevisionCondition, ids: Collection<String>?): UserGenrePlan =
    queueGenreScope(store, game).plan(operation, expected, ids)

internal fun queueGenreAccepted(admission: UserGenreAdmission): UserGenreTicket =
    flowShaped<UserGenreAdmission.Accepted>(admission).ticket

/** The store's actual reply to [ticket], once it has finished. */
internal suspend fun queueGenreWrite(ticket: UserGenreTicket): UserGenreWrite =
    flowShaped<UserGenreQueueResult.Written>(ticket.await().result).write

/** One plan through [queue], which must commit. */
internal suspend fun queueGenreDurable(queue: UserGenreQueue, scope: QueueGenreScope, operation: UUID,
    expected: GenreRevisionCondition, ids: Collection<String>?): UserGenreWrite.Durable =
    flowShaped(queueGenreWrite(queueGenreAccepted(queue.submit(scope.plan(operation, expected, ids)))))

/**
 * [block] while the store's writer is held, as a background worker would hold it; released when [block] returns, and
 * any work [block] started is joined before this returns. No store read may run inside [block].
 */
internal suspend fun <T> queueGenreHolding(store: DurableStore, block: suspend CoroutineScope.() -> T): T =
    coroutineScope {
        store.holdWriterForTesting()
        try { block() } finally { store.releaseWriterForTesting() }
    }

/**
 * Another queue on the store's own shared scheduler whose commit signals [entered], then waits for [release] before
 * the actual write: a deterministic gate before BEGIN.
 */
internal suspend fun queueGenrePausedQueue(store: DurableStore, entered: CompletableDeferred<Unit>,
    release: CompletableDeferred<Unit>): UserGenreQueue {
    val genres = UserGameGenres.forStore(store)
    return UserGenreQueue(store.edits().scheduler, {
        entered.complete(Unit)
        release.await()
        genres.set(it)
    }, genres::read, genres::receipt)
}

/** An opened editor for [game]; opening must succeed. */
internal suspend fun queueGenreEditor(store: DurableStore, game: FlowGame, link: Long = game.link,
    editor: UUID = QUEUE_GENRE_EDITOR, queue: UserGenreQueue? = null): LibraryGenreEditor =
    flowShaped<LibraryGenreOpen.Opened>(LibraryGenreEditor.forTesting(store, game.id, link, editor, queue)).editor

/** Waits for [editor]'s last accepted edit and gives the store's actual reply to it. */
internal suspend fun queueGenreSettle(editor: LibraryGenreEditor): UserGenreWrite =
    queueGenreWrite(checkNotNull(editor.lastTicket) { "an accepted edit" })

/**
 * Waits for [editor]'s last accepted edit whose reply was lost after COMMIT: it must have ended exactly
 * [UserGenreQueueResult.Unknown], never Written, for the exact request the editor sent and still shows. Gives that
 * request. Only for lost-reply journeys; [queueGenreSettle] still requires the store's own Written reply.
 */
internal suspend fun queueGenreLostReply(editor: LibraryGenreEditor): UserGenreRequest {
    val ticket = checkNotNull(editor.lastTicket) { "an accepted edit" }
    val outcome = ticket.await()
    assertEquals("the reply was lost, so the outcome is unknown", UserGenreQueueResult.Unknown, outcome.result)
    val request = checkNotNull(outcome.request) { "the exact request that was sent" }
    assertEquals(ticket.operationId, request.operationId)
    assertEquals(ticket.desired, request.genreIds?.toList())
    assertEquals("the editor still shows that exact request", editor.currentRequest, request)
    return request
}

/** The time [editor]'s last accepted edit was recorded with. */
internal fun queueGenreCommittedAt(editor: LibraryGenreEditor): Long =
    checkNotNull(editor.lastTicket?.outcome?.request) { "a finished edit" }.committedAtMillis

/** What the editor shows: desired, durable, whether durable is known, its revision, status and failure. */
internal fun queueGenreLook(view: LibraryGenreView): List<Any?> =
    listOf(view.desired, view.durable, view.durableKnown, view.durableRevision, view.status, view.failure)

/**
 * A finite list of canonical [items] whose iterator calls [onFirst] when it hands out its first item: a caller that is
 * cancelled while its own collection is being read.
 */
internal class QueueGenreCancelling(private val items: List<String>, private val onFirst: () -> Unit) :
    AbstractCollection<String>() {
    override val size: Int get() = items.size
    override fun iterator(): Iterator<String> = object : Iterator<String> {
        private var next = 0
        override fun hasNext() = next < items.size
        override fun next(): String {
            if (!hasNext()) throw NoSuchElementException()
            if (next == 0) onFirst()
            return items[next++]
        }
    }
}

/** Work on the store's shared worker that reads [game]'s rows and the store meta after everything queued before it. */
internal class QueueGenreBarrier(private val store: DurableStore, private val game: UUID) : WriterWork {
    private val done = CompletableDeferred<Pair<List<Any?>, StoreMeta>>()
    private var seen: Pair<List<Any?>, StoreMeta>? = null
    override suspend fun execute() { seen = flowRows(store, game) to flowMeta(store) }
    override fun complete() { done.complete(checkNotNull(seen)) }
    override fun failed(error: Exception) { done.completeExceptionally(error) }
    suspend fun await(): Pair<List<Any?>, StoreMeta> = done.await()
}

/** [game]'s rows and the store meta as the shared worker sees them once all work admitted before this call has run. */
internal suspend fun queueGenreAfterEverything(store: DurableStore, game: UUID): Pair<List<Any?>, StoreMeta> {
    val barrier = QueueGenreBarrier(store, game)
    check(store.edits().scheduler.submit(barrier) == null) { "the barrier was admitted" }
    return barrier.await()
}

/**
 * The public [LibraryGenreEditor.open] through a context whose application, database and no-backup directories are a
 * unique private folder under the test's cache, holding the store's existing recovery condition: a published marker
 * without an active record. The app's own database is never touched; the folder is removed afterwards.
 */
internal suspend fun queueGenrePrivateOpen(): LibraryGenreOpen {
    val target = InstrumentationRegistry.getInstrumentation().targetContext
    val root = File(target.cacheDir, "queue-genre-private-${UUID.randomUUID()}")
    val context = QueueGenrePrivateContext(target, root)
    try {
        val directory = DatabaseGenerations.directory(context, QUEUE_GENRE_STORE)
        check(directory.mkdirs() && File(directory, "published.marker").createNewFile())
        return LibraryGenreEditor.open(context, UUID.randomUUID(), 1, QUEUE_GENRE_EDITOR)
    } finally {
        DurableStore.open(context, QUEUE_GENRE_STORE).close()
        root.deleteRecursively()
    }
}

private const val QUEUE_GENRE_STORE = "goldenage-retro.db"

/** A context whose application, database and no-backup directories all lie inside [root]. */
private class QueueGenrePrivateContext(base: Context, private val root: File) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this
    override fun getDatabasePath(name: String): File =
        if (name.startsWith(File.separator)) File(name) else File(File(root, "databases"), name)
    override fun getNoBackupFilesDir(): File = File(root, "no-backup").also { it.mkdirs() }
}

/** Closes the library's store, runs [block] on the same disposable database reopened, and closes that again. */
internal suspend fun queueGenreReopen(library: QueueGenreLibrary, block: suspend (DurableStore) -> Unit) {
    library.store.close()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val reopened = DurableStore.open(context, library.fixture.name)
    try { block(reopened) } finally { reopened.close() }
}
