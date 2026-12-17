/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.security.http.ProviderPauses
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import org.json.JSONException
import org.json.JSONObject

/**
 * ScreenScraper's developer credentials from app/build.gradle.kts (IMP-09.06, INV-199) stay within the request boundary
 * and are never logged, shown or kept.
 */
internal object ScreenScraperCredentials {
    /** False in a build made without them: the ScreenScraper page then says so and nothing is sent. */
    val available: Boolean get() = BuildConfig.SS_DEV_ID.isNotEmpty() && BuildConfig.SS_DEV_PASSWORD.isNotEmpty()

    internal fun <T> use(action: (id: String, password: String) -> T): T =
        action(unmask(BuildConfig.SS_DEV_ID, "id"), unmask(BuildConfig.SS_DEV_PASSWORD, "password"))

    /** Reads back what app/build.gradle.kts wrote; the two must change together. */
    internal fun unmask(masked: ByteArray, label: String): String {
        val stream = keystream("goldenage.screenscraper.$label.${masked.size}.com.goldenageretro.launcher", masked.size)
        return String(ByteArray(masked.size) { i -> (masked[i].toInt() xor stream[i].toInt()).toByte() }, Charsets.UTF_8)
    }

    private fun keystream(seed: String, size: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var block = 0
        while (out.size() < size) out.write(MessageDigest.getInstance("SHA-256").digest("$seed#${block++}".toByteArray(Charsets.UTF_8)))
        return out.toByteArray().copyOf(size)
    }
}

/**
 * What ScreenScraper says about a user's account (`ssuserInfos`): the limits a batch must obey (IMP-09.10) and the account's
 * standing. A number ScreenScraper left out is null and shown as not given, never as zero.
 */
internal data class ScraperAccount(
    val name: String, val level: Int?, val contributions: Int?,
    val requestsToday: Int?, val maxRequestsPerDay: Int?, val failedToday: Int?, val maxFailedPerDay: Int?,
    val maxPerMinute: Int?, val maxThreads: Int?, val maxDownloadKbps: Int?, val lastVisit: String?, val region: String?,
)

/** One answer from ScreenScraper. A failure carries the provider's own words when it gave any, never a credential. */
internal sealed interface ScraperResult<out T> {
    data class Ok<T>(val value: T) : ScraperResult<T> {
        override fun toString(): String = "Ok"
    }
    /** The user name or password was refused. */
    data object WrongLogin : ScraperResult<Nothing>
    /** ScreenScraper does not know this game. */
    data object NotFound : ScraperResult<Nothing>
    /** The service is closed, over quota or refused this app; [message] is ScreenScraper's text. */
    data class Refused(val code: Int, val message: String) : ScraperResult<Nothing> {
        override fun toString(): String = "Refused($code)"
    }
    /** No network, a timeout, or an answer that could not be read. */
    data class Unreachable(val reason: String) : ScraperResult<Nothing>
    /** ScreenScraper asked Goldenage to slow down and may be asked again at [untilMillis]; nothing was sent (INV-434). */
    data class Paused(val untilMillis: Long) : ScraperResult<Nothing>
    data object NotInThisBuild : ScraperResult<Nothing>
    /** Protected storage is unavailable; no anonymous request substitutes for that failure. */
    data object CredentialsUnavailable : ScraperResult<Nothing>
}

/**
 * The ScreenScraper API (api2). HTTPS to one host only through the shared bounded client (IMP-17.02, baseline 492):
 * platform TLS 1.2+ with the host name verified explicitly (INV-242), every resolved address checked to be public and
 * connected to directly, redirects returned rather than followed, so the credentials in a request can never be carried
 * to another origin (INV-49). Blocking; call it off the main thread.
 */
internal object ScreenScraperClient {
    internal const val HOST = "api.screenscraper.fr"
    private const val SOFTWARE = "GoldenageRetro"
    @Volatile private var folder: File? = null
    @Volatile private var built: BoundedHttps? = null
    private val userAgent get() = "$SOFTWARE/${BuildConfig.VERSION_NAME}"

    /**
     * Gives the client the app's shared record of hosts that asked it to slow down (baseline 519, INV-434); the app calls
     * it as it starts. It keeps only the record's folder, never a Context, and reads nothing: the client is built and
     * the record read on the first request. Until then every request is refused rather than sent without a pause that
     * could be kept.
     */
    fun configure(context: Context) {
        folder = AppProviderPauses.folder(context)
        ScreenScraperRequests.configure(context)
    }

    private val https: BoundedHttps?
        get() = built ?: folder?.let { at ->
            synchronized(this) { built ?: BoundedHttps(pauses = ProviderPauses.shared(at)).also { built = it } }
        }

    /**
     * `ssuserInfos`: the account's name and limits, which also proves the login works (INV-FA-16).
     * Requires affirmative account evidence (`id` plus at least one recognized numeric/quota field) so an empty
     * `{"response":{"ssuser":{}}}` never authorizes saving credentials.
     */
    fun account(user: String, password: String): ScraperResult<ScraperAccount> {
        if (!ScreenScraperRequests.isHandler) return ScreenScraperRequests.account(user, password)
        return call("ssuserInfos.php", mapOf("ssid" to user, "sspassword" to password)) { json ->
            val account = json.getJSONObject("response").getJSONObject("ssuser")
            parseAccountObject(account) ?: throw JSONException("ScreenScraper ssuser missing affirmative account fields")
        }
    }

    /** Pure-Kotlin affirmative validation for `ssuserInfos` JSON bodies (INV-FA-16). */
    internal fun parseAccountResponseStrict(body: String): ScraperResult<ScraperAccount> {
        val root = ScreenScraperJson.parseStrictObject(body) ?: return ScraperResult.Unreachable("unreadable")
        val response = root["response"] as? Map<*, *> ?: return ScraperResult.Unreachable("unreadable")
        val ssuser = response["ssuser"] as? Map<*, *> ?: return ScraperResult.Unreachable("unreadable")
        fun text(key: String): String? = when (val v = ssuser[key]) {
            is String -> v.trim().takeIf { it.isNotEmpty() }
            is Long -> v.toString()
            else -> null
        }
        fun number(key: String): Int? = when (val v = ssuser[key]) {
            is Long -> v.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
        val id = text("id") ?: return ScraperResult.Unreachable("unreadable")
        val level = number("niveau")
        val contributions = number("contribution")
        val requestsToday = number("requeststoday")
        val maxRequestsPerDay = number("maxrequestsperday")
        val failedToday = number("requestskotoday")
        val maxFailedPerDay = number("maxrequestskoperday")
        val maxPerMinute = number("maxrequestspermin")
        val maxThreads = number("maxthreads")
        val maxDownloadKbps = number("maxdownloadspeed")
        val hasQuotaOrProfileMetric = listOf(
            level, contributions, requestsToday, maxRequestsPerDay, failedToday, maxFailedPerDay,
            maxPerMinute, maxThreads, maxDownloadKbps,
        ).any { it != null }
        if (!hasQuotaOrProfileMetric) return ScraperResult.Unreachable("unreadable")
        return ScraperResult.Ok(
            ScraperAccount(
                name = id, level = level, contributions = contributions,
                requestsToday = requestsToday, maxRequestsPerDay = maxRequestsPerDay,
                failedToday = failedToday, maxFailedPerDay = maxFailedPerDay,
                maxPerMinute = maxPerMinute, maxThreads = maxThreads,
                maxDownloadKbps = maxDownloadKbps, lastVisit = text("datedernierevisite"), region = text("favregion"),
            ),
        )
    }

    private fun parseAccountObject(account: JSONObject): ScraperAccount? {
        fun number(key: String) = if (account.has(key) && !account.isNull(key)) account.optString(key).trim().toIntOrNull() else null
        fun text(key: String) = if (account.has(key) && !account.isNull(key)) account.optString(key).trim().takeIf { it.isNotEmpty() } else null
        val id = text("id") ?: return null
        val level = number("niveau")
        val contributions = number("contribution")
        val requestsToday = number("requeststoday")
        val maxRequestsPerDay = number("maxrequestsperday")
        val failedToday = number("requestskotoday")
        val maxFailedPerDay = number("maxrequestskoperday")
        val maxPerMinute = number("maxrequestspermin")
        val maxThreads = number("maxthreads")
        val maxDownloadKbps = number("maxdownloadspeed")
        val hasQuotaOrProfileMetric = listOf(
            level, contributions, requestsToday, maxRequestsPerDay, failedToday, maxFailedPerDay,
            maxPerMinute, maxThreads, maxDownloadKbps,
        ).any { it != null }
        if (!hasQuotaOrProfileMetric) return null
        return ScraperAccount(
            name = id, level = level, contributions = contributions,
            requestsToday = requestsToday, maxRequestsPerDay = maxRequestsPerDay,
            failedToday = failedToday, maxFailedPerDay = maxFailedPerDay,
            maxPerMinute = maxPerMinute, maxThreads = maxThreads,
            maxDownloadKbps = maxDownloadKbps, lastVisit = text("datedernierevisite"), region = text("favregion"),
        )
    }

    /** `ssinfraInfos`: needs only the developer credentials, so it proves they are accepted. The count of scrapers online. */
    fun infrastructure(): ScraperResult<Int> {
        if (!ScreenScraperRequests.isHandler) return ScreenScraperRequests.infrastructure()
        return call("ssinfraInfos.php", emptyMap()) { json ->
        json.getJSONObject("response").getJSONObject("serveurs").optString("nbscrapeurs").toIntOrNull() ?: 0
    }

    }

    /**
     * `jeuInfos`: one game on ScreenScraper [system], by its file's [fingerprint] first when there is one, with its file name
     * (and size when known) beside it (IMP-09.11, INV-FA-16). Rejects empty `response.jeu` objects lacking affirmative
     * game identity so prior details are never overwritten by an unproven payload.
     */
    fun game(login: ScraperLogin.Saved?, system: Int, fileName: String, size: Long?,
        fingerprint: Fingerprint? = null): ScraperResult<ScrapedGame> {
        if (!ScreenScraperRequests.isHandler) return ScreenScraperRequests.game(login, system, fileName, size,
            fingerprint)
        return call("jeuInfos.php", gameQuery(system, fileName, size, fingerprint) + buildMap {
            login?.let { put("ssid", it.user); put("sspassword", it.password) }
        }) { json ->
            val parsed = ScrapedGame.read(json.getJSONObject("response").getJSONObject("jeu"))
            if (!hasAffirmativeGameEvidence(parsed)) throw JSONException("ScreenScraper jeu missing affirmative game identity")
            parsed
        }
    }

    /**
     * Requires an affirmative ScreenScraper game ID plus at least one usable metadata, media, or accepted non-empty
     * genre field (INV-FA-16): rejects `Observation.Absent`, `Observation.Rejected`, and empty `Observation.Complete`
     * so malformed or ID-only payloads never authorize metadata publication.
     */
    internal fun hasAffirmativeGameEvidence(game: ScrapedGame): Boolean {
        if (game.id.isNullOrBlank()) return false
        val hasUsableGenres = (game.genres as? com.goldenageretro.persistence.ScreenScraperGenreMap.Observation.Complete)
            ?.sourceIds?.isNotEmpty() == true
        return game.title != null ||
            game.description != null ||
            game.year != null ||
            game.publisher != null ||
            game.media.isNotEmpty() ||
            hasUsableGenres
    }

    /** Pure-Kotlin affirmative validation for `jeuInfos` JSON bodies matching [hasAffirmativeGameEvidence] (INV-FA-16). */
    internal fun hasAffirmativeGameJson(body: String): Boolean {
        val root = ScreenScraperJson.parseStrictObject(body) ?: return false
        val response = root["response"] as? Map<*, *> ?: return false
        val jeu = response["jeu"] as? Map<*, *> ?: return false
        val id = when (val rawId = jeu["id"]) {
            is String -> rawId.trim().takeIf { it.isNotEmpty() }
            is Long -> rawId.takeIf { it > 0L }?.toString()
            else -> null
        } ?: return false
        if (id.isEmpty()) return false
        val hasTitle = (jeu["noms"] as? List<*>)?.any { ((it as? Map<*, *>)?.get("text") as? String)?.isNotBlank() == true } == true
        val hasSynopsis = (jeu["synopsis"] as? List<*>)?.any { ((it as? Map<*, *>)?.get("text") as? String)?.isNotBlank() == true } == true
        val hasDates = (jeu["dates"] as? List<*>)?.any {
            val txt = (it as? Map<*, *>)?.get("text") as? String
            txt != null && txt.trim().take(4).toIntOrNull() in 1950..2100
        } == true
        val hasMedias = (jeu["medias"] as? List<*>)?.any { ((it as? Map<*, *>)?.get("url") as? String)?.isNotBlank() == true } == true
        val hasGenres = (jeu["genres"] as? List<*>)?.let { list ->
            list.isNotEmpty() && list.all { entry ->
                val raw = (entry as? Map<*, *>)?.get("id")
                val parsed = when (raw) {
                    is String -> raw.trim().toIntOrNull()
                    is Long -> raw.toInt()
                    else -> null
                }
                parsed != null && parsed > 0
            }
        } == true
        val hasPublisher = ((jeu["editeur"] as? Map<*, *>)?.get("text") as? String)?.isNotBlank() == true
        return hasTitle || hasSynopsis || hasDates || hasMedias || hasGenres || hasPublisher
    }

    /**
     * The game's part of a `jeuInfos` request: always its own system, so a same-named game on another platform can never
     * answer (T27, INV-27), the checksums first when known, then the name and size. No login is in it.
     */
    internal fun gameQuery(system: Int, fileName: String, size: Long?, fingerprint: Fingerprint?): Map<String, String> = buildMap {
        put("systemeid", system.toString()); put("romtype", "rom"); put("romnom", fingerprint?.innerName ?: fileName)
        (fingerprint?.size ?: size)?.let { put("romtaille", it.toString()) }
        fingerprint?.let { put("crc", it.crc32); put("md5", it.md5); put("sha1", it.sha1) }
    }

    /**
     * One media file from a URL ScreenScraper gave, no larger than [BodyRole.Media]'s 40 MiB. Only HTTPS on ScreenScraper's
     * own hosts is fetched, and redirects are refused, because its media URLs carry the credentials (INV-49, INV-199).
     * A larger file is refused rather than kept in part.
     */
    fun download(url: String): ByteArray? {
        if (!ScreenScraperRequests.isHandler) return ScreenScraperRequests.download(url)
        val target = HttpsTarget.parse(url)?.takeIf(::mediaHost) ?: return null
        val result = (https ?: return null).get(HttpsRequest(target, BodyRole.Media, userAgent))
        return (result as? HttpsResult.Answered)?.takeIf { it.status in 200..299 }?.body?.takeIf { it.isNotEmpty() }
    }

    /** ScreenScraper's own hosts over HTTPS: `screenscraper.fr` and its sub-domains, nothing else. */
    internal fun mediaHost(url: URL): Boolean = HttpsTarget.parse(url.toString())?.let(::mediaHost) ?: false

    private fun mediaHost(target: HttpsTarget): Boolean =
        target.host == "screenscraper.fr" || target.host.endsWith(".screenscraper.fr")

    /** The largest API answer read (baseline 121): far above any game or account answer, and never trimmed to fit. */
    internal val API_LIMIT: Int = BodyRole.Api.successCap

    /** The largest refusal read: ScreenScraper's are a line of text, and only [MESSAGE_LIMIT] characters are kept. */
    internal val ERROR_LIMIT: Int = BodyRole.Api.errorCap

    private fun <T> call(endpoint: String, extra: Map<String, String>, read: (JSONObject) -> T): ScraperResult<T> {
        if (!ScreenScraperCredentials.available) return ScraperResult.NotInThisBuild
        val client = https ?: return ScraperResult.Unreachable("not configured")
        return ScreenScraperCredentials.use { id, password ->
            val target = HttpsTarget.parse(requestUrl(endpoint, id, password, extra))
                ?: return@use ScraperResult.Unreachable("unusable request")
            val credentials = listOfNotNull(id, password, extra["ssid"], extra["sspassword"])
            answer(client.get(HttpsRequest(target, BodyRole.Api, userAgent)), credentials, read)
        }
    }

    /** Wire format only. Never render or log this URL. */
    internal fun requestUrl(endpoint: String, id: String, password: String, extra: Map<String, String>): String {
        val query = (mapOf("devid" to id, "devpassword" to password, "softname" to SOFTWARE,
            "output" to "json") + extra)
            .entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        return "https://$HOST/api2/$endpoint?$query"
    }

    /**
     * The bounded client's [result] as an answer (baseline 492): the same classification [respond] applies, so a
     * status means what it meant before. A redirect is a refusal with no text; a body over its cap is unreachable
     * under the name it always had, never cut short into an answer.
     */
    private fun <T> answer(result: HttpsResult, credentials: List<String>,
        read: (JSONObject) -> T): ScraperResult<T> = when (result) {
        is HttpsResult.Answered -> classify(result.status, result.body.toString(Charsets.UTF_8), credentials, read)
        is HttpsResult.Throttled -> classify(result.status, result.body.toString(Charsets.UTF_8), credentials, read)
        is HttpsResult.Redirected -> ScraperResult.Refused(result.status, "")
        is HttpsResult.Paused -> ScraperResult.Paused(result.untilMillis)
        is HttpsResult.Refused -> ScraperResult.Unreachable("refused destination")
        is HttpsResult.Failed -> ScraperResult.Unreachable(
            if (result.failure == Failure.TooLarge) ResponseTooLargeException::class.java.simpleName else result.cause)
    }

    /**
     * [connection]'s status and body as an answer (baseline 121). The caller opens, configures and disconnects it; this
     * reads one body, success or error, through its byte limit, and calls [read] at most once. A body over its limit is
     * unreachable, never cut short into an answer. Requests now go through [BoundedHttps]; this connection-shaped entry
     * keeps the baseline-121 fixtures driving the same [classify] the client's answers use.
     */
    internal fun <T> respond(connection: HttpsURLConnection, read: (JSONObject) -> T): ScraperResult<T> = try {
        val code = connection.responseCode
        val body = (if (code in 200..299) connection.inputStream?.use { ScreenScraperStreams.readCapped(it, API_LIMIT) }
            else connection.errorStream?.use { ScreenScraperStreams.readCapped(it, ERROR_LIMIT) })
            ?.toString(Charsets.UTF_8).orEmpty()
        classify(code, body, emptyList(), read)
    } catch (failure: java.io.IOException) {
        // The exception's class only: its message can carry the request URL, and with it the credentials.
        ScraperResult.Unreachable(failure.javaClass.simpleName)
    }

    private fun <T> classify(code: Int, body: String, credentials: List<String>,
        read: (JSONObject) -> T): ScraperResult<T> = when {
        // Nesting beyond ScreenScraperJson.MAX_DEPTH is a JSONException too (baseline 123): unreadable, never read.
        code in 200..299 -> try { ScraperResult.Ok(read(ScreenScraperJson.parseObject(body))) }
            catch (_: org.json.JSONException) { ScraperResult.Unreachable("unreadable answer") }
        // ScreenScraper answers a refused login with 401 or 403 and plain text (its API documentation).
        code == HttpURLConnection.HTTP_UNAUTHORIZED || (code == HttpURLConnection.HTTP_FORBIDDEN &&
            body.contains("identifiant", ignoreCase = true)) -> ScraperResult.WrongLogin
        // "Erreur : Rom/Iso/Dossier non trouvée !" (its API documentation: 404 for an unknown game).
        code == HttpURLConnection.HTTP_NOT_FOUND -> ScraperResult.NotFound
        else -> ScraperResult.Refused(code, refusalMessage(body, credentials))
    }

    /** A provider can echo the URL or login. Keep safe plain text only, before applying the display limit. */
    internal fun refusalMessage(body: String, credentials: List<String>): String {
        val message = body.trim()
        if (message.startsWith('{') || message.startsWith('[') || message.startsWith('<')) return ""
        val decoded = try { URLDecoder.decode(message, "UTF-8") } catch (_: IllegalArgumentException) { return "" }
        if (SENSITIVE_REPLY.containsMatchIn(message) || SENSITIVE_REPLY.containsMatchIn(decoded)) return ""
        if (credentials.any { it.isNotEmpty() && (it in message || it in decoded) }) return ""
        return message.take(MESSAGE_LIMIT)
    }

    private val SENSITIVE_REPLY = Regex("""https?://|\b(?:devid|devpassword|ssid|sspassword)\b""", RegexOption.IGNORE_CASE)
    private const val MESSAGE_LIMIT = 200
}
