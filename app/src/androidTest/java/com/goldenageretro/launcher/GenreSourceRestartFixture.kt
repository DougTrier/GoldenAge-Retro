/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.sqlite.SQLiteConnection
import com.goldenageretro.persistence.GenreProvenance
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchRead
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderCommand
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderMutation
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.persistence.ProviderResult
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreRead
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue

/*
 * Genre456 source sign-out evidence helpers (INV-89/94/159/332). They drive only ordinary typed public APIs on the
 * GenreEditorFixture store or its genre445-owned copy and read raw rows read-only. The credential reference is a
 * synthetic opaque handle: no vault, secret, account or network is touched, and clearing it is the store half of
 * sign-out only. Expected IDs and counts belong to the caller; nothing here decides what is correct.
 */

/** The shared store name GenreEditorFixture and GenreRestartStore each keep private. */
internal const val GENRE456_STORE = "goldenage-retro.db"

/** Every public store call is bounded; a hung owner fails the phase instead of stalling Root's joined run. */
internal fun <T> withSourceStore(context: Context, action: suspend (ProviderStore) -> T): T = runBlocking {
    withTimeout(20_000) {
        val store = ProviderStore.open(context, GENRE456_STORE)
        try { action(store) } finally { store.close() }
    }
}

/** Ordinary configuration with a synthetic opaque reference, through the typed provider CAS. */
internal suspend fun configureSyntheticSource(store: ProviderStore): ProviderCredentialReference {
    val before = store.read(SourceGameGenres.PROVIDER)
    val config = checkNotNull(ProviderConnection.create(SourceGameGenres.PROVIDER, "ScreenScraper", true,
        "https://api.screenscraper.fr", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
    val reference = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)
    val result = store.change(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
        before.record?.revision ?: 0, ProviderMutation.Put(config, reference)))
    assertTrue("Synthetic provider configuration commits: $result", result is ProviderResult.Durable)
    return reference
}

/** The explicit user opt-in, as a preference CAS against the current state. */
internal suspend fun optInSource(source: SourceGameGenres): SourceGenreWrite {
    val state = source.state()
    return source.control(SourceGenreControl(state.generation, state.receiptEpoch, UUID.randomUUID(),
        state.sourceEpoch, state.providerRevision, true, 4_000))
}

/** One numeric ScreenScraper observation through a freshly frozen scope; a missing scope fails, never a result. */
internal suspend fun observeSource(source: SourceGameGenres, gameId: UUID, link: Long, ids: List<Int>):
    SourceGenreWrite {
    val scope = checkNotNull(source.scope(gameId, link)) { "Authorized published game has a current source scope" }
    return source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(ids), 5_000))
}

/** The current readable observation; Unreadable fails rather than reading as absent. */
internal suspend fun sourceObservation(source: SourceGameGenres, gameId: UUID, link: Long):
    GenreProvenance.SourceGenres? {
    val read = source.read(gameId, link)
    assertTrue("Source read is structurally available: $read", read is SourceGenreRead.Ready)
    return (read as SourceGenreRead.Ready).observation
}

/** The public effective search input's per-game resolutions; a refusal fails rather than reading as unknown. */
internal fun effectiveResolutions(context: Context): Map<UUID, GenreProvenance.Resolution> = runBlocking {
    val read = withTimeout(20_000) {
        LibraryEffectiveGenreSearchInput.read(context, LibraryBrowseScope.LIBRARY_VISIBLE)
    }
    assertTrue("Effective search input reads the synthetic library: $read",
        read is LibraryEffectiveGenreSearchRead.Ready)
    (read as LibraryEffectiveGenreSearchRead.Ready).resolutions
}

/** Raw source namespace rows, read only; meta is -1 when the namespace was never initialized. */
internal data class SourceRows(val observations: Long, val members: Long, val meta: Long, val authority: String)

internal fun sourceRows(db: SQLiteConnection): SourceRows {
    val observations = db.prepare("SELECT COUNT(*) FROM source_game_genre").use { check(it.step()); it.getLong(0) }
    val members = db.prepare("SELECT COUNT(*) FROM source_game_genre_member").use { check(it.step()); it.getLong(0) }
    val meta = db.prepare("SELECT revision FROM source_genre_meta WHERE id=1").use {
        if (it.step()) it.getLong(0) else -1
    }
    val authority = ArrayList<String>()
    db.prepare("SELECT providerId, enabled, epoch, changedRevision, everConfigured FROM source_genre_authority " +
        "ORDER BY providerId").use { row ->
        while (row.step()) authority += (0..4).joinToString("/") { row.getText(it) }
    }
    return SourceRows(observations, members, meta, authority.joinToString(";"))
}

/** Every game_identity row in fixed order, columns as text; read only. */
internal fun gameIdentities(db: SQLiteConnection): List<String> {
    val rows = ArrayList<String>()
    db.prepare("SELECT * FROM game_identity ORDER BY gameId").use { row ->
        while (row.step()) rows += (0 until row.getColumnCount()).joinToString("|") {
            if (row.isNull(it)) "null" else row.getText(it)
        }
    }
    return rows
}

/** The canonical game IDs game_identity holds; read only. */
internal fun gameIds(db: SQLiteConnection): Set<String> {
    val ids = HashSet<String>()
    db.prepare("SELECT gameId FROM game_identity").use { row -> while (row.step()) ids += row.getText(0) }
    return ids
}
