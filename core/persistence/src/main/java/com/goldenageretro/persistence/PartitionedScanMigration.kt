/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Dynamic per-platform scanner partition (Project Warp Speed, schema 74).
 *
 * Each top-level folder under a registered library root owns one independent partition row, plus a
 * `"__root__"` partition for loose files at the root level. Adding a new platform folder later
 * dynamically registers a new partition without rescanning existing platforms.
 */
@Entity(
    tableName = "scan_platform_partition",
    primaryKeys = ["rootId", "partitionKey"],
    foreignKeys = [
        ForeignKey(
            entity = LibraryRootRow::class,
            parentColumns = ["rootId"],
            childColumns = ["rootId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["rootId"]),
        Index(value = ["detectedPlatformId"]),
    ],
)
internal data class ScanPlatformPartitionRow(
    val rootId: String,
    val partitionKey: String,
    val folderDocumentId: String,
    val folderDisplayName: String,
    val detectedPlatformId: String?,
    val folderMtimeMillis: Long,
    val fileCount: Long,
    val fingerprint: String,
    val descriptorCount: Long,
    val rulesVersion: Long,
    val status: String,
    val lastScannedMillis: Long,
)

/**
 * Classified game/file row belonging to one [ScanPlatformPartitionRow].
 *
 * Keeps stable [gameId] bound via `local_library_source_identity` so Favorites, Collections,
 * Custom Genres, Manual Mappings, Launch History, Artwork, and Aliases stay attached across rescans.
 */
@Entity(
    tableName = "scan_partition_game",
    primaryKeys = ["rootId", "partitionKey", "documentId"],
    foreignKeys = [
        ForeignKey(
            entity = ScanPlatformPartitionRow::class,
            parentColumns = ["rootId", "partitionKey"],
            childColumns = ["rootId", "partitionKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["gameId"]),
        Index(value = ["platformId"]),
        Index(value = ["headerState"]),
    ],
)
internal data class ScanPartitionGameRow(
    val rootId: String,
    val partitionKey: String,
    val documentId: String,
    val parentDocumentId: String?,
    val gameId: String,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val flags: Long,
    val platformId: String?,
    val classification: String,
    val disposition: String,
    val reason: String?,
    val mappingId: String?,
    val mappingRevision: Long?,
    val suppressedByDocumentId: String?,
    val headerState: String,
    val headerPlatformId: String?,
    val headerTitle: String?,
)

/** Scoped descriptor (`.cue`/`.m3u`/`.gdi`/`.ccd`) coverage edge inside a single partition. */
@Entity(
    tableName = "scan_partition_descriptor_edge",
    primaryKeys = ["rootId", "partitionKey", "parentDocumentId", "ordinal"],
    foreignKeys = [
        ForeignKey(
            entity = ScanPlatformPartitionRow::class,
            parentColumns = ["rootId", "partitionKey"],
            childColumns = ["rootId", "partitionKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["rootId", "partitionKey", "targetDocumentId"]),
    ],
)
internal data class ScanPartitionDescriptorEdgeRow(
    val rootId: String,
    val partitionKey: String,
    val parentDocumentId: String,
    val ordinal: Long,
    val targetDocumentId: String?,
    val role: String,
    val qualified: Long,
)

/** Copied-generation additive migration for Project Warp Speed per-platform scan partitions. */
internal object SchemaSeventyThreeToSeventyFour : Migration(PARTITION_SCAN_FROM, PARTITION_SCAN_TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_platform_partition (" +
                "rootId TEXT NOT NULL," +
                "partitionKey TEXT NOT NULL," +
                "folderDocumentId TEXT NOT NULL," +
                "folderDisplayName TEXT NOT NULL," +
                "detectedPlatformId TEXT," +
                "folderMtimeMillis INTEGER NOT NULL," +
                "fileCount INTEGER NOT NULL," +
                "fingerprint TEXT NOT NULL," +
                "descriptorCount INTEGER NOT NULL," +
                "rulesVersion INTEGER NOT NULL," +
                "status TEXT NOT NULL," +
                "lastScannedMillis INTEGER NOT NULL," +
                "PRIMARY KEY(rootId,partitionKey)," +
                "FOREIGN KEY(rootId) REFERENCES library_root(rootId) ON UPDATE NO ACTION ON DELETE RESTRICT)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_scan_platform_partition_rootId ON scan_platform_partition(rootId)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_scan_platform_partition_detectedPlatformId ON " +
            "scan_platform_partition(detectedPlatformId)"
        )

        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_partition_game (" +
                "rootId TEXT NOT NULL," +
                "partitionKey TEXT NOT NULL," +
                "documentId TEXT NOT NULL," +
                "parentDocumentId TEXT," +
                "gameId TEXT NOT NULL," +
                "displayName TEXT NOT NULL," +
                "mimeType TEXT," +
                "sizeBytes INTEGER NOT NULL," +
                "lastModifiedMillis INTEGER NOT NULL," +
                "flags INTEGER NOT NULL," +
                "platformId TEXT," +
                "classification TEXT NOT NULL," +
                "disposition TEXT NOT NULL," +
                "reason TEXT," +
                "mappingId TEXT," +
                "mappingRevision INTEGER," +
                "suppressedByDocumentId TEXT," +
                "headerState TEXT NOT NULL," +
                "headerPlatformId TEXT," +
                "headerTitle TEXT," +
                "PRIMARY KEY(rootId,partitionKey,documentId)," +
                "FOREIGN KEY(rootId,partitionKey) REFERENCES scan_platform_partition(rootId,partitionKey) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_scan_partition_game_gameId ON scan_partition_game(gameId)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_scan_partition_game_platformId ON scan_partition_game(platformId)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_scan_partition_game_headerState ON scan_partition_game(headerState)"
        )

        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS scan_partition_descriptor_edge (" +
                "rootId TEXT NOT NULL," +
                "partitionKey TEXT NOT NULL," +
                "parentDocumentId TEXT NOT NULL," +
                "ordinal INTEGER NOT NULL," +
                "targetDocumentId TEXT," +
                "role TEXT NOT NULL," +
                "qualified INTEGER NOT NULL," +
                "PRIMARY KEY(rootId,partitionKey,parentDocumentId,ordinal)," +
                "FOREIGN KEY(rootId,partitionKey) REFERENCES scan_platform_partition(rootId,partitionKey) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_scan_partition_descriptor_edge_rootId_partitionKey_targetDocumentId " +
                "ON scan_partition_descriptor_edge(rootId,partitionKey,targetDocumentId)"
        )
    }
}

private const val PARTITION_SCAN_FROM = 73
internal const val PARTITION_SCAN_TO = 74

/** Appends schema 74's partitioned scan tables after every pre-74 fingerprint entry. */
internal fun partitionedScans(queries: MutableMap<String, Pair<List<String>, String>>, sourceVersion: Int) {
    if (sourceVersion >= PARTITION_SCAN_TO) {
        queries["scan_platform_partition"] = listOf(
            "rootId", "partitionKey", "folderDocumentId", "folderDisplayName", "detectedPlatformId",
            "folderMtimeMillis", "fileCount", "fingerprint", "descriptorCount", "rulesVersion",
            "status", "lastScannedMillis",
        ) to "rootId,partitionKey"
        queries["scan_partition_game"] = listOf(
            "rootId", "partitionKey", "documentId", "parentDocumentId", "gameId", "displayName",
            "mimeType", "sizeBytes", "lastModifiedMillis", "flags", "platformId", "classification",
            "disposition", "reason", "mappingId", "mappingRevision", "suppressedByDocumentId",
            "headerState", "headerPlatformId", "headerTitle",
        ) to "rootId,partitionKey,documentId"
        queries["scan_partition_descriptor_edge"] = listOf(
            "rootId", "partitionKey", "parentDocumentId", "ordinal", "targetDocumentId", "role", "qualified",
        ) to "rootId,partitionKey,parentDocumentId,ordinal"
    }
}
