/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.backup.BackupFileWrites
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.OwnedDownloads
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import android.util.Base64
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Arrays

internal enum class PictureRefusal { Unreadable, TooLarge, TooManyPixels, NotAPicture, NoRoom }

/**
 * Managed pictures (IMP-08.02; THEMING.md limits): the person's original is copied once into the app's own storage by
 * content hash and never changed, so deleting the source does not break the look; a display-size derivative is made
 * from it with EXIF orientation applied and transparency kept (ImageDecoder). The source file is only read.
 */
internal object AppearancePictures {
    const val MAX_FILE = 32L * 1024 * 1024
    internal const val MAX_SIDE = 8_192
    internal const val MAX_PIXELS = 40_000_000L

    /** A device test's own folder in place of the app's, so a test never writes the installed app's pictures. */
    @Volatile internal var testRoot: File? = null

    private fun dir(context: Context, name: String) =
        File(testRoot ?: File(context.applicationContext.filesDir, "appearance"), name).apply { mkdirs() }

    /** Imports the picture at [uri]; the hash on success, or why not. */
    fun import(context: Context, uri: Uri): Pair<String?, PictureRefusal?> {
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: return null to PictureRefusal.Unreadable
        val bytes = try {
            stream.use { bounded(it) }
        } catch (_: IOException) {
            return null to PictureRefusal.Unreadable
        } ?: return null to PictureRefusal.TooLarge
        return store(context, bytes)
    }

    /** Stores [bytes] as an original after checking it decodes within the limits. */
    fun store(context: Context, bytes: ByteArray): Pair<String?, PictureRefusal?> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null to PictureRefusal.NotAPicture
        if (bounds.outWidth > MAX_SIDE || bounds.outHeight > MAX_SIDE) return null to PictureRefusal.TooManyPixels
        if (bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) return null to PictureRefusal.TooManyPixels
        val hash = sha256(bytes)
        val original = File(dir(context, "originals"), hash)
        if (!original.isFile) {
            if (allocatable(context) < bytes.size * 3L) return null to PictureRefusal.NoRoom
            return BackupFileWrites.changing {
                val atomic = KeptAtomicFile(original)
                if (publishAppearanceFile(atomic, bytes)) hash to null
                else null to PictureRefusal.NoRoom
            }
        }
        return hash to null
    }

    /** Space Android can give the app's own storage, counting cache it may clear. */
    private fun allocatable(context: Context): Long = try {
        val storage = context.getSystemService(StorageManager::class.java) ?: return 0L
        storage.getAllocatableBytes(storage.getUuidForPath(context.filesDir))
    } catch (_: IOException) { 0L }

    fun original(context: Context, hash: String): ByteArray? {
        if (!isManagedPictureHash(hash)) return null
        return readManagedFile(File(dir(context, "originals"), hash))?.takeIf { sha256(it) == hash }
    }

    /**
     * [original] for a backup (Codex release re-audit 17, finding 17-02): a picture that cannot be read now (opening or
     * reading it fails) is an [IOException], so the backup fails rather than carrying the chosen picture as missing and
     * a restore committing a look without it. One that is not there, or is not the picture its name says (not a plain
     * file, past the size kept, or other bytes), is already missing here as everywhere else: null, and a restore
     * counts it as missing.
     */
    fun originalForBackup(context: Context, hash: String, reserve: (Long) -> Unit = {},
        release: (Long) -> Unit = {}): ByteArray? {
        if (!isManagedPictureHash(hash)) return null
        val file = File(dir(context, "originals"), hash)
        val descriptor = try {
            Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or
                OsConstants.O_CLOEXEC, 0)
        } catch (failure: android.system.ErrnoException) {
            if (failure.errno == OsConstants.ENOENT || failure.errno == OsConstants.ELOOP) return null
            throw IOException("A chosen picture could not be read", failure)
        }
        return try {
            val stat = Os.fstat(descriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size > MAX_FILE) null
            else {
                // Counted before it is read (Codex release re-audit 18, finding 18-01), and given back when what is
                // read is not the picture, which is then not carried.
                reserve(stat.st_size)
                FileInputStream(descriptor).use { input -> bounded(input) }?.takeIf { sha256(it) == hash }
                    ?: null.also { release(stat.st_size) }
            }
        } catch (failure: android.system.ErrnoException) {
            throw IOException("A chosen picture could not be read", failure)
        } finally {
            if (descriptor.valid()) Os.close(descriptor)
        }
    }

    /** Stat and read the same opened object; neither original nor derivative cache may follow a final link. */
    private fun readManagedFile(file: File): ByteArray? = try {
        val descriptor = Os.open(file.path,
            OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(descriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size > MAX_FILE) null
            else FileInputStream(descriptor).use { input -> bounded(input) }
        } finally {
            if (descriptor.valid()) Os.close(descriptor)
        }
    } catch (_: IOException) { null }
      catch (_: android.system.ErrnoException) { null }
      catch (_: SecurityException) { null }

    private fun cachedPicture(file: File, side: Int): Bitmap? = readManagedFile(file)?.let { bytes ->
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth in 1..side && bounds.outHeight in 1..side) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else null
    }

    /**
     * The picture for [hash] at most [maxSide] pixels on its longer side, upright and with its transparency; made once
     * and kept as a derivative (re-creatable, so Storage may clear it). Null when missing or unreadable.
     */
    fun derived(context: Context, hash: String, maxSide: Int): Bitmap? {
        if (!isManagedPictureHash(hash)) return null
        val side = maxSide.coerceIn(256, 4_096)
        val cached = File(dir(context, "derived"), "$hash-$side.png")
        cachedPicture(cached, side)?.let { return it }
        val bytes = original(context, hash) ?: return null
        // ImageDecoder applies the photo's EXIF orientation and keeps transparency; decoded straight at display size.
        val sized = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val scale = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: IOException) { return null } catch (_: IllegalArgumentException) { return null }
        try {
            val out = ByteArrayOutputStream()
            sized.compress(Bitmap.CompressFormat.PNG, 100, out)
            val atomic = KeptAtomicFile(cached)
            val stream = atomic.startWrite()
            try {
                stream.write(out.toByteArray()); atomic.finishWrite(stream)
            } catch (e: IOException) {
                atomic.failWrite(stream); throw e
            }
        } catch (_: IOException) {
            // The derivative is only a convenience; the picture still shows from memory.
        }
        return sized
    }

    /**
     * The picture for [hash] as Android's own animated drawable when it is an animated GIF or WebP, at most [maxSide]
     * pixels on its longer side; null for a still picture, a missing original or one Android cannot animate (T85,
     * INV-85). Frames are decoded as it plays, never held all at once.
     */
    fun animated(context: Context, hash: String, maxSide: Int): android.graphics.drawable.AnimatedImageDrawable? {
        val bytes = original(context, hash) ?: return null
        val side = maxSide.coerceIn(256, 4_096)
        return try {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val scale = minOf(1f, side.toFloat() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            } as? android.graphics.drawable.AnimatedImageDrawable
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private fun bounded(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_FILE) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

private const val PICTURE_HASH_LENGTH = 64
private fun isManagedPictureHash(hash: String): Boolean =
    hash.length == PICTURE_HASH_LENGTH && hash.all { it in '0'..'9' || it in 'a'..'f' }

/** What reading a look package found, before anything is applied. */
internal sealed interface PackageRead {
    class Ready(val name: String, val author: String, val credits: String, val look: Look, val refused: Set<String>,
        val unknownFields: Set<String>, val missingPictures: Int, val selection: LookScope955? = null,
        val unavailable: Set<String> = emptySet(), val missingIconPack: Boolean = false) : PackageRead
    data object NotAPackage : PackageRead
    data object Newer : PackageRead
    data object TooLarge : PackageRead
}

/**
 * Look packages (IMP-08.05): one JSON file with schemaVersion and minimumFeatureVersion, name, author, credits, the
 * overrides and the pictures (base64 with their hash, verified on import). Export is written as a new file to
 * Download/Goldenage/Looks; nothing else from the app, no game, save, key or path is ever in it. Import shows a
 * compatibility preview (refused values, unknown fields, missing pictures) and applies only as a labelled trial the
 * person then keeps.
 */
internal object LookPackages {
    const val SCHEMA = 1
    const val FEATURE = 1
    private const val MAX_PACKAGE = 64L * 1024 * 1024
    private val KNOWN = setOf(
        "schemaVersion", "minimumFeatureVersion", "name", "author", "credits", "overrides", "backdrops", "pictures",
    )

    fun export(context: Context, name: String, author: String, credits: String, look: Look,
        onPublished: (Uri) -> Unit = {}): Boolean {
        if (look.iconDependency != null) return ScopedLookPackage955.export(context, name, author, credits, look,
            LookScope955(LookParts955.supported), whole = true, onPublished = onPublished)
        if (Appearance.iconProblem984(context)) return false
        if (ThemeResolver.bundled().resolve(look.overrides).rejectedKeys.isNotEmpty()) return false
        val attribution = LookCredits897.forExport(look.sourceCredits, author, credits)
            ?.takeIf { LookReferences902.portable(name, it) } ?: return false
        val pictures = JSONObject()
        for (hash in look.pictureHashes()) {
            val bytes = AppearancePictures.original(context, hash) ?: return false
            pictures.put(hash, Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        val json = JSONObject().put("schemaVersion", SCHEMA).put("minimumFeatureVersion", FEATURE)
            .put("name", name.take(48)).put("author", attribution.author).put("credits", attribution.credits)
            .put("overrides", JSONObject(look.overrides as Map<*, *>))
            .put("backdrops", JSONObject(look.backdrops.mapKeys { it.key.name } as Map<*, *>)).put("pictures", pictures)
        return publish955(context, name, json, onPublished)
    }

    /**
     * The existing pending-row writer is shared; scope never changes publication or failure ownership. [onPublished]
     * gets the published file once it is confirmed, so it can be offered on the BBS (baseline 1079).
     */
    internal fun publish955(
        context: Context,
        name: String,
        json: JSONObject,
        onPublished: (Uri) -> Unit = {},
    ): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "${safe(name)}.goldenage-look.json")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Looks")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = OwnedDownloads.insert(context, values) ?: return false
        val published = try {
            resolver.openOutputStream(uri, "w")?.use {
                it.write(json.toString().toByteArray(Charsets.UTF_8))
            } ?: throw IOException("no stream")
            if (!OwnedDownloads.publish(context, uri)) throw IOException("Look publication was not confirmed")
            true
        } catch (_: Exception) {
            // Removed while still pending; one already published whole is kept (18-06's pattern).
            OwnedDownloads.settle(context, uri) == OwnedDownloads.State.VISIBLE
        }
        if (published) runCatching { onPublished(uri) }
        return published
    }

    fun read(context: Context, uri: Uri): PackageRead {
        val text = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(64 * 1024); var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_PACKAGE) return PackageRead.TooLarge
                    out.write(buffer, 0, n)
                }
                out.toString("UTF-8")
            } ?: return PackageRead.NotAPackage
        } catch (_: IOException) {
            return PackageRead.NotAPackage
        } catch (_: SecurityException) {
            return PackageRead.NotAPackage
        }
        val json = try { ScreenScraperJson.parseObject(text) }
            catch (_: JSONException) { return PackageRead.NotAPackage }
        val declaredVersion = version(json, "schemaVersion") ?: return PackageRead.NotAPackage
        if (declaredVersion > 3L) return PackageRead.Newer
        if (version(json, "schemaVersion") == 3L) {
            val minimum = version(json, "minimumFeatureVersion") ?: return PackageRead.NotAPackage
            if (minimum > 3L) return PackageRead.Newer
            if (minimum != 3L) return PackageRead.NotAPackage
            return ScopedLookPackage955.read(context, json, withIcons = true)
        }
        if (json.has(IconDependency984.FIELD)) return PackageRead.NotAPackage
        if (version(json, "schemaVersion") == 2L) {
            val minimum = version(json, "minimumFeatureVersion") ?: return PackageRead.NotAPackage
            if (minimum > 2L) return PackageRead.Newer
            if (minimum != 2L) return PackageRead.NotAPackage
            return ScopedLookPackage955.read(context, json)
        }
        versionRefusal(json)?.let { return it }
        return readContents955(context, json)
    }

    internal fun readContents955(context: Context, json: JSONObject): PackageRead {
        val attribution = try { LookCredits897.fromPackage(json) }
            catch (_: JSONException) { return PackageRead.NotAPackage }
        val overrides = json.optJSONObject("overrides")
            ?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
        val pictures = json.optJSONObject("pictures")
        var missing = 0
        val unavailable = mutableSetOf<String>()
        val backdrops = HashMap<ScreenScope, String>()
        json.optJSONObject("backdrops")?.let { o ->
            for (key in o.keys()) {
                val scope = ScreenScope.entries.firstOrNull { it.name == key } ?: continue
                val hash = o.optString(key)
                val bytes = pictures?.optString(hash)?.takeIf { it.isNotEmpty() }?.let {
                    try { Base64.decode(it, Base64.DEFAULT) } catch (_: IllegalArgumentException) { null }
                }
                // A picture whose bytes do not match its declared hash is refused, and its screen inherits.
                val stored = bytes?.takeIf { AppearancePictures.sha256(it) == hash }
                    ?.let { AppearancePictures.store(context, it).first }
                if (stored == null) {
                    missing++; unavailable += LookParts955.picture(scope)
                } else backdrops[scope] = stored
            }
        }
        // A cover overlay's picture comes in like a backdrop's; missing or mismatched bytes are left out.
        val kept = overrides.toMutableMap()
        for ((key, hash) in overrides.filterKeys(ThemeResolver::isOverlayKey)) {
            val bytes = pictures?.optString(hash)?.takeIf { it.isNotEmpty() }?.let {
                try { Base64.decode(it, Base64.DEFAULT) } catch (_: IllegalArgumentException) { null }
            }
            val stored = bytes?.takeIf { AppearancePictures.sha256(it) == hash }
                ?.let { AppearancePictures.store(context, it).first }
            if (stored == null) { missing++; unavailable += key; kept.remove(key) }
        }
        val look = Look(kept, backdrops, attribution.takeUnless { it.author.isBlank() && it.credits.isBlank() })
        return PackageRead.Ready(
            json.optString("name").take(48), attribution.author, attribution.credits,
            look, Appearance.refused(look), json.keys().asSequence().filter { it !in KNOWN }.toSet(),
            missing, unavailable = unavailable,
        )
    }

    private fun versionRefusal(json: JSONObject): PackageRead? {
        val schema = version(json, "schemaVersion")
        val minimum = version(json, "minimumFeatureVersion", 0L)
        if (schema == null || minimum == null) return PackageRead.NotAPackage
        return if (schema > SCHEMA || minimum > FEATURE) PackageRead.Newer else null
    }

    private fun version(json: JSONObject, name: String, absent: Long? = null): Long? {
        if (!json.has(name)) return absent
        val raw = json.opt(name)
        val value: Long? = if (raw is Int) raw.toLong() else if (raw is Long) raw else null
        return value?.takeIf { it >= 0 }
    }

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9 ._-]"), "_").take(48).ifBlank { "Look" }
}

/** finishWrite can log a failed rename; only confirmed, synced bytes acknowledge a durable look or original. */
internal fun publishAppearanceFile(target: AtomicFile, bytes: ByteArray): Boolean = try {
    val stream = target.startWrite()
    try {
        stream.write(bytes)
        stream.fd.sync()
        target.finishWrite(stream)
    } catch (error: IOException) { target.failWrite(stream); throw error }
    val directory = Os.open(checkNotNull(target.baseFile.parentFile).absolutePath,
        OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
    try {
        if (!OsConstants.S_ISDIR(Os.fstat(directory).st_mode)) throw IOException("Unavailable appearance folder")
        Os.fsync(directory)
    } finally { Os.close(directory) }
    val file = target.baseFile
    // The rename went through (KeptAtomicFile throws when it does not), so a read-back that cannot run now says
    // nothing against these bytes: never "not saved" over a file that holds them (the inventory sweep after Codex's
    // seventeenth re-audit, 16-05's pattern). Bytes read back that differ are still not saved.
    try {
        file.isFile && file.length() == bytes.size.toLong() && file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var offset = 0
            while (offset < bytes.size) {
                val count = input.read(buffer, 0, minOf(buffer.size, bytes.size - offset))
                if (count <= 0 || !Arrays.equals(buffer, 0, count, bytes, offset, offset + count)) return@use false
                offset += count
            }
            input.read() == -1
        }
    } catch (_: IOException) { true }
} catch (_: IOException) { false }
  catch (_: SecurityException) { false }
  catch (_: android.system.ErrnoException) { false }
