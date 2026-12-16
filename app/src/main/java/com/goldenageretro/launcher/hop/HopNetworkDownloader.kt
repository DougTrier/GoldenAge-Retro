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
import androidx.core.net.toUri
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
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
import kotlinx.coroutines.suspendCancellableCoroutine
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

    /**
     * Hidden non-audio staging filename so interrupted transfers NEVER appear as playable tracks.
     * Pass a unique per-operation [nonce] so concurrent or stale hidden files are never collided with or deleted.
     */
    fun stagingFileName(safeFinalName: String, nonce: String = ""): String =
        if (nonce.isBlank()) ".$safeFinalName$STAGING_SUFFIX" else ".$safeFinalName.$nonce$STAGING_SUFFIX"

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
    data class Completed(
        val finalId: String,
        val bytesCopied: Long,
        val finalFileName: String = "",
        val sha256: String = "",
    ) : HopCopyOutcome

    data class InsufficientStorage(val availableBytes: Long, val requiredBytes: Long) : HopCopyOutcome
    data class StorageError(val reason: String, val cleanupSucceeded: Boolean = true) : HopCopyOutcome
    data class Cancelled(val cleanupSucceeded: Boolean = true) : HopCopyOutcome
    data class Failed(val reason: String, val cleanupSucceeded: Boolean = true) : HopCopyOutcome
}

/**
 * Pure-Kotlin verified streaming download engine (tested deterministically on JVM with fault injection).
 *
 * Enforces every download invariant (`INV-HOP-DL-001`..`INV-HOP-DL-005`):
 * - Pre-flight free-storage check with safety headroom.
 * - Never treats an unverified existing filename as already-downloaded; preserves unrelated files by disambiguating.
 * - Reserves unique operation-owned `.hoppart` staging documents; deletes ONLY the exact document ID it created.
 * - Immediately unblocks active reads upon coroutine cancellation via cancellable stream closure.
 * - Streams in bounded 64 KiB chunks computing SHA-256 on the fly; verifies byte completeness before atomic rename.
 * - Handles rename-time collisions without overwriting existing files and reports verified cleanup completion.
 */
internal object HopVerifiedCopyEngine {
    const val MAX_COLLISION_ATTEMPTS = 64
    private const val MAX_STAGING_NONCE_ATTEMPTS = 8
    private val NONCE_RANDOM = SecureRandom()

    interface TargetAdapter {
        fun availableBytes(): Long
        fun findExisting(fileName: String): String?
        fun createStaging(stagingName: String): String?
        fun openStagingOutput(stagingId: String): OutputStream?
        fun renameStaging(stagingId: String, finalName: String): String?
        fun deleteStaging(stagingId: String): Boolean
        fun displayNameOf(documentId: String): String? = null
    }

    private fun nextNonce(): String {
        val bytes = ByteArray(4)
        NONCE_RANDOM.nextBytes(bytes)
        val hex = CharArray(8)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }

    private fun toHex(digest: ByteArray): String {
        val out = CharArray(digest.size * 2)
        val digits = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = digits[v ushr 4]
            out[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(out)
    }

    private fun chooseUnusedCandidateName(
        baseSafeFileName: String,
        target: TargetAdapter,
        startAttempt: Int = 1,
    ): Pair<String, Int>? {
        for (attempt in startAttempt..MAX_COLLISION_ATTEMPTS) {
            val candidate = if (attempt == 1) baseSafeFileName
            else HopDownloadPaths.disambiguateAudioFileName(baseSafeFileName, attempt)
            if (target.findExisting(candidate) == null) return candidate to attempt
        }
        return null
    }

    /** Creates an operation-owned staging document using unique nonces; NEVER deletes any pre-existing file. */
    private fun createOwnedStaging(
        candidateFileName: String,
        target: TargetAdapter,
    ): String? {
        for (attempt in 0 until MAX_STAGING_NONCE_ATTEMPTS) {
            val stagingName = HopDownloadPaths.stagingFileName(candidateFileName, nextNonce())
            if (target.findExisting(stagingName) != null) continue
            val createdId = target.createStaging(stagingName)
            if (createdId != null) return createdId
        }
        return null
    }

    private fun finalizeToUnusedName(
        stagingId: String,
        baseSafeFileName: String,
        initialAttempt: Int,
        target: TargetAdapter,
    ): Pair<String, String>? {
        for (attempt in initialAttempt..MAX_COLLISION_ATTEMPTS) {
            val candidate = if (attempt == 1) baseSafeFileName
            else HopDownloadPaths.disambiguateAudioFileName(baseSafeFileName, attempt)
            if (target.findExisting(candidate) != null) continue
            val finalId = target.renameStaging(stagingId, candidate)
            if (finalId != null) {
                val actualName = target.displayNameOf(finalId)?.takeIf { it.isNotBlank() } ?: candidate
                return finalId to actualName
            }
        }
        return null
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
        if (isCancelled() || !coroutineContext.isActive) return HopCopyOutcome.Cancelled(cleanupSucceeded = true)

        val chosen = chooseUnusedCandidateName(safeFileName, target)
            ?: return HopCopyOutcome.StorageError(
                "Could not find an unused filename in Music folder; existing files preserved.",
            )
        val (targetName, initialAttempt) = chosen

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

        val stagingId = createOwnedStaging(targetName, target)
            ?: return HopCopyOutcome.StorageError("Could not create staging file in Music folder.")

        var completed = false
        val activeInput = AtomicReference<InputStream?>(null)
        val closerJob = coroutineContext[Job]?.let { parentJob ->
            CoroutineScope(parentJob + Dispatchers.Unconfined).launch {
                suspendCancellableCoroutine<Unit> { cont ->
                    cont.invokeOnCancellation {
                        activeInput.getAndSet(null)?.let { runCatching { it.close() } }
                    }
                }
            }
        }
        fun cleanupOwnedStaging(): Boolean =
            runCatching { target.deleteStaging(stagingId) }.getOrDefault(false)

        try {
            if (isCancelled() || !coroutineContext.isActive) {
                return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupOwnedStaging()).also { completed = true }
            }
            val input = openSource()
                ?: return HopCopyOutcome.Failed("Network track is unavailable.", cleanupSucceeded = cleanupOwnedStaging()).also { completed = true }
            activeInput.set(input)
            if (isCancelled() || !coroutineContext.isActive) {
                activeInput.getAndSet(null)?.let { runCatching { it.close() } }
                return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupOwnedStaging()).also { completed = true }
            }
            val output = target.openStagingOutput(stagingId)
                ?: run {
                    activeInput.getAndSet(null)?.let { runCatching { it.close() } }
                    return HopCopyOutcome.StorageError(
                        "Could not open Music folder for writing.",
                        cleanupSucceeded = cleanupOwnedStaging(),
                    ).also { completed = true }
                }
            val md = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            input.use { src ->
                output.use { dst ->
                    val buf = ByteArray(HopDownloadPaths.BUFFER_SIZE)
                    while (true) {
                        if (isCancelled() || !coroutineContext.isActive) {
                            return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupOwnedStaging()).also { completed = true }
                        }
                        val n = src.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            if (copied > maxWritableBytes - n.toLong()) {
                                val cleaned = cleanupOwnedStaging()
                                completed = true
                                return if (expectedBytes > 0L && copied + n.toLong() > expectedBytes) {
                                    HopCopyOutcome.Failed(
                                        "Remote file exceeded declared size ($expectedBytes bytes); partial file discarded.",
                                        cleanupSucceeded = cleaned,
                                    )
                                } else {
                                    HopCopyOutcome.InsufficientStorage(
                                        avail,
                                        copied + n.toLong() + HopDownloadPaths.STORAGE_HEADROOM_BYTES,
                                    )
                                }
                            }
                            try {
                                dst.write(buf, 0, n)
                            } catch (_: IOException) {
                                return HopCopyOutcome.StorageError(
                                    "Local storage write failed; partial file removed.",
                                    cleanupSucceeded = cleanupOwnedStaging(),
                                ).also { completed = true }
                            }
                            md.update(buf, 0, n)
                            copied += n.toLong()
                            onProgress(copied, expectedBytes)
                            if (isPlaybackActive()) delay(10L)
                        }
                    }
                    try {
                        dst.flush()
                    } catch (_: IOException) {
                        return HopCopyOutcome.StorageError(
                            "Local storage flush failed; partial file removed.",
                            cleanupSucceeded = cleanupOwnedStaging(),
                        ).also { completed = true }
                    }
                }
            }
            if (isCancelled() || !coroutineContext.isActive) {
                return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupOwnedStaging()).also { completed = true }
            }
            if (copied <= 0L || (expectedBytes > 0L && copied != expectedBytes)) {
                return HopCopyOutcome.Failed(
                    "Incomplete download ($copied of $expectedBytes bytes); partial file discarded.",
                    cleanupSucceeded = cleanupOwnedStaging(),
                ).also { completed = true }
            }
            val finalized = finalizeToUnusedName(stagingId, safeFileName, initialAttempt, target)
                ?: return HopCopyOutcome.StorageError(
                    "Could not finalize downloaded track in Music folder without colliding with existing files.",
                    cleanupSucceeded = cleanupOwnedStaging(),
                ).also { completed = true }
            completed = true
            return HopCopyOutcome.Completed(
                finalId = finalized.first,
                bytesCopied = copied,
                finalFileName = finalized.second,
                sha256 = toHex(md.digest()),
            )
        } catch (_: CancellationException) {
            val cleaned = cleanupOwnedStaging()
            completed = true
            return HopCopyOutcome.Cancelled(cleanupSucceeded = cleaned)
        } catch (_: IOException) {
            val cleaned = cleanupOwnedStaging()
            completed = true
            return if (isCancelled() || !coroutineContext.isActive) {
                HopCopyOutcome.Cancelled(cleanupSucceeded = cleaned)
            } else {
                HopCopyOutcome.Failed("Network disconnected during download; partial file removed.", cleanupSucceeded = cleaned)
            }
        } catch (_: Exception) {
            val cleaned = cleanupOwnedStaging()
            completed = true
            return if (isCancelled() || !coroutineContext.isActive) {
                HopCopyOutcome.Cancelled(cleanupSucceeded = cleaned)
            } else {
                HopCopyOutcome.Failed("Download interrupted; partial file removed.", cleanupSucceeded = cleaned)
            }
        } finally {
            activeInput.set(null)
            closerJob?.cancel()
            if (!completed) {
                cleanupOwnedStaging()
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
        val matchedLocalUris = HashMap<String, T>()
        val extraNetwork = ArrayList<T>()

        // Strict verified-identity linking (`INV-HOP-DL-001`): NEVER match unrelated local files by filename alone.
        for (net in networkItems) {
            val linkedUri = copyLinks[networkKeyOf(net)]
            val localMatch = linkedUri?.let { localByUri[it] }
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

/** Verified local offline copy metadata (`INV-HOP-DL-001`): requires trusted content identity (size + SHA-256). */
internal data class HopLocalCopyRecord(
    val localUri: String,
    val byteSize: Long = -1L,
    val sha256: String = "",
) {
    val isContentVerified: Boolean
        get() = localUri.isNotBlank() && byteSize > 0L && sha256.length == 64
}

/** Persistent atomic relationship store (`canonicalNetworkKey -> HopLocalCopyRecord`) surviving restarts & offline periods. */
internal class HopLocalCopyRegistry(private val file: AtomicFile) {
    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Volatile
    private var cached: Map<String, HopLocalCopyRecord>? = null

    @Volatile
    private var corruptOrUnreadable: Boolean = false

    @Synchronized
    fun allRecords(): Map<String, HopLocalCopyRecord> {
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
                return emptyMap<String, HopLocalCopyRecord>().also { cached = it }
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
            val out = LinkedHashMap<String, HopLocalCopyRecord>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val raw: Any = obj.opt(k) ?: continue
                val rec = when (raw) {
                    is JSONObject -> {
                        val u = raw.optString("uri", "")
                        val sz = raw.optLong("size", -1L)
                        val hash = raw.optString("sha256", "")
                        if (u.isNotEmpty()) HopLocalCopyRecord(u, sz, hash) else null
                    }
                    is String -> if (raw.isNotEmpty()) HopLocalCopyRecord(raw) else null
                    else -> null
                }
                if (k.isNotEmpty() && rec != null) out[k] = rec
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
    fun all(): Map<String, String> = allRecords().mapValues { it.value.localUri }

    @Synchronized
    fun recordForKey(networkKey: String): HopLocalCopyRecord? = allRecords()[networkKey]

    @Synchronized
    fun keyForLocalUri(localUri: String): String? =
        allRecords().entries.firstOrNull { it.value.localUri == localUri }?.key

    @Synchronized
    fun recordLink(networkKey: String, localUri: String, byteSize: Long = -1L, sha256: String = "") {
        if (networkKey.isBlank() || localUri.isBlank()) return
        val current = allRecords()
        if (corruptOrUnreadable) return
        val next = LinkedHashMap(current)
        next.remove(networkKey)
        next[networkKey] = HopLocalCopyRecord(localUri, byteSize, sha256)
        while (next.size > MAX_LINKS) {
            val oldest = next.keys.firstOrNull() ?: break
            next.remove(oldest)
        }
        persistRecords(next)
    }

    @Synchronized
    fun removeLink(networkKey: String) {
        if (networkKey.isBlank()) return
        val current = allRecords()
        if (corruptOrUnreadable || networkKey !in current) return
        val next = LinkedHashMap(current)
        next.remove(networkKey)
        persistRecords(next)
    }

    private fun persistRecords(next: LinkedHashMap<String, HopLocalCopyRecord>) {
        val obj = JSONObject()
        next.forEach { (k, rec) ->
            val entry = JSONObject()
            entry.put("uri", rec.localUri)
            if (rec.byteSize > 0L) entry.put("size", rec.byteSize)
            if (rec.sha256.isNotEmpty()) entry.put("sha256", rec.sha256)
            obj.put(k, entry)
        }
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
    val cancelling: Boolean = false,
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

    /**
     * Signals cancellation on the active job and marks status as pending cleanup WITHOUT releasing ownership
     * prematurely — the cancelling worker publishes verified terminal cleanup status once staging cleanup finishes.
     */
    fun requestCancelAndUpdate(
        flow: MutableStateFlow<HopDownloadStatus>,
        transform: (HopDownloadStatus) -> HopDownloadStatus,
    ): Job? {
        val toCancel = synchronized(lock) {
            val prev = activeJob
            if (prev != null) flow.update(transform)
            prev
        }
        toCancel?.cancel()
        return toCancel
    }

    fun finishCancelledIfCurrent(
        ownerJob: Job,
        flow: MutableStateFlow<HopDownloadStatus>,
        next: HopDownloadStatus,
    ) {
        synchronized(lock) {
            if (activeJob === ownerJob) {
                flow.value = next
                activeJob = null
            }
        }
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
        jobGate.requestCancelAndUpdate(_status) {
            if (it.active) {
                it.copy(
                    cancelling = true,
                    message = "Cancelling download — cleaning up partial file...",
                    isError = false,
                )
            } else {
                it
            }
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

    private fun publishCancelledStatus(
        ownerJob: Job,
        saved: Int,
        skipped: Int,
        cleanupSucceeded: Boolean,
    ) {
        val msg = if (cleanupSucceeded) {
            "Download cancelled; partial file removed."
        } else {
            "Download cancelled; partial file cleanup failed."
        }
        jobGate.finishCancelledIfCurrent(
            ownerJob,
            _status,
            HopDownloadStatus(
                active = false,
                cancelling = false,
                savedCount = saved,
                skippedCount = skipped,
                message = msg,
                isError = !cleanupSucceeded,
            ),
        )
    }

    private fun formatBatchSummary(
        tracks: List<HopTrack>,
        label: String,
        saved: Int,
        skipped: Int,
        failedMsg: String?,
    ): String {
        val tag = label.ifBlank { if (tracks.size == 1) tracks.first().title else "${tracks.size} tracks" }
        return when {
            failedMsg != null && saved == 0 -> failedMsg
            saved > 0 && skipped > 0 -> "Saved $saved ($skipped already local) · $tag"
            saved > 0 -> "Saved $saved to Local Music · $tag"
            skipped > 0 -> "Already available offline · $tag"
            else -> failedMsg ?: "Download finished."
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
                    publishCancelledStatus(ownerJob, saved, skipped, cleanupSucceeded = true)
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
                val expectedSize = queryRemoteSize(track.uri)
                if (expectedSize <= 0L) {
                    failedMsg = "Could not verify remote file size for ${track.title}."
                    continue
                }

                // Trusted verified reuse ONLY (`INV-HOP-DL-001`): never infer identity from filename alone.
                val verifiedExisting = verifyTrustedOfflineCopy(netKey, expectedSize)
                if (verifiedExisting != null) {
                    val localCoverUri = findExistingLocalCover(destFolder, albumDirId)
                    val verifiedUri = verifiedExisting.localUri.toUri()
                    val verifiedName = queryDisplayName(verifiedUri) ?: baseSafeFile
                    val localTrack = recordLocalTrackLink(
                        destFolder,
                        localKind,
                        track,
                        verifiedUri,
                        verifiedName,
                        localCoverUri,
                        verifiedExisting.byteSize,
                        verifiedExisting.sha256,
                    )
                    recordRecentDownload(destFolder, localTrack)
                    skipped++
                    _localChangeVersion.update { it + 1L }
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
                    safeFileName = baseSafeFile,
                    expectedBytes = expectedSize,
                    openSource = { runCatching { app.contentResolver.openInputStream(track.uri) }.getOrNull() },
                    target = adapter,
                    isCancelled = { !coroutineContext.isActive },
                    isPlaybackActive = { playbackPriorityActive },
                    onProgress = { copied, total ->
                        jobGate.updateStatusIfCurrent(ownerJob, _status) { cur ->
                            if (cur.active && !cur.cancelling) cur.copy(bytesCopied = copied, bytesTotal = total) else cur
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
                        val finalName = outcome.finalFileName.ifBlank { queryDisplayName(localDocUri) ?: baseSafeFile }
                        val localTrack = recordLocalTrackLink(
                            destFolder,
                            localKind,
                            track,
                            localDocUri,
                            finalName,
                            localCoverUri,
                            outcome.bytesCopied,
                            outcome.sha256,
                        )
                        recordRecentDownload(destFolder, localTrack)
                        saved++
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
                    is HopCopyOutcome.Cancelled -> {
                        publishCancelledStatus(ownerJob, saved, skipped, cleanupSucceeded = outcome.cleanupSucceeded)
                        return@withContext
                    }
                    is HopCopyOutcome.Failed -> {
                        failedMsg = outcome.reason
                    }
                }
            }
            val summary = formatBatchSummary(tracks, label, saved, skipped, failedMsg)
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
        } catch (cancelled: CancellationException) {
            publishCancelledStatus(ownerJob, saved, skipped, cleanupSucceeded = true)
            throw cancelled
        } finally {
            jobGate.releaseIfCurrent(ownerJob)
        }
    }

    /**
     * Verifies whether an existing registry link points to an intact local file whose byte size and SHA-256
     * content digest still match the verified download record (and current remote size). Any missing, altered,
     * or legacy unverified link is invalidated so the track is cleanly re-downloaded.
     */
    private suspend fun verifyTrustedOfflineCopy(netKey: String, expectedRemoteSize: Long): HopLocalCopyRecord? {
        val rec = registry.recordForKey(netKey) ?: return null
        if (!rec.isContentVerified || (expectedRemoteSize > 0L && rec.byteSize != expectedRemoteSize)) {
            registry.removeLink(netKey)
            return null
        }
        val uri = runCatching { rec.localUri.toUri() }.getOrNull() ?: run {
            registry.removeLink(netKey)
            return null
        }
        val actualHash = computeLocalSha256AndSize(uri)
        if (actualHash == null || actualHash.first != rec.byteSize || !actualHash.second.equals(rec.sha256, ignoreCase = true)) {
            registry.removeLink(netKey)
            return null
        }
        return rec
    }

    private suspend fun computeLocalSha256AndSize(uri: Uri): Pair<Long, String>? = try {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(HopDownloadPaths.BUFFER_SIZE)
            var total = 0L
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) {
                    md.update(buf, 0, n)
                    total += n.toLong()
                }
            }
            val digest = md.digest()
            val out = CharArray(digest.size * 2)
            val digits = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                out[i * 2] = digits[v ushr 4]
                out[i * 2 + 1] = digits[v and 0x0F]
            }
            total to String(out)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    private fun recordLocalTrackLink(
        destFolder: Uri,
        localKind: HopSourceKind,
        track: HopTrack,
        localDocUri: Uri,
        safeFile: String,
        localCoverUri: Uri?,
        byteSize: Long,
        sha256: String,
    ): HopTrack {
        val netKey = HopUnifiedLibraryMerger.canonicalDownloadKey(track.profileId, track.canonicalSourcePath, track.uri.toString())
        registry.recordLink(netKey, localDocUri.toString(), byteSize, sha256)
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
        var coverWritten = false
        try {
            coroutineContext.ensureActive()
            val outStream = app.contentResolver.openOutputStream(created, "w")
                ?: throw IOException("Could not open cover output stream")
            outStream.use { it.write(bytes) }
            coverWritten = true
            created
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            if (!coverWritten) {
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, created) }
            }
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

        override fun deleteStaging(stagingId: String): Boolean = runCatching {
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, stagingId)
            DocumentsContract.deleteDocument(app.contentResolver, uri)
        }.getOrDefault(false)

        override fun displayNameOf(documentId: String): String? =
            queryDisplayName(DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId))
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
