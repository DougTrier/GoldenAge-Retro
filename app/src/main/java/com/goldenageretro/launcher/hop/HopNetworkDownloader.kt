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

    data class InsufficientStorage(
        val availableBytes: Long,
        val requiredBytes: Long,
        val cleanupSucceeded: Boolean = true,
    ) : HopCopyOutcome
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

    private sealed interface StreamFailure {
        data object Cancelled : StreamFailure
        data class OversizeRemote(val expectedBytes: Long) : StreamFailure
        data class InsufficientStorage(val availableBytes: Long, val requiredBytes: Long) : StreamFailure
        data object WriteFailed : StreamFailure
        data object FlushFailed : StreamFailure
    }

    /** Formats honest post-close cleanup status (`INV-GB-10`): never claims removal unless verified. */
    internal fun cleanupSuffix(cleaned: Boolean): String =
        if (cleaned) "partial file removed." else "partial file cleanup failed."

    private suspend fun streamToStaging(
        input: InputStream,
        output: OutputStream,
        expectedBytes: Long,
        avail: Long,
        maxWritableBytes: Long,
        isCancelled: () -> Boolean,
        isPlaybackActive: () -> Boolean,
        onProgress: (copied: Long, total: Long) -> Unit,
    ): StreamCopyResult {
        val md = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        var failure: StreamFailure? = null
        input.use { src ->
            output.use { dst ->
                val buf = ByteArray(HopDownloadPaths.BUFFER_SIZE)
                while (true) {
                    if (isCancelled() || !coroutineContext.isActive) {
                        failure = StreamFailure.Cancelled
                        break
                    }
                    val n = src.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        if (copied > maxWritableBytes - n.toLong()) {
                            failure = if (expectedBytes > 0L && copied + n.toLong() > expectedBytes) {
                                StreamFailure.OversizeRemote(expectedBytes)
                            } else {
                                StreamFailure.InsufficientStorage(
                                    avail,
                                    copied + n.toLong() + HopDownloadPaths.STORAGE_HEADROOM_BYTES,
                                )
                            }
                            break
                        }
                        try {
                            dst.write(buf, 0, n)
                        } catch (_: IOException) {
                            failure = StreamFailure.WriteFailed
                            break
                        }
                        md.update(buf, 0, n)
                        copied += n.toLong()
                        onProgress(copied, expectedBytes)
                        if (isPlaybackActive()) delay(10L)
                    }
                }
                if (failure == null) {
                    try {
                        dst.flush()
                    } catch (_: IOException) {
                        failure = StreamFailure.FlushFailed
                    }
                }
            }
        }
        return StreamCopyResult(copied = copied, sha256 = if (failure == null) toHex(md.digest()) else "", failure = failure)
    }

    private data class StreamCopyResult(
        val copied: Long,
        val sha256: String,
        val failure: StreamFailure?,
    )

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
            return HopCopyOutcome.InsufficientStorage(avail, required, cleanupSucceeded = true)
        }

        val maxBudgetBytes = (avail - HopDownloadPaths.STORAGE_HEADROOM_BYTES).coerceAtLeast(0L)
        val maxWritableBytes = if (expectedBytes > 0L) minOf(expectedBytes, maxBudgetBytes) else maxBudgetBytes

        val stagingId = createOwnedStaging(targetName, target)
            ?: return HopCopyOutcome.StorageError("Could not create staging file in Music folder.")

        var finalizedOk = false
        var cleanupAttempted = false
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
        fun cleanupAfterClose(): Boolean {
            cleanupAttempted = true
            return runCatching { target.deleteStaging(stagingId) }.getOrDefault(false)
        }

        try {
            if (isCancelled() || !coroutineContext.isActive) {
                return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupAfterClose())
            }
            val input = openSource()
                ?: run {
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.Failed(
                        "Network track is unavailable; ${cleanupSuffix(cleaned)}",
                        cleanupSucceeded = cleaned,
                    )
                }
            activeInput.set(input)
            if (isCancelled() || !coroutineContext.isActive) {
                activeInput.getAndSet(null)?.let { runCatching { it.close() } }
                return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupAfterClose())
            }
            val output = target.openStagingOutput(stagingId)
                ?: run {
                    activeInput.getAndSet(null)?.let { runCatching { it.close() } }
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.StorageError(
                        "Could not open Music folder for writing; ${cleanupSuffix(cleaned)}",
                        cleanupSucceeded = cleaned,
                    )
                }

            // Both input and output are GUARANTEED closed before any cleanup runs (`INV-GB-10`).
            val streamResult = streamToStaging(
                input = input,
                output = output,
                expectedBytes = expectedBytes,
                avail = avail,
                maxWritableBytes = maxWritableBytes,
                isCancelled = isCancelled,
                isPlaybackActive = isPlaybackActive,
                onProgress = onProgress,
            )
            when (val fail = streamResult.failure) {
                is StreamFailure.Cancelled -> {
                    return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupAfterClose())
                }
                is StreamFailure.OversizeRemote -> {
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.Failed(
                        "Remote file exceeded declared size (${fail.expectedBytes} bytes); ${cleanupSuffix(cleaned)}",
                        cleanupSucceeded = cleaned,
                    )
                }
                is StreamFailure.InsufficientStorage -> {
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.InsufficientStorage(
                        availableBytes = fail.availableBytes,
                        requiredBytes = fail.requiredBytes,
                        cleanupSucceeded = cleaned,
                    )
                }
                is StreamFailure.WriteFailed -> {
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.StorageError(
                        "Local storage write failed; ${cleanupSuffix(cleaned)}",
                        cleanupSucceeded = cleaned,
                    )
                }
                is StreamFailure.FlushFailed -> {
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.StorageError(
                        "Local storage flush failed; ${cleanupSuffix(cleaned)}",
                        cleanupSucceeded = cleaned,
                    )
                }
                null -> Unit
            }

            if (isCancelled() || !coroutineContext.isActive) {
                return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupAfterClose())
            }
            val copied = streamResult.copied
            if (copied <= 0L || (expectedBytes > 0L && copied != expectedBytes)) {
                val cleaned = cleanupAfterClose()
                return HopCopyOutcome.Failed(
                    "Incomplete download ($copied of $expectedBytes bytes); ${cleanupSuffix(cleaned)}",
                    cleanupSucceeded = cleaned,
                )
            }
            val finalized = finalizeToUnusedName(stagingId, safeFileName, initialAttempt, target)
                ?: run {
                    val cleaned = cleanupAfterClose()
                    return HopCopyOutcome.StorageError(
                        "Could not finalize downloaded track without colliding with existing files; ${cleanupSuffix(cleaned)}",
                        cleanupSucceeded = cleaned,
                    )
                }
            finalizedOk = true
            return HopCopyOutcome.Completed(
                finalId = finalized.first,
                bytesCopied = copied,
                finalFileName = finalized.second,
                sha256 = streamResult.sha256,
            )
        } catch (_: CancellationException) {
            return HopCopyOutcome.Cancelled(cleanupSucceeded = cleanupAfterClose())
        } catch (_: IOException) {
            val cleaned = cleanupAfterClose()
            return if (isCancelled() || !coroutineContext.isActive) {
                HopCopyOutcome.Cancelled(cleanupSucceeded = cleaned)
            } else {
                HopCopyOutcome.Failed(
                    "Network disconnected during download; ${cleanupSuffix(cleaned)}",
                    cleanupSucceeded = cleaned,
                )
            }
        } catch (_: Exception) {
            val cleaned = cleanupAfterClose()
            return if (isCancelled() || !coroutineContext.isActive) {
                HopCopyOutcome.Cancelled(cleanupSucceeded = cleaned)
            } else {
                HopCopyOutcome.Failed(
                    "Download interrupted; ${cleanupSuffix(cleaned)}",
                    cleanupSucceeded = cleaned,
                )
            }
        } finally {
            activeInput.set(null)
            closerJob?.cancel()
            if (!finalizedOk && !cleanupAttempted) {
                cleanupAfterClose()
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
    /**
     * Canonical offline-copy identity scoped to physical share + relative path inside profile scope (INV-5D-05).
     * Never aliases two shares on the same whole-server profile, while keeping overlapping roots on the same
     * physical share+path mapped to one canonical key.
     */
    @JvmOverloads
    fun canonicalDownloadKey(
        profileId: String,
        canonicalSourcePath: String,
        fallbackUri: String,
        canonicalFileKey: String = "",
    ): String {
        val normFileKey = canonicalFileKey.replace('\\', '/').trim('/').lowercase(Locale.ROOT)
        if (profileId.isNotEmpty() && normFileKey.isNotEmpty()) {
            return "$profileId|$normFileKey"
        }
        val normPath = canonicalSourcePath.replace('\\', '/').trim('/').lowercase(Locale.ROOT)
        val uriScope = extractUriShareScope(fallbackUri, normPath)
        return when {
            profileId.isNotEmpty() && uriScope.isNotEmpty() && normPath.isNotEmpty() ->
                "$profileId|$uriScope|$normPath"
            profileId.isNotEmpty() && normPath.isNotEmpty() ->
                "$profileId|$normPath"
            else -> fallbackUri.lowercase(Locale.ROOT)
        }
    }

    /** Extracts a stable authority/share scope prefix from [rawUri] preceding [normPath], if present. */
    private fun extractUriShareScope(rawUri: String, normPath: String): String {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return ""
        val decoded = runCatching { java.net.URLDecoder.decode(trimmed, "UTF-8") }.getOrDefault(trimmed)
        val schemeIdx = decoded.indexOf("://")
        if (schemeIdx < 0) return ""
        val afterScheme = decoded.substring(schemeIdx + 3)
        val slashIdx = afterScheme.indexOf('/')
        val authority = (if (slashIdx >= 0) afterScheme.substring(0, slashIdx) else afterScheme).lowercase(Locale.ROOT)
        val rawPath = (if (slashIdx >= 0) afterScheme.substring(slashIdx + 1) else "")
            .replace('\\', '/')
            .trim('/')
            .lowercase(Locale.ROOT)
        val prefix = if (normPath.isNotEmpty() && rawPath.endsWith(normPath)) {
            rawPath.removeSuffix(normPath).trim('/')
        } else {
            rawPath.substringBeforeLast('/', "")
        }
        return when {
            authority.isNotEmpty() && prefix.isNotEmpty() -> "$authority/$prefix"
            prefix.isNotEmpty() -> prefix
            authority.isNotEmpty() -> authority
            else -> ""
        }
    }

    fun canonicalDownloadKey(track: HopTrack): String = canonicalDownloadKey(
        profileId = track.profileId,
        canonicalSourcePath = track.canonicalSourcePath,
        fallbackUri = track.uri.toString(),
        canonicalFileKey = track.canonicalFileKey,
    )

    fun matchFingerprint(artist: String, album: String, fileName: String): String {
        val a = HopMediaMetadata.normalizeForMatch(artist)
        val b = HopMediaMetadata.normalizeForMatch(album)
        val f = fileName.trim().lowercase(Locale.ROOT)
        return "$a|$b|$f"
    }

    /**
     * Pure JVM-testable merge algorithm retaining typed trust state (`INV-GB-07`, `INV-HOP-DL-001`).
     *
     * A local recording may replace a network selection ONLY when the registry entry is content-verified
     * AND passes [isTrustedRecord] (binding destination tree, source revision, document, and content).
     * Unverified/legacy entries NEVER suppress the remote recording or grant an offline badge.
     */
    fun <T> mergeUnifiedItems(
        localItems: List<T>,
        networkItems: List<T>,
        localUriOf: (T) -> String,
        networkKeyOf: (T) -> String,
        copyRecords: Map<String, HopLocalCopyRecord>,
        preferLocalInUnified: Boolean,
        markLocalWithNetworkLink: (local: T, net: T) -> T,
        markNetworkHasOfflineCopy: (net: T) -> T,
        expectedTreeUri: String? = null,
        isTrustedRecord: (rec: HopLocalCopyRecord, local: T, net: T) -> Boolean = { rec, _, _ ->
            rec.isTrustedFor(expectedTreeUri = expectedTreeUri)
        },
    ): List<T> {
        val localByUri = localItems.associateBy(localUriOf)
        val matchedLocalUris = HashMap<String, T>()
        val extraNetwork = ArrayList<T>()

        for (net in networkItems) {
            val rec = copyRecords[networkKeyOf(net)]
            val localMatch = if (rec != null && rec.isContentVerified && rec.belongsToTree(expectedTreeUri)) {
                localByUri[rec.localUri]?.takeIf { candidate -> isTrustedRecord(rec, candidate, net) }
            } else {
                null
            }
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
        copyRecords: Map<String, HopLocalCopyRecord>,
        preferLocalInUnified: Boolean = true,
        expectedTreeUri: String? = null,
        verifyLocalContent: (rec: HopLocalCopyRecord, local: HopTrack, net: HopTrack) -> Boolean = { rec, local, net ->
            rec.isTrustedFor(
                expectedTreeUri = expectedTreeUri,
                currentRemoteSize = net.sourceSizeBytes,
                currentRemoteMtimeMs = net.sourceLastModifiedMs,
                observedLocalSize = local.sourceSizeBytes,
                observedLocalMtimeMs = local.sourceLastModifiedMs,
            )
        },
    ): List<HopTrack> = mergeUnifiedItems(
        localItems = localTracks,
        networkItems = networkTracks,
        localUriOf = { it.uri.toString() },
        networkKeyOf = { canonicalDownloadKey(it) },
        copyRecords = copyRecords,
        preferLocalInUnified = preferLocalInUnified,
        expectedTreeUri = expectedTreeUri,
        isTrustedRecord = verifyLocalContent,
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

/**
 * Verified local offline copy metadata (`INV-GB-07`, `INV-HOP-DL-001`):
 * binds destination tree, source revision (size + mtime), document URI, and verified SHA-256 content.
 */
internal data class HopLocalCopyRecord(
    val localUri: String,
    val byteSize: Long = -1L,
    val sha256: String = "",
    val destinationTreeUri: String = "",
    val remoteSizeBytes: Long = -1L,
    val remoteMtimeMs: Long = 0L,
    val localLastModifiedMs: Long = 0L,
) {
    val isContentVerified: Boolean
        get() = localUri.isNotBlank() && byteSize > 0L && sha256.length == 64 &&
            (remoteSizeBytes <= 0L || remoteSizeBytes == byteSize)

    fun belongsToTree(expectedTreeUri: String?): Boolean {
        if (expectedTreeUri.isNullOrBlank()) return true
        if (destinationTreeUri.isNotBlank()) return destinationTreeUri == expectedTreeUri
        return localUri.startsWith(expectedTreeUri)
    }

    fun isTrustedFor(
        expectedTreeUri: String? = null,
        currentRemoteSize: Long = -1L,
        currentRemoteMtimeMs: Long = 0L,
        observedLocalSize: Long = -1L,
        observedLocalMtimeMs: Long = 0L,
    ): Boolean {
        if (!isContentVerified) return false
        if (!belongsToTree(expectedTreeUri)) return false
        if (currentRemoteSize > 0L && byteSize != currentRemoteSize) return false
        if (remoteSizeBytes > 0L && currentRemoteSize > 0L && remoteSizeBytes != currentRemoteSize) return false
        if (currentRemoteMtimeMs > 0L && remoteMtimeMs > 0L && remoteMtimeMs != currentRemoteMtimeMs) return false
        if (observedLocalSize > 0L && observedLocalSize != byteSize) return false
        if (observedLocalMtimeMs > 0L && localLastModifiedMs > 0L && observedLocalMtimeMs != localLastModifiedMs) return false
        return true
    }
}

/** Three-valued verification result separating proven mismatch from transient/unknown provider reads (X02 / INV-5D-06). */
internal enum class HopOfflineVerification {
    Verified,
    Disproved,
    Inconclusive,
}

/** Result of reading and hashing a local document for offline copy verification (X02). */
internal sealed interface HopLocalDigestRead {
    data object Inconclusive : HopLocalDigestRead
    data class Computed(val byteSize: Long, val sha256: String) : HopLocalDigestRead
}

/**
 * Pure verification policy for persisted [HopLocalCopyRecord] entries (X02 / INV-5D-06).
 * - Unknown provider size (`observedSize == null`), unreadable stamp (`!stampReadable`), or failed IO digest read
 *   yields [HopOfflineVerification.Inconclusive] so the UI withholds the badge without destroying the persisted link.
 * - Only a proven size, timestamp, or SHA-256 content mismatch yields [HopOfflineVerification.Disproved].
 */
internal object HopOfflineCopyVerifier {
    fun evaluate(
        rec: HopLocalCopyRecord,
        observedSize: Long?,
        observedMtimeMs: Long,
        stampReadable: Boolean,
        cachedSha: String?,
        computeDigest: () -> HopLocalDigestRead,
        onDigestVerified: (String) -> Unit = {},
    ): HopOfflineVerification {
        if (!rec.isContentVerified) return HopOfflineVerification.Disproved
        if (!stampReadable) return HopOfflineVerification.Inconclusive
        if (observedSize != null && observedSize != rec.byteSize) return HopOfflineVerification.Disproved
        if (rec.localLastModifiedMs > 0L && observedMtimeMs > 0L && observedMtimeMs != rec.localLastModifiedMs) {
            return HopOfflineVerification.Disproved
        }
        if (cachedSha != null) {
            return if (cachedSha.equals(rec.sha256, ignoreCase = true)) {
                HopOfflineVerification.Verified
            } else {
                HopOfflineVerification.Disproved
            }
        }
        return when (val digest = computeDigest()) {
            HopLocalDigestRead.Inconclusive -> HopOfflineVerification.Inconclusive
            is HopLocalDigestRead.Computed -> {
                if (digest.byteSize == rec.byteSize && digest.sha256.equals(rec.sha256, ignoreCase = true)) {
                    onDigestVerified(digest.sha256)
                    HopOfflineVerification.Verified
                } else {
                    HopOfflineVerification.Disproved
                }
            }
        }
    }
}

/**
 * Persistent atomic relationship store (`canonicalNetworkKey -> HopLocalCopyRecord`) surviving restarts & offline periods.
 *
 * Enforces `INV-GB-18`: every successfully persisted registry is bounded in encoded UTF-8 bytes BEFORE atomic commit
 * so a fresh process can always read it under the same schema and limits.
 */
internal class HopLocalCopyRegistry(
    private val store: ByteStore,
    private val maxStoreBytes: Int = MAX_STORE_BYTES,
    private val maxLinks: Int = MAX_LINKS,
) {
    interface ByteStore {
        fun readBytes(maxBytes: Int): ReadResult
        fun writeBytes(bytes: ByteArray): Boolean
    }

    sealed interface ReadResult {
        data object Absent : ReadResult
        data object Unreadable : ReadResult
        data class Ready(val bytes: ByteArray) : ReadResult
    }

    private class AtomicFileByteStore(private val file: AtomicFile) : ByteStore {
        override fun readBytes(maxBytes: Int): ReadResult = try {
            if (file.baseFile.exists() && file.baseFile.length() > maxBytes) {
                ReadResult.Unreadable
            } else {
                val bytes = file.readFully()
                if (bytes.size > maxBytes) ReadResult.Unreadable else ReadResult.Ready(bytes)
            }
        } catch (_: FileNotFoundException) {
            val absent = runCatching {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            }.getOrDefault(false)
            if (absent) ReadResult.Absent else ReadResult.Unreadable
        } catch (_: Throwable) {
            ReadResult.Unreadable
        }

        override fun writeBytes(bytes: ByteArray): Boolean {
            val out = try {
                file.startWrite()
            } catch (_: Exception) {
                return false
            }
            return try {
                out.write(bytes)
                file.finishWrite(out)
                true
            } catch (_: Exception) {
                runCatching { file.failWrite(out) }
                false
            }
        }
    }

    constructor(file: AtomicFile, maxStoreBytes: Int = MAX_STORE_BYTES, maxLinks: Int = MAX_LINKS) :
        this(AtomicFileByteStore(file), maxStoreBytes, maxLinks)

    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Volatile
    private var cached: Map<String, HopLocalCopyRecord>? = null

    @Volatile
    private var corruptOrUnreadable: Boolean = false

    val isUnreadable: Boolean get() = corruptOrUnreadable

    @Synchronized
    fun allRecords(): Map<String, HopLocalCopyRecord> {
        cached?.let { return it }
        val bytes = when (val r = store.readBytes(maxStoreBytes)) {
            ReadResult.Absent -> {
                corruptOrUnreadable = false
                return emptyMap<String, HopLocalCopyRecord>().also { cached = it }
            }
            ReadResult.Unreadable -> {
                corruptOrUnreadable = true
                return emptyMap()
            }
            is ReadResult.Ready -> r.bytes
        }
        if (bytes.size > maxStoreBytes) {
            corruptOrUnreadable = true
            return emptyMap()
        }
        val map = try {
            val parsed = parseRecordsJson(String(bytes, Charsets.UTF_8))
                ?: run {
                    corruptOrUnreadable = true
                    return emptyMap()
                }
            corruptOrUnreadable = false
            parsed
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
    fun recordForKey(networkKey: String): HopLocalCopyRecord? = allRecords()[networkKey]

    @Synchronized
    fun keyForLocalUri(localUri: String): String? =
        allRecords().entries.firstOrNull { it.value.localUri == localUri }?.key

    @Synchronized
    fun recordLink(
        networkKey: String,
        localUri: String,
        byteSize: Long = -1L,
        sha256: String = "",
        destinationTreeUri: String = "",
        remoteSizeBytes: Long = byteSize,
        remoteMtimeMs: Long = 0L,
        localLastModifiedMs: Long = 0L,
    ): Boolean {
        if (networkKey.isBlank() || localUri.isBlank()) return false
        val current = allRecords()
        if (corruptOrUnreadable) return false
        val next = LinkedHashMap(current)
        next.remove(networkKey)
        next[networkKey] = HopLocalCopyRecord(
            localUri = localUri,
            byteSize = byteSize,
            sha256 = sha256,
            destinationTreeUri = destinationTreeUri,
            remoteSizeBytes = remoteSizeBytes,
            remoteMtimeMs = remoteMtimeMs,
            localLastModifiedMs = localLastModifiedMs,
        )
        while (next.size > maxLinks) {
            val oldest = next.keys.firstOrNull() ?: break
            next.remove(oldest)
        }
        return persistRecords(next)
    }

    @Synchronized
    fun removeLink(networkKey: String): Boolean {
        if (networkKey.isBlank()) return false
        val current = allRecords()
        if (corruptOrUnreadable) return false
        if (networkKey !in current) return true
        val next = LinkedHashMap(current)
        next.remove(networkKey)
        return persistRecords(next)
    }

    /**
     * Conditionally removes [networkKey] only if the persisted record still equals [expected] (X02 / INV-5D-06),
     * preventing a stale background verifier from deleting a newer replacement download record.
     */
    @Synchronized
    fun removeLinkIfMatches(networkKey: String, expected: HopLocalCopyRecord): Boolean {
        if (networkKey.isBlank()) return false
        val current = allRecords()
        if (corruptOrUnreadable) return false
        val existing = current[networkKey] ?: return true
        if (existing != expected) return false
        val next = LinkedHashMap(current)
        next.remove(networkKey)
        return persistRecords(next)
    }

    private fun encodeRecords(records: LinkedHashMap<String, HopLocalCopyRecord>): ByteArray {
        val sb = StringBuilder(records.size * 180 + 2)
        sb.append('{')
        var first = true
        records.forEach { (k, rec) ->
            if (!first) sb.append(',')
            first = false
            appendJsonString(sb, k)
            sb.append(":{\"uri\":")
            appendJsonString(sb, rec.localUri)
            if (rec.byteSize > 0L) sb.append(",\"size\":").append(rec.byteSize)
            if (rec.sha256.isNotEmpty()) {
                sb.append(",\"sha256\":")
                appendJsonString(sb, rec.sha256)
            }
            if (rec.destinationTreeUri.isNotEmpty()) {
                sb.append(",\"tree\":")
                appendJsonString(sb, rec.destinationTreeUri)
            }
            if (rec.remoteSizeBytes > 0L && rec.remoteSizeBytes != rec.byteSize) {
                sb.append(",\"rsize\":").append(rec.remoteSizeBytes)
            }
            if (rec.remoteMtimeMs > 0L) sb.append(",\"rmtime\":").append(rec.remoteMtimeMs)
            if (rec.localLastModifiedMs > 0L) sb.append(",\"lmtime\":").append(rec.localLastModifiedMs)
            sb.append('}')
        }
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun persistRecords(next: LinkedHashMap<String, HopLocalCopyRecord>): Boolean {
        var encoded = encodeRecords(next)
        // Enforce exact encoded byte budget BEFORE commit (`INV-GB-18`) so cold reopen always succeeds.
        while (encoded.size > maxStoreBytes && next.size > 1) {
            val excessRatio = (encoded.size - maxStoreBytes).toDouble() / encoded.size.toDouble()
            val dropCount = (next.size * excessRatio).toInt().coerceIn(1, next.size - 1)
            repeat(dropCount) {
                val oldest = next.keys.firstOrNull() ?: return@repeat
                next.remove(oldest)
            }
            encoded = encodeRecords(next)
        }
        if (encoded.size > maxStoreBytes) return false
        if (!store.writeBytes(encoded)) return false
        cached = LinkedHashMap(next)
        return true
    }

    private class StrictRecordJsonReader(private val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun consume(ch: Char): Boolean {
            skipWs()
            if (pos < s.length && s[pos] == ch) {
                pos++
                return true
            }
            return false
        }

        fun readString(): String? {
            skipWs()
            if (pos >= s.length || s[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) return null
                        when (val esc = s[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) return null
                                val code = s.substring(pos, pos + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }

        fun readLong(): Long? {
            skipWs()
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            if (pos == start) return null
            return s.substring(start, pos).toLongOrNull()
        }

        fun skipValue(): Boolean {
            skipWs()
            if (pos >= s.length) return false
            when (s[pos]) {
                '"' -> return readString() != null
                '{' -> {
                    pos++
                    if (consume('}')) return true
                    while (true) {
                        if (readString() == null || !consume(':') || !skipValue()) return false
                        if (consume(',')) continue
                        return consume('}')
                    }
                }
                '[' -> {
                    pos++
                    if (consume(']')) return true
                    while (true) {
                        if (!skipValue()) return false
                        if (consume(',')) continue
                        return consume(']')
                    }
                }
                else -> {
                    val start = pos
                    while (pos < s.length && s[pos] !in charArrayOf(',', '}', ']', ' ', '\t', '\r', '\n')) pos++
                    return pos > start
                }
            }
        }

        fun readRecordObject(): HopLocalCopyRecord? {
            if (!consume('{')) return null
            var uri = ""
            var size = -1L
            var sha = ""
            var tree = ""
            var rSize = -1L
            var rMtime = 0L
            var lMtime = 0L
            if (!consume('}')) {
                while (true) {
                    val field = readString() ?: return null
                    if (!consume(':')) return null
                    when (field) {
                        "uri" -> uri = readString() ?: return null
                        "size" -> size = readLong() ?: return null
                        "sha256" -> sha = readString() ?: return null
                        "tree" -> tree = readString() ?: return null
                        "rsize" -> rSize = readLong() ?: return null
                        "rmtime" -> rMtime = readLong() ?: return null
                        "lmtime" -> lMtime = readLong() ?: return null
                        else -> if (!skipValue()) return null
                    }
                    if (consume(',')) continue
                    if (!consume('}')) return null
                    break
                }
            }
            return if (uri.isNotEmpty()) HopLocalCopyRecord(uri, size, sha, tree, rSize, rMtime, lMtime) else null
        }

        fun readRoot(): LinkedHashMap<String, HopLocalCopyRecord>? {
            if (!consume('{')) return null
            val out = LinkedHashMap<String, HopLocalCopyRecord>()
            if (!consume('}')) {
                while (true) {
                    val key = readString() ?: return null
                    if (!consume(':')) return null
                    skipWs()
                    if (pos >= s.length) return null
                    val rec = when (s[pos]) {
                        '{' -> readRecordObject()
                        '"' -> readString()?.takeIf { it.isNotEmpty() }?.let { HopLocalCopyRecord(it) }
                        else -> if (skipValue()) null else return null
                    }
                    if (key.isNotEmpty() && rec != null) out[key] = rec
                    if (consume(',')) continue
                    if (!consume('}')) return null
                    break
                }
            }
            skipWs()
            return if (pos == s.length) out else null
        }
    }

    private fun parseRecordsJson(text: String): LinkedHashMap<String, HopLocalCopyRecord>? =
        StrictRecordJsonReader(text).readRoot()

    companion object {
        const val FILE_NAME = "hop-local-copies.json"
        const val MAX_LINKS = 20_000
        const val MAX_STORE_BYTES = 4 * 1024 * 1024

        private fun appendJsonString(sb: StringBuilder, value: String) {
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(Locale.US, ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
            sb.append('"')
        }
    }
}

/**
 * Watermarked recent-download overlay (`INV-GB-08`).
 *
 * Captures a monotonic version before each complete local listing; reconciling retires every commit that
 * predates the listing (preventing deleted downloads from resurrecting) while preserving concurrent commits
 * that completed after enumeration began.
 */
internal class HopRecentDownloadLedger<T>(private val maxEntries: Int = 512) {
    private data class Entry<T>(val commitVersion: Long, val key: String, val item: T)

    private val lock = Any()
    private var commitClock: Long = 0L
    private var activeFolderKey: String? = null
    private val entries = ArrayList<Entry<T>>()

    fun beginListing(folderKey: String?): Long = synchronized(lock) {
        if (folderKey != null && activeFolderKey != null && activeFolderKey != folderKey) {
            activeFolderKey = folderKey
            entries.clear()
        }
        commitClock
    }

    fun record(folderKey: String, itemKey: String, item: T): Long = synchronized(lock) {
        if (activeFolderKey != folderKey) {
            activeFolderKey = folderKey
            entries.clear()
        }
        entries.removeAll { it.key == itemKey }
        val v = ++commitClock
        entries.add(Entry(v, itemKey, item))
        if (entries.size > maxEntries) entries.removeAt(0)
        v
    }

    fun reconcileListing(
        folderKey: String,
        listingStartWatermark: Long,
        listedItems: List<T>,
        keyOf: (T) -> String,
    ): List<T> {
        val newerOnly = synchronized(lock) {
            if (activeFolderKey != folderKey) {
                emptyList()
            } else {
                entries.removeAll { it.commitVersion <= listingStartWatermark }
                entries.map { it.item }
            }
        }
        if (newerOnly.isEmpty()) return listedItems
        val map = LinkedHashMap<String, T>(listedItems.size + newerOnly.size)
        listedItems.forEach { map[keyOf(it)] = it }
        newerOnly.forEach { map.putIfAbsent(keyOf(it), it) }
        return map.values.toList()
    }

    fun snapshot(folderKey: String?): List<T> = synchronized(lock) {
        if (folderKey == null || folderKey != activeFolderKey) emptyList() else entries.map { it.item }
    }
}

/**
 * Pure terminal reducer for mixed download batches (`INV-GB-11`).
 *
 * Partitions every requested track into `saved + reused + failed + cancelled == requested` so a failed sibling
 * is NEVER concealed behind a successful download.
 */
internal data class HopDownloadBatchSummary(
    val requested: Int,
    val saved: Int,
    val reused: Int,
    val failed: Int,
    val cancelled: Int,
    val failedTitles: List<String>,
    val partialFailure: Boolean,
    val isError: Boolean,
    val message: String,
)

internal object HopDownloadBatchReducer {
    fun summarize(
        requested: Int,
        label: String,
        saved: Int,
        reused: Int,
        failedTitles: List<String>,
        firstFailedMsg: String?,
        cancelled: Int = 0,
    ): HopDownloadBatchSummary {
        val failed = failedTitles.size
        val tag = label.ifBlank { if (requested == 1) "track" else "$requested tracks" }
        val partialFailure = failed > 0 && (saved > 0 || reused > 0)
        val message = when {
            partialFailure -> {
                val okParts = buildList {
                    if (saved > 0) add("Saved $saved")
                    if (reused > 0) add("$reused already offline")
                }.joinToString(", ")
                val sample = failedTitles.firstOrNull()?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                "$okParts; $failed failed$sample · $tag"
            }
            failed > 0 -> firstFailedMsg ?: "Failed to download $failed of $requested · $tag"
            saved > 0 && reused > 0 -> "Saved $saved ($reused already local) · $tag"
            saved > 0 -> "Saved $saved to Local Music · $tag"
            reused > 0 -> "Already available offline · $tag"
            else -> "Download finished."
        }
        return HopDownloadBatchSummary(
            requested = requested,
            saved = saved,
            reused = reused,
            failed = failed,
            cancelled = cancelled,
            failedTitles = failedTitles,
            partialFailure = partialFailure,
            isError = failed > 0,
            message = message,
        )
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
    val failedCount: Int = 0,
    val failedTitles: List<String> = emptyList(),
    val partialFailure: Boolean = false,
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
 * Thread-safe single-active-batch job ownership gate for explicit downloads (`INV-GB-09`).
 *
 * Installs identity-checked ownership retirement (`invokeOnCompletion`) around the ENTIRE job lifecycle
 * (lazy start, predecessor join, permit wait, destination check, and batch body) so after the last owned
 * work settles there is neither a completed owner nor an indefinitely cancelling status.
 */
internal class HopDownloadJobGate {
    private val lock = Any()
    private var activeJob: Job? = null
    private var trackedStatusFlow: MutableStateFlow<HopDownloadStatus>? = null

    fun launchReplacing(
        scope: CoroutineScope,
        statusFlow: MutableStateFlow<HopDownloadStatus>? = null,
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
            if (statusFlow != null) trackedStatusFlow = statusFlow
        }
        next.invokeOnCompletion { cause ->
            synchronized(lock) {
                if (activeJob === next) {
                    activeJob = null
                    val flow = statusFlow ?: trackedStatusFlow
                    if (flow != null) {
                        val cur = flow.value
                        if (cur.active || cur.cancelling) {
                            flow.value = cur.copy(
                                active = false,
                                cancelling = false,
                                message = if (cause is CancellationException) {
                                    "Download cancelled."
                                } else {
                                    cur.message.ifBlank { "Download stopped." }
                                },
                                isError = cause != null && cause !is CancellationException,
                            )
                        }
                    }
                }
            }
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
            if (activeJob === ownerJob) {
                trackedStatusFlow = flow
                flow.update(transform)
            }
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
     * prematurely — the cancelling worker (or `invokeOnCompletion` if cancelled before entering worker cleanup)
     * publishes terminal status and retires ownership once settled (`INV-GB-09`).
     */
    fun requestCancelAndUpdate(
        flow: MutableStateFlow<HopDownloadStatus>,
        transform: (HopDownloadStatus) -> HopDownloadStatus,
    ): Job? {
        val toCancel = synchronized(lock) {
            val prev = activeJob
            if (prev != null) {
                trackedStatusFlow = flow
                flow.update(transform)
            }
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
    private val recentLedger = HopRecentDownloadLedger<HopTrack>(maxEntries = 512)
    private val verifiedDigestCache = android.util.LruCache<String, String>(512)

    @Volatile
    var playbackPriorityActive: Boolean = false

    private val _status = MutableStateFlow(HopDownloadStatus())
    val statusFlow: StateFlow<HopDownloadStatus> = _status.asStateFlow()

    private val _localChangeVersion = MutableStateFlow(0L)
    val localChangeVersionFlow: StateFlow<Long> = _localChangeVersion.asStateFlow()

    fun beginLocalListing(destFolder: Uri?): Long = recentLedger.beginListing(destFolder?.toString())

    fun reconcileLocalListing(destFolder: Uri, startWatermark: Long, listed: List<HopTrack>): List<HopTrack> =
        recentLedger.reconcileListing(destFolder.toString(), startWatermark, listed) { it.uri.toString() }

    fun snapshotRecentDownloads(destFolder: Uri?): List<HopTrack> =
        recentLedger.snapshot(destFolder?.toString())

    private fun recordRecentDownload(destFolder: Uri, localTrack: HopTrack) {
        recentLedger.record(destFolder.toString(), localTrack.uri.toString(), localTrack)
    }

    /**
     * Off-UI-thread content & revision trust verification used during unified merge (`INV-GB-07`, `X02`).
     * Separates [HopOfflineVerification.Verified], [HopOfflineVerification.Disproved], and
     * [HopOfflineVerification.Inconclusive] so an unknown provider size (`COLUMN_SIZE = null`) or transient
     * read failure hides the badge for the current view WITHOUT deleting the persisted offline association.
     */
    fun verifyRecordForBrowse(
        rec: HopLocalCopyRecord,
        local: HopTrack,
        net: HopTrack,
        expectedTreeUri: String?,
    ): Boolean {
        if (!rec.isTrustedFor(
                expectedTreeUri = expectedTreeUri,
                currentRemoteSize = net.sourceSizeBytes,
                currentRemoteMtimeMs = net.sourceLastModifiedMs,
                observedLocalSize = local.sourceSizeBytes,
                observedLocalMtimeMs = local.sourceLastModifiedMs,
            )
        ) {
            return false
        }
        val localUri = runCatching { rec.localUri.toUri() }.getOrNull() ?: return false
        val stamp = queryDocumentStamp(localUri)
        val cacheKey = stamp?.let { "${rec.localUri}|${it.sizeBytes ?: -1L}|${it.lastModifiedMs}" }
        val outcome = HopOfflineCopyVerifier.evaluate(
            rec = rec,
            observedSize = stamp?.sizeBytes,
            observedMtimeMs = stamp?.lastModifiedMs ?: 0L,
            stampReadable = stamp != null,
            cachedSha = cacheKey?.let { key -> synchronized(verifiedDigestCache) { verifiedDigestCache.get(key) } },
            computeDigest = {
                val computed = computeLocalSha256AndSizeBlocking(localUri)
                if (computed == null) {
                    HopLocalDigestRead.Inconclusive
                } else {
                    HopLocalDigestRead.Computed(computed.first, computed.second)
                }
            },
            onDigestVerified = { sha ->
                if (cacheKey != null) synchronized(verifiedDigestCache) { verifiedDigestCache.put(cacheKey, sha) }
            },
        )
        return when (outcome) {
            HopOfflineVerification.Verified -> true
            HopOfflineVerification.Inconclusive -> false
            HopOfflineVerification.Disproved -> {
                val netKey = HopUnifiedLibraryMerger.canonicalDownloadKey(net)
                registry.removeLinkIfMatches(netKey, rec)
                false
            }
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
        jobGate.launchReplacing(scope, statusFlow = _status) { ownerJob, prevJob ->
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
        failedTitles: List<String> = emptyList(),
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
                failedCount = failedTitles.size,
                failedTitles = failedTitles,
                partialFailure = failedTitles.isNotEmpty() && (saved > 0 || skipped > 0),
                message = msg,
                isError = !cleanupSucceeded || failedTitles.isNotEmpty(),
            ),
        )
    }

    private fun publishFatalBatchError(
        ownerJob: Job,
        saved: Int,
        skipped: Int,
        failedTitles: List<String>,
        message: String,
    ) {
        jobGate.updateStatusIfCurrent(ownerJob, _status) {
            HopDownloadStatus(
                active = false,
                savedCount = saved,
                skippedCount = skipped,
                failedCount = failedTitles.size,
                failedTitles = failedTitles,
                partialFailure = saved > 0 || skipped > 0,
                message = message,
                isError = true,
            )
        }
    }

    private suspend fun finalizeCompletedTrackCopy(
        destFolder: Uri,
        localKind: HopSourceKind,
        albumDirId: String,
        track: HopTrack,
        baseSafeFile: String,
        remoteStamp: DocumentStamp,
        outcome: HopCopyOutcome.Completed,
        copiedCoverDirs: MutableSet<String>,
    ): RecordedLinkResult {
        val localDocUri = DocumentsContract.buildDocumentUriUsingTree(destFolder, outcome.finalId)
        val artUri = track.folderArtUri
        val localCoverUri = if (artUri != null && copiedCoverDirs.add(albumDirId)) {
            copySidecarArtIfMissing(destFolder, albumDirId, artUri)
        } else {
            findExistingLocalCover(destFolder, albumDirId)
        }
        val finalName = outcome.finalFileName.ifBlank { queryDisplayName(localDocUri) ?: baseSafeFile }
        val localStamp = queryDocumentStamp(localDocUri)
        val linked = recordLocalTrackLink(
            destFolder = destFolder,
            localKind = localKind,
            track = track,
            localDocUri = localDocUri,
            safeFile = finalName,
            localCoverUri = localCoverUri,
            byteSize = outcome.bytesCopied,
            sha256 = outcome.sha256,
            remoteMtimeMs = remoteStamp.lastModifiedMs,
            localMtimeMs = localStamp?.lastModifiedMs ?: 0L,
        )
        recordRecentDownload(destFolder, linked.localTrack)
        return linked
    }

    private suspend fun runDownloadBatch(
        ownerJob: Job,
        destFolder: Uri,
        tracks: List<HopTrack>,
        label: String,
    ) = withContext(Dispatchers.IO) {
        val localKind = HopCrate.detectLocalSourceKind(destFolder)
        var saved = 0
        var skipped = 0
        var firstFailedMsg: String? = null
        val failedTitles = ArrayList<String>()
        val copiedCoverDirs = HashSet<String>()

        try {
            for ((idx, track) in tracks.withIndex()) {
                if (!coroutineContext.isActive) {
                    publishCancelledStatus(ownerJob, saved, skipped, failedTitles, cleanupSucceeded = true)
                    return@withContext
                }
                val baseSafeFile = HopDownloadPaths.sanitizeAudioFileName(track.fileName)
                if (baseSafeFile == null) {
                    if (firstFailedMsg == null) firstFailedMsg = "Skipped unsupported filename: ${track.fileName}"
                    failedTitles.add(track.title)
                    continue
                }
                val artistDirName = HopDownloadPaths.sanitizeFolderSegment(track.albumArtist.ifBlank { track.artist }, "Unknown Artist")
                val albumDirName = HopDownloadPaths.sanitizeFolderSegment(track.album, "Singles")
                val albumDirId = ensureSafSubfolder(destFolder, listOf(artistDirName, albumDirName))
                if (albumDirId == null) {
                    publishFatalBatchError(
                        ownerJob, saved, skipped, failedTitles + track.title,
                        "Cannot write to local Music folder — re-select it in Controls → Folder.",
                    )
                    return@withContext
                }
                val netKey = HopUnifiedLibraryMerger.canonicalDownloadKey(track)
                val remoteStamp = queryRemoteFileStamp(track.uri, track.sourceLastModifiedMs)
                val expectedSize = remoteStamp.sizeBytes ?: 0L
                if (expectedSize <= 0L) {
                    if (firstFailedMsg == null) firstFailedMsg = "Could not verify remote file size for ${track.title}."
                    failedTitles.add(track.title)
                    continue
                }
                val verifiedExisting = verifyTrustedOfflineCopy(
                    netKey = netKey,
                    destTreeUri = destFolder.toString(),
                    expectedRemoteSize = expectedSize,
                    expectedRemoteMtimeMs = remoteStamp.lastModifiedMs,
                )
                if (verifiedExisting != null) {
                    val verifiedUri = verifiedExisting.localUri.toUri()
                    val linked = recordLocalTrackLink(
                        destFolder = destFolder,
                        localKind = localKind,
                        track = track,
                        localDocUri = verifiedUri,
                        safeFile = queryDisplayName(verifiedUri) ?: baseSafeFile,
                        localCoverUri = findExistingLocalCover(destFolder, albumDirId),
                        byteSize = verifiedExisting.byteSize,
                        sha256 = verifiedExisting.sha256,
                        remoteMtimeMs = remoteStamp.lastModifiedMs.takeIf { it > 0L } ?: verifiedExisting.remoteMtimeMs,
                        localMtimeMs = queryDocumentStamp(verifiedUri)?.lastModifiedMs ?: verifiedExisting.localLastModifiedMs,
                    )
                    recordRecentDownload(destFolder, linked.localTrack)
                    skipped++
                    _localChangeVersion.update { it + 1L }
                    continue
                }
                jobGate.updateStatusIfCurrent(ownerJob, _status) {
                    HopDownloadStatus(
                        active = true,
                        currentTitle = track.title,
                        trackIndex = idx + 1,
                        trackTotal = tracks.size,
                        bytesCopied = 0L,
                        bytesTotal = expectedSize,
                        savedCount = saved,
                        skippedCount = skipped,
                        failedCount = failedTitles.size,
                        message = "Downloading ${idx + 1}/${tracks.size}: ${track.title}",
                    )
                }
                val outcome = HopVerifiedCopyEngine.copyVerified(
                    safeFileName = baseSafeFile,
                    expectedBytes = expectedSize,
                    openSource = { runCatching { app.contentResolver.openInputStream(track.uri) }.getOrNull() },
                    target = SafTargetAdapter(destFolder, albumDirId),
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
                        val linked = finalizeCompletedTrackCopy(
                            destFolder, localKind, albumDirId, track, baseSafeFile, remoteStamp, outcome, copiedCoverDirs,
                        )
                        if (linked.linkPersisted) {
                            saved++
                        } else {
                            if (firstFailedMsg == null) {
                                firstFailedMsg = "Saved audio file for ${track.title}, but could not save offline link."
                            }
                            failedTitles.add(track.title)
                        }
                        _localChangeVersion.update { it + 1L }
                    }
                    is HopCopyOutcome.InsufficientStorage -> {
                        val suffix = if (outcome.cleanupSucceeded) "" else " (${HopVerifiedCopyEngine.cleanupSuffix(false)})"
                        publishFatalBatchError(
                            ownerJob, saved, skipped, failedTitles + track.title,
                            "Not enough free storage to download ${track.title}.$suffix",
                        )
                        return@withContext
                    }
                    is HopCopyOutcome.StorageError -> {
                        publishFatalBatchError(ownerJob, saved, skipped, failedTitles + track.title, outcome.reason)
                        return@withContext
                    }
                    is HopCopyOutcome.Cancelled -> {
                        publishCancelledStatus(ownerJob, saved, skipped, failedTitles, cleanupSucceeded = outcome.cleanupSucceeded)
                        return@withContext
                    }
                    is HopCopyOutcome.Failed -> {
                        if (firstFailedMsg == null) firstFailedMsg = outcome.reason
                        failedTitles.add(track.title)
                    }
                }
            }
            val summary = HopDownloadBatchReducer.summarize(
                requested = tracks.size,
                label = label,
                saved = saved,
                reused = skipped,
                failedTitles = failedTitles,
                firstFailedMsg = firstFailedMsg,
            )
            jobGate.updateStatusIfCurrent(ownerJob, _status) {
                HopDownloadStatus(
                    active = false,
                    trackIndex = tracks.size,
                    trackTotal = tracks.size,
                    savedCount = summary.saved,
                    skippedCount = summary.reused,
                    failedCount = summary.failed,
                    failedTitles = summary.failedTitles,
                    partialFailure = summary.partialFailure,
                    message = summary.message,
                    isError = summary.isError,
                )
            }
        } catch (cancelled: CancellationException) {
            publishCancelledStatus(ownerJob, saved, skipped, failedTitles, cleanupSucceeded = true)
            throw cancelled
        } finally {
            jobGate.releaseIfCurrent(ownerJob)
        }
    }

    /**
     * Verifies whether an existing registry link points to an intact local file in [destTreeUri] whose
     * byte size, SHA-256 content digest, and remote revision still match (`INV-GB-07`).
     */
    private suspend fun verifyTrustedOfflineCopy(
        netKey: String,
        destTreeUri: String,
        expectedRemoteSize: Long,
        expectedRemoteMtimeMs: Long,
    ): HopLocalCopyRecord? {
        val rec = registry.recordForKey(netKey) ?: return null
        if (!rec.isContentVerified || !rec.belongsToTree(destTreeUri)) {
            if (!rec.isContentVerified) registry.removeLinkIfMatches(netKey, rec)
            return null
        }
        if (expectedRemoteSize > 0L && rec.byteSize != expectedRemoteSize) {
            registry.removeLinkIfMatches(netKey, rec)
            return null
        }
        if (expectedRemoteMtimeMs > 0L && (rec.remoteMtimeMs <= 0L || rec.remoteMtimeMs != expectedRemoteMtimeMs)) {
            registry.removeLinkIfMatches(netKey, rec)
            return null
        }
        val uri = runCatching { rec.localUri.toUri() }.getOrNull() ?: run {
            registry.removeLinkIfMatches(netKey, rec)
            return null
        }
        val actualHash = computeLocalSha256AndSize(uri) ?: return null
        if (actualHash.first != rec.byteSize || !actualHash.second.equals(rec.sha256, ignoreCase = true)) {
            registry.removeLinkIfMatches(netKey, rec)
            return null
        }
        return rec
    }

    private fun computeLocalSha256AndSizeBlocking(uri: Uri): Pair<Long, String>? = try {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(HopDownloadPaths.BUFFER_SIZE)
            var total = 0L
            while (true) {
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
    } catch (_: Exception) {
        null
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

    private data class RecordedLinkResult(val localTrack: HopTrack, val linkPersisted: Boolean)

    private data class DocumentStamp(val sizeBytes: Long?, val lastModifiedMs: Long)

    private fun recordLocalTrackLink(
        destFolder: Uri,
        localKind: HopSourceKind,
        track: HopTrack,
        localDocUri: Uri,
        safeFile: String,
        localCoverUri: Uri?,
        byteSize: Long,
        sha256: String,
        remoteMtimeMs: Long,
        localMtimeMs: Long,
    ): RecordedLinkResult {
        val netKey = HopUnifiedLibraryMerger.canonicalDownloadKey(track)
        val persisted = registry.recordLink(
            networkKey = netKey,
            localUri = localDocUri.toString(),
            byteSize = byteSize,
            sha256 = sha256,
            destinationTreeUri = destFolder.toString(),
            remoteSizeBytes = byteSize,
            remoteMtimeMs = remoteMtimeMs,
            localLastModifiedMs = localMtimeMs,
        )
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
            hasLocalCopy = persisted,
            linkedNetworkSourceName = if (persisted) track.sourceName else "",
            linkedNetworkSourceKind = if (persisted) track.sourceKind else null,
            linkedNetworkSourceId = if (persisted) track.sourceId else "",
            linkedNetworkUri = if (persisted) track.uri else null,
            linkedNetworkAvailable = if (persisted) track.sourceAvailable else true,
            sourceSizeBytes = byteSize,
            sourceLastModifiedMs = localMtimeMs,
        )
        HopCrate.appendTrackToCachedIndex(app, destFolder, localTrack)
        return RecordedLinkResult(localTrack, persisted)
    }

    private fun queryDocumentStamp(uri: Uri): DocumentStamp? = runCatching {
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        app.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            // Preserve unknown size as null (X02): DocumentsContract explicitly allows null COLUMN_SIZE.
            val sz = if (!c.isNull(0)) c.getLong(0).takeIf { it >= 0L } else null
            val lm = if (!c.isNull(1)) c.getLong(1).coerceAtLeast(0L) else 0L
            DocumentStamp(sz, lm)
        }
    }.getOrNull()

    /** Queries remote byte size and revision timestamp via provider metadata, falling back to `statSize`. */
    private fun queryRemoteFileStamp(uri: Uri, fallbackMtimeMs: Long): DocumentStamp {
        val queried = queryDocumentStamp(uri)
        val queriedSize = queried?.sizeBytes ?: 0L
        if (queried != null && queriedSize > 0L) {
            return DocumentStamp(
                sizeBytes = queriedSize,
                lastModifiedMs = queried.lastModifiedMs.takeIf { it > 0L } ?: fallbackMtimeMs,
            )
        }
        val size = runCatching {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                pfd.statSize.coerceAtLeast(0L)
            } ?: 0L
        }.getOrDefault(0L)
        return DocumentStamp(sizeBytes = size, lastModifiedMs = queried?.lastModifiedMs?.takeIf { it > 0L } ?: fallbackMtimeMs)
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
