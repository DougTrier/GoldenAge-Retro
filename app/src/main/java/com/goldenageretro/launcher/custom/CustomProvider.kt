/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.custom

import com.goldenageretro.launcher.backup.BackupFileWrites
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.RandomGameEngine
import com.goldenageretro.launcher.ReelGame
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScreenScraperJson
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.EndpointImageRole
import com.goldenageretro.persistence.EndpointPlaceholder
import com.goldenageretro.persistence.EndpointRefusal
import com.goldenageretro.persistence.EndpointValidation
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderEndpointDefinition
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ScopedCredential
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Where a response's values are (SCRAPERS.md "limited response-field mappings"): dotted paths of object keys and small
 * array indexes only, never an expression or pattern. [results] names the list of matches ("" when the answer is the
 * list itself, or one match); [title] and [images] are read from the first match.
 */
internal class ResponseMap private constructor(val results: List<String>, val title: List<String>?,
    val images: Map<EndpointImageRole, List<String>>) {
    companion object {
        private val SEGMENT = Regex("[A-Za-z0-9_-]{1,64}")
        private const val MAX_DEPTH = 8
        private const val MAX_INDEX = 99

        /** The map in [json], or null when a path is malformed or an image role is not one the definition declares. */
        fun parse(json: JSONObject, roles: Set<EndpointImageRole>): ResponseMap? {
            val known = setOf("results", "title", "images")
            if (json.keys().asSequence().any { it !in known }) return null
            val results = path(json.optString("results", "")) ?: return null
            val title = if (json.has("title")) path(json.getString("title")) ?: return null else null
            val images = json.optJSONObject("images") ?: return null
            val map = LinkedHashMap<EndpointImageRole, List<String>>()
            for (name in images.keys()) {
                val role = EndpointImageRole.entries.firstOrNull { it.wire == name }?.takeIf { it in roles } ?: return null
                map[role] = path(images.optString(name, "")) ?: return null
            }
            return if (map.isEmpty()) null else ResponseMap(results, title, map)
        }

        private fun path(text: String): List<String>? {
            if (text.isEmpty()) return emptyList()
            val parts = text.split('.')
            if (parts.size > MAX_DEPTH || parts.any { !SEGMENT.matches(it) }) return null
            if (parts.any { part -> part.all(Char::isDigit) && part.toInt() > MAX_INDEX }) return null
            return parts
        }

        /** The value at [path] under [root], following object keys and array indexes; null when anything is missing. */
        fun at(root: Any?, path: List<String>): Any? = path.fold(root) { node, key ->
            when (node) {
                is JSONObject -> node.opt(key)
                is JSONArray -> key.toIntOrNull()?.let { node.opt(it) }
                else -> null
            } ?: return null
        }
    }
}

/** A custom art source checked and ready: its connection, definition and response map. */
internal class CustomSource(val name: String, val connection: ProviderConnection, val definition: ProviderEndpointDefinition,
    val response: ResponseMap, val text: String, val keyHeader: String?)

/** Checking a pasted definition: ready, or the one reason it was refused. */
internal sealed interface CustomCheck {
    class Ready(val source: CustomSource) : CustomCheck
    data object NotJson : CustomCheck
    data object BadName : CustomCheck
    data object BadHeader : CustomCheck
    data class Refused(val refusal: EndpointRefusal, val field: String?) : CustomCheck
    data object BadResponseMap : CustomCheck
}

/** What a Test one game found; nothing is saved by it. */
internal sealed interface CustomTest {
    data class Found(val game: String, val request: String, val status: Int, val title: String?,
        val roles: List<EndpointImageRole>, val refusedMedia: Int, val picture: Bitmap?) : CustomTest
    data object NoGame : CustomTest
    data object MissingValue : CustomTest
    data object KeyUnavailable : CustomTest
    data class Answered(val request: String, val status: Int) : CustomTest
    data object TooLarge : CustomTest
    data object Unreadable : CustomTest
    data object Unreachable : CustomTest
    data object Paused : CustomTest
}

/**
 * A person's own art source (IMP-09.04, SCRAPERS.md custom provider contract): a versioned, data-only definition checked
 * by [ProviderEndpointDefinition.validate] with a limited response map, an optional key kept in the protected vault and
 * sent only as a header to the source's own origin (INV-49, INV-113), and a Test one game preview through the shared
 * bounded client (INV-28, INV-112). Applying a source never rewrites the library; a test saves nothing.
 */
internal object CustomProviders {
    val ID: UUID = UUID.fromString("c3d4e5f6-0718-4293-a4b5-c6d7e8f90a1b")
    private val HEADER = Regex("[A-Za-z0-9-]{1,64}")

    private fun file(context: Context) =
        KeptAtomicFile(File(context.applicationContext.filesDir, "custom-provider.json"))

    fun check(name: String, keyHeader: String, text: String): CustomCheck {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > 64) return CustomCheck.BadName
        val header = keyHeader.trim().ifEmpty { null }
        if (header != null && !HEADER.matches(header)) return CustomCheck.BadHeader
        val root = try { ScreenScraperJson.parseObject(text) } catch (_: JSONException) { return CustomCheck.NotJson }
        val endpoint = root.optJSONObject("endpoint") ?: return CustomCheck.Refused(EndpointRefusal.MissingField, "endpoint")
        val origin = endpoint.optString("origin")
        val connection = ProviderConnection.create(ID, cleanName, true, origin, ProviderNetworkScope.PublicInternet,
            if (header == null) ProviderAuthentication.None else ProviderAuthentication.HeaderToken, header)
            ?: return CustomCheck.Refused(EndpointRefusal.BadOrigin, "origin")
        val definition = when (val checked = ProviderEndpointDefinition.validate(connection, plain(endpoint))) {
            is EndpointValidation.Valid -> checked.definition
            is EndpointValidation.Invalid -> return CustomCheck.Refused(checked.refusal, checked.field)
        }
        val response = root.optJSONObject("response")?.let { ResponseMap.parse(it, definition.imageRoles) }
            ?: return CustomCheck.BadResponseMap
        return CustomCheck.Ready(CustomSource(cleanName, connection, definition, response, text, header))
    }

    // Every write of the definition, by Save, Remove or a backup's restore, and the restore's check that none is saved,
    // one at a time (Codex release re-audit 15, finding 15-01): two writers share one ".new", so without this a
    // restore could say its source was applied while the editor's was the one kept.
    private val publishing = Any()

    /** Whether a definition is saved as the reader finds it: the file, or a backup an older AtomicFile left (15-04). */
    private fun present(context: Context): Boolean = file(context).baseFile.let {
        it.exists() || File(it.path + ".bak").exists()
    }

    /** The saved definition's bytes as the reader finds them, for a backup; null when none is saved. */
    fun backupBytes(context: Context): ByteArray? = synchronized(publishing) {
        try {
            file(context).readFully()
        } catch (missing: java.io.FileNotFoundException) {
            if (present(context)) throw missing else null
        }
    }

    /** How a backup's source was restored. */
    enum class Restoring { APPLIED, KEPT_EXISTING, FAILED }

    /**
     * Restores a backup's checked source [bytes] when no source is saved, as the reader finds it (the file, or an older
     * AtomicFile's backup of it: 15-04); an existing one is kept, never replaced. The check and the write are one step
     * with every other write of the definition, and the write is read back, so APPLIED means these bytes are the ones
     * saved (15-01).
     */
    fun restore(context: Context, bytes: ByteArray): Restoring = BackupFileWrites.changing {
        synchronized(publishing) {
            when {
                present(context) -> Restoring.KEPT_EXISTING
                BoundedRead.replaceChecked(file(context), bytes, MAX_DEFINITION) -> Restoring.APPLIED
                else -> Restoring.FAILED
            }
        }
    }

    /** The saved source's name, key header and definition text, or null when none is saved. */
    fun saved(context: Context): Triple<String, String, String>? = try {
        val json = WholeJson.obj(String(file(context).readFully(), Charsets.UTF_8))
        Triple(json.getString("name"), json.optString("keyHeader"), json.getString("definition"))
    } catch (_: IOException) { null } catch (_: JSONException) { null }

    /**
     * Writes [source]'s definition; whether it is on storage now. It is read back, so a write a reader beside it lost,
     * or a rename Android refused, is never "saved" (Codex release re-audit 14, finding 14-01), and [saveWithKey] keeps
     * no key for it.
     */
    fun save(context: Context, source: CustomSource): Boolean = publish(context, source) == BoundedRead.Replaced.SAVED

    /** [save], telling a definition not written from one whose read-back failed (Codex release re-audit 16, 16-05). */
    private fun publish(context: Context, source: CustomSource): BoundedRead.Replaced =
        BackupFileWrites.changing {
            synchronized(publishing) {
                BoundedRead.replaceVerified(file(context), JSONObject().put("name", source.name)
                    .put("keyHeader", source.keyHeader.orEmpty()).put("definition", source.text).toString()
                    .toByteArray(Charsets.UTF_8), MAX_DEFINITION)
            }
        }

    /** Deletes the saved definition, and any backup an older AtomicFile left of it; whether both are gone. */
    fun remove(context: Context): Boolean = BackupFileWrites.changing {
        synchronized(publishing) {
            val target = file(context)
            target.delete()
            !present(context)
        }
    }

    /** What a [saveWithKey] kept. */
    enum class Saving {
        /** The definition, and the typed key when there was one. */
        SAVED,

        /** The definition was saved; its typed key may or may not have been kept. */
        KEY_UNCONFIRMED,

        /** Nothing: the definition could not be written, and no key was kept. */
        NOT_SAVED,

        /**
         * The definition was written but could not be read back, so it may or may not be saved; no key was kept beside
         * it, and no Save is said to have failed over a definition that may be on storage (16-05).
         */
        UNCONFIRMED,
    }

    // A Save and a Remove never run at once: a Save's key kept after a Remove forgot the key, and before it deleted the
    // definition, would be left with no source while the page said Removed.
    private val changing = Mutex()

    /**
     * Saves [source] and, when it has a key header and [key] is typed, its key (INV-113). The definition is written
     * first and the key only beside a definition that was saved, so a failed Save never leaves a key in the vault with
     * no source to show or remove it by (Codex release re-audit 13, finding 13-01). One at a time with [removeWithKey].
     */
    suspend fun saveWithKey(context: Context, source: CustomSource, key: String?): Saving = changing.withLock {
        when (withContext(Dispatchers.IO) { publish(context, source) }) {
            BoundedRead.Replaced.SAVED -> Unit
            BoundedRead.Replaced.NOT_SAVED -> return@withLock Saving.NOT_SAVED
            BoundedRead.Replaced.UNCONFIRMED -> return@withLock Saving.UNCONFIRMED
        }
        val typed = key?.trim()?.ifEmpty { null }
        if (source.keyHeader == null || typed == null) return@withLock Saving.SAVED
        val login = key(context, source)
        val observed = (login.observe() as? CredentialResult.Success)?.value
            ?: return@withLock Saving.KEY_UNCONFIRMED
        val kept = login.save(observed, source.name, typed) is CredentialResult.Success
        if (kept) Saving.SAVED else Saving.KEY_UNCONFIRMED
    }

    /**
     * Removes the saved source and forgets its key (INV-113, INV-382; the pre-release sweep before Codex release
     * re-audit 13, and finding 13-01). The custom source's one vault entry, which its ID names, is always read, whether
     * or not a definition is saved or the page checked one: a key left by an earlier Save whose definition was never
     * written is found too. The entry is reached as the source saved (or, when the saved one cannot be read, as last
     * [checked] on the page, or else by the ID alone); a key or a pending change in it is forgotten first, then the
     * definition deleted, so a key that cannot be forgotten keeps its source and Remove can be tried again. Whether
     * both were done; never "removed" while the key stays or when the vault could not be read. One at a time with
     * [saveWithKey].
     */
    suspend fun removeWithKey(context: Context, checked: CustomSource?): Boolean =
        changing.withLock { removing(context, checked) }

    private suspend fun removing(context: Context, checked: CustomSource?): Boolean {
        val saved = withContext(Dispatchers.IO) {
            saved(context)?.let { (name, header, text) -> (check(name, header, text) as? CustomCheck.Ready)?.source }
        }
        val login = (saved ?: checked)?.let { key(context, it) }
            ?: UserKeyLogin(context, ID, UNREADABLE_NAME, UNREADABLE_ORIGIN)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return false
        val kept = observed.snapshot.hasCredential || observed.snapshot.pending
        if (kept && login.forget(observed) !is CredentialResult.Success) return false
        return withContext(Dispatchers.IO) { remove(context) }
    }

    /** The key's vault entry, scoped to [source]'s own origin. */
    fun key(context: Context, source: CustomSource) = UserKeyLogin(context, ID, source.name, source.connection.origin.canonical)

    /** Asks [source] about one game from the Library, with [secret] as its key when it has one; saves nothing. */
    suspend fun test(context: Context, https: BoundedHttps, source: CustomSource, secret: String?): CustomTest =
        RandomGameEngine.pool(context).randomOrNull()?.let { ask(context, https, source, secret, it) } ?: CustomTest.NoGame

    /** Asks [source] about [game]; [test]'s request, separate so its game can be named. Saves nothing. */
    suspend fun ask(context: Context, https: BoundedHttps, source: CustomSource, secret: String?, game: ReelGame): CustomTest {
        val values = HashMap<EndpointPlaceholder, String>()
        values[EndpointPlaceholder.Title] = game.title
        values[EndpointPlaceholder.Platform] = SearchLibrary.canonicalSystem(game.platformId)
        values[EndpointPlaceholder.Page] = "1"
        values[EndpointPlaceholder.Region] = Locale.getDefault().country.ifEmpty { "US" }
        values[EndpointPlaceholder.Language] = Locale.getDefault().language.ifEmpty { "en" }
        val hashes = source.definition.placeholders.intersect(setOf(EndpointPlaceholder.Crc32, EndpointPlaceholder.Md5,
            EndpointPlaceholder.Sha1, EndpointPlaceholder.Size, EndpointPlaceholder.FileName))
        if (hashes.isNotEmpty()) OneGameScrape(context).fingerprint(game.id)?.let { print ->
            values[EndpointPlaceholder.Crc32] = print.crc32
            values[EndpointPlaceholder.Md5] = print.md5
            values[EndpointPlaceholder.Sha1] = print.sha1
            values[EndpointPlaceholder.Size] = print.size.toString()
            print.innerName?.let { values[EndpointPlaceholder.FileName] = it }
        }
        val url = source.definition.lookupUrl(values) ?: return CustomTest.MissingValue
        val target = HttpsTarget.parse(url) ?: return CustomTest.MissingValue
        val credential = secret?.let { key ->
            val bytes = key.toByteArray(Charsets.UTF_8)
            try { ScopedCredential.of(source.connection, bytes) } finally { bytes.fill(0) } ?: return CustomTest.KeyUnavailable
        }
        val agent = "GoldenageRetro/${BuildConfig.VERSION_NAME}"
        val answer = credential.use { https.get(HttpsRequest(target, BodyRole.Api, agent, ProviderNetworkScope.PublicInternet, it)) }
        val body = when (answer) {
            is HttpsResult.Answered -> if (answer.status != 200) return CustomTest.Answered(url, answer.status) else answer.body
            is HttpsResult.Paused, is HttpsResult.Throttled -> return CustomTest.Paused
            else -> return CustomTest.Unreachable
        }
        if (body.size > source.definition.maxResponseBytes) return CustomTest.TooLarge
        val root = try { JSONTokenRoot.parse(String(body, Charsets.UTF_8)) } catch (_: JSONException) { return CustomTest.Unreadable }
        val list = ResponseMap.at(root, source.response.results)
        val first = if (list is JSONArray) list.opt(0) else list
        val title = source.response.title?.let { ResponseMap.at(first, it) as? String }?.take(160)
        val urls = source.response.images.mapNotNull { (role, path) -> (ResponseMap.at(first, path) as? String)?.let { role to it } }
        val allowed = urls.filter { source.definition.allowsMedia(it.second) }
        val picture = allowed.firstOrNull()?.second?.let { picture(https, it, source, agent) }
        return CustomTest.Found(game.title, url, 200, title, allowed.map { it.first }, urls.size - allowed.size, picture)
    }

    /** The first allowed picture, within the definition's media limit, decoded small; no key travels with it. */
    private fun picture(https: BoundedHttps, url: String, source: CustomSource, agent: String): Bitmap? {
        val target = HttpsTarget.parse(url) ?: return null
        val answer = https.get(HttpsRequest(target, BodyRole.Media, agent)) as? HttpsResult.Answered ?: return null
        if (answer.status != 200 || answer.body.size > source.definition.maxMediaBytes) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(answer.body, 0, answer.body.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || width > MAX_PREVIEW_SOURCE_SIDE || height > MAX_PREVIEW_SOURCE_SIDE ||
            width.toLong() * height.toLong() > MAX_PREVIEW_SOURCE_PIXELS) return null
        var sample = 1
        while (maxOf(width, height) / sample > PREVIEW_PX) sample *= 2
        return BitmapFactory.decodeByteArray(answer.body, 0, answer.body.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** The definition as plain maps, lists, strings and whole numbers, the form the validator reads. */
    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> LinkedHashMap<String, Any?>().apply { for (key in value.keys()) put(key, plain(value.opt(key))) }
        is JSONArray -> (0 until value.length()).map { plain(value.opt(it)) }
        JSONObject.NULL -> null
        is Int, is Long, is String, is Boolean -> value
        is Number -> if (value.toDouble() == value.toLong().toDouble()) value.toLong() else value
        else -> value
    }

    /** Whether a saved key can be read for [source]; the key itself only reaches [action]. */
    suspend fun <T> withKey(context: Context, source: CustomSource, action: suspend (String?) -> T): T? {
        if (source.keyHeader == null) return action(null)
        val login = key(context, source)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return null
        if (!observed.signedIn) return null
        return (login.use(observed) { action(it.key) } as? CredentialResult.Success)?.value
    }

    private const val PREVIEW_PX = 512
    private const val MAX_PREVIEW_SOURCE_SIDE = 8_192
    private const val MAX_PREVIEW_SOURCE_PIXELS = 40_000_000L
    /** The most a saved definition file holds; staging refuses a larger one, which restore could not write. */
    const val MAX_DEFINITION = 1 shl 20
    // The name and origin a vault entry is reached by when no saved or checked definition names them; the entry is
    // the custom source's own, found by its ID, and nothing is ever sent to this origin.
    private const val UNREADABLE_NAME = "Custom art source"
    private const val UNREADABLE_ORIGIN = "https://custom-source.invalid"
}

/** A JSON answer whose top level is an object or a list. */
internal object JSONTokenRoot {
    fun parse(text: String): Any = text.trimStart().let {
        if (it.startsWith("[")) ScreenScraperJson.parseArray(it) else ScreenScraperJson.parseObject(it)
    }
}
