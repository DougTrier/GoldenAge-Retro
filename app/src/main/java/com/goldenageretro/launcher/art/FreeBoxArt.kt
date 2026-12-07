/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.content.Context
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/** What one request for free box art came to. */
internal sealed interface FreeArtOutcome {
    /** [kept] pictures were saved; zero when every kind the game lacked was not found. */
    data class Saved(val kept: Int, val failures: Int = 0, val stoppedBy: FreeArtStop? = null) : FreeArtOutcome
    /** The game already has every picture this source offers; nothing was requested. */
    data object AlreadyHasArt : FreeArtOutcome
    /** The game's system has no folder in the free library. */
    data object NoSystem : FreeArtOutcome
    /** The free library has no picture under this game's name. */
    data object NotFound : FreeArtOutcome
    /** The index or game identity did not support a conclusive negative lookup. */
    data object LookupIncomplete : FreeArtOutcome
    /** The source filename and verified contents identify different games. */
    data object IdentityConflict : FreeArtOutcome
    /** The request failed or the server asked for less; nothing was saved. */
    data object Unavailable : FreeArtOutcome
    data object CredentialsRejected : FreeArtOutcome
    data class Blocked(val reason: FreeArtStop) : FreeArtOutcome
}

internal enum class FreeArtStop { EndpointUnavailable, RateLimited, Offline, LowSpace }

internal fun FreeArtStop.message(): Int = when (this) {
    FreeArtStop.EndpointUnavailable -> com.goldenageretro.launcher.R.string.freeart_endpoint_unavailable
    FreeArtStop.RateLimited -> com.goldenageretro.launcher.R.string.freeart_rate_limited
    FreeArtStop.Offline -> com.goldenageretro.launcher.R.string.freeart_unavailable
    FreeArtStop.LowSpace -> com.goldenageretro.launcher.R.string.bulk_scrape_low_space
}

/**
 * Box art with no account or setup (IMP-09.01): libretro's public thumbnail library, addressed by system and by the
 * game's No-Intro name, which most game files already carry. Nothing is downloaded until the person asks, for one game
 * or for every game without art (explicit consent). The person's own media and ScreenScraper's pictures always come
 * first: only kinds the game lacks are fetched, and nothing already saved is replaced. Every response is bounded, must
 * be a PNG, and goes through the shared bounded client with its pauses (INV-28, INV-434).
 */
internal object FreeBoxArt {
    private const val HOST = "https://raw.githubusercontent.com/libretro-thumbnails"
    private const val MAX_BYTES = 4L * 1024 * 1024

    /** At most this many names are asked for each kind of picture, best first (INV-652). */
    const val NAMES_TRIED = 4
    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** Libretro's folder for each canonical system; a system missing here has no free art. */
    private val SYSTEMS = mapOf(
        "gameboy" to "Nintendo - Game Boy", "gameboy-color" to "Nintendo - Game Boy Color",
        "gameboy-advance" to "Nintendo - Game Boy Advance", "nes" to "Nintendo - Nintendo Entertainment System",
        "famicom-disk" to "Nintendo - Family Computer Disk System",
        "super-nintendo" to "Nintendo - Super Nintendo Entertainment System", "nintendo-64" to "Nintendo - Nintendo 64",
        "nintendo-ds" to "Nintendo - Nintendo DS", "nintendo-3ds" to "Nintendo - Nintendo 3DS",
        "virtual-boy" to "Nintendo - Virtual Boy", "gamecube" to "Nintendo - GameCube", "wii" to "Nintendo - Wii",
        "mega-drive" to "Sega - Mega Drive - Genesis", "master-system" to "Sega - Master System - Mark III",
        "game-gear" to "Sega - Game Gear", "sg-1000" to "Sega - SG-1000", "sega-cd" to "Sega - Mega-CD - Sega CD",
        "sega-32x" to "Sega - 32X", "saturn" to "Sega - Saturn", "dreamcast" to "Sega - Dreamcast",
        "playstation" to "Sony - PlayStation", "playstation-2" to "Sony - PlayStation 2",
        "psp" to "Sony - PlayStation Portable", "ps-vita" to "Sony - PlayStation Vita",
        "pc-engine" to "NEC - PC Engine - TurboGrafx 16", "pc-engine-cd" to "NEC - PC Engine CD - TurboGrafx-CD",
        "neo-geo-pocket" to "SNK - Neo Geo Pocket", "neo-geo-pocket-color" to "SNK - Neo Geo Pocket Color",
        "wonderswan" to "Bandai - WonderSwan", "wonderswan-color" to "Bandai - WonderSwan Color",
        "atari-2600" to "Atari - 2600", "atari-7800" to "Atari - 7800", "atari-lynx" to "Atari - Lynx",
        "atari-jaguar" to "Atari - Jaguar", "arcade" to "MAME", "dos" to "DOS",
    )

    /** The kinds this source offers, each with its folder in the library. */
    private val KINDS = linkedMapOf(MediaKind.BOX to "Named_Boxarts", MediaKind.SCREENSHOT to "Named_Snaps")

    fun system(platformId: String?): String? = platformId?.let { SYSTEMS[com.goldenageretro.persistence.SearchLibrary.canonicalSystem(it)] }

    fun usesSteam(platformId: String?): Boolean =
        platformId?.let(com.goldenageretro.persistence.SearchLibrary::canonicalSystem) == "windows"

    /**
     * The library's file name for [title]: a game file's label without its extension, with the characters the library
     * replaces (&*\/:`<>?|") turned into underscores, as libretro names its thumbnails.
     */
    fun libraryName(title: String, fileLabel: Boolean = true): String = title.trim()
        .let { if (fileLabel) it.replace(Regex("\\.[A-Za-z0-9]{1,5}$"), "") else it }
        .map { if (it in "&*/:`<>?\\|\"") '_' else it }.joinToString("")
        .take(240)

    // An existing, known thumbnail diagnoses a broken provider path without spending one request per game.
    private const val PROBE_SYSTEM = "Nintendo - Super Nintendo Entertainment System"

    internal class Run {
        private var checked = false
        private val indexedSystems = mutableSetOf<String>()
        private val namedSystems = mutableSetOf<String>()

        fun preflight(https: BoundedHttps): FreeArtStop? {
            if (checked) return null
            val target = checkNotNull(HttpsTarget.parse(pictureUrl(PROBE_SYSTEM, "Named_Boxarts", "F-Zero (USA)")))
            val header = ByteArray(PNG.size)
            var read = 0
            val outcome = https.download(HttpsRequest(target, BodyRole.Media,
                "GoldenageRetro/${BuildConfig.VERSION_NAME}"), MAX_BYTES) { bytes, count ->
                val take = minOf(count, header.size - read)
                bytes.copyInto(header, read, 0, take)
                read += take
            }
            val problem = providerStop(outcome) ?: when {
                outcome is HttpsResult.Answered && outcome.status == 200 && header.contentEquals(PNG) -> null
                outcome is HttpsResult.Failed -> FreeArtStop.Offline
                else -> FreeArtStop.EndpointUnavailable
            }
            checked = problem == null
            return problem
        }

        fun releaseListAttempt(platform: String): Boolean = namedSystems.add(platform)
        fun artIndexAttempt(platform: String): Boolean = indexedSystems.add(platform)
    }

    internal fun providerStop(result: HttpsResult): FreeArtStop? = when (result) {
        is HttpsResult.Paused -> FreeArtStop.RateLimited
        is HttpsResult.Throttled -> if (result.status == 503) FreeArtStop.EndpointUnavailable else FreeArtStop.RateLimited
        is HttpsResult.Answered -> when {
            result.status == 403 && (result.header("retry-after") != null || result.header("x-ratelimit-remaining") == "0") ->
                FreeArtStop.RateLimited
            result.status == 401 || result.status == 403 -> FreeArtStop.EndpointUnavailable
            else -> null
        }
        else -> null
    }

    private fun segment(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** The same official per-system repository carries both the index and its picture files. */
    internal fun systemRepository(system: String): String = system.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    internal fun pictureUrl(system: String, folder: String, name: String): String =
        "$HOST/${systemRepository(system)}/master/$folder/${segment(name)}.png"

    private const val PGA_TOUR_96_USA = "PGA Tour 96 (USA)"
    private const val PGA_TOUR_GOLF_REV_1 = "PGA Tour Golf (USA, Europe) (Rev 1)"
    private const val MARIO_WII_PAL_REV_2 = "New Super Mario Bros. Wii (Europe) (En,Fr,De,Es,It) (Rev 2)"
    private val RELEASE_REVISION = Regex("\\((?:Rev\\s+|v\\d)[^)]*\\)", RegexOption.IGNORE_CASE)

    /** These official box-art paths contain verified wrong-region bytes. A corrected replacement can use the same path. */
    internal fun isKnownWrongBoxArt(system: String, folder: String, name: String, sha256: () -> String): Boolean {
        if (folder != "Named_Boxarts") return false
        val rejected = when {
            system == "Sony - PlayStation" && name == PGA_TOUR_96_USA ->
                "90a779f3d18d25870fa2dc61e4e2adc63e6c5009c869116fc73717ca0afee890"
            system == "Nintendo - Wii" && name == MARIO_WII_PAL_REV_2 ->
                "a76ac7b052e47c86983cc74523be50ce2ba5111e0e2e5d304b7730f5b7a980fb"
            else -> return false
        }
        return sha256() == rejected
    }

    /** The held releases have one admissible box name. Other media and releases use the normal ranked names. */
    internal fun pictureNames(system: String, kind: MediaKind, identified: GameIdentify.Named?,
        names: List<String>, label: String? = null): List<String> {
        val exact = if (kind == MediaKind.BOX) exactBoxName(system, identified, label) else null
        return exact?.let(::listOf) ?: names.distinct().take(NAMES_TRIED)
    }

    private fun exactBoxName(system: String, identified: GameIdentify.Named?, label: String?): String? {
        val sourceLabel = identified?.sourceLabel?.let(NameTable::base)
        val source = sourceLabel ?: label?.let(NameTable::base)
        val release = identified?.takeUnless { it.by == GameIdentify.By.TITLE }?.name
        val checksumRelease = identified?.takeIf { it.by == GameIdentify.By.CHECKSUM }?.name
        return when (system) {
            "Atari - 2600" -> "Combat _ Tank-Plus (USA)".takeIf {
                checksumRelease == "Combat ~ Tank-Plus (Japan, USA) (En)" &&
                    sourceLabel.equals("Combat (USA)", ignoreCase = true)
            }
            "Sony - PlayStation" -> PGA_TOUR_96_USA.takeIf {
                source.equals(it, ignoreCase = true) ||
                    (release == it && source?.let(NameTable::regions).orEmpty().isEmpty())
            }
            "Nintendo - Wii" -> MARIO_WII_PAL_REV_2.takeIf {
                val regions = source?.let(NameTable::regions).orEmpty()
                val revision = source?.let { RELEASE_REVISION.find(it)?.value }
                source.equals(it, ignoreCase = true) || source?.let(NameTable::loose) == NameTable.loose(it) ||
                    (release == it && regions.all { region -> region == "Europe" } &&
                        (revision == null || revision.equals("(Rev 2)", ignoreCase = true)))
            }
            "Sega - Mega Drive - Genesis" -> when {
                release == PGA_TOUR_GOLF_REV_1 || source.equals(PGA_TOUR_GOLF_REV_1, ignoreCase = true) ->
                    PGA_TOUR_GOLF_REV_1
                release == null && source.equals("PGA Tour Golf (USA, Europe) (v1.2)", ignoreCase = true) -> source
                else -> null
            }
            "Sega - Game Gear" -> "Putt _ Putter (USA, Europe, Brazil) (En)".takeIf {
                checksumRelease == "Putt & Putter (USA, Europe, Brazil) (En)" &&
                    sourceLabel.equals("Putt & Putter (USA, Europe)", ignoreCase = true)
            }
            else -> null
        }
    }

    /** A 404 for a guessed name does not establish that the exact game has no artwork. */
    internal fun missingPictureOutcome(
        index: ArtNames?,
        identified: GameIdentify.Named?,
        unavailable: Boolean,
        blocked: FreeArtStop?,
    ): FreeArtOutcome = when {
        blocked != null -> FreeArtOutcome.Blocked(blocked)
        unavailable -> FreeArtOutcome.Unavailable
        index == null || index.size == 0 || identified == null || identified.by == GameIdentify.By.TITLE ->
            FreeArtOutcome.LookupIncomplete
        else -> FreeArtOutcome.NotFound
    }

    /** Asks for the kinds [gameId] lacks and keeps those found. Blocking; call it off the main thread. */
    suspend fun fetch(context: Context, gameId: String, platformId: String?, title: String?,
        https: BoundedHttps = BoundedHttps(), run: Run? = null, onRequest: () -> Unit = {},
        art: GameArt = GameArt.shared(context)): FreeArtOutcome {
        // A Windows game with its Steam ID gets Steam's own pictures, no key (baseline 1145, INV-834).
        if (usesSteam(platformId)) {
            return SteamStoreArt.fetch(context, gameId, https, onRequest)
        }
        val system = system(platformId) ?: return FreeArtOutcome.NoSystem
        val media = ScrapedMedia(context)
        val have = media.read(gameId)?.kinds?.keys.orEmpty()
        val wanted = KINDS.filterKeys { it !in have }
        if (wanted.isEmpty()) return FreeArtOutcome.AlreadyHasArt
        run?.preflight(https)?.let { return FreeArtOutcome.Blocked(it) }
        // The release name from the game's own header, checksum or name against this platform's names (IMP-32.16,
        // INV-651), so "Animal Crossing - New Leaf (Europe)" finds "... (Europe) (En,Fr,De,Es,It)"; the file's name when
        // the platform has no list or nothing fits, as before.
        val table = platformId?.let {
            if (run == null || run.releaseListAttempt(it)) GameNames.ensure(context, it, https)
            else GameNames.kept(context, it)
        }
        val identified = when (val identity = table?.let { GameIdentify.artworkIdentity(context, gameId, platformId, it) }) {
            GameIdentify.ArtworkIdentity.Conflict -> return FreeArtOutcome.IdentityConflict
            GameIdentify.ArtworkIdentity.Ambiguous -> return FreeArtOutcome.LookupIncomplete
            is GameIdentify.ArtworkIdentity.Candidate -> identity.named
            null -> null
        }
        // The name a sure identification gives becomes the game's shown title where none was set (INV-683), art or not.
        GameIdentify.shownTitle(identified)?.let {
            media.saveIdentified(gameId, it)
            withContext(Dispatchers.Main) { art.changed(gameId, refreshSearch = run == null) }
        }
        // The library's own picture names for this game's title and region come first (INV-653); then the release name
        // and its other releases (INV-652), then the file's name, as before.
        val artIndex = platformId?.let {
            GameNames.art(context, it, https.takeIf { _ -> run == null || run.artIndexAttempt(it) })
        }
        val art = artIndex?.best(identified?.name, title,
            preferIdentifiedRelease = identified?.by == GameIdentify.By.CHECKSUM).orEmpty()
        val names = (art + listOfNotNull(identified?.name) + identified?.name?.let { table?.releases(it, title) }.orEmpty())
            .map { libraryName(it, fileLabel = false) }
            .plus(listOfNotNull(title?.let(::libraryName)))
            .filter { it.isNotBlank() }
        if (names.isEmpty()) return FreeArtOutcome.LookupIncomplete
        val found = LinkedHashMap<MediaKind, ByteArray>()
        var unavailable = false
        var blocked: FreeArtStop? = null
        fetchPictures@ for ((kind, folder) in wanted) for (name in pictureNames(system, kind, identified, names, title)) {
            val target = HttpsTarget.parse(pictureUrl(system, folder, name)) ?: continue
            val body = ByteArrayOutputStream()
            onRequest()
            val result = https.download(HttpsRequest(target, BodyRole.Media, "GoldenageRetro/${BuildConfig.VERSION_NAME}"),
                MAX_BYTES) { bytes, count -> body.write(bytes, 0, count) }
            blocked = providerStop(result)
            if (blocked != null) break@fetchPictures
            when {
                result is HttpsResult.Answered && result.status == 200 -> {
                    val bytes = body.toByteArray()
                    if (bytes.size >= PNG.size && bytes.copyOfRange(0, PNG.size).contentEquals(PNG)) {
                        if (isKnownWrongBoxArt(system, folder, name) {
                            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                        }) continue
                        found[kind] = bytes
                        break
                    }
                    unavailable = true
                }
                result is HttpsResult.Answered && result.status == 404 -> Unit
                else -> { unavailable = true; break }
            }
        }
        if (found.isEmpty()) return missingPictureOutcome(artIndex, identified, unavailable, blocked)
        val kept = media.saveAcknowledged(gameId, ScrapedGame(null, null, null, null, null, emptyMap()),
            found, details = false, source = com.goldenageretro.launcher.scrape.ArtSource.LIBRETRO, onlyMissing = true)
        if (kept.files == 0 && kept.failures == 0 && blocked == null) return FreeArtOutcome.AlreadyHasArt
        return FreeArtOutcome.Saved(kept.files, kept.failures, blocked)
    }
}

/**
 * Free box art for a list of games, from the platform menu (IMP-09.01): games that already have a cover are skipped,
 * one in-flight title per eligible provider, and the run keeps going if the menu closes. Two consecutive failures from
 * the same source pause the run so a broken service is not asked about every remaining game.
 */
internal object FreeArtBatch {
    data class Progress(val total: Int, val checked: Int, val added: Int, val running: Boolean,
        val unreachable: Boolean,
        val jobId: java.util.UUID? = null, val interrupted: Boolean = false, val uncertain: Int = 0,
        val failed: Int = 0, val notFound: Int = 0, val skipped: Int = 0, val requests: Long = 0,
        /** Stopped at the person's art limit (INV-643). */
        val artLimit: Boolean = false,
        /** The platform the run was started for, as its menu names it; null when resumed from the jobs list. */
        val label: String? = null, val stoppedBy: FreeArtStop? = null)

    /** What a platform menu shows of the current run (INV-646). */
    enum class View { OWN, ELSEWHERE, NONE }

    /**
     * A menu shows a run only when it was started from that menu's platform; another platform's run still under way is
     * said as such, and a finished one is not shown at all. On the Odin (October 29) Game Boy's menu said "Done: 77 games
     * got pictures", GameCube's result.
     */
    fun view(run: Progress?, label: String): View = when {
        run == null -> View.NONE
        run.label == label -> View.OWN
        run.running -> View.ELSEWHERE
        else -> View.NONE
    }

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val state = kotlinx.coroutines.flow.MutableStateFlow<Progress?>(null)
    val progress: kotlinx.coroutines.flow.StateFlow<Progress?> = state
    private var job: kotlinx.coroutines.Job? = null
    @Volatile private var current: com.goldenageretro.launcher.scrape.ScrapeCheckpoint? = null
    @Volatile private var pauseRequested = false
    /** Optional owned-test observation; production does not retain or log an exception/credential payload. */
    @Volatile internal var failureObserved: ((Throwable) -> Unit)? = null
    /** Real context-scoped I/O construction for owned fixtures; ordinary app rendering remains shared. */
    internal var artFactory: (Context) -> GameArt = { GameArt.shared(it) }

    /** Owned fixtures replace only provider I/O, never checkpoint/selection/count/worker control flow. */
    internal var fetchGame:
        suspend (Context, LibraryGamePreview, BoundedHttps, FreeBoxArt.Run, () -> Unit) -> FreeArtOutcome =
        { context, game, https, run, requested ->
            FreeBoxArt.fetch(context, game.gameId.toString(), game.platformId, game.title, https, run, requested,
                art = artFactory(context))
        }

    fun start(context: Context, games: List<com.goldenageretro.persistence.LibraryGamePreview>, label: String? = null): Boolean =
        start(context, com.goldenageretro.launcher.scrape.ListScrapeInput(games), label)

    fun start(context: Context, input: com.goldenageretro.launcher.scrape.BatchScrapeInput, label: String? = null): Boolean =
        begin(context, input, null, label)

    /** Explicit Resume reuses the original free-art scope/options; inspection never calls this. */
    fun resume(context: Context, jobId: java.util.UUID): Boolean = begin(context, null, jobId)

    @Synchronized private fun begin(context: Context, input: com.goldenageretro.launcher.scrape.BatchScrapeInput?,
        resume: java.util.UUID?, label: String? = null): Boolean {
        if (state.value?.running == true || job?.isActive == true) return false
        val app = context.applicationContext
        pauseRequested = false
        state.value = Progress(input?.total ?: 0, 0, 0, running = true, unreachable = false, label = label)
        job = scope.launch {
            var owned: com.goldenageretro.launcher.scrape.ScrapeCheckpoint? = null
            try {
                val options = com.goldenageretro.launcher.scrape.ScrapeRunChoices.free()
                val old = resume?.let { (com.goldenageretro.persistence.LibraryScrapeRuns.open(app).inspect(it)
                    as? com.goldenageretro.persistence.ScrapeRunRead.Recorded)?.record }
                if (resume != null) {
                    if (old == null || old.plan.options != options) {
                        state.value = state.value?.copy(interrupted = true); return@launch
                    }
                    publish(old)
                    if (old.pending.isNotEmpty()) { state.value = state.value?.copy(interrupted = true); return@launch }
                }
                owned = if (resume == null)
                    com.goldenageretro.launcher.scrape.ScrapeCheckpoint.start(app, checkNotNull(input), options)
                    else com.goldenageretro.launcher.scrape.ScrapeCheckpoint.resume(app, resume, options)
                val checkpoint = owned ?: run { state.value = state.value?.copy(interrupted = true); return@launch }
                current = checkpoint
                checkpoint.pauseRequested = pauseRequested
                publish(checkpoint.record)
                if (!pauseRequested) run(app, checkpoint)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (problem: Exception) {
                failureObserved?.invoke(problem)
                state.value = state.value?.copy(interrupted = true)
            }
            finally {
                owned?.let { checkpoint ->
                    publish(checkpoint.record)
                    if (checkpoint.record.pending.isNotEmpty()) state.value = state.value?.copy(
                        interrupted = true, uncertain = checkpoint.record.pending.size)
                    checkpoint.close()
                }
                state.value = state.value?.copy(running = false)
                current = null
                input?.close()
            }
        }
        return true
    }

    private fun publish(record: com.goldenageretro.persistence.ScrapeRunRecord) {
        val counts = record.counts
        state.update { it?.copy(total = Math.toIntExact(record.plan.total),
            checked = Math.toIntExact(counts.processed),
            added = Math.toIntExact(counts.saved), failed = Math.toIntExact(counts.failed),
            notFound = Math.toIntExact(counts.notFound), skipped = Math.toIntExact(counts.skipped),
            requests = counts.requests, jobId = record.plan.identity.jobId, uncertain = record.pending.size) }
    }

    private suspend fun run(app: Context, checkpoint: com.goldenageretro.launcher.scrape.ScrapeCheckpoint) {
        val art = artFactory(app)
        val https = com.goldenageretro.launcher.AppProviderPauses.client(app)
        val budget = com.goldenageretro.launcher.scrape.ScrapeRequestBudget(0, null)
        val spend = com.goldenageretro.launcher.storage.ArtSpend(java.io.File(app.filesDir, "scraped")) {
            com.goldenageretro.launcher.storage.ArtLimit(app).read()
        }
        val providerRun = FreeBoxArt.Run()
        val libretro = Mutex()
        val steam = Mutex()
        val settle = Mutex()
        val failuresInARow = mutableMapOf<Mutex, Int>()
        // Two providers can work independently. Admit a title only after its provider's slot is available, so a paused
        // provider leaves later targets pending and contributes no extra intent or request to the checkpoint.
        val anySaved = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            coroutineScope {
                repeat(2) {
                launch {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        var slot: Mutex? = null
                        try {
                            val item = checkpoint.next { candidate ->
                                if (candidate == null || art.scrapeMedia(candidate.gameId.toString())?.hasBoxArt == true) {
                                    return@next com.goldenageretro.launcher.scrape.ScrapeAdmission.Skip
                                }
                                val provider = if (FreeBoxArt.usesSteam(candidate.platformId)) steam else libretro
                                provider.lock()
                                slot = provider
                                if (checkpoint.pauseRequested) return@next com.goldenageretro.launcher.scrape.ScrapeAdmission.Pause
                                val other = if (provider === steam) libretro else steam
                                if (!com.goldenageretro.launcher.storage.StorageCare.roomFor(app, if (other.isLocked) 2 * GAME_ROOM else GAME_ROOM)) {
                                    checkpoint.pauseRequested = true
                                    state.update { it?.copy(stoppedBy = FreeArtStop.LowSpace) }
                                    return@next com.goldenageretro.launcher.scrape.ScrapeAdmission.Pause
                                }
                                if (!spend.admits(ScrapedMedia.folder(app, candidate.gameId.toString()))) {
                                    checkpoint.pauseRequested = true
                                    state.update { it?.copy(artLimit = true) }
                                    return@next com.goldenageretro.launcher.scrape.ScrapeAdmission.Pause
                                }
                                com.goldenageretro.launcher.scrape.ScrapeAdmission.Run(
                                    checkNotNull(budget.acquire(FreeBoxArt.NAMES_TRIED * 2)))
                            } ?: break
                            val allowance = item.allowance
                            try {
                                val game = item.game
                                if (game == null) {
                                    settle.withLock {
                                        checkpoint.finish(item, com.goldenageretro.persistence.ScrapeRunDisposition.SKIPPED, 0)
                                        publish(checkpoint.record)
                                    }
                                    continue
                                }
                                val requested = checkNotNull(allowance)
                                val outcome = try { fetchGame(app, game, https, providerRun, requested::dispatched) }
                                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                    catch (_: Exception) { FreeArtOutcome.Unavailable }
                                settle.withLock {
                                    val provider = checkNotNull(slot)
                                    val failures = if (outcome == FreeArtOutcome.Unavailable) (failuresInARow[provider] ?: 0) + 1 else 0
                                    failuresInARow[provider] = failures
                                    val stop = when (outcome) {
                                        is FreeArtOutcome.Blocked -> outcome.reason
                                        is FreeArtOutcome.Saved -> outcome.stoppedBy
                                        else -> null
                                    }
                                    if (stop != null || failures >= 2) {
                                        checkpoint.pauseRequested = true
                                        state.update { it?.copy(stoppedBy = it.stoppedBy ?: stop, unreachable = it.unreachable || failures >= 2) }
                                    }
                                    checkpoint.finish(item, disposition(outcome, requested.attempts), requested.attempts)
                                    publish(checkpoint.record)
                                }
                                if (outcome is FreeArtOutcome.Saved && outcome.kept > 0) {
                                    anySaved.set(true)
                                    withContext(Dispatchers.Main) {
                                        art.changed(game.gameId.toString(), refreshSearch = false)
                                    }
                                }
                            } finally { allowance?.close() }
                        } finally { slot?.unlock() }
                    }
                }
            }
        }
        } finally {
            if (anySaved.get()) {
                withContext(NonCancellable + Dispatchers.Main) { art.refreshSearch() }
            }
        }
    }

    private fun disposition(outcome: FreeArtOutcome, requests: Long): com.goldenageretro.persistence.ScrapeRunDisposition = when {
        outcome is FreeArtOutcome.Saved && outcome.kept > 0 && outcome.failures == 0 ->
            com.goldenageretro.persistence.ScrapeRunDisposition.SAVED
        outcome == FreeArtOutcome.NotFound -> com.goldenageretro.persistence.ScrapeRunDisposition.NOT_FOUND
        // A skip certifies no provider work. If artwork appeared during a lookup, record that no new file
        // was published and preserve the actual request count and the other action's source attribution.
        requests == 0L && (outcome == FreeArtOutcome.NoSystem || outcome == FreeArtOutcome.AlreadyHasArt) ->
            com.goldenageretro.persistence.ScrapeRunDisposition.SKIPPED
        else -> com.goldenageretro.persistence.ScrapeRunDisposition.FAILED
    }

    /** Graceful Pause keeps completed counts and avoids manufacturing an interrupted provider request. */
    fun stop() { pauseRequested = true; current?.pauseRequested = true }

    /** Join the existing worker for owned diagnostics; never starts or retries work. */
    internal suspend fun awaitStopped() { job?.join() }

    /** Exact live-owner check; an ended progress snapshot is not a running capability. */
    internal fun owns(jobId: java.util.UUID): Boolean =
        current?.record?.plan?.identity?.jobId == jobId && job?.isActive == true

    /** Revoke further claims, then await known in-flight outcomes before durable Cancel. */
    internal suspend fun pauseAndJoin(jobId: java.util.UUID) {
        if (owns(jobId)) { stop(); job?.join() }
    }


    private const val GAME_ROOM = 64L * 1024 * 1024
}
