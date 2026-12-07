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
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunDisposition
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunState
import com.goldenageretro.security.CredentialResult
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How a scrape of many games stands, for its progress panel and strip. */
internal data class BatchProgress(
    val label: String, val total: Int, val done: Int = 0, val saved: Int = 0, val notFound: Int = 0, val skipped: Int = 0,
    val failed: Int = 0, val requests: Int = 0, val requestsBefore: Int? = null, val maxPerDay: Int? = null,
    val now: String? = null, val state: BatchState = BatchState.RUNNING,
    /** When ScreenScraper may be asked again, once it has asked Goldenage to wait ([BatchState.WAITING]). */
    val pausedUntil: Long? = null,
    val jobId: UUID? = null,
    val requestsAtStart: Int = 0,
    val uncertain: Int = 0,
    val choices: com.goldenageretro.persistence.ScrapeRunOptions? = null,
    /** Games that got genres in this run, and games ScreenScraper had no usable genre for (INV-781); this run only. */
    val genresAdded: Int = 0,
    val genresNone: Int = 0,
    /** Games skipped because they have no system ScreenScraper knows (INV-783); this run only. */
    val needsSystem: Int = 0,
) {
    /** Requests today, counting this run: ScreenScraper's own count when the account gave it, else this run's alone. */
    val requestsToday: Int get() = (requestsBefore ?: 0) + requests -
        if (requestsBefore == null) 0 else requestsAtStart
}

internal enum class BatchState {
    /** Sealed targets or their current identity could not be read; retained media is not rolled back. */
    INPUT_UNAVAILABLE,
    /** An interrupted intent has no confirmed outcome and must not dispatch itself again. */
    INTERRUPTED,
    RUNNING, FINISHED, STOPPED,
    /** The account's daily limit would be passed: stopped with the work so far kept (IMP-09.10). */
    DAILY_LIMIT,
    /** ScreenScraper refused the login. */
    LOGIN_REFUSED,
    /** Vault/key/write failure must not continue anonymously. */
    CREDENTIALS_UNAVAILABLE,
    PROVIDER_UNAVAILABLE,
    /** ScreenScraper could not be reached three times in a row. */
    UNREACHABLE,
    /** Process background capacity reached. */
    BACKGROUND_BUSY,
    /** ScreenScraper asked Goldenage to wait; nothing more is sent before [BatchProgress.pausedUntil] (INV-434). */
    WAITING,
    /** The device is near its free-space floor: stopped before the next game, with the work so far kept (INV-529). */
    LOW_SPACE,
    /** The person's art limit is reached: stopped with the work so far kept (INV-643). */
    ART_LIMIT,
    /** The kept job records have no room for another of this size: resume one, or forget a finished one (INV-784). */
    JOBS_FULL,
}

/**
 * Scrapes many games with one choice (Doug 2026-09-28, approved design: a platform's "Scrape all titles" and "Scrape titles"
 * for picked cards). Games that already have a picture are skipped, so pressing it again carries on where a stopped run
 * ended. Before starting it reads the account's limits (IMP-09.10): never more games at once than the account's threads
 * (at most [MOST_AT_ONCE]), and it stops before a game that could pass the daily limit, keeping what is saved. Each game
 * goes through the same lookup and fetch as a single Scrape, into Goldenage's own storage (INV-200). One run at a time,
 * kept by the app while the user browses.
 */
internal object BatchScrape {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow<BatchProgress?>(null)
    val progress: StateFlow<BatchProgress?> = state
    private var job: Job? = null
    @Volatile private var current: ScrapeCheckpoint? = null
    @Volatile private var pauseRequested = false

    /** Only provider I/O construction is replaceable by owned deterministic native fixtures. */
    internal var scraperFactory: (Context, ScraperLogin, ScraperLogin.Observed, () -> Unit) -> OneGameScrape =
        { context, login, observed, requested ->
            OneGameScrape(context, login, expected = observed, requestStarted = requested)
        }
    /** Scoped owned fixtures use the real loader for their own context; production retains its shared loader. */
    internal var artFactory: (Context) -> GameArt = { GameArt.shared(it) }
    internal var accountRead: suspend (ScraperLogin, ScraperLogin.Observed) -> ScraperResult<ScraperAccount?> =
        { credentials, observed -> credentials.request(observed) { login ->
            if (login == null) ScraperResult.WrongLogin
            else LibraryBackgroundWork.run { ScreenScraperClient.account(login.user, login.password) }
        } }

    val running: Boolean get() = state.value?.state == BatchState.RUNNING

    /** Whether a game's media fits above the device's low-space floor; a device test stands in a full device here. */
    internal var roomFor: (Context, Long) -> Boolean = com.goldenageretro.launcher.storage.StorageCare::roomFor

    /** Starts the exact explicit list; admission is durable before any account/game request. */
    fun start(context: Context, label: String, games: List<LibraryGamePreview>, choice: ScrapeChoice.Choice,
        login: ScraperLogin = ScraperLogin(context.applicationContext)): Boolean =
        start(context, label, ListScrapeInput(games), choice, login)

    /** Both legacy-list and sealed-query routes converge on the existing durable journal. */
    fun start(context: Context, label: String, input: BatchScrapeInput, choice: ScrapeChoice.Choice,
        login: ScraperLogin = ScraperLogin(context.applicationContext)): Boolean =
        begin(context, label, input, choice, null, login)

    /** Explicit foreground Resume uses stored choices, not the latest chooser defaults. */
    fun resume(context: Context, jobId: UUID, label: String,
        login: ScraperLogin = ScraperLogin(context.applicationContext)): Boolean =
        begin(context, label, null, null, jobId, login)

    @Synchronized private fun begin(context: Context, label: String, input: BatchScrapeInput?,
        choice: ScrapeChoice.Choice?, resume: UUID?, login: ScraperLogin): Boolean {
        if (running || job?.isActive == true) return false
        val app = context.applicationContext
        pauseRequested = false
        state.value = BatchProgress(label, input?.total ?: 0)
        job = scope.launch {
            var owned: ScrapeCheckpoint? = null
            try {
                val observed = (login.observe() as? CredentialResult.Success)?.value
                if (observed == null || observed.problem != null) {
                    finish(BatchState.CREDENTIALS_UNAVAILABLE); return@launch
                }
                val previous = resume?.let {
                    (LibraryScrapeRuns.open(app).inspect(it) as? ScrapeRunRead.Recorded)?.record
                }
                if (resume != null && previous == null) { finish(BatchState.INPUT_UNAVAILABLE); return@launch }
                val choices = previous?.plan?.options?.let(ScrapeRunChoices::choice) ?: checkNotNull(choice)
                val options = ScrapeRunChoices.screen(choices, observed)
                if (previous != null) {
                    publish(previous)
                    if (previous.plan.options != options) { finish(BatchState.CREDENTIALS_UNAVAILABLE); return@launch }
                    if (previous.pending.isNotEmpty()) {
                        state.update { it?.copy(uncertain = previous.pending.size) }
                        finish(BatchState.INTERRUPTED); return@launch
                    }
                }
                owned = if (resume == null) ScrapeCheckpoint.start(app, checkNotNull(input), options)
                    else ScrapeCheckpoint.resume(app, resume, options)
                val checkpoint = owned ?: run {
                    // Refused for room among the kept jobs, not for its targets (INV-784).
                    val full = resume == null && !LibraryScrapeRuns.open(app).room(checkNotNull(input).total.toLong())
                    finish(if (full) BatchState.JOBS_FULL else BatchState.INPUT_UNAVAILABLE); return@launch
                }
                current = checkpoint
                checkpoint.pauseRequested = pauseRequested
                publish(checkpoint.record)
                state.update { it?.copy(requestsAtStart = Math.toIntExact(checkpoint.record.counts.requests)) }
                if (checkpoint.record.state == ScrapeRunState.COMPLETE) finish(BatchState.FINISHED)
                else if (pauseRequested) finish(BatchState.STOPPED)
                else run(app, checkpoint, choices, login, observed)
            } catch (cancelled: CancellationException) {
                finish(BatchState.STOPPED); throw cancelled
            } catch (_: Exception) { finish(BatchState.INPUT_UNAVAILABLE) }
            finally {
                owned?.let { checkpoint ->
                    publish(checkpoint.record)
                    if (checkpoint.record.pending.isNotEmpty()) state.update {
                        it?.copy(state = BatchState.INTERRUPTED, uncertain = checkpoint.record.pending.size, now = null)
                    }
                    checkpoint.close()
                }
                current = null
                input?.close()
            }
        }
        return true
    }

    /** Pause stops new claims and lets in-flight known outcomes settle before the job becomes resumable. */
    fun stop() { pauseRequested = true; current?.pauseRequested = true }

    /** Clears only the presentation; retained durable records remain available for explicit inspection. */
    fun dismiss() { if (!running && job?.isActive != true) state.value = null }

    /** Owned diagnostics wait for structured cleanup rather than racing a last progress emission. */
    internal suspend fun awaitStopped() { job?.join() }

    /** Exact live-owner check; an ended progress snapshot is not a running capability. */
    internal fun owns(jobId: java.util.UUID): Boolean =
        current?.record?.plan?.identity?.jobId == jobId && job?.isActive == true

    /** Revoke further claims, then await known in-flight outcomes before durable Cancel. */
    internal suspend fun pauseAndJoin(jobId: java.util.UUID) {
        if (owns(jobId)) { stop(); job?.join() }
    }


    private fun publish(record: com.goldenageretro.persistence.ScrapeRunRecord) {
        val counts = record.counts
        state.update { it?.copy(total = Math.toIntExact(record.plan.total), done = Math.toIntExact(counts.processed),
            saved = Math.toIntExact(counts.saved), notFound = Math.toIntExact(counts.notFound),
            skipped = Math.toIntExact(counts.skipped), failed = Math.toIntExact(counts.failed),
            jobId = record.plan.identity.jobId, choices = record.plan.options,
            requests = maxOf(it.requests, Math.toIntExact(counts.requests))) }
    }

    /** Fresh account limits use the same pinned credential observation as game/media requests. */
    private suspend fun accountThreads(credentials: ScraperLogin, observed: ScraperLogin.Observed): Int? = try {
        when (val account = accountRead(credentials, observed)) {
            is ScraperResult.Ok -> {
                state.update { it?.copy(requestsBefore = account.value?.requestsToday, maxPerDay = account.value?.maxRequestsPerDay) }
                (account.value?.maxThreads ?: 1).coerceIn(1, MOST_AT_ONCE)
            }
            ScraperResult.WrongLogin -> { finish(BatchState.LOGIN_REFUSED); null }
            ScraperResult.CredentialsUnavailable -> { finish(BatchState.CREDENTIALS_UNAVAILABLE); null }
            is ScraperResult.Paused -> { endWaiting(account.untilMillis); null }
            is ScraperResult.Unreachable -> { finish(BatchState.UNREACHABLE); null }
            is ScraperResult.Refused -> {
                finish(if (account.code in LIMIT_CODES) BatchState.DAILY_LIMIT else BatchState.PROVIDER_UNAVAILABLE)
                null
            }
            ScraperResult.NotInThisBuild, ScraperResult.NotFound -> { finish(BatchState.PROVIDER_UNAVAILABLE); null }
        }
    } catch (_: LibraryBackgroundBusyException) { finish(BatchState.BACKGROUND_BUSY); null }

    private suspend fun run(context: Context, checkpoint: ScrapeCheckpoint, choice: ScrapeChoice.Choice,
        login: ScraperLogin, observed: ScraperLogin.Observed) {
        val threads = accountThreads(login, observed) ?: return
        val art = artFactory(context)
        val initial = checkNotNull(state.value)
        val base = initial.requests
        val dispatched = AtomicInteger()
        val budget = ScrapeRequestBudget((initial.requestsBefore ?: 0).toLong(), initial.maxPerDay?.toLong())
        val gaps = ScraperGenreImport.open(context)
        val asked = GenreAsked(context)
        // Turning Genres from ScreenScraper on is the person's choice for genres; a bulk run has no chooser of its own (it
        // keeps the last single-game choice), so the fill does not also wait on Details (INV-777; Doug, 2026-11-04: "I dont
        // see option to select individual items in the bulk scrape").
        val preflight = Admission(context, art, budget, 1 + choice.kinds.size) { game ->
            gaps.lacksGenres(game.gameId, game.identityLinkRevision) && !asked.asked(game.gameId, game.identityLinkRevision)
        }
        val lock = Mutex()
        val anySaved = java.util.concurrent.atomic.AtomicBoolean(false)
        var unreachableInARow = 0
        try {
            coroutineScope { repeat(threads) {
            launch {
                var allowance: ScrapeRequestBudget.Ticket? = null
                val scraper = scraperFactory(context, login, observed) {
                    checkNotNull(allowance).dispatched()
                    val attempts = Math.addExact(base, dispatched.incrementAndGet())
                    state.update { it?.copy(requests = attempts) }
                }
                while (isActive) {
                    val item = checkpoint.next(preflight::check) ?: break
                    allowance = item.allowance
                    try {
                        val game = item.game
                        if (game == null) {
                            checkpoint.finish(item, ScrapeRunDisposition.SKIPPED, 0)
                            publish(checkpoint.record); continue
                        }
                        val id = game.gameId.toString()
                        val title = com.goldenageretro.launcher.GameTitles.split(game.title ?: "").first
                        state.update { it?.copy(now = title) }
                        // A game admitted although it has art is here only for the genres it lacks (INV-777): its art
                        // and details are left as they are.
                        val genresOnly = art.hasPicture(id)
                        // Bulk scraping already bounds its own concurrency by account threads and request budget;
                        // keep network fetches off LibraryBackgroundWork so interactive Search never waits behind them.
                        val outcome = when (val found = scraper.lookup(game)) {
                            is ScrapeLookup.Found -> if (genresOnly) scraper.genresOnly(id, found)
                                else scraper.fetchBound(id, found, choice.kinds, choice.details)
                            is ScrapeLookup.Stopped -> found.outcome
                        }
                        // A genre-only answer with no genre Goldenage can keep is an answer, not a failure: it is
                        // remembered so the next run does not ask again (INV-781).
                        val genreAnswer = if (genresOnly) (outcome as? ScrapeOutcome.Saved)?.genres else null
                        val noGenre = (genreAnswer as? ScraperGenreOutcome.Refused)?.reason in NO_GENRE
                        if (genreAnswer is ScraperGenreOutcome.Durable) state.update { it?.copy(genresAdded = it.genresAdded + 1) }
                        if (noGenre) {
                            asked.remember(game.gameId, game.identityLinkRevision)
                            state.update { it?.copy(genresNone = it.genresNone + 1) }
                        }
                        // A game with no system ScreenScraper knows was never asked (the lookup stops before reading the
                        // file or sending anything): skipped and counted, not a failure (INV-783).
                        val noSystem = outcome == ScrapeOutcome.NoSystem
                        if (noSystem) state.update { it?.copy(needsSystem = it.needsSystem + 1) }
                        val disposition = when {
                            outcome.savedSuccessfully -> ScrapeRunDisposition.SAVED
                            noSystem -> ScrapeRunDisposition.SKIPPED
                            genreAnswer is ScraperGenreOutcome.Durable -> ScrapeRunDisposition.SAVED
                            noGenre -> ScrapeRunDisposition.SKIPPED
                            outcome is ScrapeOutcome.Failed && outcome.result == ScraperResult.NotFound ->
                                ScrapeRunDisposition.NOT_FOUND
                            else -> ScrapeRunDisposition.FAILED
                        }
                        if (disposition == ScrapeRunDisposition.FAILED) ScrapeDiagnostics.failed(context, outcome, genresOnly, game.platformId)
                        checkpoint.finish(item, disposition, checkNotNull(allowance).attempts)
                        publish(checkpoint.record)
                        if (outcome is ScrapeOutcome.Saved) {
                            anySaved.set(true)
                            withContext(Dispatchers.Main) { art.changed(id, refreshSearch = false) }
                        }
                        val stop = lock.withLock {
                            val unreachable = outcome is ScrapeOutcome.Failed &&
                                outcome.result is ScraperResult.Unreachable
                            unreachableInARow = if (unreachable) unreachableInARow + 1 else 0
                            unreachableInARow >= UNREACHABLE_IN_A_ROW
                        }
                        val refused = outcome is ScrapeOutcome.Failed &&
                            (outcome.result as? ScraperResult.Refused)?.code in LIMIT_CODES
                        val paused = (outcome as? ScrapeOutcome.Failed)?.result as? ScraperResult.Paused
                        if (paused != null) endWaiting(paused.untilMillis)
                        else terminal(outcome, refused, stop)?.let(::finish)
                    } finally { allowance?.close(); allowance = null }
                }
            }
        } }
        } finally {
            if (anySaved.get()) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { art.refreshSearch() }
            }
        }
        finish(if (checkpoint.pauseRequested) BatchState.STOPPED else BatchState.FINISHED)
    }

    /** Provider pause and space/quota checks happen before intent admission, including anonymous first use. */
    private class Admission(private val context: Context, private val art: GameArt,
        private val budget: ScrapeRequestBudget, private val ceiling: Int,
        private val lacksGenres: suspend (LibraryGamePreview) -> Boolean) {
        private val spend = com.goldenageretro.launcher.storage.ArtSpend(java.io.File(context.filesDir, "scraped")) {
            com.goldenageretro.launcher.storage.ArtLimit(context).read()
        }

        suspend fun check(candidate: LibraryGamePreview?): ScrapeAdmission {
            // A game with art is skipped unless the run would add genres it lacks (INV-777; Doug, 2026-11-03: "why are
            // we stil seeing Unknown Genre").
            if (candidate == null) return ScrapeAdmission.Skip
            if (art.hasPicture(candidate.gameId.toString()) && !lacksGenres(candidate)) return ScrapeAdmission.Skip
            val until = com.goldenageretro.launcher.AppProviderPauses.of(context).pausedUntil(ScreenScraperClient.HOST)
            return if (until != null) { endWaiting(until); ScrapeAdmission.Pause } else allowance(candidate.gameId.toString())
        }

        private suspend fun allowance(gameId: String): ScrapeAdmission = when {
            !roomFor(context, GAME_ROOM) -> { finish(BatchState.LOW_SPACE); ScrapeAdmission.Pause }
            !spend.admits(ScrapedMedia.folder(context, gameId)) -> { finish(BatchState.ART_LIMIT); ScrapeAdmission.Pause }
            else -> budget.acquire(ceiling)?.let(ScrapeAdmission::Run)
                ?: run { finish(BatchState.DAILY_LIMIT); ScrapeAdmission.Pause }
        }
    }

    /**
     * One preview's lookup and fetch (435). [lookup] is given the actual preview, so the source scope it freezes before
     * the request belongs to that preview, and the same offer goes to [fetch]; nothing is looked up again or rescoped.
     * [requests] counts the lookup when found, then the chosen kinds offered, in the order the run always counted them.
     */
    internal suspend fun scrapeGame(game: LibraryGamePreview, choice: ScrapeChoice.Choice,
        lookup: suspend (LibraryGamePreview) -> ScrapeLookup, fetch: suspend (String, ScrapeLookup.Found) -> ScrapeOutcome,
        requests: (Int) -> Unit): ScrapeOutcome =
        when (val found = lookup(game)) {
            is ScrapeLookup.Found -> {
                requests(1)
                val saved = fetch(game.gameId.toString(), found)
                requests(found.game.media.keys.count { kind -> kind in choice.kinds })
                saved
            }
            is ScrapeLookup.Stopped -> found.outcome
        }

    /** ScreenScraper asked Goldenage to wait until [untilMillis]: the run ends as waiting, unless it already ended. */
    private fun endWaiting(untilMillis: Long) {
        state.update { if (it == null || it.state != BatchState.RUNNING) it else it.copy(pausedUntil = untilMillis) }
        finish(BatchState.WAITING)
    }

    /** The first reason to end wins; a run already stopped by the user stays stopped. */
    private fun finish(end: BatchState) {
        state.update { if (it == null || it.state != BatchState.RUNNING) it else it.copy(state = end, now = null) }
        if (end != BatchState.FINISHED) current?.pauseRequested = true
    }

    /** Preserve existing refusal priority and keep protected-login failure explicit. */
    private fun terminal(outcome: ScrapeOutcome, limit: Boolean, unreachable: Boolean): BatchState? = when {
        outcome is ScrapeOutcome.BackgroundBusy -> BatchState.BACKGROUND_BUSY
        limit -> BatchState.DAILY_LIMIT
        unreachable -> BatchState.UNREACHABLE
        outcome is ScrapeOutcome.Failed && outcome.result == ScraperResult.WrongLogin -> BatchState.LOGIN_REFUSED
        outcome is ScrapeOutcome.Failed && (outcome.result == ScraperResult.NotInThisBuild ||
            outcome.result is ScraperResult.Refused) -> BatchState.PROVIDER_UNAVAILABLE
        outcome is ScrapeOutcome.Failed && outcome.result == ScraperResult.CredentialsUnavailable -> BatchState.CREDENTIALS_UNAVAILABLE
        else -> null
    }

    /** ScreenScraper documents thread, daily request and unsuccessful-request limits. */
    private val LIMIT_CODES = setOf(429, 430, 431)
    private const val MOST_AT_ONCE = 4
    /** ScreenScraper's answer held no genre Goldenage can keep: none, or only ones its table leaves unmapped (INV-781). */
    private val NO_GENRE = setOf(com.goldenageretro.persistence.SourceGenreWrite.Reason.ABSENT,
        com.goldenageretro.persistence.SourceGenreWrite.Reason.UNMAPPED)
    private const val UNREACHABLE_IN_A_ROW = 3
    /** Headroom for one game's media above the device's free-space floor (a box, screenshots and a manual). */
    private const val GAME_ROOM = 64L * 1024 * 1024
}
