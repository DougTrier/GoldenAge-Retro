/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext

internal object UnifiedLibraryQueries {
    private val buildColumns = listOf(
        text("indexId", 36), text("ownerGeneration", 36), number("sourceEpoch"),
        number("sourceStoreRevision"), text("sourceBrowseId", 36, true), number("sourceBrowseHeadRevision", true),
        number("sourceBrowseClock"), number("sourceMembershipRevision"), text("localeTag", 64),
        text("sortVersion", 128), number("normalizerVersion"), text("phase", 32), number("activeSlot", true),
        text("afterGameId", 36, true), number("buildRevision"), number("outputRevision"), number("gameCount"),
        number("localCount"), number("providerOnlyCount"), number("providerKindCount")
    )
    private val headColumns = listOf(text("scopeKind", 32), text("indexId", 36), number("revision"))

    suspend fun active(db: PooledConnection): UnifiedLibraryBuildRow? =
        builds(db, "activeSlot IS NOT NULL", emptyList()).singleOrNull()

    suspend fun read(db: PooledConnection, id: UUID): UnifiedLibraryBuildRow? =
        builds(db, "indexId=?", listOf(id.toString())).singleOrNull()

    suspend fun head(db: PooledConnection): UnifiedLibraryHeadRow? =
        ObservedOutcomeRows(db, currentCoroutineContext()).read(
            "unified_library_head", headColumns, "scopeKind='unified_library'", emptyList(), 1
        ).singleOrNull()?.let { row ->
            UnifiedLibraryHeadRow(row.text(0), row.text(1), row.number(2)).also {
                if (it.scopeKind != "unified_library" || it.revision <= 0) ObservedOutcomeRows.invalid()
                uuid(it.indexId)
            }
        }

    fun source(row: UnifiedLibraryBuildRow): UnifiedLibrarySourceStamp {
        val provider = ProviderReadStamp(UUID.fromString(row.ownerGeneration), row.sourceEpoch, row.sourceStoreRevision)
        val browseId = row.sourceBrowseId?.let { UUID.fromString(it) }
        return UnifiedLibrarySourceStamp(
            provider, browseId, row.sourceBrowseHeadRevision, row.sourceBrowseClock,
            row.sourceMembershipRevision, row.localeTag, row.sortVersion, row.normalizerVersion
        )
    }

    private suspend fun builds(db: PooledConnection, where: String, args: List<String>): List<UnifiedLibraryBuildRow> =
        ObservedOutcomeRows(db, currentCoroutineContext()).read("unified_library_build", buildColumns, where, args, 1).map { r ->
            UnifiedLibraryBuildRow(
                r.text(0), r.text(1), r.number(2), r.number(3), r.optionalText(4), r.optionalNumber(5),
                r.number(6), r.number(7), r.text(8), r.text(9), r.number(10), r.text(11),
                r.optionalNumber(12)?.let { if (it != 1L) ObservedOutcomeRows.invalid(); 1 },
                r.optionalText(13), r.number(14), r.number(15), r.number(16), r.number(17),
                r.number(18), r.number(19)
            ).also(::validateBuild)
        }

    private fun validateBuild(row: UnifiedLibraryBuildRow) {
        uuid(row.indexId); uuid(row.ownerGeneration)
        row.sourceBrowseId?.let(::uuid)
        row.afterGameId?.let(::uuid)
        val canonical = row.sourceEpoch > 0 && row.sourceStoreRevision >= 0
        val browse = if (row.sourceBrowseId == null) row.sourceBrowseHeadRevision == null else row.sourceBrowseHeadRevision != null && row.sourceBrowseHeadRevision > 0
        val clocks = row.sourceBrowseClock >= 0 && row.sourceMembershipRevision >= 0
        val versions = row.localeTag.isNotEmpty() && row.sortVersion.isNotEmpty() && row.normalizerVersion > 0
        val counts = row.gameCount >= 0 && row.localCount >= 0 && row.providerOnlyCount >= 0 && row.providerKindCount >= 0
        val total = try { Math.addExact(row.localCount, row.providerOnlyCount) == row.gameCount } catch (_: ArithmeticException) { false }
        val kinds = row.providerKindCount >= row.providerOnlyCount && try { row.providerKindCount <= Math.multiplyExact(128L, row.gameCount) } catch (_: ArithmeticException) { false }
        val validPhase = (row.activeSlot == null) == (row.phase in setOf("published", "abandoned"))

        val validCursor = (row.afterGameId == null) == (row.gameCount == 0L)
        if (!validCursor) ObservedOutcomeRows.invalid()

        val outputClocks = row.buildRevision > 0 && row.outputRevision > 0

        if (!canonical || !browse || !clocks || !versions || !counts || !total || !kinds || !validPhase || !outputClocks) {
            ObservedOutcomeRows.invalid()
        }
        if (row.phase !in setOf("building", "published", "abandoned")) ObservedOutcomeRows.invalid()
    }

    suspend fun entries(db: PooledConnection, id: UUID, after: UUID?, titles: LibraryBrowseTitles): List<UnifiedLibraryEntryRow> =
        entryRows(db, id, after, titles, null)

    /** Exact bounded lookup shares the publication decoder; it does not scan a UUID page to find a game. */
    suspend fun entry(db: PooledConnection, id: UUID, gameId: UUID,
        titles: LibraryBrowseTitles): UnifiedLibraryEntryRow? = entryRows(db, id, null, titles, gameId).singleOrNull()

    private suspend fun entryRows(db: PooledConnection, id: UUID, after: UUID?, titles: LibraryBrowseTitles,
        gameId: UUID?): List<UnifiedLibraryEntryRow> {
        val sql = "SELECT " +
            "CASE WHEN typeof(indexId)='text' AND length(CAST(indexId AS BLOB))<=144 THEN indexId ELSE NULL END, typeof(indexId), " +
            "CASE WHEN typeof(gameId)='text' AND length(CAST(gameId AS BLOB))<=144 THEN gameId ELSE NULL END, typeof(gameId), " +
            "CASE WHEN typeof(identityLinkRevision)='integer' THEN identityLinkRevision ELSE NULL END, typeof(identityLinkRevision), " +
            "CASE WHEN typeof(origin)='text' AND length(CAST(origin AS BLOB))<=128 THEN origin ELSE NULL END, typeof(origin), " +
            "CASE WHEN typeof(originBuildId)='text' AND length(CAST(originBuildId AS BLOB))<=144 THEN originBuildId ELSE NULL END, typeof(originBuildId), " +
            "CASE WHEN typeof(sourceGenerationId)='text' AND length(CAST(sourceGenerationId AS BLOB))<=144 THEN sourceGenerationId ELSE NULL END, typeof(sourceGenerationId), " +
            "CASE WHEN typeof(sourceDocumentId)='text' AND length(CAST(sourceDocumentId AS BLOB))<=4096 THEN sourceDocumentId ELSE NULL END, typeof(sourceDocumentId), " +
            "CASE WHEN typeof(firstSeenMillis)='integer' THEN firstSeenMillis ELSE NULL END, typeof(firstSeenMillis), " +
            "CASE WHEN typeof(providerKindCount)='integer' THEN providerKindCount ELSE NULL END, typeof(providerKindCount), " +
            "CASE WHEN typeof(platformId)='text' AND length(CAST(platformId AS BLOB))<=256 THEN platformId ELSE NULL END, typeof(platformId), " +
            "CASE WHEN typeof(classification)='text' AND length(CAST(classification AS BLOB))<=64 THEN classification ELSE NULL END, typeof(classification), " +
            "CASE WHEN typeof(unavailable)='integer' THEN unavailable ELSE NULL END, typeof(unavailable), " +
            "CASE WHEN typeof(displayTitle)='text' AND length(CAST(displayTitle AS BLOB))<=4096 THEN displayTitle ELSE NULL END, typeof(displayTitle), " +
            "CASE WHEN typeof(titleOrigin)='text' AND length(CAST(titleOrigin AS BLOB))<=64 THEN titleOrigin ELSE NULL END, typeof(titleOrigin), " +
            "CASE WHEN typeof(normalizedTitle)='text' AND length(CAST(normalizedTitle AS BLOB))<=8192 THEN normalizedTitle ELSE NULL END, typeof(normalizedTitle), " +
            "CASE WHEN typeof(alphaGroup)='text' AND length(CAST(alphaGroup AS BLOB))<=4 THEN alphaGroup ELSE NULL END, typeof(alphaGroup), " +
            "CASE WHEN typeof(unknownOrder)='integer' THEN unknownOrder ELSE NULL END, typeof(unknownOrder), " +
            "CASE WHEN typeof(sortKey)='blob' AND length(sortKey)<=16384 THEN sortKey ELSE NULL END, typeof(sortKey) " +
            "FROM unified_library_entry WHERE indexId=? " +
            (if (gameId != null) "AND gameId=? " else if (after != null) "AND gameId>? " else "") +
            "ORDER BY gameId LIMIT " + (if (gameId == null) "49" else "2")

        return db.usePrepared(sql) { statement ->
            statement.bindText(1, id.toString())
            if (gameId != null) statement.bindText(2, gameId.toString())
            else if (after != null) statement.bindText(2, after.toString())
            val list = ArrayList<UnifiedLibraryEntryRow>()
            while (statement.step()) {
                fun checkType(idx: Int, type: String) {
                    if (statement.getText(idx * 2 + 1) != type) ObservedOutcomeRows.invalid()
                }
                fun getTextNotNull(idx: Int): String {
                    checkType(idx, "text")
                    if (statement.isNull(idx * 2)) ObservedOutcomeRows.invalid()
                    return statement.getText(idx * 2)
                }
                fun getTextOrNull(idx: Int): String? {
                    if (statement.getText(idx * 2 + 1) == "null") return null
                    return getTextNotNull(idx)
                }
                fun getLongNotNull(idx: Int): Long {
                    checkType(idx, "integer")
                    if (statement.isNull(idx * 2)) ObservedOutcomeRows.invalid()
                    return statement.getLong(idx * 2)
                }
                fun getLongOrNull(idx: Int): Long? {
                    if (statement.getText(idx * 2 + 1) == "null") return null
                    return getLongNotNull(idx)
                }
                fun getBlobOrNull(idx: Int): ByteArray? {
                    if (statement.getText(idx * 2 + 1) == "null") return null
                    checkType(idx, "blob")
                    if (statement.isNull(idx * 2)) ObservedOutcomeRows.invalid()
                    return statement.getBlob(idx * 2)
                }

                val row = UnifiedLibraryEntryRow(
                    indexId = getTextNotNull(0),
                    gameId = getTextNotNull(1),
                    identityLinkRevision = getLongNotNull(2),
                    origin = getTextNotNull(3),
                    originBuildId = getTextOrNull(4),
                    sourceGenerationId = getTextOrNull(5),
                    sourceDocumentId = getTextOrNull(6),
                    firstSeenMillis = getLongOrNull(7),
                    providerKindCount = getLongNotNull(8),
                    platformId = getTextOrNull(9),
                    classification = getTextNotNull(10),
                    unavailable = getLongOrNull(11),
                    displayTitle = getTextOrNull(12),
                    titleOrigin = getTextNotNull(13),
                    normalizedTitle = getTextOrNull(14),
                    alphaGroup = getTextOrNull(15),
                    unknownOrder = getLongNotNull(16),
                    sortKey = getBlobOrNull(17)
                )
                list.add(row)
            }
            list
        }.also { list ->
            if (gameId != null && list.size > 1) ObservedOutcomeRows.invalid()
            var lastGameId = after?.toString()
            for (row in list) {
                if (row.indexId != id.toString() || gameId != null && row.gameId != gameId.toString())
                    ObservedOutcomeRows.invalid()
                if (lastGameId != null && row.gameId <= lastGameId) ObservedOutcomeRows.invalid()
                lastGameId = row.gameId

                validateEntry(row, titles)
                if (row.origin == "provider") {
                    val gameId = UUID.fromString(row.gameId)
                    val linkRev = GameProviderStored.canonicalLink(db, gameId)
                    if (linkRev == null || linkRev != row.identityLinkRevision) ObservedOutcomeRows.invalid()
                    val birth = ProviderLibraryStored.birth(db, gameId)
                    if (birth != null) {
                        if (row.firstSeenMillis != birth.firstSeenMillis) ObservedOutcomeRows.invalid()
                    } else {
                        if (row.firstSeenMillis != null) ObservedOutcomeRows.invalid()
                    }
                }
            }
        }
    }

    private fun validateEntry(row: UnifiedLibraryEntryRow, titles: LibraryBrowseTitles) {
        uuid(row.indexId); uuid(row.gameId)
        row.originBuildId?.let(::uuid); row.sourceGenerationId?.let(::uuid)
        if (row.identityLinkRevision <= 0 || row.providerKindCount !in 0..128) ObservedOutcomeRows.invalid()
        row.firstSeenMillis?.let { if (it < 0) ObservedOutcomeRows.invalid() }

        val title = titles.source(row.displayTitle)
        if (row.displayTitle != title.display || row.titleOrigin != title.origin || row.normalizedTitle != title.normalized || row.alphaGroup != title.alphaGroup || row.unknownOrder != title.unknownOrder) ObservedOutcomeRows.invalid()
        val sortKeyMatches = if (row.sortKey == null && title.sortKey == null) true
            else if (row.sortKey != null && title.sortKey != null) row.sortKey.contentEquals(title.sortKey)
            else false
        if (!sortKeyMatches) ObservedOutcomeRows.invalid()

        if (title.unknownOrder == 1L) {
            if (row.displayTitle != null || row.normalizedTitle != null || row.alphaGroup != null || row.sortKey != null) ObservedOutcomeRows.invalid()
        } else {
            if (row.unknownOrder != 0L) ObservedOutcomeRows.invalid()
        }

        if (row.classification.isEmpty()) ObservedOutcomeRows.invalid()
        if (row.platformId != null && row.platformId.isEmpty()) ObservedOutcomeRows.invalid()

        val validOrigin = if (row.origin == "local") {
            row.originBuildId != null && row.sourceGenerationId != null &&
            row.sourceDocumentId != null && row.sourceDocumentId.isNotEmpty() &&
            row.unavailable != null && (row.unavailable == 0L || row.unavailable == 1L)
        } else if (row.origin == "provider") {
            row.originBuildId == null && row.sourceGenerationId == null &&
            row.sourceDocumentId == null && row.platformId == null &&
            row.unavailable == null && row.providerKindCount > 0
        } else false
        if (!validOrigin) ObservedOutcomeRows.invalid()
    }

    /** When every expected list is empty, even one malformed kind for this page is a mismatch. */
    suspend fun hasAnyKinds(db: PooledConnection, id: UUID, games: List<UUID>): Boolean {
        if (games.isEmpty()) return false
        require(games.size <= UnifiedLibrarySourceQueries.PAGE_SIZE)
        val keys = games.joinToString(",") { "?" }
        val sql = "SELECT 1 FROM unified_library_kind WHERE indexId=? AND gameId IN ($keys) LIMIT 1"
        return db.usePrepared(sql) { row ->
            row.bindText(1, id.toString())
            games.forEachIndexed { index, game -> row.bindText(index + 2, game.toString()) }
            row.step()
        }
    }

    suspend fun kinds(db: PooledConnection, id: UUID, gameId: UUID): List<String> {
        val sql = "SELECT CASE WHEN typeof(kind)='text' AND length(CAST(kind AS BLOB))<=64 THEN kind ELSE NULL END, typeof(kind) FROM unified_library_kind WHERE indexId=? AND gameId=? ORDER BY kind LIMIT 129"
        return db.usePrepared(sql) { statement ->
            statement.bindText(1, id.toString())
            statement.bindText(2, gameId.toString())
            val list = ArrayList<String>()
            var lastKind: String? = null
            while (statement.step()) {
                if (list.size == 128) ObservedOutcomeRows.invalid()
                if (statement.getText(1) != "text" || statement.isNull(0)) ObservedOutcomeRows.invalid()
                val kind = statement.getText(0)
                if (kind !in setOf("local-emulator", "android-game", "moonlight", "steam", "app-shortcut")) ObservedOutcomeRows.invalid()
                if (lastKind != null && kind <= lastKind) ObservedOutcomeRows.invalid()
                lastKind = kind
                list.add(kind)
            }
            list
        }
    }

    private fun uuid(value: String) {
        try { if (UUID.fromString(value).toString() != value) ObservedOutcomeRows.invalid() }
        catch (_: IllegalArgumentException) { ObservedOutcomeRows.invalid() }
    }
}
