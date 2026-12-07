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
import androidx.room.PooledConnection
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Reuse the complete default Library search input only under the same canonical store evidence. */
internal object LibraryIndexedSearch {
    private val owner = Mutex()
    private const val MAX_GENRE_ROWS = 250_000
    private const val MAX_WITNESS_BYTES = 16 * 1024 * 1024

    internal data class SeedOptions(
        val shareSource: Boolean = true,
        val setBased: Boolean = true,
        val proveNoTargets: Boolean = true,
    )

    internal data class Admission(
        val summary: UnifiedLibrarySummary,
        val stamp: EffectiveGenreStamp,
        val key: String,
        val hasProviders: Boolean = false,
    )

    private data class RamEntry(
        val dbPath: String,
        val key: String,
        val ready: LibraryEffectiveGenreSearchInput.UnifiedReady,
    )

    private val ramCache = AtomicReference<RamEntry?>(null)

    private fun canonicalDbPath(context: Context): String = try {
        context.applicationContext.getDatabasePath("goldenage-retro.db").canonicalPath
    } catch (_: Exception) {
        context.applicationContext.getDatabasePath("goldenage-retro.db").absolutePath
    }

    suspend fun read(context: Context, strict: suspend () -> LibraryEffectiveGenreSearchInput.UnifiedReady?):
        LibraryEffectiveGenreSearchInput.UnifiedReady? = OdinSearchProfile.run("search-input") { withContext(Dispatchers.IO) {
        owner.withLock {
            val store = optional { DurableStore.open(context.applicationContext, "goldenage-retro.db") }
                ?: return@withLock strict()
            val dbPath = canonicalDbPath(context)
            val before = OdinSearchProfile.time("index.admission.before") { admission(store, allowProviders = true) }
                ?: return@withLock strict()
            val cached = ramCache.get()
            if (cached != null && cached.dbPath == dbPath && cached.key == before.key &&
                sameAdmission(before, admission(store, allowProviders = true))
            ) {
                return@withLock cached.ready
            }
            if (!before.hasProviders) {
                val count = before.summary.totals.games.toInt()
                val entries = OdinSearchProfile.time("index.sqlite-cache-read") {
                    optional { LibrarySearchIndex.read(context, before.key, count) }
                }
                if (entries != null && sameAdmission(before, OdinSearchProfile.time("index.admission.after-hit") {
                        admission(store, allowProviders = false)
                    })
                ) {
                    val result = ready(before, entries)
                    ramCache.set(RamEntry(dbPath, before.key, result))
                    return@withLock result
                }
                val seed = OdinSearchProfile.time("index.seed") {
                    optional {
                        val options = OdinSearchProfile.seedOptions(context)
                        seed(store, before, options.shareSource, options.setBased, options.proveNoTargets)
                    }
                }
                if (seed != null && sameAdmission(before, OdinSearchProfile.time("index.admission.after-seed") {
                        admission(store, allowProviders = false)
                    })
                ) {
                    currentCoroutineContext().ensureActive()
                    OdinSearchProfile.time("index.sqlite-cache-write") {
                        optional { LibrarySearchIndex.write(context, before.key, seed) }
                    }
                    val result = OdinSearchProfile.time("index.ready-mapping") { ready(before, seed) }
                    ramCache.set(RamEntry(dbPath, before.key, result))
                    return@withLock result
                }
            }
            val prepared = OdinSearchProfile.time("index.legacy-fallback") { strict() } ?: return@withLock null
            if (prepared.summary.stamp.sameView(before.summary.stamp) &&
                prepared.summary.totals == before.summary.totals && prepared.authority == before.stamp.authority &&
                sameAdmission(before, admission(store, allowProviders = true))
            ) {
                ramCache.set(RamEntry(dbPath, before.key, prepared))
                if (!before.hasProviders) {
                    val snapshot = prepared.games.map {
                        LibrarySearchIndex.Entry(it, prepared.resolutions.getValue(it.gameId))
                    }
                    currentCoroutineContext().ensureActive()
                    optional { LibrarySearchIndex.write(context, before.key, snapshot) }
                }
            }
            prepared
        }
    } }

    private fun ready(before: Admission, entries: List<LibrarySearchIndex.Entry>):
        LibraryEffectiveGenreSearchInput.UnifiedReady {
        val resolutions = Collections.unmodifiableMap(entries.associate { it.game.gameId to it.resolution })
        val genres = Collections.unmodifiableMap(resolutions.mapValues { (_, resolution) ->
            (resolution as? GenreProvenance.Resolution.Resolved)?.genreIds.orEmpty()
        })
        return LibraryEffectiveGenreSearchInput.UnifiedReady(before.summary,
            Collections.unmodifiableList(entries.map { it.game }), genres, before.stamp.authority,
            resolutions, offlineEvaluated = false)
    }

    private suspend fun seed(store: DurableStore, before: Admission, shareSource: Boolean,
        setBased: Boolean, proveNoTargets: Boolean): List<LibrarySearchIndex.Entry>? {
        val totals = before.summary.totals
        val reader = UnifiedLibraryBrowseReader.forStore(store, Locale.getDefault().toLanguageTag(), before.stamp)
        val entries = ArrayList<LibrarySearchIndex.Entry>(totals.games.toInt())
        val seen = HashSet<UUID>()
        val complete = reader.searchSeed(before.summary.stamp.pin,
            UnifiedLibraryBrowseTotals(totals.games, totals.unavailable, totals.unresolvedLocal),
            shareSource, setBased, proveNoTargets) { page ->
            val public = UnifiedLibraryPresentation.view(page) as UnifiedLibraryView.Page
            val genres = checkNotNull(public.effectiveGenres)
            check(genres.size == public.games.size)
            for (game in public.games) {
                check(seen.add(game.gameId))
                entries += LibrarySearchIndex.Entry(UnifiedLibraryCards.of(game).preview, genres.getValue(game.gameId))
            }
        }
        return entries.takeIf { complete && it.size.toLong() == totals.games }
    }

    internal fun sameAdmission(before: Admission, after: Admission?): Boolean =
        after != null && after.key == before.key &&
            before.summary.stamp.sameView(after.summary.stamp) && before.stamp == after.stamp

    // Read-only WAL snapshot (DSH-AUDIT-N1): avoids holding SQLite's IMMEDIATE writer lock while hashing up to
    // 250,000 genre rows / 16 MiB SHA-256, keeping writer transactions unblocked during admission checks.
    private suspend fun admission(store: DurableStore, allowProviders: Boolean = false): Admission? = optional {
        store.librarySearchRead { meta, live ->
            live()
            val titles = LibraryBrowseTitles(Locale.getDefault().toLanguageTag())
            OdinSearchProfile.sqlite(this)
            val pin = OdinSearchProfile.time("admission.authority") { UnifiedLibraryViewAuthority.read(this, meta, titles) } ?: return@librarySearchRead null
            val hasTargets = pin.build.providerKindCount != 0L || pin.build.providerOnlyCount != 0L ||
                UnifiedLibraryBrowseReader.hasPinnedProviderTargets(this, pin)
            // Provider targets skip the SQLite seed fast-path (their addressed validators run through strict()),
            // while still participating in the Admission-verified RAM cache once strict() succeeds.
            if (hasTargets && !allowProviders) {
                return@librarySearchRead null
            }
            val evidence = ProjectionEvidenceEpoch.current(this) ?: return@librarySearchRead null
            val effective = LibraryEffectiveGenreAuthorities.read(this, meta) ?: return@librarySearchRead null
            val stamp = EffectiveGenreStamp(UserGenreStamp(meta.generation, meta.revision), effective)
            val totals = if (!hasTargets) {
                OdinSearchProfile.time("admission.global-totals") {
                    UnifiedLibraryBrowseReader.searchIndexTotals(this, pin, live)
                } ?: return@librarySearchRead null
            } else {
                // Provider-backed views verify totals against prepared.summary.totals on cache fill.
                UnifiedLibraryBrowseTotals(pin.build.gameCount, 0L, 0L)
            }
            if (totals.games !in 1..LibrarySearchIndex.MAX_ENTRIES.toLong()) return@librarySearchRead null
            val digest = MessageDigest.getInstance("SHA-256")
            val prefix = "$pin\n$stamp\n$totals\n$evidence\n${GenreWords.VERSION}\n$hasTargets\n"
            digest.update(prefix.toByteArray(Charsets.UTF_8))
            if (!OdinSearchProfile.time("admission.genre-witness") { genreWitness(digest, live) }) return@librarySearchRead null
            live()
            val summary = UnifiedLibrarySummary(UnifiedLibraryStamp(pin), UnifiedLibrarySelection.All,
                UnifiedLibraryScope.LIBRARY_VISIBLE,
                UnifiedLibraryTotals(totals.games, totals.unavailable, totals.unresolvedLocal))
            Admission(
                summary = summary,
                stamp = stamp,
                key = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) },
                hasProviders = hasTargets,
            )
        }
    }

    // These four content tables do not all advance the effective marker on direct corruption. Hash the exact
    // typed values before and after the strict seed read so an altered row still reaches the strict validators.
    private val genreTables = listOf(
        Triple("user_game_genre", listOf("gameId", "present", "catalogVersion", "identityLinkRevision",
            "genreRevision", "committedAtMillis"), "gameId"),
        Triple("user_game_genre_member", listOf("gameId", "genreId"), "gameId,genreId"),
        Triple("source_game_genre", listOf("providerId", "gameId", "sourceEpoch", "genreRevision",
            "identityLinkRevision", "catalogVersion", "mappingVersion", "observedAtMillis"), "providerId,gameId"),
        Triple("source_game_genre_member", listOf("providerId", "gameId", "sourceGenreId", "genreId"),
            "providerId,gameId,sourceGenreId"),
    )

    private suspend fun PooledConnection.genreWitness(digest: MessageDigest, live: () -> Unit): Boolean {
        val size = ByteBuffer.allocate(Int.SIZE_BYTES)
        var bytesSeen = 0L
        var rowsSeen = 0
        for ((table, columns, order) in genreTables) {
            digest.update(table.toByteArray(Charsets.US_ASCII))
            val projection = columns.joinToString { column ->
                "typeof($column),CASE WHEN length(CAST($column AS BLOB))<=4096 THEN CAST($column AS BLOB) END"
            }
            val bounded = usePrepared("SELECT $projection FROM $table ORDER BY $order LIMIT ${MAX_GENRE_ROWS + 1}") { row ->
                while (row.step()) {
                    live()
                    if (++rowsSeen > MAX_GENRE_ROWS) return@usePrepared false
                    digest.update(0x01.toByte())
                    for (column in columns.indices) {
                        val type = row.getText(column * 2)
                        val value = column * 2 + 1
                        if (row.isNull(value) || (type != "text" && type != "integer")) return@usePrepared false
                        val blob = row.getBlob(value)
                        bytesSeen += blob.size
                        if (bytesSeen > MAX_WITNESS_BYTES) return@usePrepared false
                        digest.update(if (type == "integer") 0x02.toByte() else 0x03.toByte())
                        size.clear()
                        size.putInt(blob.size)
                        digest.update(size.array())
                        digest.update(blob)
                    }
                }
                true
            }
            if (!bounded) return false
        }
        return true
    }

    private inline fun <T> optional(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
