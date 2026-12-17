/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserManager
import com.goldenageretro.launcher.ManualFollowStorage
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.apps.AndroidGameChoices
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.PortableSettingsBackup
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Section-by-section restore handlers and bounded file helpers supporting [Backups]. */
internal object BackupRestoreHandlers {

    fun restoreAppearance(context: Context, bytes: ByteArray, pictures: Map<String, ByteArray>): SectionResult {
        val look = Look.of(WholeJson.obj(String(bytes, Charsets.UTF_8)))
        var missing = 0
        val kept = look.backdrops.filterValues { hash ->
            val stored = pictures[hash]?.let { AppearancePictures.store(context, it).first }
            (stored == hash).also { if (!it) missing++ }
        }
        // A cover overlay whose picture is not in the backup is left out and counted, never drawn missing (INV-695).
        val overlays = look.overrides.filterKeys(ThemeResolver::isOverlayKey).filter { (_, hash) ->
            val stored = pictures[hash]?.let { AppearancePictures.store(context, it).first }
            (stored == hash).also { if (!it) missing++ }
        }
        val overrides = look.overrides.filterKeys { !ThemeResolver.isOverlayKey(it) } + overlays
        val restored = look.copy(backdrops = kept, overrides = overrides)
        val ok = Appearance.commit(restored)
        return SectionResult(
            BackupSection.APPEARANCE,
            if (ok) Backups.appearanceCount984(restored) else 0,
            missing,
            if (ok) 0 else 1,
        )
    }

    suspend fun restoreSettings(context: Context, bytes: ByteArray, settingsFiles: List<String>): SectionResult {
        val json = WholeJson.obj(String(bytes, Charsets.UTF_8))
        val legacy = if (json.has("manual-follow") || json.has("manual-follow.pending")) {
            ManualFollowStorage.restoring(context) {
                restoreSettingsEntries(context, json, settingsFiles)
            }
        } else restoreSettingsEntries(context, json, settingsFiles)
        var applied = legacy.applied
        var failed = legacy.failed
        for (name in PortableSettingsBackup.names.filter { json.has(it) }) {
            val restored = try {
                PortableSettingsBackup.restore(context, name, json.getString(name))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (restored) applied++ else failed++
        }
        return legacy.copy(applied = applied, failed = failed)
    }

    suspend fun restoreFlags(context: Context, bytes: ByteArray, local: LocalGames, favorite: Boolean): SectionResult {
        val shelf = LibraryShelf.open(context)
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        val seenGameIds = HashSet<UUID>()
        var applied = 0
        var notFound = 0
        var failed = 0
        for (index in 0 until list.length()) {
            val ref = GameRef.of(list.getJSONObject(index)) ?: continue
            val game = local.find(ref)
            if (game == null) { notFound++; continue }
            if (!seenGameIds.add(game.gameId)) continue
            if ((if (favorite) game.favorite else game.hidden) == true) { applied++; continue }
            try {
                val write = if (favorite) shelf.favorite(game, true) else shelf.hide(game, true)
                if (write == ShelfWrite.Saved) applied++ else failed++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed++
            }
        }
        val section = if (favorite) BackupSection.FAVORITES else BackupSection.HIDDEN
        return SectionResult(section, applied, notFound, failed)
    }

    suspend fun restoreCollections(context: Context, bytes: ByteArray, local: LocalGames): SectionResult {
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        var applied = 0
        var notFound = 0
        var failed = 0
        var full = 0
        val existing = existingCollections(context)
            ?: return SectionResult(BackupSection.COLLECTIONS, 0, 0, list.length())
        val entries = (0 until list.length()).map { index ->
            val item = list.getJSONObject(index)
            val portableId = if (item.has("id")) runCatching { UUID.fromString(item.getString("id")) }.getOrNull() else null
            Backups.ExportedCollectionIdentity(portableId, item.getString("name"))
        }
        val plan = Backups.planCollectionRestore(existing, entries) { UUID.randomUUID() }
        for (index in 0 until list.length()) {
            val item = list.getJSONObject(index)
            val name = item.getString("name")
            val target = plan[index]
            when (target.action) {
                Backups.CollectionPlanAction.CREATE -> {
                    when (BackupCollectionWrites.create(context, name, item.optLong("position", index.toLong()), target.id)) {
                        BackupCollectionWrites.Created.YES -> Unit
                        // At the device's limit the rest are named as such, not as failures (INV-614).
                        BackupCollectionWrites.Created.FULL -> { full++; continue }
                        BackupCollectionWrites.Created.NO -> { failed++; continue }
                    }
                }
                Backups.CollectionPlanAction.REACTIVATE -> {
                    if (!BackupCollectionWrites.reactivate(context, target.id)) {
                        failed++
                        continue
                    }
                }
                Backups.CollectionPlanAction.REUSE_ACTIVE -> Unit
            }
            val members = item.optJSONArray("members") ?: JSONArray()
            for (m in 0 until members.length()) {
                val game = GameRef.of(members.getJSONObject(m))?.let { local.find(it) }
                if (game == null) { notFound++; continue }
                if (BackupCollectionWrites.member(context, target.id, game)) applied++ else failed++
            }
        }
        return SectionResult(BackupSection.COLLECTIONS, applied, notFound, failed, full)
    }

    private suspend fun existingCollections(context: Context): List<Backups.ExistingCollectionIdentity>? {
        repeat(2) {
            val reads = BackupCollectionReads.openIncludingInactive(context)
            val found = ArrayList<Backups.ExistingCollectionIdentity>()
            var cursor: CollectionListCursor? = null
            var whole = true
            do {
                val page = reads.list(cursor) as? CollectionListRead.Ready
                if (page == null) { whole = false; break }
                page.items.forEach {
                    found.add(Backups.ExistingCollectionIdentity(it.collectionId, it.name, active = it.active))
                }
                cursor = page.next
            } while (cursor != null)
            if (whole) return found
        }
        return null
    }

    fun restoreAndroid(context: Context, bytes: ByteArray): SectionResult {
        val list = WholeJson.array(String(bytes, Charsets.UTF_8))
        val serial = (context.getSystemService(Context.USER_SERVICE) as? UserManager)
            ?.getSerialNumberForUser(Process.myUserHandle())
            ?: return SectionResult(BackupSection.ANDROID_GAMES, 0, 0, 1)
        var applied = 0
        var notFound = 0
        var failed = 0
        val choices = AndroidGameChoices(context)
        for (index in 0 until list.length()) {
            val pkg = list.optString(index)
            val installed = try {
                context.packageManager.getApplicationInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
            if (!installed) { notFound++; continue }
            if (choices.set(pkg, serial, add = true)) applied++ else failed++
        }
        return SectionResult(BackupSection.ANDROID_GAMES, applied, notFound, failed)
    }

    fun restoreCustom(context: Context, bytes: ByteArray): SectionResult {
        if (WholeJson.obj(String(bytes, Charsets.UTF_8)).length() == 0) {
            return SectionResult(BackupSection.CUSTOM_SOURCE, 0, 0, 0)
        }
        return when (CustomProviders.restore(context, bytes)) {
            CustomProviders.Restoring.APPLIED -> SectionResult(BackupSection.CUSTOM_SOURCE, 1, 0, 0)
            CustomProviders.Restoring.KEPT_EXISTING -> SectionResult(BackupSection.CUSTOM_SOURCE, 0, 1, 0)
            CustomProviders.Restoring.FAILED -> SectionResult(BackupSection.CUSTOM_SOURCE, 0, 0, 1)
        }
    }
}

internal data class BackupLookupKey(val platform: String, val plainTitle: String)

/**
 * Edition-preserving portable identity matcher for backup restore (`INV-GB-01`).
 *
 * A restore can mutate only a game whose edition is consistent with the portable reference:
 * coarse title collisions never short-circuit past edition-significant punctuation or conflicting filenames,
 * while benign renames of the same edition (e.g. adding region/verification tags or changing container extension)
 * remain restorable when edition identity agrees.
 */
internal object BackupGameMatcher {
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
    private val NON_EDITION = Regex("[^\\p{L}\\p{N}+!'#&*?²³]+")
    private val BRACKET_TAG = Regex("\\(([^)]+)\\)|\\[([^\\]]+)\\]")
    private val REGION_TAGS = setOf(
        "usa", "us", "u", "japan", "jp", "jpn", "j", "europe", "eu", "eur", "e",
        "world", "w", "uk", "france", "fr", "germany", "de", "spain", "es", "italy", "it",
        "korea", "kr", "asia", "australia", "au", "brazil", "br", "canada", "ca", "china", "cn",
    )
    private val REV_TAG = Regex("^(?:rev\\s*[a-z0-9.]+|v\\d+(?:\\.\\d+)*|ver\\.?\\s*\\d+(?:\\.\\d+)*|beta\\s*\\d*|proto\\s*\\d*)$")
    private val DISC_TAG = Regex("^(?:disc|disk|cd|side|tape)\\s*[a-z0-9]+$")

    fun plainKey(title: String): String =
        title.lowercase(Locale.ROOT).replace(NON_ALNUM, " ").trim()

    fun editionTitleKey(title: String): String = title
        .replace('＋', '+')
        .replace('！', '!')
        .replace('’', '\'')
        .replace('‘', '\'')
        .lowercase(Locale.ROOT)
        .replace(NON_EDITION, " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    fun fileEditionStem(fileName: String): String {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val withoutExt = base.substringBeforeLast('.', base)
        val withoutTags = BRACKET_TAG.replace(withoutExt, " ")
        return editionTitleKey(withoutTags)
    }

    private fun extractTagCategories(fileName: String): Map<String, Set<String>> {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
        val withoutExt = base.substringBeforeLast('.', base)
        val regions = LinkedHashSet<String>()
        val revs = LinkedHashSet<String>()
        val discs = LinkedHashSet<String>()
        for (match in BRACKET_TAG.findAll(withoutExt)) {
            val raw = (match.groupValues[1].ifEmpty { match.groupValues[2] })
                .lowercase(Locale.ROOT)
                .trim()
                .replace(Regex("\\s+"), " ")
            if (raw.isEmpty()) continue
            val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            for (part in parts) {
                when {
                    part in REGION_TAGS -> regions.add(part)
                    REV_TAG.matches(part) -> revs.add(part)
                    DISC_TAG.matches(part) -> discs.add(part)
                }
            }
        }
        return mapOf("region" to regions, "rev" to revs, "disc" to discs)
    }

    fun filesEditionCompatible(refFile: String, candidateFile: String): Boolean {
        val refBase = refFile.substringAfterLast('/').substringAfterLast('\\')
        val candBase = candidateFile.substringAfterLast('/').substringAfterLast('\\')
        if (refBase == candBase) return true
        val refStem = fileEditionStem(refBase)
        val candStem = fileEditionStem(candBase)
        if (refStem.isEmpty() || candStem.isEmpty() || refStem != candStem) return false
        val refTags = extractTagCategories(refBase)
        val candTags = extractTagCategories(candBase)
        for (cat in listOf("region", "rev", "disc")) {
            val r = refTags[cat].orEmpty()
            val c = candTags[cat].orEmpty()
            if (r.isNotEmpty() && c.isNotEmpty() && r != c) return false
        }
        return true
    }

    suspend fun <T> resolve(
        ref: GameRef,
        coarseCandidates: List<T>,
        titleOf: (T) -> String,
        fileOf: suspend (T) -> String?,
    ): T? {
        if (coarseCandidates.isEmpty()) return null
        val refEdition = editionTitleKey(ref.title)
        if (coarseCandidates.size > 1) {
            val wantFile = ref.file ?: return null
            val matched = ArrayList<T>()
            for (candidate in coarseCandidates) {
                if (editionTitleKey(titleOf(candidate)) != refEdition) continue
                if (fileOf(candidate) == wantFile) matched.add(candidate)
            }
            return matched.singleOrNull()
        }
        val only = coarseCandidates.single()
        if (editionTitleKey(titleOf(only)) != refEdition) return null
        val wantFile = ref.file
        if (wantFile != null) {
            val candFile = fileOf(only)
            if (candFile != null && !filesEditionCompatible(wantFile, candFile)) return null
        }
        return only
    }
}

/** This device's games, indexed by platform and plain title once per restore (IMP-11.03, `INV-GB-01`). */
internal class LocalGames(private val context: Context) {
    private var index: Map<BackupLookupKey, List<LibraryGamePreview>>? = null
    private val launches = GameLaunches.open(context)

    suspend fun find(ref: GameRef): LibraryGamePreview? {
        val all = index ?: LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null)
            .mapNotNull { game ->
                val platform = game.platformId ?: return@mapNotNull null
                val title = game.title ?: return@mapNotNull null
                BackupLookupKey(SearchLibrary.canonicalSystem(platform), BackupGameMatcher.plainKey(title)) to game
            }
            .groupBy({ it.first }, { it.second }).also { index = it }
        val candidates = all[
            BackupLookupKey(SearchLibrary.canonicalSystem(ref.platform), BackupGameMatcher.plainKey(ref.title)),
        ].orEmpty()
        return BackupGameMatcher.resolve(
            ref = ref,
            coarseCandidates = candidates,
            titleOf = { it.title.orEmpty() },
            fileOf = { game ->
                val docId = when (val src = launches.source(game.gameId.toString())) {
                    is LaunchSource.Ready -> src.documentId
                    is LaunchSource.FolderAway -> src.documentId
                    else -> null
                }
                docId?.substringAfterLast('/')
            },
        )
    }
}

/** Ends a read past [limit] bytes, so a huge or endless file cannot fill memory. */
internal class CountingStream(private val input: InputStream, private val limit: Long) : InputStream() {
    class TooLong : IOException("too long")
    private var count = 0L
    override fun read(): Int = input.read().also { if (it >= 0 && ++count > limit) throw TooLong() }
    override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also {
        if (it > 0) { count += it; if (count > limit) throw TooLong() }
    }
    override fun close() = input.close()
}

private const val SMALL_SETTING_BYTES = 64 * 1024

/** Settings file capture preserves unrelated legacy bytes and bounds the two Manual values. */
internal fun captureSettingsFiles(context: Context, names: List<String>): JSONObject {
    val settings = JSONObject()
    names.forEach { name ->
        if (name == PanelChoice.SAVED) {
            PanelChoice(context).backupValue()?.let { settings.put(name, it) }
        } else if (name == "manual-follow" || name == "manual-follow.pending") {
            ManualFollowStorage(context).backupValue(name)?.let { settings.put(name, it) }
        } else if (name == "media-extras" || name == "scrape-choice") {
            val file = File(context.filesDir, name)
            val bytes = try {
                KeptAtomicFile(file).readFully()
            } catch (missing: FileNotFoundException) {
                if (file.exists() || File(file.path + ".bak").exists()) throw missing else null
            }
            bytes?.takeIf { it.size < SMALL_SETTING_BYTES }?.let { settings.put(name, String(it, Charsets.UTF_8)) }
        } else File(context.filesDir, name).takeIf { it.isFile && it.length() < SMALL_SETTING_BYTES }
            ?.let { settings.put(name, it.readText()) }
    }
    return settings
}

internal fun restoreSettingsEntries(context: Context, json: JSONObject, names: List<String>): SectionResult {
    var applied = 0
    var failed = 0
    for (name in json.keys()) {
        if (name !in names) continue
        if (name == PanelChoice.SAVED) {
            val kept = try {
                PanelChoice(context).save(PanelChoice.decode(json.getString(name)))
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (kept) applied++ else failed++
            continue
        }
        if (name == "manual-follow" || name == "manual-follow.pending") {
            val kept = ManualFollowStorage(context).restoreValue(name, json.getString(name))
            if (kept) applied++ else failed++
            continue
        }
        val value = json.getString(name)
        val kept = when (name) {
            "media-extras" -> value.trim().let { it == "0" || it == "1" } &&
                MediaExtras.set(context, value.trim() == "1")
            "scrape-choice" -> ScrapeChoice.parse(value)?.let { ScrapeChoice(context).save(it) } == true
            else -> false
        }
        if (kept) applied++ else failed++
    }
    return SectionResult(BackupSection.SETTINGS, applied, 0, failed)
}
