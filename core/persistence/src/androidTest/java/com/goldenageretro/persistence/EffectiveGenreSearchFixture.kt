/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/*
 * Test-only helpers for the436 effective genre reader over the existing published synthetic Flow libraries. Source
 * and user observations are written only through the public/internal writers (SourceGameGenres, UserGameGenres,
 * provider commands); raw SQL appears only in the clearly named Effective*Corrupt helpers, which damage the
 * disposable store on purpose. Every name is Effective-prefixed so no other fixture collides.
 */

/** Explicit opt-in or opt-out of the source preference, at the current state. */
internal suspend fun effectivePreference(store: DurableStore, enabled: Boolean): SourceGenreWrite {
    val source = SourceGameGenres(store)
    val before = source.state()
    return source.control(SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(),
        before.sourceEpoch, before.providerRevision, enabled, 4_000))
}

internal suspend fun effectiveEnable(store: DurableStore) {
    val result = effectivePreference(store, true)
    assertTrue("explicit source opt-in commits: $result", result is SourceGenreWrite.Durable)
    assertTrue(SourceGameGenres(store).state().authorized)
}

/** A current source observation of numeric [ids] for [game], durably committed through the facade. */
internal suspend fun effectiveSource(store: DurableStore, game: FlowGame, ids: Set<Int>,
    at: Long = 5_000): SourceGenreWrite.Durable {
    val source = SourceGameGenres(store)
    val scope = checkNotNull(source.scope(game.id, game.link)) { "a current source scope" }
    return flowShaped(source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(ids), at)))
}

/** The user's own choice ([ids] null is a reset) through the existing writer; its durable revision. */
internal suspend fun effectiveUser(store: DurableStore, game: FlowGame, ids: List<String>?, expected: Long = 0): Long =
    flowDurable(store, flowRequest(store, game, UUID.randomUUID(), expected, ids)).revision

/** Ordinary ScreenScraper configuration with a synthetic opaque reference; never a vault key or credential. */
internal suspend fun effectiveConnection(store: DurableStore, enabled: Boolean = true, label: String = "ScreenScraper",
    reference: ProviderCredentialReference? = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)):
    ProviderCredentialReference? {
    val before = store.provider(SourceGameGenres.PROVIDER)
    val config = checkNotNull(ProviderConnection.create(SourceGameGenres.PROVIDER, label, enabled,
        "https://api.screenscraper.fr", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
    assertTrue(store.changeProvider(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
        before.record?.revision ?: 0, ProviderMutation.Put(config, reference))) is ProviderResult.Durable)
    return reference
}

/** The ordinary half of sign-out: the exact credential reference cleared, which revokes only source data. */
internal suspend fun effectiveSignOut(store: DurableStore, reference: ProviderCredentialReference) =
    assertEquals(ProviderReferenceClear.Cleared, store.clearProviderReference(SourceGameGenres.PROVIDER, reference))

internal fun FlowGame.effectiveLookup(link: Long = this.link) = UserGenreLookup(id, link)

internal suspend fun effectiveStamp(store: DurableStore): EffectiveGenreStamp =
    checkNotNull(EffectiveGenreSearch.stamp(store)) { "a readable effective stamp" }

/** One batch over [games] at a fresh stamp, which must be Ready; its resolutions. */
internal suspend fun effectiveResolutions(store: DurableStore, games: List<FlowGame>):
    Map<UUID, GenreProvenance.Resolution> =
    flowShaped<EffectiveGenreBatch.Ready>(EffectiveGenreSearch.batch(store, effectiveStamp(store),
        games.map { it.effectiveLookup() })).resolutions

internal suspend fun effectiveResolution(store: DurableStore, game: FlowGame): GenreProvenance.Resolution =
    effectiveResolutions(store, listOf(game)).getValue(game.id)

/** How many marker rows the source namespace holds now: proof a read did not initialize it. */
internal suspend fun effectiveMarkerRows(store: DurableStore): Long = store.assetTransaction {
    usePrepared("SELECT COUNT(*) FROM source_genre_meta") { check(it.step()); it.getLong(0) }
}

/** Disposable raw corruption of [game]'s stored source observation; [assignment] is a fixed SQL SET clause. */
internal suspend fun effectiveCorruptSource(store: DurableStore, game: FlowGame, assignment: String) =
    store.assetTransaction { execSQL("UPDATE source_game_genre SET $assignment WHERE gameId='${game.id}'") }

/** Disposable raw corruption of [game]'s stored source members; [assignment] is a fixed SQL SET clause. */
internal suspend fun effectiveCorruptSourceMembers(store: DurableStore, game: FlowGame, assignment: String) =
    store.assetTransaction { execSQL("UPDATE source_game_genre_member SET $assignment WHERE gameId='${game.id}'") }

/**
 * Disposable raw insertion of a malformed source row for [game] while the source is off or concealed: the reader
 * must still refuse it. The authority row must already exist (an explicit control has been made).
 */
internal suspend fun effectiveCorruptHiddenSourceRow(store: DurableStore, game: FlowGame) = store.assetTransaction {
    execSQL("INSERT INTO source_game_genre VALUES('${SourceGameGenres.PROVIDER}','${game.id}',X'31',1,${game.link}," +
        "${GenreWords.VERSION},${ScreenScraperGenreMap.VERSION},1)")
}

/** Disposable raw extra marker row: the namespace is then malformed, never silently ignored. */
internal suspend fun effectiveCorruptExtraMarker(store: DurableStore) =
    store.assetTransaction { execSQL("INSERT INTO source_genre_meta VALUES(2,0)") }

/** Disposable raw removal of the marker while authority rows remain: a partial namespace. */
internal suspend fun effectiveCorruptMissingMarker(store: DurableStore) =
    store.assetTransaction { execSQL("DELETE FROM source_genre_meta") }

/** A collection of lookups that reports [reported] items but offers [offered], counting each one handed out. */
internal class EffectiveLying(private val reported: Int, private val offered: List<UserGenreLookup>) :
    AbstractCollection<UserGenreLookup>() {
    var visits = 0
        private set
    override val size: Int get() = reported
    override fun iterator(): Iterator<UserGenreLookup> = object : Iterator<UserGenreLookup> {
        private var next = 0
        override fun hasNext() = next < offered.size
        override fun next(): UserGenreLookup {
            if (!hasNext()) throw NoSuchElementException()
            visits++
            return offered[next++]
        }
    }
}

/** The complete scoped preview input, as the public input reader builds it from single-use sessions. */
internal suspend fun effectiveScoped(store: DurableStore,
    scope: LibraryBrowseScope = LibraryBrowseScope.LIBRARY_VISIBLE): LibrarySearchRead.Ready<LibraryGamePreview> {
    val inventory = LibraryBrowseCatalog.forTesting(store, "en-US")
    val platforms = try { inventory.platforms(scope, null) as LibraryPlatformRead.Ready } finally { inventory.close() }
    val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
    try {
        val games = ArrayList<LibraryGamePreview>()
        var view = catalog.firstScoped(scope, null)
        assertTrue("current scoped page prerequisite: $view", view is LibraryBrowseView.Page)
        while (view is LibraryBrowseView.Page) {
            games += view.games
            view = view.nextToken?.let { catalog.next(it) } ?: break
        }
        assertEquals(platforms.summary.visibleCount, games.size.toLong())
        return LibrarySearchRead.Ready(platforms, games)
    } finally { catalog.close() }
}

internal fun LibraryGamePreview.flow() = FlowGame(gameId, identityLinkRevision)
