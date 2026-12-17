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
import android.provider.DocumentsContract
import android.util.AtomicFile
import androidx.core.net.toUri
import com.goldenageretro.launcher.smb.SmbClient
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.NetworkShares
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.optStrictString(key: String): String =
    (opt(key) as? String) ?: ""

private fun JSONObject.optStrictBoolean(key: String, default: Boolean): Boolean =
    (opt(key) as? Boolean) ?: default

private fun Char.isUnsafePathChar(): Boolean =
    isISOControl() || this == '\u0000' || Character.getType(this) == Character.FORMAT.toInt()

/** Storage origin classification for unified local + SD card + network music library filtering. */
internal enum class HopSourceKind {
    LOCAL,
    SD_CARD,
    NAS,
    NETWORK_SHARE,
    ;

    val label: String
        get() = when (this) {
            LOCAL -> "Local Music"
            SD_CARD -> "SD Card"
            NAS -> "NAS"
            NETWORK_SHARE -> "Network Share"
        }

    companion object {
        fun parse(raw: String?): HopSourceKind =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NAS
    }
}

/** Live reachability state of a configured network connection profile (`INV-HOP-NET-004`). */
internal enum class HopLibraryAvailability {
    UNKNOWN,
    ONLINE,
    UNAVAILABLE,
    DISCONNECTED,
}

/** Live background scan progress for one music library folder root. */
internal data class HopNetworkScanProgress(
    val rootId: String,
    val profileId: String,
    val running: Boolean,
    val foldersVisited: Int = 0,
    val tracksFound: Int = 0,
    val message: String = "",
    val truncated: Boolean = false,
)

/**
 * Authenticated network server connection profile (`INV-HOP-NET-001`, `INV-HOP-NET-002`).
 *
 * Strictly separated from music folder roots: ONE profile may back MULTIPLE independent [HopNetworkFolderRoot]s
 * without re-entering credentials. Passwords are NEVER stored here — authentication secrets live exclusively
 * inside GoldenAge Retro's encrypted `core/security` Vault under [smbShareId] managed by [SmbShares].
 */
internal data class HopNetworkProfile(
    val id: String,
    val smbShareId: String,
    val displayName: String,
    val host: String,
    val port: Int = SmbClient.PORT,
    /** Empty when registered for the whole server (`\\host`); non-empty when scoped to one share (`\\host\Share`). */
    val boundShare: String = "",
    val domain: String = "",
    val user: String = "",
    val sourceKind: HopSourceKind = HopSourceKind.NAS,
    val enabled: Boolean = true,
) {
    val serverLabel: String
        get() = if (boundShare.isEmpty()) "\\\\$host" else "\\\\$host\\$boundShare"

    /**
     * Effective server/account/scope identity used to bind browsed folder selections to the exact endpoint
     * viewed by the user (N04 / INV-5D-03). Cosmetic label/kind/enabled edits keep the same fingerprint,
     * while host, port, user, domain, or boundShare edits change it and invalidate stale folder submissions.
     */
    val endpointFingerprint: String
        get() = "${host.trim().lowercase(Locale.ROOT)}:$port|" +
            "${user.trim().lowercase(Locale.ROOT)}|" +
            "${domain.trim().lowercase(Locale.ROOT)}|" +
            boundShare.trim().lowercase(Locale.ROOT)

    fun toNonSecretFieldMap(): Map<String, Any> = linkedMapOf(
        "id" to id,
        "smbShareId" to smbShareId,
        "displayName" to displayName,
        "host" to host,
        "port" to port,
        "boundShare" to boundShare,
        "domain" to domain,
        "user" to user,
        "sourceKind" to sourceKind.name,
        "enabled" to enabled,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        toNonSecretFieldMap().forEach { (k, v) -> put(k, v) }
    }

    companion object {
        fun fromJson(o: JSONObject): HopNetworkProfile? {
            val id = o.optStrictString("id").trim()
            val smbShareId = o.optStrictString("smbShareId").trim()
            val host = o.optStrictString("host").trim()
            if (id.isEmpty() || smbShareId.isEmpty() || host.isEmpty()) return null
            if (id.any(Char::isUnsafePathChar) || smbShareId.any(Char::isUnsafePathChar)) return null
            if (host.length > 255 || host.any { it.isUnsafePathChar() || it.isWhitespace() || it == '/' || it == '\\' }) return null
            val port = o.optInt("port", SmbClient.PORT).coerceIn(1, 65535)
            val rawBound = o.optStrictString("boundShare").ifEmpty { o.optStrictString("share") }.trim()
            val boundShare = if (rawBound.isEmpty()) "" else (HopNetworkPaths.sanitizeShareName(rawBound) ?: return null)
            val displayName = o.optStrictString("displayName").trim().ifEmpty { host }
            return HopNetworkProfile(
                id = id,
                smbShareId = smbShareId,
                displayName = displayName.take(120),
                host = host,
                port = port,
                boundShare = boundShare,
                domain = o.optStrictString("domain").trim().take(256),
                user = o.optStrictString("user").trim().take(256),
                sourceKind = HopSourceKind.parse(o.optStrictString("sourceKind").ifEmpty { "NAS" }),
                enabled = o.optStrictBoolean("enabled", true),
            )
        }
    }
}

/**
 * One independently selected music library folder root attached to a [HopNetworkProfile].
 *
 * Users may add, remove, enable, disable, and recursively scan individual folder roots without
 * re-entering credentials. Removing a root removes ONLY its library index reference, never physical files.
 */
internal data class HopNetworkFolderRoot(
    val id: String,
    val profileId: String,
    val displayName: String,
    val share: String,
    val subfolder: String = "",
    val enabled: Boolean = true,
    val recursive: Boolean = true,
    val lastScanEpochMs: Long = 0L,
    val trackCount: Int = 0,
    val albumCount: Int = 0,
    val lastScanTruncated: Boolean = false,
    val lastScanTruncatedReason: String = "",
) {
    fun uncPath(host: String): String = buildString {
        append("\\\\").append(host)
        if (share.isNotEmpty()) append("\\").append(share)
        if (subfolder.isNotEmpty()) append("\\").append(subfolder.replace('/', '\\'))
    }

    /** Normalized lower-case share/subfolder path used for overlap & duplicate detection. */
    val canonicalRootPath: String
        get() = listOf(share, subfolder)
            .filter { it.isNotEmpty() }
            .joinToString("/")
            .lowercase(Locale.ROOT)

    fun toNonSecretFieldMap(): Map<String, Any> = linkedMapOf(
        "id" to id,
        "profileId" to profileId,
        "displayName" to displayName,
        "share" to share,
        "subfolder" to subfolder,
        "enabled" to enabled,
        "recursive" to recursive,
        "lastScanEpochMs" to lastScanEpochMs,
        "trackCount" to trackCount,
        "albumCount" to albumCount,
        "lastScanTruncated" to lastScanTruncated,
        "lastScanTruncatedReason" to lastScanTruncatedReason,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        toNonSecretFieldMap().forEach { (k, v) -> put(k, v) }
    }

    companion object {
        fun fromJson(o: JSONObject): HopNetworkFolderRoot? {
            val id = o.optStrictString("id").trim()
            val profileId = o.optStrictString("profileId").trim()
            val rawShare = (o.opt("share") as? String) ?: return null
            val share = HopNetworkPaths.sanitizeShareName(rawShare) ?: return null
            if (id.isEmpty() || profileId.isEmpty()) return null
            if (id.any(Char::isUnsafePathChar) || profileId.any(Char::isUnsafePathChar)) return null
            val subfolder = HopNetworkPaths.sanitizeSubfolder(o.optStrictString("subfolder")) ?: return null
            val displayName = o.optStrictString("displayName").trim().ifEmpty {
                if (subfolder.isNotEmpty()) "$share/$subfolder" else share
            }
            return HopNetworkFolderRoot(
                id = id,
                profileId = profileId,
                displayName = displayName.take(120),
                share = share,
                subfolder = subfolder,
                enabled = o.optStrictBoolean("enabled", true),
                recursive = o.optStrictBoolean("recursive", true),
                lastScanEpochMs = o.optLong("lastScanEpochMs", 0L).coerceAtLeast(0L),
                trackCount = o.optInt("trackCount", 0).coerceAtLeast(0),
                albumCount = o.optInt("albumCount", 0).coerceAtLeast(0),
                lastScanTruncated = o.optStrictBoolean("lastScanTruncated", false),
                lastScanTruncatedReason = o.optStrictString("lastScanTruncatedReason").take(240),
            )
        }
    }
}

/** Strict SMB path parser, overlap detector & traversal guard shared across all entry points. */
internal object HopNetworkPaths {
    private const val MAX_PATH_LEN = 512

    data class ParsedTarget(
        val host: String,
        val share: String,
        val subfolder: String,
    )

    /**
     * Parses either a full UNC path (`\\NAS\Share\Music` or `//192.168.1.100/Media/Music`) or separate
     * host + share + optional subfolder inputs, strictly rejecting path traversal (`..`) and control chars.
     */
    fun parseInput(rawHost: String, rawShare: String = "", rawSubfolder: String = ""): ParsedTarget? {
        if ((rawHost + rawShare + rawSubfolder).any(Char::isUnsafePathChar)) return null
        val hRaw = rawHost.trim()
        val hTrim = if (hRaw.startsWith("smb://", ignoreCase = true)) "//" + hRaw.substring("smb://".length) else hRaw
        val sTrim = rawShare.trim()
        val fTrim = rawSubfolder.trim()

        val uncNormalized = hTrim.replace('\\', '/')
        val (rawHostPart, extractedShare, extractedSub) = if (uncNormalized.startsWith("//")) {
            val parts = uncNormalized.removePrefix("//").split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            Triple(parts[0], parts.getOrNull(1).orEmpty(), if (parts.size > 2) parts.drop(2).joinToString("/") else "")
        } else if ('/' in uncNormalized && sTrim.isEmpty()) {
            val parts = uncNormalized.split('/').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            Triple(parts[0], parts.getOrNull(1).orEmpty(), if (parts.size > 2) parts.drop(2).joinToString("/") else "")
        } else {
            Triple(hTrim.trim('/'), "", "")
        }

        val host = if (rawHostPart.startsWith("[") && rawHostPart.endsWith("]")) {
            rawHostPart.substring(1, rawHostPart.length - 1).trim()
        } else {
            rawHostPart
        }
        if (host.isEmpty() || host.length > 255 || host.any { it.isWhitespace() || it == '/' || it == '\\' }) return null

        val combinedSharePath = listOf(extractedShare, sTrim.replace('\\', '/').trim('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/")
        val shareParts = combinedSharePath.split('/').filter { it.isNotEmpty() }
        val finalShare = if (shareParts.isEmpty()) "" else (sanitizeShareName(shareParts.first()) ?: return null)
        val shareSub = if (shareParts.size > 1) shareParts.drop(1).joinToString("/") else ""

        val rawCombinedSub = listOf(extractedSub, shareSub, fTrim).filter { it.isNotBlank() }.joinToString("/")
        val cleanSub = sanitizeSubfolder(rawCombinedSub) ?: return null
        return ParsedTarget(host = host, share = finalShare, subfolder = cleanSub)
    }

    /**
     * Validates a single SMB share name, rejecting empty values, path separators, traversal (`.` / `..`),
     * drive/colon chars, control chars, NUL, lengths > 255, and administrative `IPC$`.
     */
    fun sanitizeShareName(raw: String): String? {
        if (raw.any { it.isUnsafePathChar() || it == ':' || it == '/' || it == '\\' }) return null
        val clean = raw.trim()
        if (clean.isEmpty() || clean.length > 255 || clean == "." || clean == "..") return null
        if (clean.equals("IPC$", ignoreCase = true)) return null
        return clean
    }

    /** Returns a normalized `/`-separated relative subfolder, or `null` if traversal (`..`) or illegal characters exist. */
    fun sanitizeSubfolder(raw: String): String? {
        if (raw.length > MAX_PATH_LEN) return null
        if (raw.any { it.isUnsafePathChar() || it == ':' }) return null
        val norm = raw.replace('\\', '/').trim('/')
        if (norm.isBlank()) return ""
        val segments = norm.split('/')
        val clean = ArrayList<String>(segments.size)
        for (seg in segments) {
            if (seg.isEmpty()) continue
            val trimmed = seg.trim()
            if (trimmed.isEmpty() || trimmed == ".") continue
            if (trimmed == ".." || seg.length > 255) return null
            clean.add(seg)
        }
        return clean.joinToString("/")
    }

    /** Joins a base relative subfolder and child name safely, preserving legitimate boundary spaces while rejecting traversal. */
    fun joinRelative(base: String, child: String): String? {
        if (child.any { it.isUnsafePathChar() || it == ':' || it == '/' || it == '\\' }) return null
        val trimmed = child.trim()
        if (trimmed.isEmpty() || child.length > 255 || trimmed == "." || trimmed == "..") {
            return null
        }
        val cleanBase = sanitizeSubfolder(base) ?: return null
        return if (cleanBase.isEmpty()) child else "$cleanBase/$child"
    }

    /** True when [ancestorPath] is equal to or a parent folder of [candidatePath] on the same share. */
    fun pathsOverlap(pathA: String, pathB: String): Boolean {
        val a = pathA.trim('/').lowercase(Locale.ROOT)
        val b = pathB.trim('/').lowercase(Locale.ROOT)
        return a == b || a.startsWith("$b/") || b.startsWith("$a/")
    }

    /** Canonical deduplication key for an SMB file across overlapping roots on the same server. */
    fun canonicalFileKey(host: String, port: Int, share: String, relativeFilePath: String): String {
        val normRel = relativeFilePath.replace('\\', '/').trim('/').lowercase(Locale.ROOT)
        return "${host.lowercase(Locale.ROOT)}:$port/${share.lowercase(Locale.ROOT)}/$normRel"
    }

    /**
     * Deduplicates network tracks across overlapping folder roots cleanly: when two roots cover the same
     * physical SMB file, keeps the track from the more specific folder root (longest canonical root path),
     * preventing duplicate tracks in the unified library while keeping each root's own cache intact.
     */
    fun <T> deduplicateByCanonicalPath(
        rootItems: List<Pair<HopNetworkFolderRoot, List<Pair<String, T>>>>,
        profilesById: Map<String, HopNetworkProfile>,
    ): List<T> {
        val ordered = rootItems.sortedByDescending { it.first.canonicalRootPath.length }
        val seenKeys = HashSet<String>()
        val result = ArrayList<T>()
        for ((root, items) in ordered) {
            val profile = profilesById[root.profileId]
            for ((relPath, item) in items) {
                val key = if (relPath.isNotEmpty() && profile != null) {
                    canonicalFileKey(profile.host, profile.port, root.share, relPath)
                } else {
                    "${root.id}:$relPath".lowercase(Locale.ROOT)
                }
                if (seenKeys.add(key)) result.add(item)
            }
        }
        return result
    }

    fun deduplicateTracksAcrossRoots(
        rootTracks: List<Pair<HopNetworkFolderRoot, List<HopTrack>>>,
        profilesById: Map<String, HopNetworkProfile>,
    ): List<HopTrack> = deduplicateByCanonicalPath(
        rootItems = rootTracks.map { (root, list) ->
            root to list.map { t -> (t.canonicalSourcePath.ifEmpty { t.uri.toString() }) to t }
        },
        profilesById = profilesById,
    )

    /** Builds the owned DocumentsProvider document URI (`content://<pkg>.ownedfolders/document/net:<shareId>:<path>`). */
    fun documentUri(packageName: String, smbShareId: String, shareName: String, relativePath: String, wholeServerShare: Boolean): Uri {
        val docPath = if (wholeServerShare && shareName.isNotEmpty()) {
            if (relativePath.isEmpty()) shareName else "$shareName/$relativePath"
        } else {
            relativePath
        }
        return DocumentsContract.buildDocumentUri(
            "$packageName.ownedfolders",
            NetworkShares.rootId(smbShareId) + docPath,
        )
    }
}

/** Fail-closed store read outcome (mirrors `SmbShares.Registry`): corrupt files are NEVER overwritten. */
internal sealed interface HopStoreRead<out T> {
    data object Missing : HopStoreRead<Nothing>
    data class Ready<T>(val items: List<T>) : HopStoreRead<T>
    data object Unreadable : HopStoreRead<Nothing>
}

/** Atomic non-secret store for saved network server profiles (`hop-network-profiles.json`, `INV-HOP-NET-002`). */
internal class HopNetworkProfileStore(
    private val file: AtomicFile,
) {
    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Synchronized
    fun readStrict(): HopStoreRead<HopNetworkProfile> {
        val bytes = try {
            if (file.baseFile.exists() && file.baseFile.length() > MAX_STORE_BYTES) return HopStoreRead.Unreadable
            file.readFully()
        } catch (_: FileNotFoundException) {
            val absent = try {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) {
                false
            }
            return if (absent) HopStoreRead.Missing else HopStoreRead.Unreadable
        } catch (_: Throwable) {
            return HopStoreRead.Unreadable
        }
        if (bytes.size > MAX_STORE_BYTES) return HopStoreRead.Unreadable
        return try {
            val arr = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (arr.length() > MAX_PROFILES) return HopStoreRead.Unreadable
            val out = ArrayList<HopNetworkProfile>(arr.length())
            val seenIds = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return HopStoreRead.Unreadable
                val rec = HopNetworkProfile.fromJson(obj) ?: return HopStoreRead.Unreadable
                if (!seenIds.add(rec.id)) return HopStoreRead.Unreadable
                out.add(rec)
            }
            HopStoreRead.Ready(out)
        } catch (_: Exception) {
            HopStoreRead.Unreadable
        } catch (_: StackOverflowError) {
            HopStoreRead.Unreadable
        } catch (_: OutOfMemoryError) {
            HopStoreRead.Unreadable
        }
    }

    @Synchronized
    fun readAll(): List<HopNetworkProfile> = when (val r = readStrict()) {
        is HopStoreRead.Ready -> r.items
        HopStoreRead.Missing, HopStoreRead.Unreadable -> emptyList()
    }

    @Synchronized
    fun writeAll(records: List<HopNetworkProfile>) {
        val arr = JSONArray()
        records.take(MAX_PROFILES).forEach { arr.put(it.toJson()) }
        val out = file.startWrite()
        try {
            out.write(arr.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    companion object {
        const val FILE_NAME = "hop-network-profiles.json"
        const val MAX_PROFILES = 32
        private const val MAX_STORE_BYTES = 2 * 1024 * 1024
    }
}

/** Atomic non-secret store for music library folder roots (`hop-network-roots.json`, `INV-HOP-NET-002`). */
internal class HopNetworkRootStore(
    private val file: AtomicFile,
) {
    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Synchronized
    fun readStrict(): HopStoreRead<HopNetworkFolderRoot> {
        val bytes = try {
            if (file.baseFile.exists() && file.baseFile.length() > MAX_STORE_BYTES) return HopStoreRead.Unreadable
            file.readFully()
        } catch (_: FileNotFoundException) {
            val absent = try {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) {
                false
            }
            return if (absent) HopStoreRead.Missing else HopStoreRead.Unreadable
        } catch (_: Throwable) {
            return HopStoreRead.Unreadable
        }
        if (bytes.size > MAX_STORE_BYTES) return HopStoreRead.Unreadable
        return try {
            val arr = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (arr.length() > MAX_ROOTS) return HopStoreRead.Unreadable
            val out = ArrayList<HopNetworkFolderRoot>(arr.length())
            val seenIds = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return HopStoreRead.Unreadable
                val rec = HopNetworkFolderRoot.fromJson(obj) ?: return HopStoreRead.Unreadable
                if (!seenIds.add(rec.id)) return HopStoreRead.Unreadable
                out.add(rec)
            }
            HopStoreRead.Ready(out)
        } catch (_: Exception) {
            HopStoreRead.Unreadable
        } catch (_: StackOverflowError) {
            HopStoreRead.Unreadable
        } catch (_: OutOfMemoryError) {
            HopStoreRead.Unreadable
        }
    }

    @Synchronized
    fun readAll(): List<HopNetworkFolderRoot> = when (val r = readStrict()) {
        is HopStoreRead.Ready -> r.items
        HopStoreRead.Missing, HopStoreRead.Unreadable -> emptyList()
    }

    @Synchronized
    fun writeAll(records: List<HopNetworkFolderRoot>) {
        val arr = JSONArray()
        records.take(MAX_ROOTS).forEach { arr.put(it.toJson()) }
        val out = file.startWrite()
        try {
            out.write(arr.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    companion object {
        const val FILE_NAME = "hop-network-roots.json"
        const val MAX_ROOTS = 128
        private const val MAX_STORE_BYTES = 2 * 1024 * 1024
    }
}

/**
 * Persistent per-album physical medium preference (`VINYL`, `CD`, or `TAPE`).
 * Fail-closed on corrupt/unreadable JSON so existing preferences are never silently wiped.
 */
internal class HopAlbumMediumStore(
    private val file: AtomicFile,
) {
    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Volatile
    private var cached: Map<String, HopDeckMode>? = null

    @Volatile
    private var corruptOrUnreadable: Boolean = false

    private val _version = MutableStateFlow(0L)
    val versionFlow: StateFlow<Long> = _version.asStateFlow()

    @Synchronized
    fun all(): Map<String, HopDeckMode> {
        cached?.let { return it }
        val bytes = try {
            if (file.baseFile.exists() && file.baseFile.length() > MAX_STORE_BYTES) {
                corruptOrUnreadable = true
                return emptyMap<String, HopDeckMode>().also { cached = it }
            }
            file.readFully()
        } catch (_: FileNotFoundException) {
            val absent = try {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) {
                false
            }
            corruptOrUnreadable = !absent
            return emptyMap<String, HopDeckMode>().also { cached = it }
        } catch (_: Throwable) {
            corruptOrUnreadable = true
            return emptyMap<String, HopDeckMode>().also { cached = it }
        }
        if (bytes.size > MAX_STORE_BYTES) {
            corruptOrUnreadable = true
            return emptyMap<String, HopDeckMode>().also { cached = it }
        }
        val loaded = try {
            val obj = WholeJson.obj(String(bytes, Charsets.UTF_8))
            val out = LinkedHashMap<String, HopDeckMode>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optStrictString(k)
                HopDeckMode.entries.firstOrNull { it.name == v }?.let { out[k] = it }
            }
            corruptOrUnreadable = false
            out
        } catch (_: Exception) {
            corruptOrUnreadable = true
            emptyMap()
        } catch (_: StackOverflowError) {
            corruptOrUnreadable = true
            emptyMap()
        } catch (_: OutOfMemoryError) {
            corruptOrUnreadable = true
            emptyMap()
        }
        cached = loaded
        return loaded
    }

    @Synchronized
    fun get(albumKey: String): HopDeckMode? = all()[normalizeKey(albumKey)]

    @Synchronized
    fun set(albumKey: String, mode: HopDeckMode?) {
        val key = normalizeKey(albumKey)
        if (key.isEmpty()) return
        val current = LinkedHashMap(all())
        if (corruptOrUnreadable) return
        if (mode == null) {
            current.remove(key)
        } else {
            current.remove(key)
            current[key] = mode
        }
        while (current.size > MAX_ENTRIES) {
            val oldest = current.keys.firstOrNull() ?: break
            current.remove(oldest)
        }
        val obj = JSONObject()
        current.forEach { (k, v) -> obj.put(k, v.name) }
        val out = file.startWrite()
        try {
            out.write(obj.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
            cached = LinkedHashMap(current)
            _version.update { it + 1L }
        } catch (_: Exception) {
            file.failWrite(out)
        }
    }

    private fun normalizeKey(raw: String): String = raw.trim().lowercase(Locale.ROOT).take(200)

    companion object {
        const val FILE_NAME = "hop-album-mediums.json"
        private const val MAX_ENTRIES = 5000
        private const val MAX_STORE_BYTES = 2 * 1024 * 1024
    }
}

/** Result of a network library operation, carrying safe user-facing error codes (never passwords). */
internal sealed interface HopNetworkOpResult<out T> {
    data class Ok<T>(val value: T) : HopNetworkOpResult<T>
    data class Failed(val code: String, val message: String) : HopNetworkOpResult<Nothing>
}

/** Outcome of a conservative shared-credential ownership check before retiring a Vault SMB login (`R08`, `INV-GB-19`). */
internal sealed interface HopShareOwnershipGateResult<out T> {
    data class Allowed<T>(val value: T) : HopShareOwnershipGateResult<T>
    data class BlockedInUse(val profileNames: List<String>) : HopShareOwnershipGateResult<Nothing>
    data class BlockedUnreadable(val reason: String) : HopShareOwnershipGateResult<Nothing>
}

/** Truthful credential retirement outcome when removing a Hop network profile (`INV-GB-15`). */
internal enum class HopCredentialRemovalOutcome {
    CLEARED,
    ALREADY_ABSENT,
    RETAINED_BY_GAME_LIBRARY,
    RETAINED_BY_OTHER_PROFILE,
    RETAINED_BY_REQUEST,
    UNKNOWN_RETAINED,
    CLEAR_FAILED_RETAINED,
}

/** Explicit removal receipt distinguishing removed vs retained shared credentials (`INV-GB-15`). */
internal data class HopProfileRemovalReceipt(
    val profileId: String,
    val displayName: String,
    val credentialOutcome: HopCredentialRemovalOutcome,
) {
    val credentialsCleared: Boolean
        get() = credentialOutcome == HopCredentialRemovalOutcome.CLEARED ||
            credentialOutcome == HopCredentialRemovalOutcome.ALREADY_ABSENT

    fun userMessage(): String = when (credentialOutcome) {
        HopCredentialRemovalOutcome.CLEARED ->
            "Removed $displayName and cleared its Vault credentials."
        HopCredentialRemovalOutcome.ALREADY_ABSENT ->
            "Removed $displayName (no Vault credentials remained)."
        HopCredentialRemovalOutcome.RETAINED_BY_GAME_LIBRARY ->
            "Removed $displayName. Sign-in kept in Vault because Game Library still uses this server (manage in Settings → Network Shares)."
        HopCredentialRemovalOutcome.RETAINED_BY_OTHER_PROFILE ->
            "Removed $displayName. Sign-in kept in Vault because another Hop music profile still uses this server."
        HopCredentialRemovalOutcome.RETAINED_BY_REQUEST ->
            "Removed $displayName (Vault sign-in kept as requested)."
        HopCredentialRemovalOutcome.UNKNOWN_RETAINED ->
            "Removed $displayName. Sign-in kept in Vault because Game Library usage could not be verified (manage in Settings → Network Shares)."
        HopCredentialRemovalOutcome.CLEAR_FAILED_RETAINED ->
            "Removed $displayName, but Vault credentials could not be cleared — manage them in Settings → Network Shares."
    }
}

/** Truthful scan admission receipt returned by the network library scheduler (`INV-GB-16`). */
internal enum class HopScanAdmission {
    STARTED,
    ALREADY_RUNNING,
    ROOT_DISABLED,
    PROFILE_DISABLED,
    ROOT_NOT_FOUND,
    NOT_REQUESTED,
}

internal data class HopFolderRootAddReceipt(
    val root: HopNetworkFolderRoot,
    val scanAdmission: HopScanAdmission,
    val alreadyExisted: Boolean,
) {
    val scanStarted: Boolean
        get() = scanAdmission == HopScanAdmission.STARTED || scanAdmission == HopScanAdmission.ALREADY_RUNNING

    fun userMessage(): String = when (scanAdmission) {
        HopScanAdmission.STARTED ->
            if (alreadyExisted) "Folder '${root.displayName}' already added; rescanning now."
            else "Added folder '${root.displayName}' and started scanning."
        HopScanAdmission.ALREADY_RUNNING ->
            "Folder '${root.displayName}' is already scanning."
        HopScanAdmission.ROOT_DISABLED ->
            "Folder '${root.displayName}' is currently disabled — click Enable to scan it."
        HopScanAdmission.PROFILE_DISABLED ->
            "Server profile is disconnected — click Reconnect to scan '${root.displayName}'."
        HopScanAdmission.ROOT_NOT_FOUND ->
            "Folder root could not be found to scan."
        HopScanAdmission.NOT_REQUESTED ->
            "Saved folder '${root.displayName}'."
    }
}

internal data class HopSavedProfileReceipt(
    val profile: HopNetworkProfile,
    val initialRoot: HopNetworkFolderRoot?,
    val scanAdmission: HopScanAdmission,
) {
    val scanStarted: Boolean
        get() = initialRoot != null &&
            (scanAdmission == HopScanAdmission.STARTED || scanAdmission == HopScanAdmission.ALREADY_RUNNING)
}

internal enum class GameLibraryShareUsage { USED, UNUSED, UNKNOWN }

/**
 * Conservative, mutex-serialized shared SMB credential ownership guard (`R08`, `INV-GB-19`, `INV-HOP-NET-001`).
 * Never maps an unreadable profile store to an empty list and blocks removal while an in-flight
 * Hop registration has reserved [smbShareId].
 */
internal object HopShareOwnershipGuard {
    suspend fun <T> guardRemoval(
        smbShareId: String,
        writeMutex: Mutex,
        readProfilesStrict: () -> HopStoreRead<HopNetworkProfile>,
        inFlightReservedShares: () -> Set<String> = { emptySet() },
        onAllowed: suspend () -> T,
    ): HopShareOwnershipGateResult<T> = writeMutex.withLock {
        if (smbShareId in inFlightReservedShares()) {
            return@withLock HopShareOwnershipGateResult.BlockedInUse(listOf("Pending Hop server registration"))
        }
        when (val read = readProfilesStrict()) {
            is HopStoreRead.Missing -> HopShareOwnershipGateResult.Allowed(onAllowed())
            is HopStoreRead.Unreadable -> HopShareOwnershipGateResult.BlockedUnreadable(
                "Could not verify whether The Hop Network Music still uses this sign-in (profile store unreadable); keeping credentials to avoid breaking saved libraries.",
            )
            is HopStoreRead.Ready -> {
                val owners = read.items.filter { it.smbShareId == smbShareId }
                if (owners.isNotEmpty()) {
                    HopShareOwnershipGateResult.BlockedInUse(owners.map { it.displayName.ifBlank { it.host } })
                } else {
                    HopShareOwnershipGateResult.Allowed(onAllowed())
                }
            }
        }
    }
}

/**
 * Pure-Kotlin recoverable multi-store coordinator for profile/root/Vault ownership transitions (`INV-GB-15`, `INV-GB-19`).
 *
 * Guarantees:
 * - In-flight share reservation + post-lock liveness revalidation so a saved profile NEVER points to a forgotten share.
 * - Authoritative profile retirement commits BEFORE root retirement and Vault credential removal, rolling back
 *   cleanly if root persistence fails so a failed write converges to a complete old or new state.
 * - Truthful [HopProfileRemovalReceipt] whenever shared credentials are retained or fail to clear.
 */
internal object HopOwnershipTransitionCoordinator {
    suspend fun removeProfileRecoverably(
        profileId: String,
        forgetCredentials: Boolean,
        writeMutex: Mutex,
        readProfilesStrict: () -> HopStoreRead<HopNetworkProfile>,
        readRootsStrict: () -> HopStoreRead<HopNetworkFolderRoot>,
        writeProfiles: (List<HopNetworkProfile>) -> Unit,
        writeRoots: (List<HopNetworkFolderRoot>) -> Unit,
        checkGameLibraryUsage: suspend (String) -> GameLibraryShareUsage,
        shareExistsInVault: (String) -> Boolean = { false },
        forgetShareFromVault: suspend (String) -> SmbShares.Forgetting,
        onCommittedInMemory: (List<HopNetworkProfile>, List<HopNetworkFolderRoot>) -> Unit = { _, _ -> },
        isShareReserved: (String) -> Boolean = { false },
        sharePresence: (String) -> SmbShares.SharePresence = { sid ->
            if (shareExistsInVault(sid)) SmbShares.SharePresence.PRESENT else SmbShares.SharePresence.ABSENT
        },
    ): HopNetworkOpResult<Pair<HopProfileRemovalReceipt, List<HopNetworkFolderRoot>>> = writeMutex.withLock {
        val pRead = readProfilesStrict()
        val rRead = readRootsStrict()
        if (pRead is HopStoreRead.Unreadable || rRead is HopStoreRead.Unreadable) {
            return@withLock HopNetworkOpResult.Failed("store", "Could not read saved network stores; nothing was changed.")
        }
        val originalProfiles = (pRead as? HopStoreRead.Ready)?.items
            ?: return@withLock HopNetworkOpResult.Failed("not_found", "Profile not found.")
        val target = originalProfiles.firstOrNull { it.id == profileId }
            ?: return@withLock HopNetworkOpResult.Failed("not_found", "Profile not found.")
        val originalRoots = (rRead as? HopStoreRead.Ready)?.items ?: emptyList()
        val removedRoots = originalRoots.filter { it.profileId == profileId }
        val nextProfiles = originalProfiles.filterNot { it.id == profileId }
        val nextRoots = originalRoots.filterNot { it.profileId == profileId }

        // 1. Commit profile retirement FIRST so a failure leaves roots and Vault credentials 100% untouched (`INV-GB-19`).
        try {
            writeProfiles(nextProfiles)
        } catch (_: Exception) {
            return@withLock HopNetworkOpResult.Failed("store", "Could not persist profile removal; nothing was changed.")
        }
        // 2. Commit root retirement SECOND; verify rollback result honestly if root persistence fails (`INV-FA-10`).
        try {
            writeRoots(nextRoots)
        } catch (_: Exception) {
            val rollbackOk = runCatching { writeProfiles(originalProfiles) }.isSuccess
            if (rollbackOk) {
                return@withLock HopNetworkOpResult.Failed("store", "Could not persist folder root removal; profile was preserved.")
            }
            val diskProfiles = (readProfilesStrict() as? HopStoreRead.Ready)?.items
            val diskRoots = (readRootsStrict() as? HopStoreRead.Ready)?.items
            if (diskProfiles != null && diskRoots != null) {
                onCommittedInMemory(diskProfiles, diskRoots)
            }
            return@withLock HopNetworkOpResult.Failed(
                "store_indeterminate",
                "Profile removal was interrupted and rollback failed; reload and retry removing remaining folder roots.",
            )
        }
        onCommittedInMemory(nextProfiles, nextRoots)

        // 3. Retire Vault credential ONLY after durable owner transition, using authoritative presence & ownership (`INV-GB-15`, `INV-FA-08`, `INV-FA-09`, `INV-5D-03`).
        val credOutcome = if (!forgetCredentials) {
            HopCredentialRemovalOutcome.RETAINED_BY_REQUEST
        } else {
            retireShareLocked(
                shareId = target.smbShareId,
                currentProfiles = nextProfiles,
                isShareReserved = isShareReserved,
                checkGameLibraryUsage = checkGameLibraryUsage,
                sharePresence = sharePresence,
                forgetShareFromVault = forgetShareFromVault,
            )
        }
        HopNetworkOpResult.Ok(
            HopProfileRemovalReceipt(
                profileId = target.id,
                displayName = target.displayName.ifBlank { target.host },
                credentialOutcome = credOutcome,
            ) to removedRoots,
        )
    }

    /**
     * Validates that [profileId] still exists and matches [effectiveShare] inside [writeMutex] before persisting a
     * new [HopNetworkFolderRoot] so concurrent profile removal or retargeting can never commit an orphan root (INV-5D-04).
     */
    suspend fun addFolderRootLocked(
        profileId: String,
        effectiveShare: String,
        cleanSub: String,
        displayName: String,
        recursive: Boolean,
        writeMutex: Mutex,
        readProfilesStrict: () -> HopStoreRead<HopNetworkProfile>,
        readRootsStrict: () -> HopStoreRead<HopNetworkFolderRoot>,
        writeRoots: (List<HopNetworkFolderRoot>) -> Unit,
        nextRootId: (List<String>) -> String,
        onCommittedRoots: (List<HopNetworkFolderRoot>) -> Unit,
        expectedEndpointFingerprint: String? = null,
    ): HopNetworkOpResult<Pair<HopNetworkFolderRoot, Boolean>> {
        val batch = addFolderRootsLocked(
            profileId, listOf(HopFolderChoice(effectiveShare, cleanSub)), displayName, recursive,
            writeMutex, readProfilesStrict, readRootsStrict, writeRoots, nextRootId, onCommittedRoots,
            expectedEndpointFingerprint, requireEnabled = false,
        )
        return when (batch) {
            is HopNetworkOpResult.Failed -> batch
            is HopNetworkOpResult.Ok -> {
                val created = batch.value.added.singleOrNull()
                HopNetworkOpResult.Ok((created ?: batch.value.existing.single()) to (created == null))
            }
        }
    }

    /** Recheck the whole selection under one ownership lock, then publish one atomic root snapshot. */
    suspend fun addFolderRootsLocked(
        profileId: String,
        folders: List<HopFolderChoice>,
        displayName: String,
        recursive: Boolean,
        writeMutex: Mutex,
        readProfilesStrict: () -> HopStoreRead<HopNetworkProfile>,
        readRootsStrict: () -> HopStoreRead<HopNetworkFolderRoot>,
        writeRoots: (List<HopNetworkFolderRoot>) -> Unit,
        nextRootId: (List<String>) -> String,
        onCommittedRoots: (List<HopNetworkFolderRoot>) -> Unit,
        expectedEndpointFingerprint: String? = null,
        requireEnabled: Boolean = true,
    ): HopNetworkOpResult<HopFolderBatch> = writeMutex.withLock {
        val liveProfiles = when (val p = readProfilesStrict()) {
            HopStoreRead.Unreadable -> return@withLock HopNetworkOpResult.Failed("store", "Could not read saved network profiles.")
            HopStoreRead.Missing -> emptyList()
            is HopStoreRead.Ready -> p.items
        }
        val profile = liveProfiles.firstOrNull { it.id == profileId }
            ?: return@withLock HopNetworkOpResult.Failed("not_found", "Connection profile no longer exists.")
        val expectedFp = expectedEndpointFingerprint?.trim().orEmpty()
        if (expectedFp.isNotEmpty() && profile.endpointFingerprint != expectedFp) {
            return@withLock HopNetworkOpResult.Failed(
                "stale_profile",
                "Server settings changed since you browsed — browse again before adding this folder.",
            )
        }
        if (requireEnabled && (!profile.enabled || expectedFp.isEmpty())) {
            return@withLock HopNetworkOpResult.Failed("disconnected", "Reconnect and browse the server again.")
        }
        val chosen = folders.distinctBy { it.key }
        if (chosen.isEmpty() || folders.any { !it.valid() }) {
            return@withLock HopNetworkOpResult.Failed("entry", "Select valid folders on this server.")
        }
        if (profile.boundShare.isNotEmpty() && chosen.any { !it.share.equals(profile.boundShare, ignoreCase = true) }) {
            return@withLock HopNetworkOpResult.Failed("entry", "This server profile is scoped to share '${profile.boundShare}'.")
        }
        val current = when (val r = readRootsStrict()) {
            HopStoreRead.Unreadable -> return@withLock HopNetworkOpResult.Failed("store", "Could not read saved folder roots.")
            HopStoreRead.Missing -> mutableListOf()
            is HopStoreRead.Ready -> r.items.toMutableList()
        }
        val byPath = current.filter { it.profileId == profileId }.associateBy { it.canonicalRootPath }
        val existing = chosen.mapNotNull { byPath[it.key] }
        val fresh = chosen.filterNot { it.key in byPath }
        if (current.size + fresh.size > HopNetworkRootStore.MAX_ROOTS) {
            return@withLock HopNetworkOpResult.Failed("full", "Room for ${HopNetworkRootStore.MAX_ROOTS - current.size} more folders. Nothing added.")
        }
        val added = fresh.map { item ->
            val tail = item.subfolder.substringAfterLast('/').ifEmpty { item.share }
            HopNetworkFolderRoot(
                id = nextRootId(current.map { it.id }),
                profileId = profileId,
                displayName = displayName.trim().ifEmpty { "${profile.displayName} · $tail" }.take(120),
                share = item.share,
                subfolder = item.subfolder,
                recursive = recursive,
            ).also { current.add(it) }
        }
        if (added.isNotEmpty()) {
            try {
                writeRoots(current)
            } catch (_: Exception) {
                return@withLock HopNetworkOpResult.Failed("store", "Could not save the selected folders. Try again.")
            }
            onCommittedRoots(current)
        }
        HopNetworkOpResult.Ok(HopFolderBatch(added, existing))
    }

    /** Outcome of startup/manual orphan-root reconciliation after a split-store interruption (INV-FA-10). */
    data class OrphanReconciliationResult(
        val prunedOrphans: List<HopNetworkFolderRoot>,
        val remainingOrphans: List<HopNetworkFolderRoot>,
        val writeFailed: Boolean = false,
    )

    /**
     * Reconciles orphaned folder roots whose parent profile no longer exists (e.g. after a split-store crash or
     * double write failure, INV-FA-10). Never prunes when either store is unreadable (fail-closed); when pruning write
     * fails, surfaces remaining orphans so handheld and Local Hub UIs expose explicit removal actions.
     */
    suspend fun reconcileOrphanRoots(
        writeMutex: Mutex,
        readProfilesStrict: () -> HopStoreRead<HopNetworkProfile>,
        readRootsStrict: () -> HopStoreRead<HopNetworkFolderRoot>,
        writeRoots: (List<HopNetworkFolderRoot>) -> Unit,
        onCommittedRoots: (List<HopNetworkFolderRoot>) -> Unit,
    ): OrphanReconciliationResult = writeMutex.withLock {
        val liveProfileIds = when (val p = readProfilesStrict()) {
            HopStoreRead.Unreadable -> return@withLock OrphanReconciliationResult(emptyList(), emptyList())
            HopStoreRead.Missing -> emptySet()
            is HopStoreRead.Ready -> p.items.mapTo(HashSet()) { it.id }
        }
        val roots = when (val r = readRootsStrict()) {
            HopStoreRead.Unreadable, HopStoreRead.Missing -> return@withLock OrphanReconciliationResult(emptyList(), emptyList())
            is HopStoreRead.Ready -> r.items
        }
        val (valid, orphans) = roots.partition { it.profileId in liveProfileIds }
        if (orphans.isEmpty()) return@withLock OrphanReconciliationResult(emptyList(), emptyList())
        return@withLock try {
            writeRoots(valid)
            onCommittedRoots(valid)
            OrphanReconciliationResult(prunedOrphans = orphans, remainingOrphans = emptyList(), writeFailed = false)
        } catch (_: Exception) {
            OrphanReconciliationResult(prunedOrphans = emptyList(), remainingOrphans = orphans, writeFailed = true)
        }
    }

    /**
     * Atomic compare-and-retire for a shared SMB login (INV-FA-08, INV-FA-09, INV-5D-03): acquires the shared
     * [ownershipLock] (preventing concurrent Game Library folder registration on the same share), re-reads current
     * profiles, checks active in-flight reservations, requires authoritative [GameLibraryShareUsage.UNUSED], and
     * treats unreadable or retiring share registries as [HopCredentialRemovalOutcome.UNKNOWN_RETAINED].
     */
    suspend fun retireShareIfUnowned(
        shareId: String,
        writeMutex: Mutex,
        readProfilesStrict: () -> HopStoreRead<HopNetworkProfile>,
        isShareReserved: (String) -> Boolean,
        checkGameLibraryUsage: suspend (String) -> GameLibraryShareUsage,
        sharePresence: (String) -> SmbShares.SharePresence,
        forgetShareFromVault: suspend (String) -> SmbShares.Forgetting,
        ownershipLock: Mutex? = null,
    ): HopCredentialRemovalOutcome {
        suspend fun runUnderWriteLock(): HopCredentialRemovalOutcome = writeMutex.withLock {
            val currentProfiles = when (val read = readProfilesStrict()) {
                HopStoreRead.Unreadable -> return@withLock HopCredentialRemovalOutcome.UNKNOWN_RETAINED
                HopStoreRead.Missing -> emptyList()
                is HopStoreRead.Ready -> read.items
            }
            retireShareLocked(
                shareId = shareId,
                currentProfiles = currentProfiles,
                isShareReserved = isShareReserved,
                checkGameLibraryUsage = checkGameLibraryUsage,
                sharePresence = sharePresence,
                forgetShareFromVault = forgetShareFromVault,
            )
        }
        return if (ownershipLock != null) ownershipLock.withLock { runUnderWriteLock() } else runUnderWriteLock()
    }

    private suspend fun retireShareLocked(
        shareId: String,
        currentProfiles: List<HopNetworkProfile>,
        isShareReserved: (String) -> Boolean,
        checkGameLibraryUsage: suspend (String) -> GameLibraryShareUsage,
        sharePresence: (String) -> SmbShares.SharePresence,
        forgetShareFromVault: suspend (String) -> SmbShares.Forgetting,
    ): HopCredentialRemovalOutcome {
        if (currentProfiles.any { it.smbShareId == shareId } || isShareReserved(shareId)) {
            return HopCredentialRemovalOutcome.RETAINED_BY_OTHER_PROFILE
        }
        return when (checkGameLibraryUsage(shareId)) {
            GameLibraryShareUsage.USED -> HopCredentialRemovalOutcome.RETAINED_BY_GAME_LIBRARY
            GameLibraryShareUsage.UNKNOWN -> HopCredentialRemovalOutcome.UNKNOWN_RETAINED
            GameLibraryShareUsage.UNUSED -> when (sharePresence(shareId)) {
                SmbShares.SharePresence.ABSENT -> HopCredentialRemovalOutcome.ALREADY_ABSENT
                SmbShares.SharePresence.UNREADABLE,
                SmbShares.SharePresence.RETIRING,
                -> HopCredentialRemovalOutcome.UNKNOWN_RETAINED
                SmbShares.SharePresence.PRESENT -> when (forgetShareFromVault(shareId)) {
                    SmbShares.Forgetting.FORGOTTEN -> HopCredentialRemovalOutcome.CLEARED
                    SmbShares.Forgetting.NOT_FORGOTTEN,
                    SmbShares.Forgetting.UNCONFIRMED,
                    -> HopCredentialRemovalOutcome.CLEAR_FAILED_RETAINED
                }
            }
        }
    }
}

/**
 * Single authoritative Network Music Library Manager shared by ALL three UI access points (`INV-HOP-NET-008`):
 * 1. Settings → The Hop → Network Libraries
 * 2. Local Hub PC Configuration Webpage (`TransferServer`)
 * 3. The Hop's compact vintage hi-fi Network Library dialog.
 *
 * Separates authenticated [HopNetworkProfile]s from independently selectable [HopNetworkFolderRoot]s,
 * strictly reuses [SmbShares] & `core/security` Vault (`INV-HOP-NET-001`, `INV-HOP-NET-002`, `INV-HOP-NET-010`),
 * prevents duplicate indexing across overlapping folders, and rescans only affected roots.
 */
internal class HopNetworkLibraryManager private constructor(context: Context) {
    private val app = context.applicationContext
    private val profileStore = HopNetworkProfileStore(app)
    private val rootStore = HopNetworkRootStore(app)
    val mediumStore = HopAlbumMediumStore(app)
    private val scanner = HopNetworkScanner(app)
    private val writeMutex = Mutex()
    private val inFlightLock = Any()
    private val inFlightShareCounts = HashMap<String, Int>()
    private val bgScope = CoroutineScope(SupervisorJob() + HopBackground.scan)
    private val scanJobs = HashMap<String, Job>()
    private var scanEpoch = 0L
    private val random = SecureRandom()

    private val _profiles = MutableStateFlow(profileStore.readAll())
    val profilesFlow: StateFlow<List<HopNetworkProfile>> = _profiles.asStateFlow()

    private val _roots = MutableStateFlow(rootStore.readAll())
    val rootsFlow: StateFlow<List<HopNetworkFolderRoot>> = _roots.asStateFlow()

    private val _availability = MutableStateFlow<Map<String, HopLibraryAvailability>>(
        _profiles.value.associate { it.id to if (it.enabled) HopLibraryAvailability.UNKNOWN else HopLibraryAvailability.DISCONNECTED },
    )
    val availabilityFlow: StateFlow<Map<String, HopLibraryAvailability>> = _availability.asStateFlow()

    private val _scanProgress = MutableStateFlow<Map<String, HopNetworkScanProgress>>(emptyMap())
    val scanProgressFlow: StateFlow<Map<String, HopNetworkScanProgress>> = _scanProgress.asStateFlow()

    init {
        bgScope.launch {
            val reconciled = HopOwnershipTransitionCoordinator.reconcileOrphanRoots(
                writeMutex = writeMutex,
                readProfilesStrict = { profileStore.readStrict() },
                readRootsStrict = { rootStore.readStrict() },
                writeRoots = { rootStore.writeAll(it) },
                onCommittedRoots = { _roots.value = it },
            )
            if (reconciled.prunedOrphans.isNotEmpty()) {
                reconciled.prunedOrphans.forEach { orphan ->
                    runCatching { scanner.deleteCache(orphan.id) }
                }
                bumpIndexVersion()
            }
        }
    }

    private val _indexVersion = MutableStateFlow(0L)
    val indexVersionFlow: StateFlow<Long> = _indexVersion.asStateFlow()

    fun profiles(): List<HopNetworkProfile> = _profiles.value
    fun roots(): List<HopNetworkFolderRoot> = _roots.value
    fun rootsForProfile(profileId: String): List<HopNetworkFolderRoot> = _roots.value.filter { it.profileId == profileId }
    fun findProfile(id: String): HopNetworkProfile? = _profiles.value.firstOrNull { it.id == id }
    fun findRoot(id: String): HopNetworkFolderRoot? = _roots.value.firstOrNull { it.id == id }

    private fun reserveShare(shareId: String) {
        synchronized(inFlightLock) {
            inFlightShareCounts[shareId] = (inFlightShareCounts[shareId] ?: 0) + 1
        }
    }

    private fun unreserveShare(shareId: String) {
        synchronized(inFlightLock) {
            val cur = inFlightShareCounts[shareId] ?: return
            if (cur <= 1) inFlightShareCounts.remove(shareId) else inFlightShareCounts[shareId] = cur - 1
        }
    }

    private fun reservedShareSnapshot(): Set<String> = synchronized(inFlightLock) { inFlightShareCounts.keys.toSet() }

    /**
     * Conservative, mutex-serialized shared-credential ownership check for Game Library `Forget` (`R08`, `INV-GB-19`, `INV-HOP-NET-001`).
     * Strictly distinguishes `Missing` (safe) from `Unreadable` (blocked!) and blocks removal while an in-flight
     * Hop registration has reserved [smbShareId].
     */
    suspend fun <T> withVerifiedShareUnusedByHop(
        smbShareId: String,
        onAllowed: suspend () -> T,
    ): HopShareOwnershipGateResult<T> = HopShareOwnershipGuard.guardRemoval(
        smbShareId = smbShareId,
        writeMutex = writeMutex,
        readProfilesStrict = { profileStore.readStrict() },
        inFlightReservedShares = ::reservedShareSnapshot,
        onAllowed = onAllowed,
    )

    /** Tests SMB 3.1.1 authentication & listing without persisting anything (`INV-HOP-NET-003`). */
    suspend fun testConnection(
        hostInput: String,
        shareInput: String,
        subfolderInput: String,
        user: String,
        domain: String,
        password: String,
    ): HopNetworkOpResult<List<String>> = withContext(Dispatchers.IO) {
        val parsed = HopNetworkPaths.parseInput(hostInput, shareInput, subfolderInput)
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Enter a valid host, IP, or UNC path without '..'.")
        val pathArg = listOf(parsed.share, parsed.subfolder).filter { it.isNotEmpty() }.joinToString("/")
        SmbShares.get(app).browse(parsed.host, pathArg, user, domain, password).fold(
            onSuccess = { folders -> HopNetworkOpResult.Ok(folders) },
            onFailure = { failure -> refusalToOpFailure(failure) },
        )
    }

    /** Authenticated share/folder browsing before saving (nothing kept until Save). */
    suspend fun browseUnregistered(
        hostInput: String,
        pathInput: String,
        user: String,
        domain: String,
        password: String,
    ): HopNetworkOpResult<List<String>> = withContext(Dispatchers.IO) {
        val parsed = HopNetworkPaths.parseInput(hostInput, pathInput, "")
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Invalid server address or folder path.")
        val pathArg = listOf(parsed.share, parsed.subfolder).filter { it.isNotEmpty() }.joinToString("/")
        SmbShares.get(app).browse(parsed.host, pathArg, user, domain, password).fold(
            onSuccess = { folders -> HopNetworkOpResult.Ok(folders) },
            onFailure = { failure -> refusalToOpFailure(failure) },
        )
    }

    /**
     * Authenticated share/folder browsing on an already-saved [HopNetworkProfile] using its Vault credential
     * (ZERO password re-entry!). With [share] empty on a whole-server profile, lists available SMB shares.
     */
    suspend fun browseProfile(
        profileId: String,
        share: String = "",
        relativeSubfolder: String = "",
    ): HopNetworkOpResult<List<String>> = withContext(Dispatchers.IO) {
        val profile = findProfile(profileId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Connection profile not found.")
        if (!profile.enabled) {
            return@withContext HopNetworkOpResult.Failed("disconnected", "${profile.displayName} is disconnected. Reconnect it first.")
        }
        val cleanShare = if (share.trim().isEmpty()) {
            ""
        } else {
            HopNetworkPaths.sanitizeShareName(share)
                ?: return@withContext HopNetworkOpResult.Failed("entry", "Invalid SMB share name.")
        }
        if (profile.boundShare.isNotEmpty() && cleanShare.isNotEmpty() &&
            !cleanShare.equals(profile.boundShare, ignoreCase = true)
        ) {
            return@withContext HopNetworkOpResult.Failed("entry", "This server profile is scoped to share '${profile.boundShare}'.")
        }
        val cleanSub = HopNetworkPaths.sanitizeSubfolder(relativeSubfolder)
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Invalid folder path.")
        val shares = SmbShares.get(app)
        val smb = shares.all().firstOrNull { it.id == profile.smbShareId }
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Server credential not found in vault.")
        val targetPath = when {
            smb.share.isEmpty() -> listOf(cleanShare, cleanSub).filter { it.isNotEmpty() }.joinToString("/")
            else -> cleanSub
        }
        try {
            val dirs = shares.list(profile.smbShareId, targetPath, null)
                .filter { it.directory }
                .map { it.name }
                .sortedBy { it.lowercase(Locale.ROOT) }
            setAvailability(profile.id, HopLibraryAvailability.ONLINE)
            HopNetworkOpResult.Ok(dirs)
        } catch (_: Exception) {
            setAvailability(profile.id, HopLibraryAvailability.UNAVAILABLE)
            HopNetworkOpResult.Failed("unreachable", "Could not browse ${profile.displayName}: source is unavailable.")
        }
    }

    /**
     * Authenticates a server connection profile with SMB 3.1.1, stores credentials exclusively in the Vault
     * via [SmbShares], and optionally attaches an initial music folder root & starts its scan.
     */
    suspend fun saveProfile(
        displayName: String,
        hostInput: String,
        shareInput: String = "",
        subfolderInput: String = "",
        user: String,
        domain: String,
        password: String,
        sourceKind: HopSourceKind = HopSourceKind.NAS,
        existingProfileId: String? = null,
        addInitialRoot: Boolean = true,
        triggerScan: Boolean = true,
    ): HopNetworkOpResult<HopSavedProfileReceipt> = withContext(Dispatchers.IO) {
        val parsed = HopNetworkPaths.parseInput(hostInput, shareInput, subfolderInput)
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Enter a valid server/IP or UNC path.")
        // Fail-closed pre-check BEFORE touching Vault so we never orphan credentials on full/unreadable store!
        val preCheck = writeMutex.withLock {
            val pFail = when (val r = profileStore.readStrict()) {
                HopStoreRead.Unreadable -> HopNetworkOpResult.Failed("store", "Could not read saved network profiles; nothing was changed.")
                HopStoreRead.Missing -> null
                is HopStoreRead.Ready -> {
                    val willUpdate = existingProfileId != null && r.items.any { it.id == existingProfileId } ||
                        r.items.any { it.host.equals(parsed.host, ignoreCase = true) && it.user.equals(user.trim(), ignoreCase = true) }
                    if (!willUpdate && r.items.size >= HopNetworkProfileStore.MAX_PROFILES) {
                        HopNetworkOpResult.Failed("full", "Maximum ${HopNetworkProfileStore.MAX_PROFILES} profiles saved.")
                    } else null
                }
            }
            if (pFail != null) return@withLock pFail
            if (addInitialRoot && parsed.share.isNotEmpty()) {
                when (val rr = rootStore.readStrict()) {
                    HopStoreRead.Unreadable -> HopNetworkOpResult.Failed("store", "Could not read saved folder roots; nothing was changed.")
                    HopStoreRead.Missing -> null
                    is HopStoreRead.Ready -> if (rr.items.size >= HopNetworkRootStore.MAX_ROOTS) {
                        HopNetworkOpResult.Failed("full", "Maximum ${HopNetworkRootStore.MAX_ROOTS} folder roots reached.")
                    } else null
                }
            } else null
        }
        if (preCheck != null) return@withContext preCheck

        val shares = SmbShares.get(app)
        val priorShareIds = shares.all().map { it.id }.toSet()
        // Prefer whole-server registration so multiple shares on one NAS share one Vault entry; fall back to share-scoped if needed.
        val wholeServerRes = shares.add(parsed.host, "", user, domain, password)
        val added = wholeServerRes.getOrElse {
            if (parsed.share.isEmpty()) return@withContext refusalToOpFailure(it)
            shares.add(parsed.host, parsed.share, user, domain, password).getOrElse { shareErr ->
                return@withContext refusalToOpFailure(shareErr)
            }
        }
        val wasBrandNewShare = added.share.id !in priorShareIds
        var retiredOldShareId: String? = null
        var profileChangedTarget = false
        reserveShare(added.share.id)
        val profileResult: HopNetworkOpResult<HopNetworkProfile> = try {
            writeMutex.withLock {
                // Revalidate share liveness INSIDE writeMutex (`INV-GB-19`, `INV-FA-09`): never publish to a dead/unreadable share!
                if (shares.presence(added.share.id) != SmbShares.SharePresence.PRESENT) {
                    return@withLock HopNetworkOpResult.Failed(
                        "share_gone",
                        "Server sign-in was removed before save completed; please retry saving.",
                    )
                }
                val current = when (val r = profileStore.readStrict()) {
                    HopStoreRead.Unreadable -> return@withLock HopNetworkOpResult.Failed("store", "Could not read saved network profiles.")
                    HopStoreRead.Missing -> mutableListOf()
                    is HopStoreRead.Ready -> r.items.toMutableList()
                }
                val prev = existingProfileId?.let { id -> current.firstOrNull { it.id == id } }
                    ?: current.firstOrNull {
                        it.host.equals(added.share.host, ignoreCase = true) &&
                            it.port == added.share.port &&
                            it.user.equals(added.share.user, ignoreCase = true) &&
                            it.boundShare.equals(added.share.share, ignoreCase = true)
                    }
                if (prev == null && current.size >= HopNetworkProfileStore.MAX_PROFILES) {
                    return@withLock HopNetworkOpResult.Failed("full", "Maximum ${HopNetworkProfileStore.MAX_PROFILES} profiles saved.")
                }
                val friendly = displayName.trim().ifEmpty { added.share.host }.take(120)
                val rec = HopNetworkProfile(
                    id = prev?.id ?: nextId("prof", current.map { it.id }),
                    smbShareId = added.share.id,
                    displayName = friendly,
                    host = added.share.host,
                    port = added.share.port,
                    boundShare = added.share.share,
                    domain = added.share.domain,
                    user = added.share.user,
                    sourceKind = sourceKind,
                    enabled = true,
                )
                profileChangedTarget = prev != null && (
                    prev.smbShareId != rec.smbShareId ||
                        !prev.host.equals(rec.host, ignoreCase = true) ||
                        prev.port != rec.port ||
                        prev.sourceKind != rec.sourceKind
                    )
                current.removeAll { it.id == rec.id }
                current.add(rec)
                try {
                    profileStore.writeAll(current)
                } catch (_: Exception) {
                    return@withLock HopNetworkOpResult.Failed("store", "Could not persist network profile.")
                }
                _profiles.value = current
                if (prev != null && prev.smbShareId != rec.smbShareId && current.none { it.smbShareId == prev.smbShareId }) {
                    retiredOldShareId = prev.smbShareId
                }
                HopNetworkOpResult.Ok(rec)
            }
        } finally {
            unreserveShare(added.share.id)
        }
        val profile = when (profileResult) {
            is HopNetworkOpResult.Ok -> profileResult.value
            is HopNetworkOpResult.Failed -> {
                if (wasBrandNewShare) {
                    // INV-FA-08: atomic compare-and-retire checks current profiles, reservations, and strict game usage.
                    retireShareAtomically(shares, added.share.id)
                }
                return@withContext profileResult
            }
        }
        retiredOldShareId?.let { oldId ->
            // INV-FA-08: atomic compare-and-retire prevents forgetting a share concurrently acquired by another profile.
            retireShareAtomically(shares, oldId)
        }
        if (profileChangedTarget) {
            val childRoots = rootsForProfile(profile.id)
            childRoots.forEach { child ->
                cancelAndJoinScan(child.id)
                scanner.deleteCache(child.id)
                if (triggerScan && child.enabled) startRescanRoot(child.id, fresh = true)
            }
            bumpIndexVersion()
        }
        setAvailability(profile.id, HopLibraryAvailability.ONLINE)
        val initialReceipt = if (addInitialRoot && parsed.share.isNotEmpty()) {
            when (val rootRes = addFolderRoot(profile.id, parsed.share, parsed.subfolder, displayName = "", recursive = true, triggerScan = triggerScan)) {
                is HopNetworkOpResult.Ok -> rootRes.value
                is HopNetworkOpResult.Failed -> return@withContext rootRes
            }
        } else null
        HopNetworkOpResult.Ok(
            HopSavedProfileReceipt(
                profile = profile,
                initialRoot = initialReceipt?.root,
                scanAdmission = initialReceipt?.scanAdmission ?: HopScanAdmission.NOT_REQUESTED,
            ),
        )
    }

    /** Edits a profile's display name, source kind, or enabled flag without re-entering credentials. */
    suspend fun updateProfile(
        profileId: String,
        displayName: String? = null,
        sourceKind: HopSourceKind? = null,
        enabled: Boolean? = null,
    ): HopNetworkOpResult<HopNetworkProfile> = withContext(Dispatchers.IO) {
        var shouldDisconnectShareId: String? = null
        var wasDisabledNowEnabled = false
        var sourceKindChanged = false
        val updateResult = writeMutex.withLock {
            val current = when (val r = profileStore.readStrict()) {
                HopStoreRead.Unreadable -> return@withLock HopNetworkOpResult.Failed("store", "Could not read saved network profiles.")
                HopStoreRead.Missing -> return@withLock HopNetworkOpResult.Failed("not_found", "Profile not found.")
                is HopStoreRead.Ready -> r.items.toMutableList()
            }
            val idx = current.indexOfFirst { it.id == profileId }
            if (idx < 0) return@withLock HopNetworkOpResult.Failed("not_found", "Profile not found.")
            val old = current[idx]
            val updated = old.copy(
                displayName = displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: old.displayName,
                sourceKind = sourceKind ?: old.sourceKind,
                enabled = enabled ?: old.enabled,
            )
            current[idx] = updated
            try {
                profileStore.writeAll(current)
            } catch (_: Exception) {
                return@withLock HopNetworkOpResult.Failed("store", "Could not save profile changes.")
            }
            _profiles.value = current
            if (!updated.enabled && current.none { it.id != profileId && it.enabled && it.smbShareId == updated.smbShareId }) {
                shouldDisconnectShareId = updated.smbShareId
            }
            wasDisabledNowEnabled = !old.enabled && updated.enabled
            sourceKindChanged = old.sourceKind != updated.sourceKind
            HopNetworkOpResult.Ok(updated)
        }
        val updated = when (updateResult) {
            is HopNetworkOpResult.Ok -> updateResult.value
            is HopNetworkOpResult.Failed -> return@withContext updateResult
        }
        if (sourceKindChanged) {
            runCatching { scanner.db.updateProfileSourceKind(updated.id, updated.sourceKind) }
        }
        if (!updated.enabled) {
            rootsForProfile(profileId).forEach { cancelScan(it.id) }
            shouldDisconnectShareId?.let { shareId ->
                if (checkGameLibraryShareUsage(shareId) == GameLibraryShareUsage.UNUSED) {
                    runCatching { SmbShares.get(app).disconnect(shareId) }
                }
            }
            setAvailability(profileId, HopLibraryAvailability.DISCONNECTED)
        } else if (wasDisabledNowEnabled) {
            setAvailability(profileId, HopLibraryAvailability.UNKNOWN)
        }
        bumpIndexVersion()
        HopNetworkOpResult.Ok(updated)
    }

    /** Disconnects a profile cleanly without deleting cached metadata or favorites (`INV-HOP-NET-004`). */
    suspend fun disconnectProfile(profileId: String): HopNetworkOpResult<HopNetworkProfile> =
        updateProfile(profileId = profileId, enabled = false)

    /** Re-enables a disconnected profile, probes reachability, and restores access cleanly. */
    suspend fun reconnectProfile(profileId: String): HopNetworkOpResult<HopNetworkProfile> = withContext(Dispatchers.IO) {
        val res = updateProfile(profileId = profileId, enabled = true)
        if (res is HopNetworkOpResult.Ok) checkProfileReachable(profileId)
        res
    }

    /**
     * Checks whether GoldenAge Retro's Game Library currently references [smbShareId] (`INV-HOP-NET-012`, `INV-GB-15`, `INV-FA-07`).
     * Uses strict folder reading (`foldersStrict()`) so a failed DB read returns [GameLibraryShareUsage.UNKNOWN] rather
     * than an empty list that would falsely authorize credential retirement.
     */
    private suspend fun checkGameLibraryShareUsage(smbShareId: String): GameLibraryShareUsage = try {
        val expectedAuthority = "${app.packageName}.ownedfolders"
        val folders = LibraryFolderSelection.open(app).foldersStrict() ?: return GameLibraryShareUsage.UNKNOWN
        val used = folders.any { folder ->
            SmbShares.isTreeLocationOwnedByShare(
                location = folder.location,
                shareId = smbShareId,
                expectedAuthority = expectedAuthority,
            )
        }
        if (used) GameLibraryShareUsage.USED else GameLibraryShareUsage.UNUSED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        GameLibraryShareUsage.UNKNOWN
    }

    private suspend fun retireShareAtomically(shares: SmbShares, shareId: String): HopCredentialRemovalOutcome =
        HopOwnershipTransitionCoordinator.retireShareIfUnowned(
            shareId = shareId,
            writeMutex = writeMutex,
            readProfilesStrict = { profileStore.readStrict() },
            isShareReserved = { sid -> sid in reservedShareSnapshot() },
            checkGameLibraryUsage = { checkGameLibraryShareUsage(it) },
            sharePresence = { sid -> shares.presence(sid) },
            forgetShareFromVault = { sid -> shares.forgetting(sid) },
            ownershipLock = shares.ownershipMutex,
        )

    /**
     * Removes a connection profile via [HopOwnershipTransitionCoordinator] (`INV-GB-15`, `INV-GB-19`, `INV-HOP-NET-012`, `INV-FA-08`, `INV-FA-09`, `INV-5D-03`),
     * acquiring the shared SMB share ownership lock before credential retirement so concurrent Game Library folder
     * registration cannot lose access to the share.
     */
    suspend fun removeProfile(
        profileId: String,
        forgetCredentials: Boolean = true,
    ): HopNetworkOpResult<HopProfileRemovalReceipt> = withContext(Dispatchers.IO) {
        val shares = SmbShares.get(app)
        val removalOutcome = shares.withShareOwnershipLock {
            HopOwnershipTransitionCoordinator.removeProfileRecoverably(
                profileId = profileId,
                forgetCredentials = forgetCredentials,
                writeMutex = writeMutex,
                readProfilesStrict = { profileStore.readStrict() },
                readRootsStrict = { rootStore.readStrict() },
                writeProfiles = { profileStore.writeAll(it) },
                writeRoots = { rootStore.writeAll(it) },
                checkGameLibraryUsage = { checkGameLibraryShareUsage(it) },
                isShareReserved = { sid -> sid in reservedShareSnapshot() },
                sharePresence = { sid -> shares.presence(sid) },
                forgetShareFromVault = { sid -> shares.forgetting(sid) },
                onCommittedInMemory = { nextProfiles, nextRoots ->
                    _roots.value = nextRoots
                    _profiles.value = nextProfiles
                },
            )
        }
        val (receipt, removedRoots) = when (removalOutcome) {
            is HopNetworkOpResult.Ok -> removalOutcome.value
            is HopNetworkOpResult.Failed -> return@withContext removalOutcome
        }
        removedRoots.forEach {
            cancelAndJoinScan(it.id)
            scanner.deleteCache(it.id)
            _scanProgress.update { m -> m - it.id }
        }
        _availability.update { m -> m - receipt.profileId }
        bumpIndexVersion()
        HopNetworkOpResult.Ok(receipt)
    }

    /**
     * Adds an independent music library folder root to an existing authenticated [HopNetworkProfile]
     * without re-entering credentials, re-verifying parent profile existence and scope inside [writeMutex] (`INV-GB-16`, `INV-5D-04`).
     */
    suspend fun addFolderRoot(
        profileId: String,
        share: String,
        subfolder: String = "",
        displayName: String = "",
        recursive: Boolean = true,
        triggerScan: Boolean = true,
        expectedEndpointFingerprint: String? = null,
    ): HopNetworkOpResult<HopFolderRootAddReceipt> = withContext(Dispatchers.IO) {
        val initialProfile = findProfile(profileId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Connection profile not found.")
        val rawShare = share.trim().ifEmpty { initialProfile.boundShare }
        val effectiveShare = HopNetworkPaths.sanitizeShareName(rawShare)
            ?: return@withContext HopNetworkOpResult.Failed("noshare", "Choose a valid SMB share name.")
        val cleanSub = HopNetworkPaths.sanitizeSubfolder(subfolder)
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Invalid subfolder path.")
        val added = HopOwnershipTransitionCoordinator.addFolderRootLocked(
            profileId = profileId,
            effectiveShare = effectiveShare,
            cleanSub = cleanSub,
            displayName = displayName,
            recursive = recursive,
            writeMutex = writeMutex,
            readProfilesStrict = { profileStore.readStrict() },
            readRootsStrict = { rootStore.readStrict() },
            writeRoots = { rootStore.writeAll(it) },
            nextRootId = { existingIds -> nextId("root", existingIds) },
            onCommittedRoots = { _roots.value = it },
            expectedEndpointFingerprint = expectedEndpointFingerprint,
        )
        val (root, alreadyExisted) = when (added) {
            is HopNetworkOpResult.Ok -> added.value
            is HopNetworkOpResult.Failed -> return@withContext added
        }
        bumpIndexVersion()
        val admission = if (triggerScan) startRescanRoot(root.id) else HopScanAdmission.NOT_REQUESTED
        HopNetworkOpResult.Ok(HopFolderRootAddReceipt(root, admission, alreadyExisted))
    }

    /** Enables, disables, renames, or toggles recursion on ONE folder root without touching other roots or credentials. */
    suspend fun addSelectedFolders(
        profile: HopNetworkProfile,
        selection: HopFolderSelection,
    ): HopNetworkOpResult<String> {
        val epoch = synchronized(scanJobs) { scanEpoch }
        return withContext(HopBackground.scan) {
            val saved = HopOwnershipTransitionCoordinator.addFolderRootsLocked(
                profile.id, selection.folders, displayName = "", recursive = true,
                writeMutex = writeMutex,
                readProfilesStrict = { profileStore.readStrict() },
                readRootsStrict = { rootStore.readStrict() },
                writeRoots = { rootStore.writeAll(it) },
                nextRootId = { nextId("root", it) },
                onCommittedRoots = { _roots.value = it },
                expectedEndpointFingerprint = profile.endpointFingerprint,
            )
            when (saved) {
                is HopNetworkOpResult.Failed -> saved
                is HopNetworkOpResult.Ok -> {
                    val batch = saved.value
                    if (batch.added.isNotEmpty()) bumpIndexVersion()
                    // An exit while committing may leave saved folders, never a new background scan.
                    val queued = batch.added.count { root ->
                        synchronized(scanJobs) {
                            epoch == scanEpoch && isActive && startRescanRoot(root.id) == HopScanAdmission.STARTED
                        }
                    }
                    HopNetworkOpResult.Ok(batch.message(queued))
                }
            }
        }
    }

    suspend fun updateFolderRoot(
        rootId: String,
        displayName: String? = null,
        enabled: Boolean? = null,
        recursive: Boolean? = null,
    ): HopNetworkOpResult<HopNetworkFolderRoot> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val current = when (val r = rootStore.readStrict()) {
                HopStoreRead.Unreadable -> return@withContext HopNetworkOpResult.Failed("store", "Could not read saved folder roots.")
                HopStoreRead.Missing -> return@withContext HopNetworkOpResult.Failed("not_found", "Folder root not found.")
                is HopStoreRead.Ready -> r.items.toMutableList()
            }
            val idx = current.indexOfFirst { it.id == rootId }
            if (idx < 0) return@withContext HopNetworkOpResult.Failed("not_found", "Folder root not found.")
            val old = current[idx]
            val updated = old.copy(
                displayName = displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: old.displayName,
                enabled = enabled ?: old.enabled,
                recursive = recursive ?: old.recursive,
            )
            current[idx] = updated
            try {
                rootStore.writeAll(current)
            } catch (_: Exception) {
                return@withContext HopNetworkOpResult.Failed("store", "Could not save folder root update.")
            }
            _roots.value = current
            if (!updated.enabled) cancelScan(rootId)
            bumpIndexVersion()
            HopNetworkOpResult.Ok(updated)
        }
    }

    /**
     * Removes ONE folder root from the library: removes ONLY its library index reference and cache
     * (NEVER modifies or deletes physical files on the NAS/PC, and keeps the server profile & Vault intact!).
     */
    suspend fun removeFolderRoot(rootId: String): HopNetworkOpResult<Boolean> = withContext(Dispatchers.IO) {
        val removed = writeMutex.withLock {
            val current = when (val r = rootStore.readStrict()) {
                HopStoreRead.Unreadable -> return@withContext HopNetworkOpResult.Failed("store", "Could not read saved folder roots.")
                HopStoreRead.Missing -> return@withContext HopNetworkOpResult.Failed("not_found", "Folder root not found.")
                is HopStoreRead.Ready -> r.items.toMutableList()
            }
            val target = current.firstOrNull { it.id == rootId }
                ?: return@withContext HopNetworkOpResult.Failed("not_found", "Folder root not found.")
            current.removeAll { it.id == rootId }
            try {
                rootStore.writeAll(current)
            } catch (_: Exception) {
                return@withContext HopNetworkOpResult.Failed("store", "Could not save folder root removal.")
            }
            _roots.value = current
            target
        }
        // Cancel & join AFTER removing from `_roots` so no concurrent `startRescanRoot` can restart for `rootId`!
        cancelAndJoinScan(removed.id)
        scanner.deleteCache(removed.id)
        _scanProgress.update { m -> m - removed.id }
        bumpIndexVersion()
        HopNetworkOpResult.Ok(true)
    }

    /** Non-blocking reachability probe for a profile (`INV-HOP-NET-004`). */
    suspend fun checkProfileReachable(profileId: String): Boolean = withContext(Dispatchers.IO) {
        val profile = findProfile(profileId) ?: return@withContext false
        val prevState = _availability.value[profile.id]
        if (!profile.enabled) {
            if (findProfile(profileId) != null) setAvailability(profile.id, HopLibraryAvailability.DISCONNECTED)
            if (prevState != HopLibraryAvailability.DISCONNECTED) bumpIndexVersion()
            return@withContext false
        }
        val shares = SmbShares.get(app)
        if (shares.all().none { it.id == profile.smbShareId }) {
            if (findProfile(profileId) != null) setAvailability(profile.id, HopLibraryAvailability.UNAVAILABLE)
            if (prevState != HopLibraryAvailability.UNAVAILABLE) bumpIndexVersion()
            return@withContext false
        }
        val probePath = rootsForProfile(profileId).firstOrNull()?.let { r ->
            if (profile.boundShare.isEmpty()) listOf(r.share, r.subfolder).filter { it.isNotEmpty() }.joinToString("/")
            else r.subfolder
        }.orEmpty()
        val ok = runCatching { shares.answers(profile.smbShareId, probePath) }.getOrDefault(false)
        if (findProfile(profileId) == null) return@withContext false
        val nextState = if (ok) HopLibraryAvailability.ONLINE else HopLibraryAvailability.UNAVAILABLE
        setAvailability(profile.id, nextState)
        if (prevState != nextState) bumpIndexVersion()
        ok
    }

    /** Non-blocking reachability probe for ONE specific folder root (used by Discover handoff). */
    suspend fun checkRootReachable(rootId: String): Boolean = withContext(Dispatchers.IO) {
        val root = findRoot(rootId) ?: return@withContext false
        val profile = findProfile(root.profileId) ?: return@withContext false
        if (!profile.enabled || !root.enabled) return@withContext false
        val shares = SmbShares.get(app)
        if (shares.all().none { it.id == profile.smbShareId }) {
            if (findProfile(profile.id) != null) setAvailability(profile.id, HopLibraryAvailability.UNAVAILABLE)
            return@withContext false
        }
        val probePath = if (profile.boundShare.isEmpty()) {
            listOf(root.share, root.subfolder).filter { it.isNotEmpty() }.joinToString("/")
        } else {
            root.subfolder
        }
        val ok = runCatching { shares.answers(profile.smbShareId, probePath) }.getOrDefault(false)
        if (findProfile(profile.id) == null) return@withContext false
        val nextState = if (ok) HopLibraryAvailability.ONLINE else HopLibraryAvailability.UNAVAILABLE
        if (_availability.value[profile.id] != nextState) {
            setAvailability(profile.id, nextState)
            bumpIndexVersion()
        }
        ok
    }

    /** Starts an incremental background scan for ONLY [rootId], returning a truthful [HopScanAdmission] (`INV-GB-16`). */
    fun startRescanRoot(rootId: String, fresh: Boolean = false): HopScanAdmission {
        val root = findRoot(rootId) ?: return HopScanAdmission.ROOT_NOT_FOUND
        val profile = findProfile(root.profileId) ?: return HopScanAdmission.ROOT_NOT_FOUND
        if (!profile.enabled) return HopScanAdmission.PROFILE_DISABLED
        if (!root.enabled) return HopScanAdmission.ROOT_DISABLED
        val jobToStart: Job
        synchronized(scanJobs) {
            val prev = scanJobs[rootId]
            prev?.cancel()
            lateinit var created: Job
            created = bgScope.launch(start = CoroutineStart.LAZY) {
                try {
                    prev?.join()
                    ensureActive()
                    if (findRoot(rootId)?.enabled == true) {
                        rescanRootNow(rootId, ownerJob = created, fresh = fresh)
                    }
                } finally {
                    synchronized(scanJobs) {
                        if (scanJobs[rootId] === created) scanJobs.remove(rootId)
                    }
                }
            }
            scanJobs[rootId] = created
            jobToStart = created
        }
        jobToStart.start()
        return HopScanAdmission.STARTED
    }

    /** Starts incremental scans for all enabled folder roots belonging to [profileId]. */
    fun startRescanProfile(profileId: String) {
        rootsForProfile(profileId).filter { it.enabled }.forEach { startRescanRoot(it.id) }
    }

    fun setPlaybackPriority(active: Boolean) {
        scanner.playbackPriorityActive = active
    }

    /** Runs an incremental progressive scan for ONLY [rootId] on `Dispatchers.IO`. */
    suspend fun rescanRootNow(
        rootId: String,
        ownerJob: Job? = null,
        fresh: Boolean = false,
    ): HopNetworkOpResult<Int> = withContext(HopBackground.scan) {
        val root = findRoot(rootId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Folder root not found.")
        val profile = findProfile(root.profileId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Connection profile not found.")
        if (!profile.enabled || !root.enabled) {
            return@withContext HopNetworkOpResult.Failed("disconnected", "Folder or connection profile is disabled.")
        }
        fun isCurrentOwner(): Boolean {
            if (findRoot(root.id) == null) return false
            if (ownerJob == null) return true
            return synchronized(scanJobs) { scanJobs[root.id] === ownerJob }
        }
        fun publishProgress(progress: HopNetworkScanProgress) {
            if (isCurrentOwner()) setProgress(progress)
        }
        publishProgress(HopNetworkScanProgress(root.id, profile.id, running = true, message = "Connecting to ${root.displayName}..."))
        try {
            val preview = HopPreviewPacing()
            val result = scanner.scanFolderRoot(
                profile = profile,
                root = root,
                onBatchCommitted = { if (isCurrentOwner() && preview.due(android.os.SystemClock.elapsedRealtime())) bumpIndexVersion() },
                onProgress = { folders, tracks ->
                    publishProgress(
                        HopNetworkScanProgress(
                            rootId = root.id,
                            profileId = profile.id,
                            running = true,
                            foldersVisited = folders,
                            tracksFound = tracks,
                            message = "Scanning ${root.displayName}: $tracks tracks ($folders folders)",
                        ),
                    )
                },
                fresh = fresh,
            )
            when (result) {
                is HopNetworkScanResult.Success -> {
                    if (findProfile(profile.id) != null) setAvailability(profile.id, HopLibraryAvailability.ONLINE)
                    writeMutex.withLock {
                        val current = when (val r = rootStore.readStrict()) {
                            is HopStoreRead.Ready -> r.items.toMutableList()
                            else -> return@withLock
                        }
                        val idx = current.indexOfFirst { it.id == root.id }
                        if (idx >= 0) {
                            current[idx] = current[idx].copy(
                                lastScanEpochMs = System.currentTimeMillis(),
                                trackCount = result.trackCount,
                                albumCount = result.albumCount,
                                lastScanTruncated = false,
                                lastScanTruncatedReason = "",
                            )
                            runCatching { rootStore.writeAll(current) }
                            _roots.value = current
                        }
                    }
                    publishProgress(
                        HopNetworkScanProgress(
                            rootId = root.id,
                            profileId = profile.id,
                            running = false,
                            foldersVisited = result.foldersVisited,
                            tracksFound = result.trackCount,
                            message = "${result.trackCount} tracks in ${result.albumCount} albums",
                        ),
                    )
                    bumpIndexVersion()
                    HopNetworkOpResult.Ok(result.trackCount)
                }
                is HopNetworkScanResult.Partial -> {
                    // R06: Preserve lastScanEpochMs (last COMPLETE scan) while surfacing honest partial-scan state.
                    if (findProfile(profile.id) != null) setAvailability(profile.id, HopLibraryAvailability.ONLINE)
                    writeMutex.withLock {
                        val current = when (val r = rootStore.readStrict()) {
                            is HopStoreRead.Ready -> r.items.toMutableList()
                            else -> return@withLock
                        }
                        val idx = current.indexOfFirst { it.id == root.id }
                        if (idx >= 0) {
                            current[idx] = current[idx].copy(
                                trackCount = result.trackCount,
                                albumCount = result.albumCount,
                                lastScanTruncated = true,
                                lastScanTruncatedReason = result.reason,
                            )
                            runCatching { rootStore.writeAll(current) }
                            _roots.value = current
                        }
                    }
                    publishProgress(
                        HopNetworkScanProgress(
                            rootId = root.id,
                            profileId = profile.id,
                            running = false,
                            foldersVisited = result.foldersVisited,
                            tracksFound = result.trackCount,
                            message = "Partial scan (${result.trackCount} tracks, ${result.foldersVisited}/${result.maxFolders} folders) — ${result.reason}",
                            truncated = true,
                        ),
                    )
                    bumpIndexVersion()
                    HopNetworkOpResult.Ok(result.trackCount)
                }
                is HopNetworkScanResult.Unavailable -> {
                    // INV-HOP-NET-004: NEVER delete cached albums/tracks when a source is unreachable!
                    if (findProfile(profile.id) != null) setAvailability(profile.id, HopLibraryAvailability.UNAVAILABLE)
                    publishProgress(
                        HopNetworkScanProgress(
                            rootId = root.id,
                            profileId = profile.id,
                            running = false,
                            tracksFound = root.trackCount,
                            message = "Source unavailable (${result.reason}); cached library kept.",
                        ),
                    )
                    bumpIndexVersion()
                    HopNetworkOpResult.Failed("unreachable", result.reason)
                }
            }
        } catch (cancelled: CancellationException) {
            publishProgress(HopNetworkScanProgress(root.id, profile.id, running = false, message = "Scan paused (progress saved)"))
            throw cancelled
        } catch (_: Exception) {
            publishProgress(HopNetworkScanProgress(root.id, profile.id, running = false, tracksFound = root.trackCount, message = "Scan interrupted; cached library kept."))
            HopNetworkOpResult.Failed("scan_error", "Scan interrupted; cached library kept.")
        }
    }

    private suspend fun cancelAndJoinScan(rootId: String) {
        val job = synchronized(scanJobs) { scanJobs[rootId] }
        job?.cancelAndJoin()
        synchronized(scanJobs) {
            if (scanJobs[rootId] === job) scanJobs.remove(rootId)
        }
        _scanProgress.update { m ->
            val prev = m[rootId]
            if (prev?.running == true) m + (rootId to prev.copy(running = false, message = "Cancelled")) else m
        }
    }

    fun cancelScan(rootId: String) {
        synchronized(scanJobs) { scanJobs[rootId]?.cancel() }
        _scanProgress.update { m ->
            val prev = m[rootId]
            if (prev?.running == true) m + (rootId to prev.copy(running = false, message = "Cancelled")) else m
        }
    }

    /** Cancels background scans cleanly when leaving The Hop (`Section 10`). */
    fun cancelAllScans() {
        synchronized(scanJobs) {
            scanEpoch++
            scanJobs.values.forEach { it.cancel() }
        }
        _scanProgress.update { m ->
            m.mapValues { (_, p) -> if (p.running) p.copy(running = false, message = "Paused") else p }
        }
    }

    private fun activeOwnedRootIds(): Set<String> {
        val validProfileIds = _profiles.value.mapTo(HashSet()) { it.id }
        return _roots.value.filter { it.enabled && it.profileId in validProfileIds }.mapTo(HashSet()) { it.id }
    }

    /**
     * Loads a bounded album-preserving page of cached network tracks from indexed WAL SQLite (`INV-GB-12`).
     * Excludes orphaned roots whose parent profile no longer exists (INV-FA-10).
     */
    fun musicMatches(match: String, after: Long, signal: android.os.CancellationSignal): List<Pair<Long, HopTrack>> =
        scanner.db.musicMatches(activeOwnedRootIds(), availabilityBooleanMap(), match, after, signal)

    fun loadCachedNetworkTracksPage(
        filterRootIds: Set<String>? = null,
        limit: Int = HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW,
        offset: Int = 0,
    ): HopNetworkIndexDb.TrackPageResult {
        val enabledRoots = activeOwnedRootIds()
        val scopedRoots = if (filterRootIds != null) enabledRoots.intersect(filterRootIds) else enabledRoots
        if (scopedRoots.isEmpty()) return HopNetworkIndexDb.TrackPageResult(emptyList(), false, offset, 0)
        val availMap = availabilityBooleanMap()
        return runCatching {
            scanner.db.queryEnabledTracksPage(scopedRoots, availMap, limit = limit, offset = offset)
        }.getOrDefault(HopNetworkIndexDb.TrackPageResult(emptyList(), false, offset, 0))
    }

    /** Backwards-compatible wrapper returning tracks from [loadCachedNetworkTracksPage]. */
    fun loadAllCachedNetworkTracks(limit: Int = HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW, offset: Int = 0): List<HopTrack> =
        loadCachedNetworkTracksPage(limit = limit, offset = offset).tracks

    /** Loads all tracks for the album containing [track] directly from SQLite (`< 1 ms`), even beyond the 2,000-track UI window! */
    fun loadAlbumTracksForTrack(track: HopTrack): List<HopTrack> {
        val enabledRoots = activeOwnedRootIds()
        if (enabledRoots.isEmpty()) return emptyList()
        return runCatching {
            scanner.db.queryTracksForAlbum(
                albumKey = HopNetworkIndexDb.canonicalAlbumKey(track),
                enabledRootIds = enabledRoots,
                availabilityByProfile = availabilityBooleanMap(),
            )
        }.getOrDefault(emptyList())
    }

    /** Sub-millisecond indexed SQLite lookup for Discover History matching across 75k+ network tracks (`INV-GB-13`). */
    fun searchNetworkCandidatesForDiscover(songEntry: String, creatorHint: String = ""): List<HopTrack> {
        val enabledRoots = activeOwnedRootIds()
        if (enabledRoots.isEmpty()) return emptyList()
        val parts = songEntry.split("—", "–", " - ").map(String::trim).filter { it.isNotEmpty() }
        val tokens = if (creatorHint.isNotBlank()) parts + creatorHint.trim() else parts
        return runCatching {
            scanner.db.searchCandidatesForDiscover(tokens, enabledRoots, availabilityBooleanMap())
        }.getOrDefault(emptyList())
    }

    private fun availabilityBooleanMap(): Map<String, Boolean> {
        val avail = _availability.value
        return _profiles.value.associate { p ->
            val st = avail[p.id] ?: if (p.enabled) HopLibraryAvailability.UNKNOWN else HopLibraryAvailability.DISCONNECTED
            p.id to (p.enabled && st != HopLibraryAvailability.UNAVAILABLE && st != HopLibraryAvailability.DISCONNECTED)
        }
    }

    private fun setAvailability(profileId: String, state: HopLibraryAvailability) {
        _availability.update { it + (profileId to state) }
    }

    private fun setProgress(progress: HopNetworkScanProgress) {
        _scanProgress.update { it + (progress.rootId to progress) }
    }

    private fun bumpIndexVersion() {
        _indexVersion.update { it + 1L }
    }

    private fun nextId(prefix: String, existing: List<String>): String {
        while (true) {
            val id = "$prefix-%08x".format(random.nextInt())
            if (id !in existing) return id
        }
    }

    private fun refusalToOpFailure(failure: Throwable): HopNetworkOpResult.Failed {
        val ref = (failure as? SmbShares.Refused)?.refusal
        return when (ref) {
            SmbShares.Refusal.Entry -> HopNetworkOpResult.Failed("entry", "Check the server address, username, and password.")
            SmbShares.Refusal.SignIn -> HopNetworkOpResult.Failed("signin", "The server rejected that username or password.")
            SmbShares.Refusal.NoShare -> HopNetworkOpResult.Failed("noshare", "Share not found or access denied for this account.")
            SmbShares.Refusal.NoFolder -> HopNetworkOpResult.Failed("nofolder", "Subfolder not found on that share.")
            SmbShares.Refusal.NoEncryption -> HopNetworkOpResult.Failed("noencryption", "Server must support SMB 3.1.1 with encryption (no insecure SMB1 downgrade).")
            SmbShares.Refusal.NotLocal -> HopNetworkOpResult.Failed("notlocal", "Only local home network servers are allowed.")
            SmbShares.Refusal.Full -> HopNetworkOpResult.Failed("nasfull", "Maximum 32 network shares already saved.")
            SmbShares.Refusal.Unreachable -> HopNetworkOpResult.Failed("nasunreachable", "Server unreachable on this local network.")
            else -> HopNetworkOpResult.Failed("vault", "Could not store network connection securely.")
        }
    }

    companion object {
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: HopNetworkLibraryManager? = null

        fun shared(context: Context): HopNetworkLibraryManager =
            instance ?: synchronized(this) {
                instance ?: HopNetworkLibraryManager(context.applicationContext).also { instance = it }
            }
    }
}
