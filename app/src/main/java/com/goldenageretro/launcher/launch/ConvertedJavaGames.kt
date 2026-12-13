/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.goldenageretro.persistence.TreeGrantChanges
import com.goldenageretro.persistence.rootReadAccess
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Read-only linkage to already converted J2ME games. No native configuration, saves or original JAR is written. */
internal object ConvertedJavaGames {
    val PACKAGES = setOf("ru.playsoftware.j2meloader", "ru.woesss.j2meloader")
    const val MAX_GAMES = 4096
    const val MAX_JAR_BYTES = 64L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    private const val PREFS = "converted-java-games"
    private const val EXTERNAL = "com.android.externalstorage.documents"
    private val SHA = Regex("[0-9a-f]{64}")
    private val lock = Any()
    private val revisions = AtomicReference<Map<String, String?>>(emptyMap())

    data class Node(val id: String, val directory: Boolean)
    data class FileHash(val sha256: String, val bytes: Long)
    data class Entry(val sha256: String, val directoryId: String)
    data class Index(val tree: Uri, val entries: List<Entry>, val digest: String)
    data class Target(val packageName: String, val tree: Uri, val directoryId: String, val original: Uri,
        val sha256: String, val indexDigest: String) {
        val resources: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, "$directoryId/res.jar")
    }

    /** Only the explicitly chosen shared converted directory; never protected app storage or a guessed default. */
    fun rootId(tree: Uri): String? = try {
        val p = tree.pathSegments
        if (tree.scheme != "content" || tree.authority != EXTERNAL || tree.query != null || tree.fragment != null ||
            p.size != 2 || p[0] != "tree" || tree != DocumentsContract.buildTreeDocumentUri(EXTERNAL, p[1])) null else {
            val id = p[1]
            val names = id.substringAfter(':').split('/')
            id.takeIf { names.lastOrNull() == "converted" && id.length <= 4096 &&
                !(names.firstOrNull()?.equals("Android", true) == true &&
                    names.getOrNull(1)?.lowercase() in setOf("data", "obb")) &&
                EmulatorRoutes.documentInsideTree(id, "$id/check") }
        }
    } catch (_: IllegalArgumentException) { null }

    /** Check both saved links without probing packages, publishing revisions or touching the provider. */
    internal fun ownsReadGrant(context: Context, uri: Uri): Boolean {
        if (rootId(uri) == null) return false
        return try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            PACKAGES.any { pkg ->
                val raw = prefs.getString(pkg, null) ?: return@any false
                val saved = NativeLibraryJson().read(raw).getJSONObject("index").get("tree") as String
                saved == uri.toString() || rootId(saved.toUri()) == null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true // An unreadable link cannot rule out ownership.
        }
    }

    private fun immediate(parent: String, child: String): Boolean =
        EmulatorRoutes.documentInsideTree(parent, child) && child.removePrefix("$parent/").let {
            it.isNotEmpty() && '/' !in it && it.length <= 512 }

    fun nativePath(tree: Uri, directoryId: String): String? {
        val root = rootId(tree) ?: return null
        if (!immediate(root, directoryId)) return null
        return EmulatorRoutes.devicePath(tree, directoryId)
    }

    /** Refuse the whole index on any hash/directory ambiguity; never select a first basename match. */
    fun index(tree: Uri, entries: List<Entry>): Index? {
        if (rootId(tree) == null || entries.isEmpty() || entries.size > MAX_GAMES || entries.any {
                !SHA.matches(it.sha256) || nativePath(tree, it.directoryId) == null } ||
            entries.map { it.sha256 }.distinct().size != entries.size ||
            entries.map { it.directoryId }.distinct().size != entries.size) return null
        val sorted = entries.sortedBy { it.directoryId }.toList()
        return Index(tree, sorted, digest(encode(tree, sorted)))
    }

    private fun encode(tree: Uri, entries: List<Entry>): String = JSONObject().put("tree", tree.toString())
        .put("entries", JSONArray(entries.map { JSONArray().put(it.sha256).put(it.directoryId) })).toString()
    private fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    /** IO only. A bounded immediate-child scan, not recursive access to the emulator's other folders. */
    suspend fun scan(tree: Uri, children: (Uri, String, Int) -> List<Node>?,
        hash: suspend (Uri) -> FileHash?): Index? {
        val root = rootId(tree) ?: return null
        val deadline = SystemClock.elapsedRealtime() + 120_000
        fun checkTime() { require(SystemClock.elapsedRealtime() < deadline) }
        val dirs = children(tree, root, MAX_GAMES) ?: return null
        if (dirs.size > MAX_GAMES || dirs.map { it.id }.distinct().size != dirs.size ||
            dirs.any { !immediate(root, it.id) }) return null
        var total = 0L
        val entries = mutableListOf<Entry>()
        for (dir in dirs.filter { it.directory }) {
            currentCoroutineContext().ensureActive(); checkTime()
            val files = children(tree, dir.id, 128) ?: return null
            if (files.size > 128 || files.map { it.id }.distinct().size != files.size ||
                files.any { !immediate(dir.id, it.id) }) return null
            val readable = files.filter { !it.directory }.map { it.id.substringAfterLast('/') }.toSet()
            if ("res.jar" !in readable || "converted.dex.conf" !in readable ||
                ("converted.dex" !in readable && "converted.zip" !in readable)) continue
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "${dir.id}/res.jar")
            val bytes = hash(uri) ?: return null
            if (!SHA.matches(bytes.sha256) || bytes.bytes !in 1..MAX_JAR_BYTES) return null
            total += bytes.bytes
            if (total > MAX_TOTAL_BYTES) return null
            entries += Entry(bytes.sha256, dir.id)
        }
        currentCoroutineContext().ensureActive(); checkTime()
        return index(tree, entries)
    }

    /** Full bytes, with cancellation between chunks; file name and size are never used as content identity. */
    suspend fun hash(resolver: ContentResolver, uri: Uri): FileHash? = try {
        resolver.openInputStream(uri)?.use { input ->
            val sha = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(32 * 1024)
            var count = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) return null
                count += read
                if (count > MAX_JAR_BYTES) return null
                sha.update(buffer, 0, read)
            }
            FileHash(sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }, count)
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    private fun children(resolver: ContentResolver, tree: Uri, parent: String, max: Int): List<Node>? = try {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val mime = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val result = mutableListOf<Node>()
            while (cursor.moveToNext()) {
                if (result.size == max || cursor.isNull(id) || cursor.isNull(mime)) return null
                result += Node(cursor.getString(id), cursor.getString(mime) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
            result
        }
    } catch (_: Exception) { null }

    private fun revisionKey(context: Context, pkg: String) = "${context.packageName}/$pkg"
    private fun publish(context: Context, pkg: String, value: String?) {
        revisions.updateAndGet { it + (revisionKey(context, pkg) to value) }
    }
    fun currentDigest(context: Context, pkg: String): String? = revisions.get()[revisionKey(context, pkg)]

    fun read(context: Context, pkg: String, installation: String): Index? = synchronized(lock) {
        if (pkg !in PACKAGES) return null
        val result = try {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(pkg, null)
            val data = saved?.let { NativeLibraryJson().read(it) }
            if (data?.getString("installation") != installation) null else {
                val value = data.getJSONObject("index")
                val array = value.getJSONArray("entries")
                val entries = (0 until array.length()).map { i ->
                    val row = array.getJSONArray(i); require(row.length() == 2)
                    Entry(row.get(0) as String, row.get(1) as String)
                }
                index(value.getString("tree").toUri(), entries)
            }
        } catch (_: Exception) { null }
        publish(context, pkg, result?.digest)
        result
    }

    /** IO only. The UI checks cancellation before this explicit, installation-bound commit. */
    fun save(context: Context, pkg: String, value: Index, expectedInstallation: String,
        currentInstallation: () -> String? = { installation(context, pkg) }): Boolean = synchronized(lock) {
        if (pkg !in PACKAGES || index(value.tree, value.entries) != value ||
            currentInstallation() != expectedInstallation) return false
        val record = JSONObject().put("installation", expectedInstallation)
            .put("index", JSONObject(encode(value.tree, value.entries))).toString()
        try { NativeLibraryJson().read(record) } catch (_: Exception) { return false }
        publish(context, pkg, null)
        val saved = try {
            val committed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(pkg, record).commit()
            committed
        } catch (_: Exception) { false }
        if (saved) publish(context, pkg, value.digest)
        saved
    }

    suspend fun link(context: Context, pkg: String, tree: Uri): Int? {
        if (pkg !in PACKAGES || rootId(tree) == null) return null
        return try {
            val before = installation(context, pkg) ?: return null
            val value = scan(tree, { root, parent, max -> children(context.contentResolver, root, parent, max) },
                { uri -> hash(context.contentResolver, uri) }) ?: return null
            currentCoroutineContext().ensureActive()
            val job = currentCoroutineContext()
            synchronized(lock) {
                job.ensureActive()
                if (installation(context, pkg) != before) return null
                val resolver = context.contentResolver
                val readFlag = Intent.FLAG_GRANT_READ_URI_PERMISSION
                val saved = TreeGrantChanges.change(tree) {
                    job.ensureActive()
                    val alreadyHeld = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
                    commitWithReadGrant(alreadyHeld,
                        acquire = { resolver.takePersistableUriPermission(tree, readFlag) },
                        release = { resolver.releasePersistableUriPermission(tree, readFlag) }) {
                        job.ensureActive()
                        rootReadAccess(resolver, tree) && save(context, pkg, value, before)
                    }
                }
                if (saved) value.entries.size else null
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }

    /** Called under the link lock after scanning, so concurrent editions cannot roll back each other's grant. */
    internal fun commitWithReadGrant(alreadyHeld: Boolean, acquire: () -> Unit, release: () -> Unit,
        commit: () -> Boolean): Boolean {
        if (alreadyHeld) return commit()
        acquire()
        var saved = false
        try {
            saved = commit()
            return saved
        } finally {
            if (!saved) release()
        }
    }

    suspend fun resolve(context: Context, pkg: String, installation: String, original: Uri,
        canRead: (Uri) -> Boolean = { rootReadAccess(context.contentResolver, it) },
        hashOf: suspend (Uri) -> FileHash? = { hash(context.contentResolver, it) }): Target? {
        val value = read(context, pkg, installation) ?: return null
        if (!canRead(value.tree)) return null
        val sha = hashOf(original)?.sha256 ?: return null
        val entry = value.entries.singleOrNull { it.sha256 == sha } ?: return null
        val target = Target(pkg, value.tree, entry.directoryId, original, sha, value.digest)
        return target.takeIf { matches(context, it, canRead, hashOf) }
    }

    /** Repeat both byte identities immediately before dispatch; a deleted/reconverted game is not a cached success. */
    suspend fun matches(context: Context, target: Target,
        canRead: (Uri) -> Boolean = { rootReadAccess(context.contentResolver, it) },
        hashOf: suspend (Uri) -> FileHash? = { hash(context.contentResolver, it) }): Boolean =
        target.packageName in PACKAGES &&
        nativePath(target.tree, target.directoryId) != null && SHA.matches(target.sha256) &&
        currentDigest(context, target.packageName) == target.indexDigest &&
        canRead(target.tree) &&
        hashOf(target.original)?.sha256 == target.sha256 &&
        hashOf(target.resources)?.sha256 == target.sha256

    fun forget(context: Context, pkg: String): Boolean = synchronized(lock) {
        if (pkg !in PACKAGES) return false
        publish(context, pkg, null)
        try {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(pkg).commit()
            saved
        } catch (_: Exception) { false }
        // Do not revoke a folder grant that the Library or another feature may also use.
    }
    fun installation(context: Context, pkg: String): String? = try {
        if (pkg !in PACKAGES) null else {
            val info = context.packageManager.getPackageInfo(pkg, 0)
            val version = info.versionName.orEmpty()
            if (version.length > 256 || info.longVersionCode < 0 || info.lastUpdateTime < 0) null
            else "${info.longVersionCode}\n${info.lastUpdateTime}\n$version"
        }
    } catch (_: PackageManager.NameNotFoundException) { null } catch (_: RuntimeException) { null }
}
