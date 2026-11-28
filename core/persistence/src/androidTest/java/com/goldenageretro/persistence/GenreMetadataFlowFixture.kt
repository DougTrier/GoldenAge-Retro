/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.room.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull

/*
 * Test-only orchestration for GenreMetadataFlowTest (baseline 132): published synthetic libraries in uniquely named
 * disposable stores, and the existing baseline 124 writer, 125 search and 131 projection called exactly as a future
 * editor would. Nothing here decides an expected outcome; every name is Flow-prefixed so no other fixture collides.
 */

/** The fixed editor, operations, time and foreign generation these journeys use. */
internal val FLOW_EDITOR: UUID = UUID.fromString("6e1f3a5c-7b9d-4c2e-8f1a-3d5b7c9e1f20")
internal val FLOW_OP1: UUID = UUID.fromString("a1a1a1a1-0000-4000-8000-000000000001")
internal val FLOW_OP2: UUID = UUID.fromString("a1a1a1a1-0000-4000-8000-000000000002")
internal val FLOW_OP3: UUID = UUID.fromString("a1a1a1a1-0000-4000-8000-000000000003")
internal val FLOW_OTHER_OP: UUID = UUID.fromString("a1a1a1a1-0000-4000-8000-000000000009")
internal val FLOW_HIDE_OP: UUID = UUID.fromString("a1a1a1a1-0000-4000-8000-00000000000a")
internal val FLOW_OTHER_GENERATION: UUID = UUID.fromString("b2b2b2b2-0000-4000-8000-000000000001")
internal const val FLOW_AT: Long = 7_000
internal const val FLOW_LOST_REPLY = "flow lost reply"
internal const val FLOW_MEMBER_ABORT = "flow member abort"

/** The UTF-8 bytes of "racing" as an SQL BLOB literal. */
internal const val FLOW_RACING_BLOB = "X'726163696e67'"

/** No master row, no members and no typed receipts. */
internal val FLOW_NO_ROWS: List<Any?> = listOf(null, emptyList<String>(), 0L)

/** One published synthetic game: its ID and current identity link revision. */
internal data class FlowGame(val id: UUID, val link: Long)

/** A published fixture library and its games in browse order. */
internal class FlowLibrary(val fixture: LibraryScanFixture, val games: List<FlowGame>) {
    val store: DurableStore get() = fixture.store
    val genres: UserGameGenres get() = UserGameGenres.forTesting(fixture.store)
}

/** [value] as a [T], or an assertion failure naming what it was: a wrong shape is a red, never a cast error. */
internal inline fun <reified T> flowShaped(value: Any?): T =
    value as? T ?: throw AssertionError("expected ${T::class.simpleName}, got $value")

/** A library of one or more roots, [extra] ordinary documents each, scanned and published, then [test]. */
internal fun withFlowLibrary(extra: Int = 2, roots: Int = 1, test: suspend FlowLibrary.() -> Unit) = runBlocking {
    withLibraryScanFixture { fixture ->
        try {
            fixture.extraOrdinaryDocuments = extra
            fixture.roots(roots)
            publishLibrary(fixture)
            FlowLibrary(fixture, flowGames(fixture.store)).test()
        } finally { flowResetProbe() }
    }
}

/** Every listed game with its identity link, in the browse's order; the catalog is always closed. */
internal suspend fun flowGames(store: DurableStore): List<FlowGame> {
    val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
    try {
        val all = mutableListOf<FlowGame>()
        var view = catalog.firstFiltered(LibraryBrowseScope.SOURCE_ALL)
        while (view is LibraryBrowseView.Page) {
            all += view.games.map { FlowGame(it.gameId, it.identityLinkRevision) }
            view = view.nextToken?.let { catalog.next(it) } ?: break
        }
        return all
    } finally { catalog.close() }
}

/** The editor's scope for [game] at the store's current generation and epoch. */
internal suspend fun flowScope(store: DurableStore, game: FlowGame, link: Long = game.link): UserGenreScope {
    val snapshot = store.snapshot()
    return UserGenreScope(snapshot.generation, snapshot.epoch, game.id, link, FLOW_EDITOR)
}

/** Opening [game]'s presentation from its actual stored read. */
internal suspend fun flowOpenResult(store: DurableStore, game: FlowGame, link: Long = game.link) =
    UserGenrePresentation.open(flowScope(store, game, link), UserGameGenres.forTesting(store).read(game.id))

internal suspend fun flowOpen(store: DurableStore, game: FlowGame, link: Long = game.link): UserGenrePresentation =
    flowShaped<UserGenreProjection.Ready>(flowOpenResult(store, game, link)).state

/** A request at the store's current generation and epoch, with a fixed operation and time. */
internal suspend fun flowRequest(store: DurableStore, game: FlowGame, operation: UUID, expected: Long,
    ids: Collection<String>?, link: Long = game.link): UserGenreRequest {
    val snapshot = store.snapshot()
    return UserGenreRequest(snapshot.generation, snapshot.epoch, operation, game.id, link, expected,
        GenreWords.VERSION, ids, FLOW_AT)
}

internal fun flowPending(state: UserGenrePresentation, request: UserGenreRequest): UserGenrePresentation =
    flowShaped<UserGenreProjection.Ready>(state.pending(request)).state

/** [request] written where a durable reply is expected: a store failure is an assertion failure with its cause. */
internal suspend fun flowDurable(store: DurableStore, request: UserGenreRequest): UserGenreWrite.Durable {
    val outcome = try {
        UserGameGenres.forTesting(store).set(request)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        throw AssertionError("expected a durable write of ${request.operationId}", failure)
    }
    return flowShaped(outcome)
}

/** [request] pending in [state], actually written, and completed by its own reply, which must keep it. */
internal suspend fun flowKeep(store: DurableStore, state: UserGenrePresentation,
    request: UserGenreRequest): UserGenrePresentation {
    val pending = flowPending(state, request)
    val kept = pending.complete(request, flowDurable(store, request))
    assertEquals("${request.operationId}", UserGenreStatus.Kept, kept.status)
    return kept
}

/**
 * [request] written with its reply lost after COMMIT, through the store's own probe; gives the ordinary failure's
 * message, or null when a reply came back. Cancellation and fatal errors propagate as themselves.
 */
internal suspend fun flowLostReply(store: DurableStore, request: UserGenreRequest): String? {
    flowFailAt(TransactionStep.AfterCommitBeforeReply, FLOW_LOST_REPLY)
    val failure = try {
        UserGameGenres.forTesting(store).set(request)
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (lost: Exception) {
        lost
    } finally { flowResetProbe() }
    return failure?.message
}

internal fun flowView(state: UserGenrePresentation): List<Any?> = listOf(state.desired, state.durable, state.status)

internal fun flowChoice(ids: List<String>?, revision: Long, link: Long, at: Long = FLOW_AT) =
    UserGenreRead.Choice(ids, GenreWords.VERSION, link, revision, at)

internal fun flowDigest(request: UserGenreRequest): String =
    checkNotNull(UserGameGenreCommands.freeze(request)) { "a valid request" }.digest()

internal suspend fun flowMeta(store: DurableStore): StoreMeta = store.assetTransaction { meta -> meta }

/** The master row, its members and the typed receipt count for [game], exactly as SQL holds them. */
internal suspend fun flowRows(store: DurableStore, game: UUID): List<Any?> = store.assetTransaction {
    val master = usePrepared("SELECT present,catalogVersion,identityLinkRevision,genreRevision,committedAtMillis " +
        "FROM user_game_genre WHERE gameId=?") { s ->
        s.bindText(1, "$game")
        if (s.step()) (0 until FLOW_MASTER_COLUMNS).map { s.getLong(it) } else null
    }
    val members = usePrepared("SELECT genreId FROM user_game_genre_member WHERE gameId=? ORDER BY genreId") { s ->
        s.bindText(1, "$game"); buildList { while (s.step()) add(s.getText(0)) }
    }
    val receipts = usePrepared("SELECT COUNT(*) FROM user_game_genre_receipt WHERE gameId=?") { s ->
        s.bindText(1, "$game"); s.step(); s.getLong(0)
    }
    listOf(master, members, receipts)
}

private const val FLOW_MASTER_COLUMNS = 5

/** The master row and members of [game] as SQL literals: every value with its stored type. */
internal suspend fun flowRaw(store: DurableStore, game: UUID): List<String> = store.assetTransaction {
    val master = usePrepared("SELECT quote(present)||','||quote(catalogVersion)||','||" +
        "quote(identityLinkRevision)||','||quote(genreRevision)||','||quote(committedAtMillis) " +
        "FROM user_game_genre WHERE gameId=?") { s ->
        s.bindText(1, "$game"); if (s.step()) s.getText(0) else "absent"
    }
    listOf(master) + usePrepared(
        "SELECT quote(genreId) FROM user_game_genre_member WHERE gameId=? ORDER BY genreId") { s ->
        s.bindText(1, "$game"); buildList { while (s.step()) add(s.getText(0)) }
    }
}

/** A raw master row ([values] as SQL literals after gameId) and [members] stored directly, bypassing the writer. */
internal suspend fun flowStoreRaw(store: DurableStore, game: UUID, values: String, members: List<String>) =
    store.assetTransaction {
        execSQL("INSERT INTO user_game_genre(gameId,present,catalogVersion,identityLinkRevision,genreRevision," +
            "committedAtMillis) VALUES ('$game',$values)")
        members.forEach {
            val literal = if (it.startsWith("X'")) it else "'$it'"
            execSQL("INSERT INTO user_game_genre_member(gameId,genreId) VALUES ('$game',$literal)")
        }
    }

/** [block] with a disposable trigger aborting any 'puzzle' member insert; the trigger is always dropped. */
internal suspend fun <T> flowWithAbortingMembers(store: DurableStore, block: suspend () -> T): T {
    store.assetTransaction {
        execSQL("CREATE TRIGGER flow_abort_member BEFORE INSERT ON user_game_genre_member " +
            "WHEN NEW.genreId='puzzle' BEGIN SELECT RAISE(ABORT, '$FLOW_MEMBER_ABORT'); END")
    }
    try { return block() } finally { store.assetTransaction { execSQL("DROP TRIGGER flow_abort_member") } }
}

/** One search read over a fresh catalog, which is always closed. */
internal suspend fun flowSearch(store: DurableStore,
    boundary: suspend (SearchReadBoundary) -> Unit = {}): SearchLibraryRead {
    val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
    try { return SearchLibrary.read(catalog, boundary) } finally { catalog.close() }
}

/**
 * One search read during which [game]'s presentation, opened before it, keeps [ids] through an actual write at the
 * read's final check, once; gives the read and the state the write left, or null if the check was never reached.
 */
internal suspend fun flowSearchKeepingAtFinal(store: DurableStore, game: FlowGame,
    ids: List<String>): Pair<SearchLibraryRead, UserGenrePresentation?> {
    val state = flowOpen(store, game)
    var kept: UserGenrePresentation? = null
    val read = flowSearch(store) { boundary ->
        if (boundary == SearchReadBoundary.Final && kept == null) {
            kept = flowKeep(store, state, flowRequest(store, game, FLOW_OP1, 0, ids))
        }
    }
    return read to kept
}

internal suspend fun flowReady(store: DurableStore): SearchLibraryRead.Ready =
    flowShaped(flowSearch(store))

internal fun flowGenresOf(read: SearchLibraryRead.Ready, game: FlowGame): Set<String> =
    read.games.single { it.gameId == "${game.id}" }.genreIds

/** The game IDs the shared interpreter and matcher find for [words]. */
internal fun flowMatches(read: SearchLibraryRead.Ready, words: String): List<String> {
    val query = SearchInterpreter.parse(words, read.games.map { it.title })
    return SearchMatcher.all(query, read.games).map { it.game.gameId }
}

/** Hides [game] through the existing game-state writer, which must keep it. */
internal suspend fun flowHide(store: DurableStore, game: FlowGame) {
    val snapshot = store.snapshot()
    flowShaped<GameStateWrite.Durable>(store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch,
        FLOW_HIDE_OP, game.id, GameStateField.Hidden, game.link, 0, true)))
}

/** The registered root of the fixture folder [treeDocumentId]. */
internal suspend fun flowRootId(store: DurableStore, treeDocumentId: String): String = store.assetTransaction {
    usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") {
        it.bindText(1, treeDocumentId); check(it.step()); it.getText(0)
    }
}

/** The published games whose source is [rootId]. */
internal suspend fun flowRootGames(store: DurableStore, rootId: String): Set<String> = store.assetTransaction {
    usePrepared("SELECT e.gameId FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId " +
        "JOIN scan_generation g ON g.generationId=e.sourceGenerationId WHERE g.rootId=?") {
        it.bindText(1, rootId); buildSet { while (it.step()) add(it.getText(0)) }
    }
}

/** Closes the library's store, runs [block] on the same disposable database reopened, and closes that again. */
internal suspend fun flowReopen(library: FlowLibrary, block: suspend (DurableStore) -> Unit) {
    library.store.close()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val reopened = DurableStore.open(context, library.fixture.name)
    try { block(reopened) } finally { reopened.close() }
}

/** Throws [message] at [step] once, through the store's own transaction probe. */
internal fun flowFailAt(step: TransactionStep, message: String) {
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) error(message)
    }
}

internal fun flowResetProbe() {
    TransactionProbe.onStep = { _, _ -> }
    TransactionProbe.onFailure = {}
}

/** One write as its own caller job: what it delivered and what it threw, recorded inside that caller. */
internal class FlowCaller {
    lateinit var job: Job
    @Volatile var delivered: UserGenreWrite? = null
    @Volatile var thrown: Throwable? = null
}

/**
 * Runs [request] on Default, cancelling its caller when the store reaches [step]. The caller is a supervised child:
 * its cancellation still propagates as cancellation, while a failure it observes is recorded for the test.
 */
internal suspend fun flowCancelledAt(store: DurableStore, request: UserGenreRequest, step: TransactionStep):
    FlowCaller = supervisorScope {
    val caller = FlowCaller()
    caller.job = launch(Dispatchers.Default, CoroutineStart.LAZY) {
        try {
            caller.delivered = UserGameGenres.forTesting(store).set(request)
        } catch (cancelled: CancellationException) {
            caller.thrown = cancelled
            throw cancelled
        } catch (failure: Exception) {
            caller.thrown = failure
        }
    }
    val armed = AtomicBoolean(true)
    TransactionProbe.onStep = { reached, _ ->
        if (reached == step && armed.compareAndSet(true, false)) caller.job.cancel()
    }
    try { caller.job.start(); caller.job.join() } finally { flowResetProbe() }
    assertFalse("the store reached the step", armed.get())
    caller
}

/** Nothing of [request] was written: no choice, rows, receipt or revision. */
internal suspend fun assertFlowNothingWritten(store: DurableStore, game: FlowGame, request: UserGenreRequest,
    before: StoreMeta) {
    assertEquals(UserGenreRead.Absent, UserGameGenres.forTesting(store).read(game.id))
    assertEquals(FLOW_NO_ROWS, flowRows(store, game.id))
    val after = flowMeta(store)
    assertEquals(before.revision, after.revision)
    assertEquals(before.receiptCount, after.receiptCount)
    assertNull(store.assetTransaction { OperationReceipts.find(this, request.operationId) })
    assertNull(UserGameGenres.forTesting(store).receipt(request))
}

/** A finite collection that reports [reported] items but offers [offered], counting each one handed out. */
internal class FlowLying(private val reported: Int, private val offered: List<String>) :
    AbstractCollection<String>() {
    var visits = 0
        private set
    override val size: Int get() = reported
    override fun iterator(): Iterator<String> = object : Iterator<String> {
        private var next = 0
        override fun hasNext() = next < offered.size
        override fun next(): String {
            if (!hasNext()) throw NoSuchElementException()
            visits++
            return offered[next++]
        }
    }
}

/** A folder provider that offers no subfolders and relates no folders. */
internal object FlowNoSubfolders : LibraryFolderProvider {
    override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) = false
    override fun displayName(grant: Uri, document: String): String? = null
    override fun subfolders(grant: Uri, document: String): List<Pair<String, String>>? = emptyList()
}
