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
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A signed-APK data asset. Facts and byte identities are separate from the search vocabulary. */
internal class VerifiedGenrePack private constructor(val revision: Long, private val rows: List<Row>) {
    internal data class ReleaseIdentity(val platform: String, val release: String, val format: String, val bytes: Int,
        val sha256: String, val reference: String, val titleKeys: Set<String>)
    internal data class GenreFact(val ids: Set<String>, val references: List<String>)
    internal data class Row(val identity: ReleaseIdentity, val genre: GenreFact)

    private val byPlatform = rows.groupBy { it.identity.platform }.mapValues { (_, records) ->
        records.flatMap { row -> row.identity.titleKeys.map { key -> key to row } }
            .groupBy({ (key, _) -> key }, { (_, row) -> row })
    }

    fun candidates(platform: String?, title: String?): List<Row> {
        val system = platform ?: return emptyList()
        val records = byPlatform[system] ?: return emptyList()
        if (title.isNullOrBlank()) return emptyList()
        // Scan labels include the filename suffix. Normalize only a suffix registered for the existing system.
        val extension = PlatformRecognition.extensionOf(title)
        val label = if (extension != null && system in PlatformRecognition.usersOf(extension)) {
            title.dropLast(extension.length)
        } else title
        return records[SearchMatcher.titleKey(label)].orEmpty()
    }

    /** Only a completed read is conclusive for the lifetime of this APK. */
    internal class Loader(private val expected: String) {
        private var loaded: VerifiedGenrePack? = null
        @Volatile private var complete = false

        fun load(read: () -> ByteArray): VerifiedGenrePack? {
            if (complete) return loaded
            return synchronized(this) {
                if (!complete) {
                    val bytes = try { read() } catch (_: IOException) { return null }
                    loaded = parse(bytes, expected)
                    complete = true
                }
                loaded
            }
        }
    }

    companion object {
        const val SOURCE_ID = "verified-offline"
        const val RELEASE = 3L
        private const val FILE = "verified-genres-v1.tsv"
        private const val DIGEST = "0ab6435650187c4456f2a392fd72783e2bcc8c5524c9b2da3ab5006d7d82e351"
        private const val HEADER = "goldenage-verified-genres\t3\t"
        private const val MAX_ASSET_BYTES = 256 * 1024
        private const val MAX_ROWS = 512
        private const val MAX_CATALOG_CONTENT_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_GAME_BYTES = 32 * 1024 * 1024
        private const val READ_BLOCK_BYTES = 256 * 1024
        private const val HASH_BLOCK_BYTES = 32 * 1024
        internal const val MAX_VERIFICATION_BYTES = MAX_CATALOG_CONTENT_BYTES
        internal const val MAX_VERIFICATION_ATTEMPTS = MAX_ROWS * 2
        private val HEX = Regex("[0-9a-f]{64}")
        private val PLATFORM = Regex("[a-z0-9][a-z0-9-]{0,47}")

        private val loader = Loader(DIGEST)

        fun bundled(context: Context): VerifiedGenrePack? =
            loader.load { context.assets.open(FILE).use(::bounded) }

        private fun bounded(input: InputStream): ByteArray {
            val bytes = ByteArray(MAX_ASSET_BYTES + 1)
            var length = 0
            while (length < bytes.size) {
                val read = input.read(bytes, length, bytes.size - length)
                if (read <= 0) break
                length += read
            }
            return bytes.copyOf(length)
        }

        /** Complete validation before any row becomes visible. An absent or invalid pack contributes no facts. */
        internal fun parse(bytes: ByteArray, expected: String): VerifiedGenrePack? {
            if (bytes.size !in 1..MAX_ASSET_BYTES || digest(bytes) != expected) return null
            if (bytes.any { byte -> (byte.toInt() and 255).let { it !in 32..126 && it != 9 && it != 10 } }) return null
            val lines = bytes.decodeToString().removeSuffix("\n").split('\n')
            val revision = lines.first().takeIf { it.startsWith(HEADER) }
                ?.removePrefix(HEADER)?.toLongOrNull()?.takeIf { it == RELEASE } ?: return null
            if (lines.size !in 2..MAX_ROWS + 1) return null
            val rows = ArrayList<Row>(lines.size - 1)
            val keys = HashSet<Triple<String, String, String>>()
            var verificationBytes = 0L
            for (line in lines.drop(1)) {
                val fields = line.split('\t')
                if (fields.size != 9) return null
                val (platform, release, format, size, sha) = fields
                val length = size.toIntOrNull()?.takeIf { it in 1..MAX_GAME_BYTES } ?: return null
                if (!PLATFORM.matches(platform) || release.length !in 1..160 || !HEX.matches(sha) ||
                    format !in setOf("raw", "ines") || (format == "ines" && length <= 16)) return null
                verificationBytes += length
                if (verificationBytes > MAX_CATALOG_CONTENT_BYTES) return null
                val identityReference = fields[5].takeIf(::validReference) ?: return null
                val genres = fields[6].split(',')
                if (genres.size !in 1..8 || genres.toSet().size != genres.size || genres.any { it !in GenreWords.IDS }) return null
                val genreReferences = fields[7].split(',')
                if (genreReferences.size !in 1..4 || !genreReferences.all(::validReference)) return null
                val aliases = if (fields[8] == "-") emptyList() else fields[8].split('|')
                if (aliases.size > 4 || aliases.any { it.length !in 1..160 }) return null
                val titleKeys = (listOf(release) + aliases).map(SearchMatcher::titleKey)
                if (titleKeys.any { it.isEmpty() } || titleKeys.toSet().size != titleKeys.size ||
                    !keys.add(Triple(platform, format, sha))) return null
                val identity = ReleaseIdentity(platform, release, format, length, sha, identityReference, titleKeys.toSet())
                rows += Row(identity, GenreFact(genres.toSet(), genreReferences))
            }
            return VerifiedGenrePack(revision, rows)
        }

        private fun validReference(value: String): Boolean = value.length in 12..240 && value.startsWith("https://")

        internal fun digest(data: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(data))
        private fun hex(data: ByteArray): String = data.joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }

        /** Hash only the bounded content of the candidate, never use a title or size alone as identity. */
        internal suspend fun observedDigest(input: InputStream, format: String, bytes: Int): String? {
            val current = currentCoroutineContext()
            current.ensureActive()
            if (bytes !in 1..MAX_GAME_BYTES || (format == "ines" && bytes <= 16)) return null
            val hash = MessageDigest.getInstance("SHA-256")
            var total = 0
            if (format == "ines") {
                val header = ByteArray(16)
                while (total < header.size) {
                    current.ensureActive()
                    val read = input.read(header, total, header.size - total)
                    if (read <= 0) return null
                    total += read
                }
                if (header[0] != 0x4e.toByte() || header[1] != 0x45.toByte() || header[2] != 0x53.toByte() ||
                    header[3] != 0x1a.toByte() || (header[6].toInt() and 4) != 0) return null
            }
            // Larger sequential requests reduce interleaving between SD card streams. Keep the smaller
            // cancellation interval while hashing and read no further than the declared payload before EOF.
            val buffer = ByteArray(minOf(READ_BLOCK_BYTES, bytes - total))
            while (total < bytes) {
                current.ensureActive()
                val read = input.read(buffer, 0, minOf(buffer.size, bytes - total))
                if (read <= 0) return null
                var offset = 0
                while (offset < read) {
                    current.ensureActive()
                    val length = minOf(HASH_BLOCK_BYTES, read - offset)
                    hash.update(buffer, offset, length)
                    offset += length
                }
                total += read
            }
            current.ensureActive()
            return if (input.read() == -1) hex(hash.digest()) else null
        }
    }
}

/** One read's bounded, current evidence. No writes, network providers, remembered hashes, or launch side effects. */
internal class VerifiedGenreRead(private val context: Context) {
    private class Budget(var bytes: Long, var attempts: Int) {
        var exhausted = false
            private set

        fun spend(length: Int): Boolean {
            if (attempts <= 0 || length > bytes) {
                exhausted = true
                return false
            }
            bytes -= length
            attempts--
            return true
        }
    }

    private class Candidate(val id: UUID, val source: LaunchSource.Ready, val rows: List<VerifiedGenrePack.Row>) {
        val plans = rows.map { it.identity.format to it.identity.bytes }.distinct()
        val maxBytes = plans.sumOf { it.second.toLong() }
    }

    private val budget = Budget(VerifiedGenrePack.MAX_VERIFICATION_BYTES, VerifiedGenrePack.MAX_VERIFICATION_ATTEMPTS)
    private val launches by lazy { GameLaunches.open(context) }

    suspend fun observations(lookups: List<UserGenreLookup>, parallel: Boolean = false):
        Map<UUID, GenreProvenance.SourceGenres>? =
        withContext(Dispatchers.IO) {
            if (budget.exhausted) return@withContext null
            val pack = VerifiedGenrePack.bundled(context) ?: return@withContext emptyMap()
            val shortlisted = buildMap {
                for (lookup in lookups) {
                    ensureActive()
                    val hint = lookup.genreHint ?: continue
                    val candidates = if (hint.resolveSource) null else pack.candidates(hint.platform, hint.title)
                    if (candidates?.isEmpty() != true) put(lookup.gameId, candidates)
                }
            }
            val sources = OdinSearchProfile.time("query.sources-before") { launches.sources(shortlisted.keys.toList()) }
            if (LaunchSource.Unavailable in sources.values) return@withContext null
            val candidates = buildList {
                for ((id, source) in sources) {
                    ensureActive()
                    if (source !is LaunchSource.Ready) continue
                    val rows = shortlisted[id] ?: pack.candidates(source.platformId, source.title)
                    add(Candidate(id, source, rows))
                }
            }
            val checked = OdinSearchProfile.time("query.verify-files") { verifyBatch(candidates, parallel) }
            // Both SQL reads are short transactions. Store and live-grant authority are checked again after byte reads.
            if (budget.exhausted) return@withContext null
            val current = OdinSearchProfile.time("query.sources-after") { launches.sources(checked.keys.toList()) }
            if (LaunchSource.Unavailable in current.values) return@withContext null
            buildMap {
                for ((id, row) in checked) {
                    ensureActive()
                    val source = current[id] as? LaunchSource.Ready ?: continue
                    if (source != sources[id] || !rootReadAccess(context.contentResolver, Uri.parse(source.treeUri))) continue
                    put(id, GenreProvenance.SourceGenres(VerifiedGenrePack.SOURCE_ID, pack.revision,
                        id.toString(), GenreWords.VERSION, row.genre.ids, pack.revision, 0L))
                }
            }
        }

    private suspend fun verifyBatch(candidates: List<Candidate>, parallel: Boolean): Map<UUID, VerifiedGenrePack.Row> {
        val maxBytes = candidates.sumOf { it.maxBytes }
        val maxAttempts = candidates.sumOf { it.plans.size }
        if (!parallel || candidates.size < 2 || maxBytes > budget.bytes || maxAttempts > budget.attempts) {
            return verifyLane(candidates, budget)
        }
        // Split a page only if every attempt can fit. Near the cap, serial admission still decides
        // which attempts fit, including when a file matches before its last attempted format.
        // Each worker takes the largest remaining read when it is free, so a slow document open or large
        // cartridge cannot leave a fixed lane idle. Match publication still follows the original candidate order.
        val pending = candidates.sortedByDescending { it.maxBytes }
        val next = AtomicInteger()
        val checked = coroutineScope {
            val lanes = List(minOf(MAX_READERS, pending.size)) {
                async(readers) {
                    val local = Budget(maxBytes, maxAttempts)
                    val found = buildMap {
                        while (true) {
                            ensureActive()
                            val candidate = pending.getOrNull(next.getAndIncrement()) ?: break
                            verify(candidate, local)?.let { put(candidate.id, it) }
                        }
                    }
                    Triple(found, maxBytes - local.bytes, maxAttempts - local.attempts)
                }
            }
            buildMap {
                for (lane in lanes) {
                    val (found, bytes, attempts) = lane.await()
                    budget.bytes -= bytes
                    budget.attempts -= attempts
                    putAll(found)
                }
            }
        }
        return candidates.mapNotNull { request -> checked[request.id]?.let { request.id to it } }.toMap()
    }

    private suspend fun verifyLane(candidates: List<Candidate>, budget: Budget): Map<UUID, VerifiedGenrePack.Row> =
        buildMap {
            val current = currentCoroutineContext()
            for (candidate in candidates) {
                current.ensureActive()
                verify(candidate, budget)?.let { put(candidate.id, it) }
            }
        }

    private suspend fun verify(candidate: Candidate, budget: Budget): VerifiedGenrePack.Row? {
        val source = candidate.source
        if (candidate.rows.none { it.identity.platform == source.platformId }) return null
        val tree = Uri.parse(source.treeUri)
        // The local Android storage provider and the app's own exact read authority are the only admitted providers.
        if (tree.scheme != "content" ||
            (tree.authority != "com.android.externalstorage.documents" && !OwnedGameStorage.isOwn(tree))) return null
        val resolver = context.contentResolver
        return try {
            if (!rootReadAccess(resolver, tree)) return null
            val document = DocumentsContract.buildDocumentUriUsingTree(tree, source.documentId)
            for ((format, bytes) in candidate.plans) {
                if (!budget.spend(bytes)) return null
                val digest = resolver.openInputStream(document)?.use {
                    VerifiedGenrePack.observedDigest(it, format, bytes)
                } ?: continue
                val row = candidate.rows.singleOrNull {
                    val identity = it.identity
                    identity.platform == source.platformId && identity.format == format &&
                        identity.bytes == bytes && identity.sha256 == digest
                } ?: continue
                return row.takeIf { rootReadAccess(resolver, tree) }
            }
            null
        } catch (_: IOException) { null }
        catch (_: SecurityException) { null }
        catch (_: IllegalArgumentException) { null }
    }

    private companion object {
        private const val MAX_READERS = 8
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val readers = Dispatchers.IO.limitedParallelism(MAX_READERS)
    }
}
