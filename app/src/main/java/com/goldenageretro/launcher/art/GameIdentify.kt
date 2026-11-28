/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.goldenageretro.launcher.scrape.Fingerprint
import com.goldenageretro.launcher.scrape.FingerprintCache
import com.goldenageretro.launcher.scrape.RomFingerprint
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.SearchLibrary
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

/**
 * Recognising a game by what it is, the same way on every platform (IMP-32.16, baseline 1057, INV-651; Doug, October
 * 29: "fingerprint matching for 3DS and all platforms so it is uniform"; "we should be able to match based on different
 * file name criteria or meta data so we dont miss anything"). Strongest first: the code in the file's header, where the
 * platform keeps one; a code written in the file's name; the file's CRC32 and size, for files up to [CHECKSUM_LIMIT]
 * (the checksum ScreenScraper matching already keeps); the exact release name; the name without its language list when
 * only one release fits; the title with brackets and punctuation set aside (INV-652). The game's file is only read, a few bytes or once for the checksum, never changed (INV-195).
 */
internal object GameIdentify {
    /** Larger files are recognised by their header or name only: reading a whole disc on the Odin takes minutes. */
    const val CHECKSUM_LIMIT = 64L * 1024 * 1024
    private const val MAX_READ = 128 * 1024

    enum class By { HEADER, FILE_NAME_CODE, CHECKSUM, NAME, TITLE }

    data class Named(val name: String, val by: By, val sourceLabel: String? = null)

    sealed interface ArtworkIdentity {
        data class Candidate(val named: Named?) : ArtworkIdentity
        data object Conflict : ArtworkIdentity
        data object Ambiguous : ArtworkIdentity
    }

    /**
     * The title to show from [named] (IMP-32.16, baseline 1072, INV-683): the release name's own name part, without its
     * region and language brackets, which the file's label still gives. Only a sure identification names a game: its
     * header code, a code in its file name, its checksum or its exact release name; a loosened title match ([By.TITLE])
     * can pick the wrong release, so it never renames anything.
     */
    fun shownTitle(named: Named?): String? = named?.takeIf { it.by != By.TITLE }
        ?.let { com.goldenageretro.launcher.GameTitles.split(it.name).first.trim() }?.takeIf { it.isNotEmpty() }

    /** The decision itself, without the file: what [header] and [checksum] give, against [table]. */
    fun decide(platformId: String, fileName: String, size: Long?, table: NameTable, header: () -> HeaderId?,
        checksum: () -> Fingerprint?): Named? {
        header()?.let { id -> table.byHeader(id, fileName)?.let { return Named(it, By.HEADER) } }
        GameHeader.fromName(platformId, fileName)?.let { id -> table.byHeader(id, fileName)?.let { return Named(it, By.FILE_NAME_CODE) } }
        if (size != null && size <= CHECKSUM_LIMIT && !RomFingerprint.byNameOnly(platformId)) {
            checksum()?.let { print -> table.byFile(print.crc32, print.size)?.let { return Named(it, By.CHECKSUM) } }
        }
        table.byName(fileName)?.let { return Named(it, By.NAME) }
        return table.byTitle(fileName)?.let { Named(it, By.TITLE) }
    }

    /** Resolves [gameId]'s release for artwork, keeping a confirmed conflict distinct from an unknown name. Blocking I/O. */
    suspend fun artworkIdentity(context: Context, gameId: String, platformId: String?, table: NameTable): ArtworkIdentity {
        val unknown = ArtworkIdentity.Candidate(null)
        val source = GameLaunches.open(context.applicationContext).source(gameId) as? LaunchSource.Ready ?: return unknown
        val platform = SearchLibrary.canonicalSystem(platformId ?: source.platformId ?: return unknown)
        val uri = DocumentsContract.buildDocumentUriUsingTree(source.treeUri.toUri(), source.documentId)
        val facts = facts(context, uri) ?: return unknown
        val rawChecksum by lazy { checksum(context, source, uri, facts) }
        val candidate = decide(platform, facts.name, facts.size, table,
            header = { header(context, uri, platform, facts.name) },
            checksum = { rawChecksum })
        val verifiedChecksum = if (candidate?.by == By.CHECKSUM) rawChecksum else null
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        val identity = resolveArtwork(platform, facts.name, table, candidate, verifiedChecksum) {
            val size = facts.size ?: return@resolveArtwork null
            if (size <= 16 || size > CHECKSUM_LIMIT) return@resolveArtwork null
            try {
                context.contentResolver.openInputStream(uri)?.use { RomFingerprint.nesPayload(it, size) { !coroutine.isActive } }
            } catch (_: IOException) { null } catch (_: SecurityException) { null }
        }
        coroutine.ensureActive()
        return identity
    }

    /** Holds a distinct catalog title only when the file's bytes identify a different catalog title. */
    internal fun resolveArtwork(platform: String, label: String, table: NameTable, candidate: Named?,
        rawChecksum: Fingerprint? = null, nesPayload: () -> Fingerprint? = { null }): ArtworkIdentity {
        // The Sansui label identifies the sequel under an alternate spelling of the official No-Intro name.
        val exactLabel = table.byName(label) ?: if (platform == "nes" &&
            NameTable.base(label).equals("Legend of Zelda II, The - The Adventure of Link (USA)", ignoreCase = true)
        ) table.byName("Zelda II - The Adventure of Link (USA)") else null
        val fingerprint = rawChecksum ?: if (platform == "nes" && exactLabel != null) nesPayload() else null
        if (fingerprint != null) {
            if (table.ambiguousFile(fingerprint.crc32, fingerprint.size)) return ArtworkIdentity.Ambiguous
            val verified = table.byFile(fingerprint.crc32, fingerprint.size)
            if (verified != null && exactLabel != null && NameTable.title(exactLabel) != NameTable.title(verified)) {
                return ArtworkIdentity.Conflict
            }
        }
        return ArtworkIdentity.Candidate(candidate?.copy(sourceLabel = label))
    }

    private class Facts(val name: String, val size: Long?, val modified: Long?)

    @Volatile private var kept: FingerprintCache? = null

    /** One cache for the process, so a run over hundreds of games reads its log once. */
    private fun cache(context: Context): FingerprintCache = kept ?: synchronized(this) {
        kept ?: FingerprintCache(File(context.filesDir, "fingerprints")).also { kept = it }
    }

    private fun facts(context: Context, uri: Uri): Facts? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { row ->
            if (!row.moveToFirst()) null
            else row.getString(0)?.let { Facts(it, if (row.isNull(1)) null else row.getLong(1), if (row.isNull(2)) null else row.getLong(2)) }
        }
    } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }

    private fun header(context: Context, uri: Uri, platform: String, name: String): HeaderId? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { channel ->
                GameHeader.of(platform, name) { offset, length ->
                    if (offset < 0 || length < 0 || length > MAX_READ) null else {
                        val buffer = ByteBuffer.allocate(length)
                        while (buffer.hasRemaining()) {
                            if (channel.read(buffer, offset + buffer.position()) < 0) break
                        }
                        buffer.array().copyOf(buffer.position())
                    }
                }
            }
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }

    /** The kept checksum when the file is unchanged, else read once and kept (the cache ScreenScraper matching uses). */
    private fun checksum(context: Context, source: LaunchSource.Ready, uri: Uri, facts: Facts): Fingerprint? {
        val size = facts.size ?: return null
        val modified = facts.modified ?: return null
        val cache = cache(context)
        val key = FingerprintCache.key(source.treeUri + "|" + source.documentId, size, modified, facts.name)
        cache.get(key)?.let { return it }
        val found = try {
            context.contentResolver.openInputStream(uri)?.use { RomFingerprint.of(it, facts.name, size, {}, { false }) }
        } catch (_: IOException) { null } catch (_: SecurityException) { null }
        return found?.also { cache.put(key, it) }
    }
}
