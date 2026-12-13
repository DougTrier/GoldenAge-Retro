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
    // A larger visible view can use the existing paged WAL reader without growing the key buffer or either cache.
    private const val MAX_SNAPSHOT_GAMES = 100_000L

    internal enum class Route { INDEX, PAGED_SNAPSHOT, STRICT }

    internal fun route(games: Long, cacheLimit: Int = LibrarySearchIndex.MAX_ENTRIES): Route {
        require(cacheLimit in 0..LibrarySearchIndex.MAX_ENTRIES)
        return when {
            games !in 1..MAX_SNAPSHOT_GAMES -> Route.STRICT
            games > cacheLimit -> Route.PAGED_SNAPSHOT
            else -> Route.INDEX
        }
    }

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

    suspend fun read(context: Context, cacheLimit: Int = LibrarySearchIndex.MAX_ENTRIES,
        strict: suspend () -> LibraryEffectiveGenreSearchInput.UnifiedReady?):
        LibraryEffectiveGenreSearchInput.UnifiedReady? = OdinSearchProfile.run("search-input") { withContext(Dispatchers.IO) {
        owner.withLock {
            val store = optional { DurableStore.open(context.applicationContext, "goldenage-retro.db") }
                ?: return@withLock strict()
            val dbPath = canonicalDbPath(context)
            val before = OdinSearchProfile.time("index.admission.before") { admission(store) }
                ?: return@withLock strict()
            if (route(before.summary.totals.games, cacheLimit) == Route.PAGED_SNAPSHOT) {
                // At 100k, the separate first/next transactions would each validate all rows 2,084 times.
                // Stream 48 cards at a time under one pin. Discard the entire result if any witness changed.
                val snapshot = OdinSearchProfile.time("index.paged-snapshot") {
                    optional {
                        seed(store, before, shareSource = true, setBased = false,
                            proveNoTargets = !before.hasProviders)
                    }
                }
                currentCoroutineContext().ensureActive()
                if (snapshot == null || !sameAdmission(before, admission(store))) return@withLock strict()
                currentCoroutineContext().ensureActive()
                return@withLock ready(before, snapshot)
            }
            val cached = ramCache.get()
            if (cached != null && cached.dbPath == dbPath && cached.key == before.key &&
                sameAdmission(before, admission(store))
            ) {
                return@withLock cached.ready
            }
            val count = before.summary.totals.games.toInt()
            val entries = OdinSearchProfile.time("index.sqlite-cache-read") {
                optional { LibrarySearchIndex.read(context, before.key, count) }
            }
            if (entries != null && sameAdmission(before, OdinSearchProfile.time("index.admission.after-hit") {
                    admission(store)
                })
            ) {
                val result = ready(before, entries)
                ramCache.set(RamEntry(dbPath, before.key, result))
                return@withLock result
            }
            val seed = OdinSearchProfile.time("index.seed") {
                optional {
                    val options = OdinSearchProfile.seedOptions(context)
                    seed(
                        store, before, options.shareSource, options.setBased,
                        proveNoTargets = options.proveNoTargets && !before.hasProviders,
                    )
                }
            }
            if (seed != null && sameAdmission(before, OdinSearchProfile.time("index.admission.after-seed") {
                    admission(store)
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
            val prepared = OdinSearchProfile.time("index.legacy-fallback") { strict() } ?: return@withLock null
            if (prepared.summary.stamp.sameView(before.summary.stamp) &&
                prepared.summary.totals == before.summary.totals && prepared.authority == before.stamp.authority &&
                sameAdmission(before, admission(store))
            ) {
                ramCache.set(RamEntry(dbPath, before.key, prepared))
                val snapshot = prepared.games.map {
                    LibrarySearchIndex.Entry(it, prepared.resolutions.getValue(it.gameId))
                }
                currentCoroutineContext().ensureActive()
                optional { LibrarySearchIndex.write(context, before.key, snapshot) }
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
    private suspend fun admission(store: DurableStore): Admission? = optional {
        store.librarySearchRead { meta, live ->
            live()
            val titles = LibraryBrowseTitles(Locale.getDefault().toLanguageTag())
            OdinSearchProfile.sqlite(this)
            val pin = OdinSearchProfile.time("admission.authority") { UnifiedLibraryViewAuthority.read(this, meta, titles) } ?: return@librarySearchRead null
            val hasTargets = pin.build.providerKindCount != 0L || pin.build.providerOnlyCount != 0L ||
                UnifiedLibraryBrowseReader.hasPinnedProviderTargets(this, pin)
            if ((hasTargets || pin.build.providerOnlyCount > 0L) && !ProviderLibraryGuards.valid(this)) {
                return@librarySearchRead null
            }
            val evidence = ProjectionEvidenceEpoch.current(this) ?: return@librarySearchRead null
            val effective = LibraryEffectiveGenreAuthorities.read(this, meta) ?: return@librarySearchRead null
            val stamp = EffectiveGenreStamp(UserGenreStamp(meta.generation, meta.revision), effective)
            val totals = OdinSearchProfile.time("admission.global-totals") {
                UnifiedLibraryBrowseReader.searchIndexTotals(this, pin, live)
            } ?: return@librarySearchRead null
            if (route(totals.games) == Route.STRICT) return@librarySearchRead null
            val digest = MessageDigest.getInstance("SHA-256")
            val prefix = "$pin\n$stamp\n$totals\n$evidence\n${GenreWords.VERSION}\n$hasTargets\n"
            digest.update(prefix.toByteArray(Charsets.UTF_8))
            if (!OdinSearchProfile.time("admission.genre-witness") { genreWitness(digest, live) }) return@librarySearchRead null
            if (hasTargets && !providerTargetWitness(digest, pin, live)) return@librarySearchRead null
            live()
            val summary = UnifiedLibrarySummary(UnifiedLibraryStamp(pin), UnifiedLibrarySelection.All,
                UnifiedLibraryScope.LIBRARY_VISIBLE,
                UnifiedLibraryTotals(totals.games, totals.unavailable, totals.unresolvedLocal))
            Admission(
                summary = summary,
                stamp = stamp,
                key = digest.digest().toHexString(),
                hasProviders = hasTargets,
            )
        }
    }

    /** Hashes all 12 validated provider-target/instance columns for [pin] so any tampering invalidates the index. */
    private suspend fun PooledConnection.providerTargetWitness(
        digest: MessageDigest,
        pin: UnifiedLibraryViewPin,
        live: () -> Unit,
    ): Boolean {
        digest.update("game_provider_target".toByteArray(Charsets.US_ASCII))
        val size = ByteBuffer.allocate(Int.SIZE_BYTES)
        var bytesSeen = 0L
        var rowsSeen = 0
        val sql = "SELECT " +
            "typeof(t.targetId),CASE WHEN length(CAST(t.targetId AS BLOB))<=64 " +
            "THEN CAST(t.targetId AS BLOB) END," +
            "typeof(t.gameId),CASE WHEN length(CAST(t.gameId AS BLOB))<=64 THEN CAST(t.gameId AS BLOB) END," +
            "typeof(t.instanceId),CASE WHEN length(CAST(t.instanceId AS BLOB))<=64 " +
            "THEN CAST(t.instanceId AS BLOB) END," +
            "typeof(t.itemId),CASE WHEN length(CAST(t.itemId AS BLOB))<=4096 THEN CAST(t.itemId AS BLOB) END," +
            "typeof(t.observedLabel),CASE WHEN length(CAST(t.observedLabel AS BLOB))<=1024 " +
            "THEN CAST(t.observedLabel AS BLOB) END," +
            "typeof(t.locator),CASE WHEN typeof(t.locator)='blob' AND length(t.locator)<=4096 " +
            "THEN t.locator END," +
            "typeof(t.locatorDigest),CASE WHEN length(CAST(t.locatorDigest AS BLOB))<=128 " +
            "THEN CAST(t.locatorDigest AS BLOB) END," +
            "typeof(t.configurationRevision),CASE WHEN typeof(t.configurationRevision)='integer' " +
            "AND length(CAST(t.configurationRevision AS BLOB))<=64 THEN CAST(t.configurationRevision AS BLOB) END," +
            "typeof(t.observationRevision),CASE WHEN typeof(t.observationRevision)='integer' " +
            "AND length(CAST(t.observationRevision AS BLOB))<=64 THEN CAST(t.observationRevision AS BLOB) END," +
            "typeof(p.kind),CASE WHEN length(CAST(p.kind AS BLOB))<=64 THEN CAST(p.kind AS BLOB) END," +
            "typeof(p.label),CASE WHEN length(CAST(p.label AS BLOB))<=1024 THEN CAST(p.label AS BLOB) END," +
            "typeof(p.configurationRevision),CASE WHEN typeof(p.configurationRevision)='integer' " +
            "AND length(CAST(p.configurationRevision AS BLOB))<=64 THEN CAST(p.configurationRevision AS BLOB) END " +
            "FROM game_provider_target t " +
            "JOIN unified_library_entry e ON e.gameId=t.gameId " +
            "LEFT JOIN game_provider_instance p ON p.instanceId=t.instanceId " +
            "WHERE e.indexId=? ORDER BY t.targetId LIMIT ${MAX_GENRE_ROWS + 1}"
        return usePrepared(sql) { row ->
            row.bindText(1, pin.head.indexId)
            while (row.step()) {
                live()
                if (++rowsSeen > MAX_GENRE_ROWS) return@usePrepared false
                digest.update(0x04.toByte())
                for (column in 0 until 12) {
                    val type = row.getText(column * 2)
                    val value = column * 2 + 1
                    val tag = when {
                        column == 5 && type == "blob" -> 0x05.toByte()
                        column != 5 && type == "integer" -> 0x02.toByte()
                        column != 5 && type == "text" -> 0x03.toByte()
                        else -> return@usePrepared false
                    }
                    if (row.isNull(value)) return@usePrepared false
                    val blob = row.getBlob(value)
                    bytesSeen += blob.size
                    if (bytesSeen > MAX_WITNESS_BYTES) return@usePrepared false
                    digest.update(tag)
                    size.clear()
                    size.putInt(blob.size)
                    digest.update(size.array())
                    digest.update(blob)
                }
            }
            true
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
