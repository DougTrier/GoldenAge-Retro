/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.goldenageretro.launcher.smb.SmbFailure
import com.goldenageretro.launcher.smb.SmbProblem
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.persistence.NetworkShareBackend
import com.goldenageretro.persistence.ScanPacing
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Result of scanning one [HopNetworkFolderRoot] into indexed WAL SQLite. */
internal sealed interface HopNetworkScanResult {
    data class Success(val trackCount: Int, val albumCount: Int, val foldersVisited: Int) : HopNetworkScanResult
    data class Unavailable(val reason: String) : HopNetworkScanResult
}

/**
 * Progressive, incremental, cancellable, bounded-concurrency SMB music scanner backed by [HopNetworkIndexDb]
 * (`INV-HOP-NET-003`, `INV-HOP-NET-004`, `INV-HOP-NET-005`, `INV-HOP-NET-007`).
 *
 * Reuses GoldenAge Retro's Project Warp Speed scanning principles adapted for SMB latency & connection limits:
 * - Bounded 3-worker parallel directory enumeration across [SmbShares]'s 3 isolated listing lanes (overlapping
 *   Wi-Fi RTTs ~3x while keeping audio streaming on separate file lanes).
 * - Leaf-folder `mtime_ms` carry-forward fast path (`net_folders`): unchanged leaf album folders skip SMB
 *   `QUERY_DIRECTORY` round-trips completely and carry forward in SQLite in `< 0.1 ms`!
 * - OS & NAS trash folder pruning (`.git`, `.thumbs`, `@eaDir`, `#recycle`, `$recycle.bin`, etc.).
 * - Progressive WAL batch commits (every 250 tracks / 20 folders) so albums appear & play immediately.
 * - Playback-priority & [ScanPacing] throttling: drops to 1 worker + 50ms yield whenever audio or a game runs.
 * - Mid-scan network failure aborts immediately WITHOUT pruning cached rows (`INV-HOP-NET-004`).
 */
internal class HopNetworkScanner(
    context: Context,
    val db: HopNetworkIndexDb = HopNetworkIndexDb(context.applicationContext),
) {
    private val app = context.applicationContext
    private val pkg = app.packageName
    private val scanSemaphore = Semaphore(MAX_CONCURRENT_SCANS)

    @Volatile
    var playbackPriorityActive: Boolean = false

    fun deleteCache(rootId: String) {
        runCatching { db.deleteRootIndex(rootId) }
    }

    private data class FolderFrame(
        val relPath: String,
        val depth: Int,
        val mtimeMs: Long,
        val parentArtist: String,
        val parentAlbum: String,
        val parentArtUri: Uri?,
        val parentBackUri: Uri?,
        val parentSidecars: HopSidecarUris,
    )

    private class ScanRunState(
        val rootId: String,
        val scanGen: Long,
        val specificity: Int,
        val db: HopNetworkIndexDb,
        val onBatchCommitted: () -> Unit,
        val onProgress: (Int, Int) -> Unit,
    ) {
        val dbMutex = Mutex()
        val pendingRows = ArrayList<HopNetworkIndexDb.BatchRow>(BATCH_FLUSH_TRACKS)
        val pendingFolders = ArrayList<HopCachedFolderMeta>(BATCH_FLUSH_FOLDERS)
        val pendingCarryFolders = ArrayList<String>(CARRY_FLUSH_FOLDERS)
        val foldersVisited = AtomicInteger(0)
        val tracksSeen = AtomicInteger(0)
        val pendingDirs = AtomicInteger(0)
        val aborted = AtomicBoolean(false)
        val truncated = AtomicBoolean(false)
        val fatalError = AtomicReference<String?>(null)

        suspend fun recordFolderWork(
            rows: List<HopNetworkIndexDb.BatchRow>,
            folderMeta: HopCachedFolderMeta,
            carriedFolders: List<String>,
            carriedTracks: Int,
        ) {
            coroutineContext.ensureActive()
            val visited = foldersVisited.addAndGet(1 + carriedFolders.size)
            val seen = tracksSeen.addAndGet(rows.size + carriedTracks)
            dbMutex.withLock {
                coroutineContext.ensureActive()
                pendingRows.addAll(rows)
                pendingFolders.add(folderMeta)
                pendingCarryFolders.addAll(carriedFolders)
                val shouldFlush = pendingRows.size >= BATCH_FLUSH_TRACKS ||
                    pendingFolders.size >= BATCH_FLUSH_FOLDERS ||
                    pendingCarryFolders.size >= CARRY_FLUSH_FOLDERS
                if (shouldFlush) {
                    flushLocked(visited, seen)
                }
            }
        }

        suspend fun flushRemaining() {
            dbMutex.withLock {
                coroutineContext.ensureActive()
                flushLocked(foldersVisited.get(), tracksSeen.get())
            }
        }

        private fun flushLocked(visited: Int, seen: Int) {
            var wrote = false
            if (pendingRows.isNotEmpty() || pendingFolders.isNotEmpty()) {
                db.upsertBatch(
                    rootId = rootId,
                    scanGen = scanGen,
                    rootSpecificity = specificity,
                    entries = pendingRows,
                    folders = pendingFolders,
                    foldersVisited = visited,
                    totalTracksSeen = seen,
                )
                pendingRows.clear()
                pendingFolders.clear()
                wrote = true
            }
            if (pendingCarryFolders.isNotEmpty()) {
                db.carryForwardFolders(
                    rootId = rootId,
                    scanGen = scanGen,
                    folderPaths = pendingCarryFolders,
                    foldersVisited = visited,
                    totalTracksSeen = seen,
                )
                pendingCarryFolders.clear()
                wrote = true
            }
            if (wrote) {
                onBatchCommitted()
                onProgress(visited, seen)
            }
        }
    }

    /**
     * Incrementally enumerates [root] on [profile] using [SmbShares], carrying forward unchanged leaf folders
     * by directory `mtime_ms`, skipping unchanged files (`size` + `mtime`), and committing progressive WAL batches.
     */
    suspend fun scanFolderRoot(
        profile: HopNetworkProfile,
        root: HopNetworkFolderRoot,
        onBatchCommitted: () -> Unit,
        onProgress: (foldersVisited: Int, tracksFound: Int) -> Unit,
        fresh: Boolean = false,
    ): HopNetworkScanResult = scanSemaphore.withPermit {
        val shares = SmbShares.get(app)
        val smb = shares.all().firstOrNull { it.id == profile.smbShareId }
            ?: return@withPermit HopNetworkScanResult.Unavailable("Network credential missing or removed")
        val wholeServer = smb.share.isEmpty()
        val scanGen = db.beginScanGeneration(root.id)
        val cachedFolders = if (fresh) emptyMap() else db.loadFolderCache(root.id)
        val maxDepth = if (root.recursive) MAX_SCAN_DEPTH else 0
        val signal = CancellationSignal()
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { signal.cancel() }
        val state = ScanRunState(root.id, scanGen, root.canonicalRootPath.length, db, onBatchCommitted, onProgress)
        val work = Channel<FolderFrame>(Channel.UNLIMITED)
        val playbackGate = Semaphore(1)

        val initialAlbum = root.subfolder.substringAfterLast('/').ifEmpty { root.share }
        state.pendingDirs.set(1)
        work.trySend(FolderFrame(root.subfolder, 0, 0L, "", initialAlbum, null, null, HopSidecarUris()))

        try {
            coroutineScope {
                repeat(MAX_SMB_LIST_WORKERS) {
                    launch(Dispatchers.IO) {
                        runWorkerLoop(
                            shares = shares,
                            profile = profile,
                            root = root,
                            wholeServer = wholeServer,
                            maxDepth = maxDepth,
                            cachedFolders = cachedFolders,
                            signal = signal,
                            state = state,
                            work = work,
                            playbackGate = playbackGate,
                        )
                    }
                }
            }
            state.fatalError.get()?.let { err ->
                // INV-HOP-NET-004: Mid-scan network failure NEVER calls finalizeCompletedScan or wipes cache!
                return@withPermit HopNetworkScanResult.Unavailable(err)
            }
            coroutineContext.ensureActive()
            state.flushRemaining()
            coroutineContext.ensureActive()
            val (finalTracks, finalAlbums) = if (state.truncated.get()) {
                // Bounded-folder truncation: skip destructive pruning so folders beyond MAX_SCAN_FOLDERS are not wiped.
                db.countsForRoot(root.id)
            } else {
                db.finalizeCompletedScan(root.id, scanGen, state.foldersVisited.get())
            }
            HopNetworkScanResult.Success(finalTracks, finalAlbums, state.foldersVisited.get())
        } finally {
            work.close()
            cancelHandle?.dispose()
            signal.cancel()
        }
    }

    private suspend fun runWorkerLoop(
        shares: SmbShares,
        profile: HopNetworkProfile,
        root: HopNetworkFolderRoot,
        wholeServer: Boolean,
        maxDepth: Int,
        cachedFolders: Map<String, HopCachedFolderMeta>,
        signal: CancellationSignal,
        state: ScanRunState,
        work: Channel<FolderFrame>,
        playbackGate: Semaphore,
    ) {
        for (frame in work) {
            try {
                coroutineContext.ensureActive()
                if (state.aborted.get()) continue
                if (state.foldersVisited.get() >= MAX_SCAN_FOLDERS) {
                    state.truncated.set(true)
                    continue
                }

                val children = if (playbackPriorityActive || ScanPacing.throttled) {
                    // Yield to active audio playback or foreground emulator: serialize onto 1 lane + 50ms pause.
                    playbackGate.withPermit {
                        delay(PLAYBACK_YIELD_MS)
                        listDirectory(shares, profile, root, wholeServer, frame, signal, state)
                    }
                } else {
                    listDirectory(shares, profile, root, wholeServer, frame, signal, state)
                }
                if (children == null) continue

                processDirectoryEntries(
                    profile = profile,
                    root = root,
                    wholeServer = wholeServer,
                    frame = frame,
                    children = children,
                    maxDepth = maxDepth,
                    cachedFolders = cachedFolders,
                    state = state,
                    work = work,
                )
            } finally {
                if (state.pendingDirs.decrementAndGet() <= 0) {
                    work.close()
                }
            }
        }
    }

    private fun listDirectory(
        shares: SmbShares,
        profile: HopNetworkProfile,
        root: HopNetworkFolderRoot,
        wholeServer: Boolean,
        frame: FolderFrame,
        signal: CancellationSignal,
        state: ScanRunState,
    ): List<NetworkShareBackend.Entry>? {
        val listPath = if (wholeServer) {
            if (frame.relPath.isEmpty()) root.share else "${root.share}/${frame.relPath}"
        } else {
            frame.relPath
        }
        return try {
            shares.list(profile.smbShareId, listPath, signal)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (opCanceled: android.os.OperationCanceledException) {
            if (!state.aborted.get()) throw CancellationException("Scan cancelled", opCanceled)
            null
        } catch (e: SmbFailure) {
            val skippable = frame.depth > 0 && e.problem in SKIPPABLE_SUBFOLDER_PROBLEMS
            if (!skippable) {
                state.fatalError.compareAndSet(null, "Connection interrupted (${e.problem.name})")
                state.aborted.set(true)
                signal.cancel()
            }
            null
        } catch (_: Exception) {
            state.fatalError.compareAndSet(null, "Connection unavailable")
            state.aborted.set(true)
            signal.cancel()
            null
        }
    }

    private suspend fun processDirectoryEntries(
        profile: HopNetworkProfile,
        root: HopNetworkFolderRoot,
        wholeServer: Boolean,
        frame: FolderFrame,
        children: List<NetworkShareBackend.Entry>,
        maxDepth: Int,
        cachedFolders: Map<String, HopCachedFolderMeta>,
        state: ScanRunState,
        work: Channel<FolderFrame>,
    ) {
        val folderName = frame.relPath.substringAfterLast('/').ifEmpty { root.share }
        val (localFront, localBack, localSidecars) = collectFolderArtwork(
            entries = children,
            baseRelPath = frame.relPath,
            smbShareId = profile.smbShareId,
            shareName = root.share,
            wholeServer = wholeServer,
        )
        val effFront = localFront ?: frame.parentArtUri
        val effBack = localBack ?: frame.parentBackUri
        val effSidecars = localSidecars.mergeFallback(frame.parentSidecars)

        val subDirs = ArrayList<NetworkShareBackend.Entry>()
        val audioFiles = ArrayList<NetworkShareBackend.Entry>()
        for (entry in children) {
            if (entry.name.startsWith(".")) continue
            if (entry.directory) {
                if (entry.name.lowercase(Locale.ROOT) !in PRUNED_OS_AND_NAS_DIRS) subDirs.add(entry)
            } else if (HopCrate.isAudio(entry.name, null)) {
                audioFiles.add(entry)
            }
        }

        val rows = buildFolderRows(profile, root, wholeServer, frame, folderName, audioFiles, effFront, effBack, effSidecars)
        val carriedFolders = ArrayList<String>()
        var carriedTracks = 0

        if (frame.depth < maxDepth && !state.aborted.get()) {
            val nextParentArtist = if (frame.depth == 1 && subDirs.isNotEmpty()) folderName else frame.parentArtist
            for (dir in subDirs.sortedBy { it.name.lowercase(Locale.ROOT) }) {
                val nextRel = HopNetworkPaths.joinRelative(frame.relPath, dir.name) ?: continue
                val cached = cachedFolders[nextRel.lowercase(Locale.ROOT)]
                // Leaf-folder carry-forward fast path (inspired by Project Warp Speed):
                // if this leaf album folder has an unchanged positive mtime, carry forward its SQLite rows
                // with ZERO SMB round-trips!
                if (cached != null && !cached.hasSubdirs && dir.modifiedMillis > 0L && dir.modifiedMillis == cached.mtimeMs) {
                    carriedFolders.add(cached.folderPath)
                    carriedTracks += cached.trackCount
                } else if (state.foldersVisited.get() + state.pendingDirs.get() >= MAX_SCAN_FOLDERS) {
                    state.truncated.set(true)
                } else {
                    state.pendingDirs.incrementAndGet()
                    work.trySend(
                        FolderFrame(
                            relPath = nextRel,
                            depth = frame.depth + 1,
                            mtimeMs = dir.modifiedMillis,
                            parentArtist = nextParentArtist,
                            parentAlbum = dir.name,
                            parentArtUri = effFront,
                            parentBackUri = effBack,
                            parentSidecars = effSidecars,
                        ),
                    )
                }
            }
        }

        val folderMeta = HopCachedFolderMeta(
            folderPath = frame.relPath,
            mtimeMs = frame.mtimeMs,
            hasSubdirs = subDirs.isNotEmpty(),
            trackCount = rows.size,
        )
        state.recordFolderWork(rows, folderMeta, carriedFolders, carriedTracks)
    }

    private fun buildFolderRows(
        profile: HopNetworkProfile,
        root: HopNetworkFolderRoot,
        wholeServer: Boolean,
        frame: FolderFrame,
        folderName: String,
        audioFiles: List<NetworkShareBackend.Entry>,
        effFront: Uri?,
        effBack: Uri?,
        effSidecars: HopSidecarUris,
    ): List<HopNetworkIndexDb.BatchRow> {
        if (audioFiles.isEmpty()) return emptyList()
        val existingStamps = db.loadFolderStamps(root.id, frame.relPath)
        val inferredArtist = inferFolderArtist(frame.depth, folderName, frame.parentArtist)
        val inferredAlbum = inferFolderAlbum(folderName, frame.parentAlbum)
        val inferredYear = HopMediaMetadata.extractYear(folderName)
            .ifEmpty { HopMediaMetadata.extractYear(frame.parentAlbum) }
        val out = ArrayList<HopNetworkIndexDb.BatchRow>(audioFiles.size)
        for (file in audioFiles.sortedBy { it.name.lowercase(Locale.ROOT) }) {
            val childRel = HopNetworkPaths.joinRelative(frame.relPath, file.name) ?: continue
            val canonicalKey = HopNetworkPaths.canonicalFileKey(profile.host, profile.port, root.share, childRel)
            val prevStamp = existingStamps[childRel.lowercase(Locale.ROOT)]
            val unchanged = prevStamp != null && prevStamp.size == file.size && prevStamp.modifiedMillis == file.modifiedMillis
            val docUri = HopNetworkPaths.documentUri(pkg, profile.smbShareId, root.share, childRel, wholeServer)
            val parsed = if (unchanged) {
                ParsedAudioMeta(file.name.substringBeforeLast('.'), inferredArtist, inferredAlbum, 0, 1, inferredYear)
            } else {
                parseAudioFileMetadata(file.name, inferredAlbum, inferredArtist, inferredYear, childRel)
            }
            val track = HopTrack(
                uri = docUri,
                fileName = file.name,
                title = parsed.title,
                artist = parsed.artist,
                album = parsed.album,
                trackNumber = parsed.trackNumber,
                discNumber = parsed.discNumber,
                folderArtUri = effFront,
                albumArtist = parsed.artist,
                year = parsed.year,
                backArtUri = effBack,
                sidecars = effSidecars,
                sourceId = root.id,
                profileId = profile.id,
                sourceKind = profile.sourceKind,
                sourceName = root.displayName,
                sourceAvailable = true,
                canonicalSourcePath = childRel,
            )
            out.add(
                HopNetworkIndexDb.BatchRow(
                    canonicalKey = canonicalKey,
                    folderPath = frame.relPath,
                    track = track,
                    size = file.size,
                    modifiedMillis = file.modifiedMillis,
                    unchanged = unchanged,
                ),
            )
        }
        return out
    }

    private fun collectFolderArtwork(
        entries: List<NetworkShareBackend.Entry>,
        baseRelPath: String,
        smbShareId: String,
        shareName: String,
        wholeServer: Boolean,
    ): Triple<Uri?, Uri?, HopSidecarUris> {
        var front: Uri? = null
        var back: Uri? = null
        var labelA: Uri? = null
        var labelB: Uri? = null
        var cdFront: Uri? = null
        var cdBack: Uri? = null
        var cdDisc: Uri? = null
        var cassCaseFront: Uri? = null
        var cassCaseBack: Uri? = null
        var cassA: Uri? = null
        var cassB: Uri? = null

        for (e in entries) {
            if (e.directory) continue
            val low = e.name.lowercase(Locale.ROOT)
            val rel = HopNetworkPaths.joinRelative(baseRelPath, e.name) ?: continue
            fun docUri() = HopNetworkPaths.documentUri(pkg, smbShareId, shareName, rel, wholeServer)
            when {
                front == null && (low in HopMediaMetadata.FRONT_SIDECARS || HopMediaMetadata.hasImageSuffix(low, "-front", "_front", " front")) ->
                    front = docUri()
                back == null && (low in HopMediaMetadata.BACK_SIDECARS || HopMediaMetadata.hasImageSuffix(low, "-back", "_back", " back")) ->
                    back = docUri()
                labelA == null && low in HopMediaMetadata.LABEL_A_SIDECARS -> labelA = docUri()
                labelB == null && low in HopMediaMetadata.LABEL_B_SIDECARS -> labelB = docUri()
                cdFront == null && low in HopMediaMetadata.CD_FRONT_SIDECARS -> cdFront = docUri()
                cdBack == null && low in HopMediaMetadata.CD_BACK_SIDECARS -> cdBack = docUri()
                cdDisc == null && low in HopMediaMetadata.CD_DISC_SIDECARS -> cdDisc = docUri()
                cassCaseFront == null && low in HopMediaMetadata.CASSETTE_CASE_FRONT_SIDECARS -> cassCaseFront = docUri()
                cassCaseBack == null && low in HopMediaMetadata.CASSETTE_CASE_BACK_SIDECARS -> cassCaseBack = docUri()
                cassA == null && low in HopMediaMetadata.CASSETTE_A_SIDECARS -> cassA = docUri()
                cassB == null && low in HopMediaMetadata.CASSETTE_B_SIDECARS -> cassB = docUri()
            }
        }
        return Triple(
            front,
            back,
            HopSidecarUris(
                labelA = labelA,
                labelB = labelB,
                cdFront = cdFront,
                cdBack = cdBack,
                cdDisc = cdDisc,
                cassetteCaseFront = cassCaseFront,
                cassetteCaseBack = cassCaseBack,
                cassetteA = cassA,
                cassetteB = cassB,
            ),
        )
    }

    internal data class ParsedAudioMeta(
        val title: String,
        val artist: String,
        val album: String,
        val trackNumber: Int,
        val discNumber: Int,
        val year: String,
    )

    companion object {
        private const val MAX_CONCURRENT_SCANS = 2
        private const val MAX_SMB_LIST_WORKERS = 3
        private const val MAX_SCAN_DEPTH = 10
        private const val MAX_SCAN_FOLDERS = 50_000
        private const val BATCH_FLUSH_TRACKS = 250
        private const val BATCH_FLUSH_FOLDERS = 20
        private const val CARRY_FLUSH_FOLDERS = 60
        private const val PLAYBACK_YIELD_MS = 50L

        private val SKIPPABLE_SUBFOLDER_PROBLEMS = setOf(
            SmbProblem.NotFound,
            SmbProblem.NotAFolder,
            SmbProblem.AccessDenied,
        )

        /** OS & NAS appliance metadata/trash directories skipped during music walks (mirrors PartitionedFolderWalker). */
        internal val PRUNED_OS_AND_NAS_DIRS: Set<String> = setOf(
            ".git", ".thumbs", ".thumbnails", "lost.dir",
            "\$recycle.bin", "system volume information", ".trashed", ".trash",
            "@eadir", "#recycle", "@recycle", ".appledouble", "__macosx",
        )

        private val LEADING_TRACK_NUM = Regex("^(\\d{1,3})\\s*[.\\-_)\\s]+(.+)$")
        private val DISC_REGEX = Regex("\\b(?:cd|disc|disk)\\s*(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
        private val NOISE_TAIL = Regex("\\s*(?:\\[[^\\]]*]|\\((?:320|flac|mp3|vbr|cbr|remaster|deluxe)[^)]*\\))\\s*", RegexOption.IGNORE_CASE)

        internal fun inferFolderArtist(depth: Int, folderName: String, parentArtist: String): String {
            if (parentArtist.isNotBlank()) return cleanArtistSegment(parentArtist)
            if (depth >= 1 && " - " in folderName) {
                val head = folderName.substringBefore(" - ").trim()
                if (head.length >= 2 && !head.all { it.isDigit() }) return cleanArtistSegment(head)
            }
            return ""
        }

        internal fun inferFolderAlbum(folderName: String, fallbackAlbum: String): String {
            val raw = folderName.ifBlank { fallbackAlbum }
            return NOISE_TAIL.replace(raw, " ").trim().ifEmpty { raw }
        }

        private fun cleanArtistSegment(raw: String): String {
            val cleaned = raw
                .replace(Regex("\\s*-?\\s*Discography.*$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("^!\\s*\\(\\d{4}\\)\\s*"), "")
                .replace(Regex("^\\(\\d{4}\\)\\s*"), "")
                .replace(Regex("^\\d{4}\\s*-\\s*"), "")
                .trim()
            return NOISE_TAIL.replace(cleaned, " ").trim()
        }

        internal fun parseAudioFileMetadata(
            fileName: String,
            folderAlbum: String,
            folderArtist: String,
            folderYear: String,
            relPath: String,
        ): ParsedAudioMeta {
            val stem = fileName.substringBeforeLast('.').trim()
            val numMatch = LEADING_TRACK_NUM.matchEntire(stem)
            val trackNo = numMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val remainder = numMatch?.groupValues?.get(2)?.trim() ?: stem
            val (artist, title) = if (" - " in remainder) {
                val left = remainder.substringBefore(" - ").trim()
                val right = remainder.substringAfter(" - ").trim()
                if (folderArtist.isNotBlank() && left.equals(folderArtist, ignoreCase = true)) {
                    folderArtist to right
                } else if (folderArtist.isBlank() && left.length >= 2 && right.length >= 2) {
                    left to right
                } else {
                    folderArtist.ifBlank { left } to right
                }
            } else {
                folderArtist to remainder
            }
            val discNo = DISC_REGEX.find(relPath)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 99) ?: 1
            return ParsedAudioMeta(
                title = title.ifBlank { stem },
                artist = artist,
                album = folderAlbum,
                trackNumber = trackNo,
                discNumber = discNo,
                year = folderYear,
            )
        }
    }
}
