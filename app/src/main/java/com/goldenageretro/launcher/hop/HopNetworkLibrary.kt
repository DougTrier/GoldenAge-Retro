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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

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
            val id = (o.opt("id") as? String)?.trim().orEmpty()
            val smbShareId = (o.opt("smbShareId") as? String)?.trim().orEmpty()
            val host = (o.opt("host") as? String)?.trim().orEmpty()
            if (id.isEmpty() || smbShareId.isEmpty() || host.isEmpty()) return null
            val port = o.optInt("port", SmbClient.PORT).coerceIn(1, 65535)
            val rawBound = o.optString("boundShare", o.optString("share", "")).trim()
            val boundShare = if (rawBound.isEmpty()) "" else (HopNetworkPaths.sanitizeShareName(rawBound) ?: return null)
            val displayName = o.optString("displayName", "").trim().ifEmpty { host }
            return HopNetworkProfile(
                id = id,
                smbShareId = smbShareId,
                displayName = displayName.take(120),
                host = host,
                port = port,
                boundShare = boundShare,
                domain = o.optString("domain", "").trim().take(256),
                user = o.optString("user", "").trim().take(256),
                sourceKind = HopSourceKind.parse(o.optString("sourceKind", "NAS")),
                enabled = o.optBoolean("enabled", true),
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
    )

    fun toJson(): JSONObject = JSONObject().apply {
        toNonSecretFieldMap().forEach { (k, v) -> put(k, v) }
    }

    companion object {
        fun fromJson(o: JSONObject): HopNetworkFolderRoot? {
            val id = (o.opt("id") as? String)?.trim().orEmpty()
            val profileId = (o.opt("profileId") as? String)?.trim().orEmpty()
            val rawShare = (o.opt("share") as? String) ?: return null
            val share = HopNetworkPaths.sanitizeShareName(rawShare) ?: return null
            if (id.isEmpty() || profileId.isEmpty()) return null
            val subfolder = HopNetworkPaths.sanitizeSubfolder(o.optString("subfolder", "")) ?: return null
            val displayName = o.optString("displayName", "").trim().ifEmpty {
                if (subfolder.isNotEmpty()) "$share/$subfolder" else share
            }
            return HopNetworkFolderRoot(
                id = id,
                profileId = profileId,
                displayName = displayName.take(120),
                share = share,
                subfolder = subfolder,
                enabled = o.optBoolean("enabled", true),
                recursive = o.optBoolean("recursive", true),
                lastScanEpochMs = o.optLong("lastScanEpochMs", 0L).coerceAtLeast(0L),
                trackCount = o.optInt("trackCount", 0).coerceAtLeast(0),
                albumCount = o.optInt("albumCount", 0).coerceAtLeast(0),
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
        if ((rawHost + rawShare + rawSubfolder).any { it.isISOControl() || it == '\u0000' }) return null
        val hTrim = rawHost.trim()
        val sTrim = rawShare.trim()
        val fTrim = rawSubfolder.trim()

        val uncNormalized = hTrim.replace('\\', '/')
        val (host, extractedShare, extractedSub) = if (uncNormalized.startsWith("//")) {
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
        if (raw.any { it.isISOControl() || it == '\u0000' || it == ':' || it == '/' || it == '\\' }) return null
        val clean = raw.trim()
        if (clean.isEmpty() || clean.length > 255 || clean == "." || clean == "..") return null
        if (clean.equals("IPC$", ignoreCase = true)) return null
        return clean
    }

    /** Returns a normalized `/`-separated relative subfolder, or `null` if traversal (`..`) or illegal characters exist. */
    fun sanitizeSubfolder(raw: String): String? {
        if (raw.length > MAX_PATH_LEN) return null
        if (raw.any { it.isISOControl() || it == '\u0000' || it == ':' }) return null
        val norm = raw.replace('\\', '/').trim().trim('/')
        if (norm.isEmpty()) return ""
        val segments = norm.split('/')
        val clean = ArrayList<String>(segments.size)
        for (seg in segments) {
            val trimmed = seg.trim()
            if (trimmed.isEmpty() || trimmed == ".") continue
            if (trimmed == ".." || trimmed.length > 255) return null
            clean.add(trimmed)
        }
        return clean.joinToString("/")
    }

    /** Joins a base relative subfolder and child name safely, returning null on any traversal attempt. */
    fun joinRelative(base: String, child: String): String? {
        if (child.any { it.isISOControl() || it == '\u0000' || it == ':' }) return null
        val cleanChild = child.trim()
        if (cleanChild.isEmpty() || cleanChild.length > 255 || cleanChild == "." || cleanChild == ".." ||
            '/' in cleanChild || '\\' in cleanChild
        ) {
            return null
        }
        val cleanBase = sanitizeSubfolder(base) ?: return null
        return if (cleanBase.isEmpty()) cleanChild else "$cleanBase/$cleanChild"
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
            file.readFully()
        } catch (_: FileNotFoundException) {
            val absent = try {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) {
                false
            }
            return if (absent) HopStoreRead.Missing else HopStoreRead.Unreadable
        } catch (_: Exception) {
            return HopStoreRead.Unreadable
        }
        return try {
            val arr = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (arr.length() > MAX_PROFILES) return HopStoreRead.Unreadable
            val out = ArrayList<HopNetworkProfile>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return HopStoreRead.Unreadable
                val rec = HopNetworkProfile.fromJson(obj) ?: return HopStoreRead.Unreadable
                out.add(rec)
            }
            HopStoreRead.Ready(out)
        } catch (_: Exception) {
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
            file.readFully()
        } catch (_: FileNotFoundException) {
            val absent = try {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) {
                false
            }
            return if (absent) HopStoreRead.Missing else HopStoreRead.Unreadable
        } catch (_: Exception) {
            return HopStoreRead.Unreadable
        }
        return try {
            val arr = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (arr.length() > MAX_ROOTS) return HopStoreRead.Unreadable
            val out = ArrayList<HopNetworkFolderRoot>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return HopStoreRead.Unreadable
                val rec = HopNetworkFolderRoot.fromJson(obj) ?: return HopStoreRead.Unreadable
                out.add(rec)
            }
            HopStoreRead.Ready(out)
        } catch (_: Exception) {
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
    }
}

/**
 * Persistent per-album physical medium preference (`VINYL`, `CD`, or `TAPE`).
 * Preserves the listener's chosen medium across local, NAS, and network share albums without
 * guessing solely from release year.
 */
internal class HopAlbumMediumStore(
    private val file: AtomicFile,
) {
    constructor(context: Context) : this(KeptAtomicFile(File(context.applicationContext.filesDir, FILE_NAME)))

    @Volatile
    private var cached: Map<String, HopDeckMode>? = null

    @Synchronized
    fun all(): Map<String, HopDeckMode> {
        cached?.let { return it }
        val bytes = try { file.readFully() } catch (_: Exception) {
            return emptyMap<String, HopDeckMode>().also { cached = it }
        }
        val loaded = try {
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            val out = LinkedHashMap<String, HopDeckMode>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                HopDeckMode.entries.firstOrNull { it.name == v }?.let { out[k] = it }
            }
            out
        } catch (_: Exception) {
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
        val current = all().toMutableMap()
        if (mode == null) current.remove(key) else current[key] = mode
        val obj = JSONObject()
        current.entries.take(MAX_ENTRIES).forEach { (k, v) -> obj.put(k, v.name) }
        val out = file.startWrite()
        try {
            out.write(obj.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
            cached = LinkedHashMap(current)
        } catch (_: Exception) {
            file.failWrite(out)
        }
    }

    private fun normalizeKey(raw: String): String = raw.trim().lowercase(Locale.ROOT).take(200)

    companion object {
        const val FILE_NAME = "hop-album-mediums.json"
        private const val MAX_ENTRIES = 5000
    }
}

/** Result of a network library operation, carrying safe user-facing error codes (never passwords). */
internal sealed interface HopNetworkOpResult<out T> {
    data class Ok<T>(val value: T) : HopNetworkOpResult<T>
    data class Failed(val code: String, val message: String) : HopNetworkOpResult<Nothing>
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
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanJobs = HashMap<String, Job>()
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

    private val _indexVersion = MutableStateFlow(0L)
    val indexVersionFlow: StateFlow<Long> = _indexVersion.asStateFlow()

    fun profiles(): List<HopNetworkProfile> = _profiles.value
    fun roots(): List<HopNetworkFolderRoot> = _roots.value
    fun rootsForProfile(profileId: String): List<HopNetworkFolderRoot> = _roots.value.filter { it.profileId == profileId }
    fun findProfile(id: String): HopNetworkProfile? = _profiles.value.firstOrNull { it.id == id }
    fun findRoot(id: String): HopNetworkFolderRoot? = _roots.value.firstOrNull { it.id == id }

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
    ): HopNetworkOpResult<Pair<HopNetworkProfile, HopNetworkFolderRoot?>> = withContext(Dispatchers.IO) {
        val parsed = HopNetworkPaths.parseInput(hostInput, shareInput, subfolderInput)
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Enter a valid server/IP or UNC path.")
        // Fail-closed pre-check BEFORE touching Vault so we never orphan credentials on full/unreadable store!
        val preCheck = writeMutex.withLock {
            when (val r = profileStore.readStrict()) {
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
        val profileResult: HopNetworkOpResult<HopNetworkProfile> = writeMutex.withLock {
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
        val profile = when (profileResult) {
            is HopNetworkOpResult.Ok -> profileResult.value
            is HopNetworkOpResult.Failed -> {
                if (wasBrandNewShare && _profiles.value.none { it.smbShareId == added.share.id } &&
                    !isShareUsedByGameLibrary(added.share.id)
                ) {
                    runCatching { shares.forgetting(added.share.id) }
                }
                return@withContext profileResult
            }
        }
        retiredOldShareId?.let { oldId ->
            if (!isShareUsedByGameLibrary(oldId)) runCatching { shares.forgetting(oldId) }
        }
        setAvailability(profile.id, HopLibraryAvailability.ONLINE)
        val initialRoot = if (addInitialRoot && parsed.share.isNotEmpty()) {
            when (val rootRes = addFolderRoot(profile.id, parsed.share, parsed.subfolder, displayName = "", recursive = true, triggerScan = triggerScan)) {
                is HopNetworkOpResult.Ok -> rootRes.value
                is HopNetworkOpResult.Failed -> return@withContext rootRes
            }
        } else null
        HopNetworkOpResult.Ok(profile to initialRoot)
    }

    /** Edits a profile's display name, source kind, or enabled flag without re-entering credentials. */
    suspend fun updateProfile(
        profileId: String,
        displayName: String? = null,
        sourceKind: HopSourceKind? = null,
        enabled: Boolean? = null,
    ): HopNetworkOpResult<HopNetworkProfile> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val current = when (val r = profileStore.readStrict()) {
                HopStoreRead.Unreadable -> return@withContext HopNetworkOpResult.Failed("store", "Could not read saved network profiles.")
                HopStoreRead.Missing -> return@withContext HopNetworkOpResult.Failed("not_found", "Profile not found.")
                is HopStoreRead.Ready -> r.items.toMutableList()
            }
            val idx = current.indexOfFirst { it.id == profileId }
            if (idx < 0) return@withContext HopNetworkOpResult.Failed("not_found", "Profile not found.")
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
                return@withContext HopNetworkOpResult.Failed("store", "Could not save profile changes.")
            }
            _profiles.value = current
            if (!updated.enabled) {
                rootsForProfile(profileId).forEach { cancelScan(it.id) }
                SmbShares.get(app).disconnect(updated.smbShareId)
                setAvailability(profileId, HopLibraryAvailability.DISCONNECTED)
            } else if (!old.enabled) {
                setAvailability(profileId, HopLibraryAvailability.UNKNOWN)
            }
            bumpIndexVersion()
            HopNetworkOpResult.Ok(updated)
        }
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
     * Checks whether GoldenAge Retro's Game Library currently references [smbShareId] (`INV-HOP-NET-012`).
     * Fails closed (`true`) if the game folder store cannot be read so removing a Hop music profile can NEVER
     * delete an active Game Library NAS credential!
     */
    private suspend fun isShareUsedByGameLibrary(smbShareId: String): Boolean = try {
        val prefix = NetworkShares.rootId(smbShareId)
        LibraryFolderSelection.open(app).folders().any { folder ->
            val loc = folder.location ?: return@any false
            val docId = runCatching { DocumentsContract.getTreeDocumentId(loc.toUri()) }.getOrNull()
            (docId != null && docId.startsWith(prefix)) || loc.contains(prefix)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        true
    }

    /**
     * Removes a connection profile, removes ONLY its folder root library references & index caches
     * (NEVER touching physical files!), and explicitly deletes its Vault credential via [SmbShares.forgetting]
     * only when NO other Hop profile and NO Game Library folder references that share (`INV-HOP-NET-012`).
     */
    suspend fun removeProfile(profileId: String, forgetCredentials: Boolean = true): HopNetworkOpResult<Boolean> =
        withContext(Dispatchers.IO) {
            val preCheck = writeMutex.withLock {
                val pRead = profileStore.readStrict()
                val rRead = rootStore.readStrict()
                if (pRead is HopStoreRead.Unreadable || rRead is HopStoreRead.Unreadable) {
                    return@withLock HopNetworkOpResult.Failed("store", "Could not read saved network stores; nothing was changed.")
                }
                val profiles = (pRead as? HopStoreRead.Ready)?.items.orEmpty()
                val target = profiles.firstOrNull { it.id == profileId }
                    ?: return@withLock HopNetworkOpResult.Failed("not_found", "Profile not found.")
                val sharedByOtherHop = profiles.any { it.id != profileId && it.smbShareId == target.smbShareId }
                val childRoots = (rRead as? HopStoreRead.Ready)?.items.orEmpty().filter { it.profileId == profileId }
                HopNetworkOpResult.Ok(Triple(target, sharedByOtherHop, childRoots))
            }
            val (target, sharedByOtherHop, childRoots) = when (preCheck) {
                is HopNetworkOpResult.Ok -> preCheck.value
                is HopNetworkOpResult.Failed -> return@withContext preCheck
            }

            if (forgetCredentials && !sharedByOtherHop && !isShareUsedByGameLibrary(target.smbShareId)) {
                val shares = SmbShares.get(app)
                if (shares.all().any { it.id == target.smbShareId }) {
                    when (shares.forgetting(target.smbShareId)) {
                        SmbShares.Forgetting.FORGOTTEN -> Unit
                        SmbShares.Forgetting.NOT_FORGOTTEN ->
                            return@withContext HopNetworkOpResult.Failed("vault", "Could not clear server credentials from Vault; profile kept so you can retry.")
                        SmbShares.Forgetting.UNCONFIRMED ->
                            return@withContext HopNetworkOpResult.Failed("vault_unconfirmed", "Credential removal could not be confirmed; retry removal to verify.")
                    }
                }
            }
            val removed = writeMutex.withLock {
                val currentProfiles = when (val r = profileStore.readStrict()) {
                    HopStoreRead.Unreadable -> return@withContext HopNetworkOpResult.Failed("store", "Could not read saved network profiles.")
                    HopStoreRead.Missing -> return@withContext HopNetworkOpResult.Failed("not_found", "Profile not found.")
                    is HopStoreRead.Ready -> r.items.toMutableList()
                }
                val currentRoots = when (val r = rootStore.readStrict()) {
                    HopStoreRead.Unreadable -> return@withContext HopNetworkOpResult.Failed("store", "Could not read saved folder roots.")
                    HopStoreRead.Missing -> mutableListOf()
                    is HopStoreRead.Ready -> r.items.toMutableList()
                }
                val found = currentProfiles.firstOrNull { it.id == profileId }
                    ?: return@withContext HopNetworkOpResult.Failed("not_found", "Profile not found.")
                currentProfiles.removeAll { it.id == profileId }
                currentRoots.removeAll { it.profileId == profileId }
                try {
                    profileStore.writeAll(currentProfiles)
                    rootStore.writeAll(currentRoots)
                } catch (_: Exception) {
                    return@withContext HopNetworkOpResult.Failed("store", "Could not persist profile removal.")
                }
                _profiles.value = currentProfiles
                _roots.value = currentRoots
                found
            }
            childRoots.forEach {
                cancelAndJoinScan(it.id)
                scanner.deleteCache(it.id)
                _scanProgress.update { m -> m - it.id }
            }
            _availability.update { m -> m - removed.id }
            bumpIndexVersion()
            HopNetworkOpResult.Ok(true)
        }

    /**
     * Adds an independent music library folder root to an existing authenticated [HopNetworkProfile]
     * without re-entering credentials, and scans ONLY the new folder root.
     */
    suspend fun addFolderRoot(
        profileId: String,
        share: String,
        subfolder: String = "",
        displayName: String = "",
        recursive: Boolean = true,
        triggerScan: Boolean = true,
    ): HopNetworkOpResult<HopNetworkFolderRoot> = withContext(Dispatchers.IO) {
        val profile = findProfile(profileId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Connection profile not found.")
        val rawShare = share.trim().ifEmpty { profile.boundShare }
        val effectiveShare = HopNetworkPaths.sanitizeShareName(rawShare)
            ?: return@withContext HopNetworkOpResult.Failed("noshare", "Choose a valid SMB share name.")
        if (profile.boundShare.isNotEmpty() && !effectiveShare.equals(profile.boundShare, ignoreCase = true)) {
            return@withContext HopNetworkOpResult.Failed("entry", "This server profile is scoped to share '${profile.boundShare}'.")
        }
        val cleanSub = HopNetworkPaths.sanitizeSubfolder(subfolder)
            ?: return@withContext HopNetworkOpResult.Failed("entry", "Invalid subfolder path.")
        val root = writeMutex.withLock {
            val current = when (val r = rootStore.readStrict()) {
                HopStoreRead.Unreadable -> return@withContext HopNetworkOpResult.Failed("store", "Could not read saved folder roots.")
                HopStoreRead.Missing -> mutableListOf()
                is HopStoreRead.Ready -> r.items.toMutableList()
            }
            val dup = current.firstOrNull {
                it.profileId == profileId &&
                    it.share.equals(effectiveShare, ignoreCase = true) &&
                    it.subfolder.equals(cleanSub, ignoreCase = true)
            }
            if (dup != null) return@withLock dup
            if (current.size >= HopNetworkRootStore.MAX_ROOTS) {
                return@withContext HopNetworkOpResult.Failed("full", "Maximum ${HopNetworkRootStore.MAX_ROOTS} folder roots reached.")
            }
            val friendly = displayName.trim().ifEmpty {
                val tail = cleanSub.substringAfterLast('/').ifEmpty { effectiveShare }
                "${profile.displayName} · $tail"
            }.take(120)
            val created = HopNetworkFolderRoot(
                id = nextId("root", current.map { it.id }),
                profileId = profileId,
                displayName = friendly,
                share = effectiveShare,
                subfolder = cleanSub,
                enabled = true,
                recursive = recursive,
            )
            current.add(created)
            try {
                rootStore.writeAll(current)
            } catch (_: Exception) {
                return@withContext HopNetworkOpResult.Failed("store", "Could not save folder root.")
            }
            _roots.value = current
            created
        }
        bumpIndexVersion()
        if (triggerScan && profile.enabled) startRescanRoot(root.id)
        HopNetworkOpResult.Ok(root)
    }

    /** Enables, disables, renames, or toggles recursion on ONE folder root without touching other roots or credentials. */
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
            setAvailability(profile.id, HopLibraryAvailability.DISCONNECTED)
            if (prevState != HopLibraryAvailability.DISCONNECTED) bumpIndexVersion()
            return@withContext false
        }
        val shares = SmbShares.get(app)
        if (shares.all().none { it.id == profile.smbShareId }) {
            setAvailability(profile.id, HopLibraryAvailability.UNAVAILABLE)
            if (prevState != HopLibraryAvailability.UNAVAILABLE) bumpIndexVersion()
            return@withContext false
        }
        val probePath = rootsForProfile(profileId).firstOrNull()?.let { r ->
            if (profile.boundShare.isEmpty()) listOf(r.share, r.subfolder).filter { it.isNotEmpty() }.joinToString("/")
            else r.subfolder
        }.orEmpty()
        val ok = runCatching { shares.answers(profile.smbShareId, probePath) }.getOrDefault(false)
        val nextState = if (ok) HopLibraryAvailability.ONLINE else HopLibraryAvailability.UNAVAILABLE
        setAvailability(profile.id, nextState)
        if (prevState != nextState) bumpIndexVersion()
        ok
    }

    /** Starts an incremental background scan for ONLY [rootId] (serialized per-root so concurrent rescans never race!). */
    fun startRescanRoot(rootId: String) {
        val root = findRoot(rootId) ?: return
        val profile = findProfile(root.profileId) ?: return
        if (!profile.enabled || !root.enabled) return
        synchronized(scanJobs) {
            val prev = scanJobs[rootId]
            prev?.cancel()
            scanJobs[rootId] = bgScope.launch {
                prev?.join()
                if (findRoot(rootId)?.enabled == true) {
                    rescanRootNow(rootId)
                }
            }
        }
    }

    /** Starts incremental scans for all enabled folder roots belonging to [profileId]. */
    fun startRescanProfile(profileId: String) {
        rootsForProfile(profileId).filter { it.enabled }.forEach { startRescanRoot(it.id) }
    }

    fun setPlaybackPriority(active: Boolean) {
        scanner.playbackPriorityActive = active
    }

    /** Runs an incremental progressive scan for ONLY [rootId] on `Dispatchers.IO`. */
    suspend fun rescanRootNow(rootId: String): HopNetworkOpResult<Int> = withContext(Dispatchers.IO) {
        val root = findRoot(rootId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Folder root not found.")
        val profile = findProfile(root.profileId)
            ?: return@withContext HopNetworkOpResult.Failed("not_found", "Connection profile not found.")
        if (!profile.enabled || !root.enabled) {
            return@withContext HopNetworkOpResult.Failed("disconnected", "Folder or connection profile is disabled.")
        }
        setProgress(HopNetworkScanProgress(root.id, profile.id, running = true, message = "Connecting to ${root.displayName}..."))
        try {
            val result = scanner.scanFolderRoot(
                profile = profile,
                root = root,
                onBatchCommitted = { bumpIndexVersion() },
                onProgress = { folders, tracks ->
                    setProgress(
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
            )
            when (result) {
                is HopNetworkScanResult.Success -> {
                    setAvailability(profile.id, HopLibraryAvailability.ONLINE)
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
                            )
                            rootStore.writeAll(current)
                            _roots.value = current
                        }
                    }
                    setProgress(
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
                is HopNetworkScanResult.Unavailable -> {
                    // INV-HOP-NET-004: NEVER delete cached albums/tracks when a source is unreachable!
                    setAvailability(profile.id, HopLibraryAvailability.UNAVAILABLE)
                    setProgress(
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
            val isStillCurrent = synchronized(scanJobs) { scanJobs[root.id] == null || scanJobs[root.id] == kotlin.coroutines.coroutineContext[Job] }
            if (isStillCurrent) {
                setProgress(HopNetworkScanProgress(root.id, profile.id, running = false, message = "Scan paused (progress saved)"))
            }
            throw cancelled
        } catch (_: Exception) {
            setProgress(HopNetworkScanProgress(root.id, profile.id, running = false, tracksFound = root.trackCount, message = "Scan interrupted; cached library kept."))
            HopNetworkOpResult.Failed("scan_error", "Scan interrupted; cached library kept.")
        }
    }

    private suspend fun cancelAndJoinScan(rootId: String) {
        val job = synchronized(scanJobs) { scanJobs.remove(rootId) }
        job?.cancelAndJoin()
        _scanProgress.update { m ->
            val prev = m[rootId]
            if (prev?.running == true) m + (rootId to prev.copy(running = false, message = "Cancelled")) else m
        }
    }

    fun cancelScan(rootId: String) {
        synchronized(scanJobs) { scanJobs.remove(rootId)?.cancel() }
        _scanProgress.update { m ->
            val prev = m[rootId]
            if (prev?.running == true) m + (rootId to prev.copy(running = false, message = "Cancelled")) else m
        }
    }

    /** Cancels background scans cleanly when leaving The Hop (`Section 10`). */
    fun cancelAllScans() {
        synchronized(scanJobs) {
            scanJobs.values.forEach { it.cancel() }
            scanJobs.clear()
        }
        _scanProgress.update { m ->
            m.mapValues { (_, p) -> if (p.running) p.copy(running = false, message = "Paused") else p }
        }
    }

    /**
     * Loads a bounded page of cached network tracks from indexed WAL SQLite across enabled folder roots
     * (`INV-HOP-NET-003`, `INV-HOP-NET-004`, `INV-HOP-NET-005`). Overlapping roots are already deduplicated
     * at the database primary-key layer (`canonical_key`).
     */
    fun loadAllCachedNetworkTracks(limit: Int = HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW, offset: Int = 0): List<HopTrack> {
        val enabledRoots = _roots.value.filter { it.enabled }.map { it.id }.toSet()
        if (enabledRoots.isEmpty()) return emptyList()
        val availMap = availabilityBooleanMap()
        return scanner.db.queryEnabledTracksBounded(enabledRoots, availMap, limit = limit, offset = offset)
    }

    /** Loads all tracks for the album containing [track] directly from SQLite (`< 1 ms`), even beyond the 2,000-track UI window! */
    fun loadAlbumTracksForTrack(track: HopTrack): List<HopTrack> {
        val enabledRoots = _roots.value.filter { it.enabled }.map { it.id }.toSet()
        if (enabledRoots.isEmpty()) return emptyList()
        return scanner.db.queryTracksForAlbum(
            albumKey = HopNetworkIndexDb.canonicalAlbumKey(track),
            enabledRootIds = enabledRoots,
            availabilityByProfile = availabilityBooleanMap(),
        )
    }

    /** Sub-millisecond indexed SQLite lookup for Discover History matching across 75k+ network tracks! */
    fun searchNetworkCandidatesForDiscover(songEntry: String, creatorHint: String = ""): List<HopTrack> {
        val enabledRoots = _roots.value.filter { it.enabled }.map { it.id }.toSet()
        if (enabledRoots.isEmpty()) return emptyList()
        val parts = songEntry.split("—", "–", " - ").map(String::trim).filter { it.length >= 3 }
        val tokens = if (creatorHint.isNotBlank()) parts + creatorHint.trim() else parts
        return scanner.db.searchCandidatesForDiscover(tokens, enabledRoots, availabilityBooleanMap())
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
