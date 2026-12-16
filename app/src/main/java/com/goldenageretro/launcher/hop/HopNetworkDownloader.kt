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
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.util.AtomicFile
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Pure-Kotlin path/filename sanitizer & storage-budget guard for explicit network-to-local music downloads.
 * Blocks directory traversal, Windows/FAT reserved device names, non-audio extensions, and partial-file leakage.
 */
internal object HopDownloadPaths {
    const val BUFFER_SIZE = 64 * 1024
    const val STORAGE_HEADROOM_BYTES = 64L * 1024L * 1024L
    const val UNKNOWN_SIZE_HEADROOM_BYTES = 128L * 1024L * 1024L
    const val STAGING_SUFFIX = ".hoppart"

    private val ALLOWED_AUDIO_EXTS = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav")
    private val RESERVED_NAMES = setOf(
        "con", "prn", "aux", "nul",
        "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
        "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
    )
    private val UNSAFE_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]+")
    private val MULTI_SPACE = Regex("\\s{2,}")

    /** Sanitizes an artist or album folder name so remote metadata can NEVER traverse, spoof BiDi, or create illegal paths. */
    fun sanitizeFolderSegment(raw: String, fallback: String): String {
        val stripped = buildString(raw.length) {
            for (ch in raw) {
                if (ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt()) {
                    append(' ')
                } else {
                    append(ch)
                }
            }
        }
        var s = stripped.replace("..", " ")
        s = UNSAFE_CHARS.replace(s, " ")
        s = MULTI_SPACE.replace(s, " ").trim().trim('.', ' ')
        if (s.isEmpty() || s == "." || s == "..") return fallback
        val low = s.lowercase(Locale.ROOT)
        if (low in RESERVED_NAMES || low.substringBefore('.').trimEnd() in RESERVED_NAMES) s = "_$s"
        return s.take(100).trimEnd('.', ' ').ifEmpty { fallback }
    }

    /**
     * Sanitizes a remote audio filename while preserving its verified original audio extension.
     * Returns `null` if the extension is not an approved audio format (blocks `.exe`, `.apk`, `.sh`, `.m3u`, etc.).
     */
    fun sanitizeAudioFileName(rawFileName: String, fallbackStem: String = "track"): String? {
        val baseOnly = rawFileName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (baseOnly.isEmpty() || baseOnly.contains('\u0000')) return null
        val dot = baseOnly.lastIndexOf('.')
        if (dot <= 0 || dot >= baseOnly.lastIndex) return null
        val ext = baseOnly.substring(dot + 1).lowercase(Locale.ROOT)
        if (ext.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) return null
        if (ext !in ALLOWED_AUDIO_EXTS) return null
        val rawStem = baseOnly.substring(0, dot)
        val safeStem = sanitizeFolderSegment(rawStem, fallbackStem)
        return "$safeStem.$ext"
    }

    /** Generates a deterministic disambiguated filename when two distinct network tracks collide in the same folder. */
    fun disambiguateAudioFileName(safeFileName: String, index: Int): String {
        val dot = safeFileName.lastIndexOf('.')
        if (dot <= 0) return "${safeFileName}_$index"
        val stem = safeFileName.substring(0, dot).take(92)
        val ext = safeFileName.substring(dot)
        return "$stem ($index)$ext"
    }

    /** Hidden non-audio staging filename so interrupted transfers NEVER appear as playable tracks. */
    fun stagingFileName(safeFinalName: String): String = ".$safeFinalName$STAGING_SUFFIX"

    fun audioMimeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        else -> "application/octet-stream"
    }

    /** Verifies sufficient free storage + safety headroom BEFORE opening any output file (overflow-safe). */
    fun hasSufficientStorage(
        availableBytes: Long,
        expectedFileBytes: Long,
        headroomBytes: Long = STORAGE_HEADROOM_BYTES,
    ): Boolean {
        if (availableBytes <= 0L) return false
        return if (expectedFileBytes > 0L) {
            availableBytes > headroomBytes && expectedFileBytes <= availableBytes - headroomBytes
        } else {
            availableBytes >= UNKNOWN_SIZE_HEADROOM_BYTES
        }
    }
}

/** Result of one verified atomic track download (`HopVerifiedCopyEngine`). */
internal sealed interface HopCopyOutcome {
    data class Completed(val finalId: String, val bytesCopied: Long) : HopCopyOutcome
    data class AlreadyExists(val existingId: String) : HopCopyOutcome
    data class InsufficientStorage(val availableBytes: Long, val requiredBytes: Long) : HopCopyOutcome
    data class StorageError(val reason: String) : HopCopyOutcome
    data object Cancelled : HopCopyOutcome
    data class Failed(val reason: String) : HopCopyOutcome
}

/**
 * Pure-Kotlin verified streaming download engine (tested deterministically on JVM with fault injection).
 *
 * Enforces every download invariant:
 * - Pre-flight free-storage check with safety headroom.
 * - Never silently overwrites existing files.
 * - Streams in bounded 64 KiB chunks with cooperative playback-priority pacing.
 * - Writes to hidden `.hoppart` staging file; verifies byte count completeness before atomic rename.
 * - Immediately deletes staging file on cancellation, disconnect, short read, or rename error.
 */
internal object HopVerifiedCopyEngine {
    interface TargetAdapter {
        fun availableBytes(): Long
        fun findExisting(fileName: String): String?
        fun createStaging(stagingName: String): String?
        fun openStagingOutput(stagingId: String): OutputStream?
        fun renameStaging(stagingId: String, finalName: String): String?
        fun deleteStaging(stagingId: String)
    }

    suspend fun copyVerified(
        safeFileName: String,
        expectedBytes: Long,
        openSource: () -> InputStream?,
        target: TargetAdapter,
        isCancelled: () -> Boolean,
        isPlaybackActive: () -> Boolean,
        onProgress: (copied: Long, total: Long) -> Unit = { _, _ -> },
    ): HopCopyOutcome {
        if (isCancelled()) return HopCopyOutcome.Cancelled
        val existing = target.findExisting(safeFileName)
        if (existing != null) return HopCopyOutcome.AlreadyExists(existing)

        val avail = target.availableBytes()
        if (!HopDownloadPaths.hasSufficientStorage(avail, expectedBytes)) {
            val required = if (expectedBytes > 0L) {
                if (expectedBytes > Long.MAX_VALUE - HopDownloadPaths.STORAGE_HEADROOM_BYTES) Long.MAX_VALUE
                else expectedBytes + HopDownloadPaths.STORAGE_HEADROOM_BYTES
            } else {
                HopDownloadPaths.UNKNOWN_SIZE_HEADROOM_BYTES
            }
            return HopCopyOutcome.InsufficientStorage(avail, required)
        }

        val maxBudgetBytes = (avail - HopDownloadPaths.STORAGE_HEADROOM_BYTES).coerceAtLeast(0L)
        val maxWritableBytes = if (expectedBytes > 0L) minOf(expectedBytes, maxBudgetBytes) else maxBudgetBytes

        val stagingName = HopDownloadPaths.stagingFileName(safeFileName)
        target.findExisting(stagingName)?.let { stale -> target.deleteStaging(stale) }
        val stagingId = target.createStaging(stagingName)
            ?: return HopCopyOutcome.StorageError("Could not create staging file in Music folder.")

        var completed = false
        var cancelCloseHandle: kotlinx.coroutines.DisposableHandle? = null
        try {
            val input = openSource() ?: return HopCopyOutcome.Failed("Network track is unavailable.")
            cancelCloseHandle = coroutineContext[Job]?.invokeOnCompletion { runCatching { input.close() } }
            val output = target.openStagingOutput(stagingId)
                ?: run {
                    runCatching { input.close() }
                    return HopCopyOutcome.StorageError("Could not open Music folder for writing.")
                }
            var copied = 0L
            input.use { src ->
                output.use { dst ->
                    val buf = ByteArray(HopDownloadPaths.BUFFER_SIZE)
                    while (true) {
                        if (isCancelled()) return HopCopyOutcome.Cancelled
                        val n = src.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            if (copied > maxWritableBytes - n.toLong()) {
                                return if (expectedBytes > 0L && copied + n.toLong() > expectedBytes) {
                                    HopCopyOutcome.Failed("Remote file exceeded declared size ($expectedBytes bytes); partial file discarded.")
                                } else {
                                    HopCopyOutcome.InsufficientStorage(avail, copied + n.toLong() + HopDownloadPaths.STORAGE_HEADROOM_BYTES)
                                }
                            }
                            try {
                                dst.write(buf, 0, n)
                            } catch (_: IOException) {
                                return HopCopyOutcome.StorageError("Local storage write failed; partial file removed.")
                            }
                            copied += n.toLong()
                            onProgress(copied, expectedBytes)
                            if (isPlaybackActive()) delay(10L)
                        }
                    }
                    try {
                        dst.flush()
                    } catch (_: IOException) {
                        return HopCopyOutcome.StorageError("Local storage flush failed; partial file removed.")
                    }
                }
            }
            if (isCancelled()) return HopCopyOutcome.Cancelled
            if (copied <= 0L || (expectedBytes > 0L && copied != expectedBytes)) {
                return HopCopyOutcome.Failed("Incomplete download ($copied of $expectedBytes bytes); partial file discarded.")
            }
            target.findExisting(safeFileName)?.let { existingNow ->
                return HopCopyOutcome.AlreadyExists(existingNow)
            }
            val finalId = target.renameStaging(stagingId, safeFileName)
                ?: return HopCopyOutcome.StorageError("Could not finalize downloaded track in Music folder.")
            completed = true
            return HopCopyOutcome.Completed(finalId, copied)
        } catch (cancelled: CancellationException) {
            return HopCopyOutcome.Cancelled
        } catch (_: IOException) {
            return if (isCancelled()) HopCopyOutcome.Cancelled else HopCopyOutcome.Failed("Network disconnected during download; partial file removed.")
        } catch (_: Exception) {
            return HopCopyOutcome.Failed("Download interrupted; partial file removed.")
        } finally {
            cancelCloseHandle?.dispose()
            if (!completed) {
                runCatching { target.deleteStaging(stagingId) }
            }
        }
    }
}

/**
 * Pure-Kotlin local-first unified library merger & duplicate preventer.
 *
 * When a verified local copy exists alongside a network track:
 * - In `ALL` unified view: deduplicates into ONE entry preferring the local URI (`hasLocalCopy = true`,
 *   `sourceAvailable = true` even when the NAS is offline!) while preserving its network library link.
 * - When the user explicitly filters by `NAS` / `NETWORK_SHARE` / a specific root: honors the explicit
 *   network source selection while still flagging `Available Offline`!
 */
internal object HopUnifiedLibraryMerger {
    fun canonicalDownloadKey(profileId: String, canonicalSourcePath: String, fallbackUri: String): String {
        val normPath = canonicalSourcePath.replace('\\', '/').trim('/').lowercase(Locale.ROOT)
        return if (profileId.isNotEmpty() && normPath.isNotEmpty()) "$profileId|$normPath" else fallbackUri.lowercase(Locale.ROOT)
    }

    fun matchFingerprint(artist: String, album: String, fileName: String): String {
        val a = HopMediaMetadata.normalizeForMatch(artist)
        val b = HopMediaMetadata.normalizeForMatch(album)
        val f = fileName.trim().lowercase(Locale.ROOT)
        return "$a|$b|$f"
    }

    /** Pure JVM-testable merge algorithm over generic items with explicit local-copy links. */
    fun <T> mergeUnifiedItems(
        localItems: List<T>,
        networkItems: List<T>,
        localUriOf: (T) -> String,
        networkKeyOf: (T) -> String,
        fingerprintOf: (T) -> String,
        copyLinks: Map<String, String>,
        preferLocalInUnified: Boolean,
        markLocalWithNetworkLink: (local: T, net: T) -> T,
        markNetworkHasOfflineCopy: (net: T) -> T,
    ): List<T> {
        val localByUri = localItems.associateBy(localUriOf)
        val localByFp = LinkedHashMap<String, T>(localItems.size)
        for (item in localItems) {
            val fp = fingerprintOf(item)
            if (fp.isNotEmpty()) localByFp.putIfAbsent(fp, item)
        }
        val matchedLocalUris = HashMap<String, T>()
        val extraNetwork = ArrayList<T>()

        for (net in networkItems) {
            val linkedUri = copyLinks[networkKeyOf(net)]
            val localMatch = linkedUri?.let { localByUri[it] } ?: localByFp[fingerprintOf(net)]
            if (localMatch != null) {
                if (preferLocalInUnified) {
                    matchedLocalUris[localUriOf(localMatch)] = markLocalWithNetworkLink(localMatch, net)
                } else {
                    extraNetwork.add(markNetworkHasOfflineCopy(net))
                }
            } else {
                extraNetwork.add(net)
            }
        }
        if (!preferLocalInUnified) return extraNetwork
        val mergedLocals = localItems.map { item -> matchedLocalUris[localUriOf(item)] ?: item }
        return mergedLocals + extraNetwork
    }

    fun mergeTracks(
        localTracks: List<HopTrack>,
        networkTracks: List<HopTrack>,
        copyLinks: Map<String, String>,
        preferLocalInUnified: Boolean = true,
    ): List<HopTrack> = mergeUnifiedItems(
        localItems = localTracks,
        networkItems = networkTracks,
        localUriOf = { it.uri.toString() },
        networkKeyOf = { canonicalDownloadKey(it.profileId, it.canonicalSourcePath, it.uri.toString()) },
        fingerprintOf = { matchFingerprint(it.albumArtist.ifBlank { it.artist }, it.album, it.fileName) },
        copyLinks = copyLinks,
        preferLocalInUnified = preferLocalInUnified,
        markLocalWithNetworkLink = { local, net ->
            local.copy(
                hasLocalCopy = true,
                sourceAvailable = true,
                linkedNetworkSourceName = net.sourceName,
                linkedNetworkSourceKind = net.sourceKind,
                linkedNetworkSourceId = net.sourceId,
                linkedNetworkUri = net.uri,
                linkedNetworkAvailable = net.sourceAvailable,
                folderArtUri = local.folderArtUri ?: net.folderArtUri,
                backArtUri = local.backArtUri ?: net.backArtUri,
            )
        },
        markNetworkHasOfflineCopy = { net ->
            net.copy(hasLocalCopy = true)
        },
    )
}

/** Persistent atomic relationship store (`canonicalNetworkKey -> localUri`) surviving restarts & offline periods. */
internal class HopLocalCopyRegistry(private val file: AtomicFile) {
    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Volatile
    private var cached: Map<String, String>? = null

    @Volatile
    private var corruptOrUnreadable: Boolean = false

    @Synchronized
    fun all(): Map<String, String> {
        cached?.let { return it }
        val bytes = try {
            if (file.baseFile.exists() && file.baseFile.length() > MAX_STORE_BYTES) {
                corruptOrUnreadable = true
                return emptyMap()
            }
            file.readFully()
        } catch (_: FileNotFoundException) {
            val absent = runCatching {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            }.getOrDefault(false)
            if (absent) {
                corruptOrUnreadable = false
                return emptyMap<String, String>().also { cached = it }
            }
            corruptOrUnreadable = true
            return emptyMap()
        } catch (_: Throwable) {
            corruptOrUnreadable = true
            return emptyMap()
        }
        if (bytes.size > MAX_STORE_BYTES) {
            corruptOrUnreadable = true
            return emptyMap()
        }
        val map = try {
            val obj = WholeJson.obj(String(bytes, Charsets.UTF_8))
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = (obj.opt(k) as? String) ?: ""
                if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v
            }
            corruptOrUnreadable = false
            out
        } catch (_: Exception) {
            corruptOrUnreadable = true
            return emptyMap()
        } catch (_: StackOverflowError) {
            corruptOrUnreadable = true
            return emptyMap()
        } catch (_: OutOfMemoryError) {
            corruptOrUnreadable = true
            return emptyMap()
        }
        cached = map
        return map
    }

    @Synchronized
    fun keyForLocalUri(localUri: String): String? =
        all().entries.firstOrNull { it.value == localUri }?.key

    @Synchronized
    fun recordLink(networkKey: String, localUri: String) {
        if (networkKey.isBlank() || localUri.isBlank()) return
        val current = all()
        if (corruptOrUnreadable) return
        val next = LinkedHashMap(current)
        next.remove(networkKey)
        next[networkKey] = localUri
        while (next.size > MAX_LINKS) {
            val oldest = next.keys.firstOrNull() ?: break
            next.remove(oldest)
        }
        val obj = JSONObject()
        next.forEach { (k, v) -> obj.put(k, v) }
        val out = file.startWrite()
        try {
            out.write(obj.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
            cached = LinkedHashMap(next)
        } catch (_: Exception) {
            file.failWrite(out)
        }
    }

    companion object {
        const val FILE_NAME = "hop-local-copies.json"
        private const val MAX_LINKS = 20_000
        private const val MAX_STORE_BYTES = 4 * 1024 * 1024
    }
}

/** Live UI status snapshot for explicit background downloads into the local Music folder. */
internal data class HopDownloadStatus(
    val active: Boolean = false,
    val currentTitle: String = "",
    val trackIndex: Int = 0,
    val trackTotal: Int = 0,
    val bytesCopied: Long = 0L,
    val bytesTotal: Long = 0L,
    val savedCount: Int = 0,
    val skippedCount: Int = 0,
    val message: String = "",
    val isError: Boolean = false,
) {
    val fraction: Float
        get() = when {
            bytesTotal > 0L -> (bytesCopied.toDouble() / bytesTotal.toDouble()).toFloat().coerceIn(0f, 1f)
            trackTotal > 0 -> (trackIndex.toFloat() / trackTotal.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Thread-safe single-active-batch job ownership gate for explicit downloads.
 * Captures the launching `ownerJob` by reference so `isCurrent(ownerJob)` remains exact even across
 * nested `withContext(Dispatchers.IO)` child `ScopeCoroutine` scopes, preventing stale or cancelled
 * batches from ever clobbering a newer batch's status or dropping progress updates.
 */
internal class HopDownloadJobGate {
    private val lock = Any()
    private var activeJob: Job? = null

    fun launchReplacing(
        scope: CoroutineScope,
        block: suspend (ownerJob: Job, prevJob: Job?) -> Unit,
    ): Job {
        var prev: Job? = null
        lateinit var next: Job
        next = scope.launch(start = CoroutineStart.LAZY) {
            block(next, prev)
        }
        synchronized(lock) {
            prev = activeJob
            activeJob = next
        }
        prev?.cancel()
        next.start()
        return next
    }

    fun isCurrent(ownerJob: Job): Boolean = synchronized(lock) { activeJob === ownerJob }

    fun updateStatusIfCurrent(
        ownerJob: Job,
        flow: MutableStateFlow<HopDownloadStatus>,
        transform: (HopDownloadStatus) -> HopDownloadStatus,
    ) {
        synchronized(lock) {
            if (activeJob === ownerJob) flow.update(transform)
        }
    }

    fun publishIfIdle(flow: MutableStateFlow<HopDownloadStatus>, next: HopDownloadStatus) {
        synchronized(lock) {
            if (activeJob == null) flow.value = next
        }
    }

    fun cancelActive(): Job? {
        val toCancel = synchronized(lock) { activeJob.also { activeJob = null } }
        toCancel?.cancel()
        return toCancel
    }

    fun cancelActiveAndUpdate(
        flow: MutableStateFlow<HopDownloadStatus>,
        transform: (HopDownloadStatus) -> HopDownloadStatus,
    ): Job? {
        val toCancel = synchronized(lock) {
            val prev = activeJob
            activeJob = null
            flow.update(transform)
            prev
        }
        toCancel?.cancel()
        return toCancel
    }

    fun releaseIfCurrent(ownerJob: Job) {
        synchronized(lock) {
            if (activeJob === ownerJob) activeJob = null
        }
    }
}

/**
 * Bounded explicit network-to-local music downloader (`INV-HOP-NET-003`, `INV-HOP-NET-005`, `INV-HOP-NET-007`).
 * Strictly read-only on network sources; writes exclusively into the user's authorized SAF Music folder.
 */
internal class HopNetworkDownloader private constructor(context: Context) {
    private val app = context.applicationContext
    val registry = HopLocalCopyRegistry(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workerGate = Semaphore(1)
    private val jobGate = HopDownloadJobGate()
    private val recentLock = Any()
    private var recentFolderUri: Uri? = null
    private val recentLocalTracks = ArrayList<HopTrack>()

    @Volatile
    var playbackPriorityActive: Boolean = false

    private val _status = MutableStateFlow(HopDownloadStatus())
    val statusFlow: StateFlow<HopDownloadStatus> = _status.asStateFlow()

    private val _localChangeVersion = MutableStateFlow(0L)
    val localChangeVersionFlow: StateFlow<Long> = _localChangeVersion.asStateFlow()

    fun snapshotRecentDownloads(destFolder: Uri?): List<HopTrack> = synchronized(recentLock) {
        if (destFolder == null || destFolder != recentFolderUri) emptyList() else recentLocalTracks.toList()
    }

    private fun recordRecentDownload(destFolder: Uri, localTrack: HopTrack) {
        synchronized(recentLock) {
            if (recentFolderUri != destFolder) {
                recentFolderUri = destFolder
                recentLocalTracks.clear()
            }
            recentLocalTracks.removeAll { it.uri == localTrack.uri }
            recentLocalTracks.add(localTrack)
            if (recentLocalTracks.size > 512) recentLocalTracks.removeAt(0)
        }
    }

    fun cancelDownloads() {
        jobGate.cancelActiveAndUpdate(_status) {
            if (it.active) it.copy(active = false, message = "Download cancelled (partial files removed).", isError = false) else it
        }
    }

    fun dismissBanner() {
        jobGate.publishIfIdle(_status, HopDownloadStatus())
    }

    /** Explicitly queues one track, selected tracks, or an album for verified download to the local Music folder. */
    fun downloadTracks(tracks: List<HopTrack>, label: String = "") {
        val networkOnly = tracks.filter { it.isNetwork && it.sourceAvailable }
        if (networkOnly.isEmpty()) {
            jobGate.publishIfIdle(
                _status,
                HopDownloadStatus(
                    active = false,
                    message = "No available network tracks selected to download.",
                    isError = true,
                ),
            )
            return
        }
        jobGate.launchReplacing(scope) { ownerJob, prevJob ->
            prevJob?.join()
            workerGate.withPermit {
                val destFolder = HopCrate.savedFolder(app)
                if (destFolder == null || !HopCrate.hasWritableSavedFolder(app)) {
                    jobGate.updateStatusIfCurrent(ownerJob, _status) {
                        HopDownloadStatus(
                            active = false,
                            message = "Choose a writable local Music folder first (Controls → Folder).",
                            isError = true,
                        )
                    }
                    jobGate.releaseIfCurrent(ownerJob)
                    return@withPermit
                }
                runDownloadBatch(ownerJob, destFolder, networkOnly, label)
            }
        }
    }

    private suspend fun runDownloadBatch(
        ownerJob: Job,
        destFolder: Uri,
        tracks: List<HopTrack>,
        label: String,
    ) = withContext(Dispatchers.IO) {
        fun publishStatus(next: HopDownloadStatus) {
            jobGate.updateStatusIfCurrent(ownerJob, _status) { next }
        }

        val localKind = HopCrate.detectLocalSourceKind(destFolder)
        var saved = 0
        var skipped = 0
        var failedMsg: String? = null
        val copiedCoverDirs = HashSet<String>()

        try {
            for ((idx, track) in tracks.withIndex()) {
                if (!coroutineContext.isActive) {
                    publishStatus(HopDownloadStatus(active = false, savedCount = saved, skippedCount = skipped, message = "Download cancelled."))
                    return@withContext
                }
                val baseSafeFile = HopDownloadPaths.sanitizeAudioFileName(track.fileName)
                if (baseSafeFile == null) {
                    failedMsg = "Skipped unsupported filename: ${track.fileName}"
                    continue
                }
                val artistDirName = HopDownloadPaths.sanitizeFolderSegment(track.albumArtist.ifBlank { track.artist }, "Unknown Artist")
                val albumDirName = HopDownloadPaths.sanitizeFolderSegment(track.album, "Singles")
                val albumDirId = ensureSafSubfolder(destFolder, listOf(artistDirName, albumDirName))
                if (albumDirId == null) {
                    publishStatus(
                        HopDownloadStatus(
                            active = false,
                            savedCount = saved,
                            skippedCount = skipped,
                            message = "Cannot write to local Music folder — re-select it in Controls → Folder.",
                            isError = true,
                        ),
                    )
                    return@withContext
                }
                val netKey = HopUnifiedLibraryMerger.canonicalDownloadKey(track.profileId, track.canonicalSourcePath, track.uri.toString())
                val safeFile = resolveCollisionFreeFileName(destFolder, albumDirId, baseSafeFile, netKey)
                val expectedSize = queryRemoteSize(track.uri)
                if (expectedSize <= 0L) {
                    failedMsg = "Could not verify remote file size for ${track.title}."
                    continue
                }
                publishStatus(
                    HopDownloadStatus(
                        active = true,
                        currentTitle = track.title,
                        trackIndex = idx + 1,
                        trackTotal = tracks.size,
                        bytesCopied = 0L,
                        bytesTotal = expectedSize,
                        savedCount = saved,
                        skippedCount = skipped,
                        message = "Downloading ${idx + 1}/${tracks.size}: ${track.title}",
                    ),
                )

                val adapter = SafTargetAdapter(destFolder, albumDirId)
                val outcome = HopVerifiedCopyEngine.copyVerified(
                    safeFileName = safeFile,
                    expectedBytes = expectedSize,
                    openSource = { runCatching { app.contentResolver.openInputStream(track.uri) }.getOrNull() },
                    target = adapter,
                    isCancelled = { !coroutineContext.isActive },
                    isPlaybackActive = { playbackPriorityActive },
                    onProgress = { copied, total ->
                        jobGate.updateStatusIfCurrent(ownerJob, _status) { cur ->
                            if (cur.active) cur.copy(bytesCopied = copied, bytesTotal = total) else cur
                        }
                    },
                )
                when (outcome) {
                    is HopCopyOutcome.Completed -> {
                        val localDocUri = DocumentsContract.buildDocumentUriUsingTree(destFolder, outcome.finalId)
                        val artUri = track.folderArtUri
                        val localCoverUri = if (artUri != null && copiedCoverDirs.add(albumDirId)) {
                            copySidecarArtIfMissing(destFolder, albumDirId, artUri)
                        } else {
                            findExistingLocalCover(destFolder, albumDirId)
                        }
                        val localTrack = recordLocalTrackLink(destFolder, localKind, track, localDocUri, safeFile, localCoverUri)
                        recordRecentDownload(destFolder, localTrack)
                        saved++
                        _localChangeVersion.update { it + 1L }
                    }
                    is HopCopyOutcome.AlreadyExists -> {
                        val existingUri = DocumentsContract.buildDocumentUriUsingTree(destFolder, outcome.existingId)
                        val localCoverUri = findExistingLocalCover(destFolder, albumDirId)
                        val localTrack = recordLocalTrackLink(destFolder, localKind, track, existingUri, safeFile, localCoverUri)
                        recordRecentDownload(destFolder, localTrack)
                        skipped++
                        _localChangeVersion.update { it + 1L }
                    }
                    is HopCopyOutcome.InsufficientStorage -> {
                        publishStatus(
                            HopDownloadStatus(
                                active = false,
                                savedCount = saved,
                                skippedCount = skipped,
                                message = "Not enough free storage to download ${track.title}.",
                                isError = true,
                            ),
                        )
                        return@withContext
                    }
                    is HopCopyOutcome.StorageError -> {
                        publishStatus(
                            HopDownloadStatus(
                                active = false,
                                savedCount = saved,
                                skippedCount = skipped,
                                message = outcome.reason,
                                isError = true,
                            ),
                        )
                        return@withContext
                    }
                    HopCopyOutcome.Cancelled -> {
                        publishStatus(HopDownloadStatus(active = false, savedCount = saved, skippedCount = skipped, message = "Download cancelled."))
                        return@withContext
                    }
                    is HopCopyOutcome.Failed -> {
                        failedMsg = outcome.reason
                    }
                }
            }
            val tag = label.ifBlank { if (tracks.size == 1) tracks.first().title else "${tracks.size} tracks" }
            val summary = when {
                failedMsg != null && saved == 0 -> failedMsg
                saved > 0 && skipped > 0 -> "Saved $saved ($skipped already local) · $tag"
                saved > 0 -> "Saved $saved to Local Music · $tag"
                skipped > 0 -> "Already available offline · $tag"
                else -> failedMsg ?: "Download finished."
            }
            publishStatus(
                HopDownloadStatus(
                    active = false,
                    trackIndex = tracks.size,
                    trackTotal = tracks.size,
                    savedCount = saved,
                    skippedCount = skipped,
                    message = summary,
                    isError = failedMsg != null && saved == 0,
                ),
            )
        } finally {
            jobGate.releaseIfCurrent(ownerJob)
        }
    }

    private fun resolveCollisionFreeFileName(
        treeUri: Uri,
        albumDirId: String,
        baseSafeFile: String,
        netKey: String,
    ): String {
        var candidate = baseSafeFile
        for (attempt in 1..64) {
            val existingId = findChildDocument(treeUri, albumDirId, candidate, wantDir = false) ?: return candidate
            val existingUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, existingId).toString()
            val ownerKey = registry.keyForLocalUri(existingUri)
            if (ownerKey == null || ownerKey == netKey) return candidate
            candidate = HopDownloadPaths.disambiguateAudioFileName(baseSafeFile, attempt + 1)
        }
        return candidate
    }

    private fun recordLocalTrackLink(
        destFolder: Uri,
        localKind: HopSourceKind,
        track: HopTrack,
        localDocUri: Uri,
        safeFile: String,
        localCoverUri: Uri?,
    ): HopTrack {
        val netKey = HopUnifiedLibraryMerger.canonicalDownloadKey(track.profileId, track.canonicalSourcePath, track.uri.toString())
        registry.recordLink(netKey, localDocUri.toString())
        val localTrack = track.copy(
            uri = localDocUri,
            fileName = safeFile,
            folderArtUri = localCoverUri,
            backArtUri = null,
            sidecars = HopSidecarUris(),
            sourceId = HopTrack.LOCAL_SOURCE_ID,
            profileId = "",
            sourceKind = localKind,
            sourceName = localKind.label,
            sourceAvailable = true,
            canonicalSourcePath = "",
            hasLocalCopy = true,
            linkedNetworkSourceName = track.sourceName,
            linkedNetworkSourceKind = track.sourceKind,
            linkedNetworkSourceId = track.sourceId,
            linkedNetworkUri = track.uri,
            linkedNetworkAvailable = track.sourceAvailable,
        )
        HopCrate.appendTrackToCachedIndex(app, destFolder, localTrack)
        return localTrack
    }

    /** Queries remote byte size via provider metadata (`COLUMN_SIZE` / `backend.stat`), falling back to `statSize`. */
    private fun queryRemoteSize(uri: Uri): Long {
        val fromCol = runCatching {
            app.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).coerceAtLeast(0L) else 0L
            } ?: 0L
        }.getOrDefault(0L)
        if (fromCol > 0L) return fromCol
        return runCatching {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                pfd.statSize.coerceAtLeast(0L)
            } ?: 0L
        }.getOrDefault(0L)
    }

    private fun ensureSafSubfolder(treeUri: Uri, segments: List<String>): String? = runCatching {
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        for (seg in segments) {
            val existing = findChildDocument(treeUri, curDocId, seg, wantDir = true)
            curDocId = if (existing != null) {
                existing
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
                val created = DocumentsContract.createDocument(app.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, seg)
                    ?: return null
                DocumentsContract.getDocumentId(created)
            }
        }
        curDocId
    }.getOrNull()

    private fun findChildDocument(treeUri: Uri, parentDocId: String, name: String, wantDir: Boolean? = null): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        return runCatching {
            app.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val dn = c.getString(1).orEmpty()
                    if (!dn.equals(name, ignoreCase = true)) continue
                    val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    if (wantDir != null && isDir != wantDir) continue
                    return@use c.getString(0)
                }
                null
            }
        }.getOrNull()
    }

    private fun findExistingLocalCover(treeUri: Uri, albumDirId: String): Uri? {
        for (name in COVER_CANDIDATES) {
            val existing = findChildDocument(treeUri, albumDirId, name, wantDir = false)
            if (existing != null) return DocumentsContract.buildDocumentUriUsingTree(treeUri, existing)
        }
        return null
    }

    private suspend fun copySidecarArtIfMissing(treeUri: Uri, albumDirId: String, artUri: Uri): Uri? = try {
        findExistingLocalCover(treeUri, albumDirId)?.let { return it }
        val bytes = app.contentResolver.openInputStream(artUri)?.use { input ->
            val max = MAX_COVER_BYTES
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            var total = 0
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                total += n
                if (total > max) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: return null
        if (bytes.isEmpty()) return null
        val mime = HopMediaMetadata.detectImageMime(bytes) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w !in 1..4096 || h !in 1..4096 || w.toLong() * h.toLong() > 16_777_216L) return null
        val fileName = when (mime) {
            "image/png" -> "cover.png"
            "image/webp" -> "cover.webp"
            else -> "cover.jpg"
        }
        val avail = availableBytesForTree(treeUri)
        if (!HopDownloadPaths.hasSufficientStorage(avail, bytes.size.toLong())) return null
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, albumDirId)
        val created = DocumentsContract.createDocument(app.contentResolver, parentUri, mime, fileName)
            ?: return null
        try {
            val outStream = app.contentResolver.openOutputStream(created, "w")
                ?: throw IOException("Could not open cover output stream")
            outStream.use { it.write(bytes) }
            created
        } catch (err: Exception) {
            runCatching { DocumentsContract.deleteDocument(app.contentResolver, created) }
            null
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** Resolves free space for the exact storage volume backing [treeUri] (supports internal storage AND removable SD cards). */
    private fun availableBytesForTree(treeUri: Uri): Long {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        val rootId = treeDocId.substringBefore(':', "")
        val authority = treeUri.authority
        if (!authority.isNullOrBlank() && rootId.isNotEmpty()) {
            val queried = runCatching {
                val rootsUri = DocumentsContract.buildRootsUri(authority)
                val cols = arrayOf(
                    DocumentsContract.Root.COLUMN_ROOT_ID,
                    DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
                )
                app.contentResolver.query(rootsUri, cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        if (c.getString(0).equals(rootId, ignoreCase = true) && !c.isNull(1)) {
                            val bytes = c.getLong(1)
                            if (bytes >= 0L) return@use bytes
                        }
                    }
                    -1L
                } ?: -1L
            }.getOrDefault(-1L)
            if (queried >= 0L) return queried
        }
        if (rootId.isNotEmpty() && !rootId.equals("primary", ignoreCase = true) && !rootId.equals("home", ignoreCase = true)) {
            val matchedDir = runCatching {
                app.getExternalFilesDirs(null).filterNotNull().firstOrNull { dir ->
                    dir.absolutePath.contains("/$rootId/", ignoreCase = true)
                }
            }.getOrNull()
            if (matchedDir != null) {
                return runCatching { StatFs(matchedDir.absolutePath).availableBytes }.getOrDefault(0L)
            }
            return 0L
        }
        return runCatching {
            StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        }.getOrDefault(0L)
    }

    private inner class SafTargetAdapter(
        private val treeUri: Uri,
        private val albumDirId: String,
    ) : HopVerifiedCopyEngine.TargetAdapter {
        override fun availableBytes(): Long = availableBytesForTree(treeUri)

        override fun findExisting(fileName: String): String? = findChildDocument(treeUri, albumDirId, fileName, wantDir = false)

        override fun createStaging(stagingName: String): String? = runCatching {
            // Also clean any legacy `.bin`-suffixed stale staging file before creating our unmapped `.hoppart` file.
            findChildDocument(treeUri, albumDirId, "$stagingName.bin", wantDir = false)?.let { deleteStaging(it) }
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, albumDirId)
            val created = DocumentsContract.createDocument(app.contentResolver, parentUri, STAGING_MIME, stagingName)
                ?: return null
            DocumentsContract.getDocumentId(created)
        }.getOrNull()

        override fun openStagingOutput(stagingId: String): OutputStream? = runCatching {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, stagingId)
            app.contentResolver.openOutputStream(uri, "w")
        }.getOrNull()

        override fun renameStaging(stagingId: String, finalName: String): String? = runCatching {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, stagingId)
            val renamed = DocumentsContract.renameDocument(app.contentResolver, uri, finalName) ?: return null
            DocumentsContract.getDocumentId(renamed)
        }.getOrNull()

        override fun deleteStaging(stagingId: String) {
            runCatching {
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, stagingId)
                DocumentsContract.deleteDocument(app.contentResolver, uri)
            }
        }
    }

    companion object {
        private const val MAX_COVER_BYTES = 4 * 1024 * 1024
        private const val STAGING_MIME = "application/x-hoppart"
        private val COVER_CANDIDATES = listOf("cover.jpg", "cover.png", "cover.webp")

        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: HopNetworkDownloader? = null

        fun shared(context: Context): HopNetworkDownloader =
            instance ?: synchronized(this) {
                instance ?: HopNetworkDownloader(context.applicationContext).also { instance = it }
            }
    }
}
