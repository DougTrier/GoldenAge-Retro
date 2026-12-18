/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.CompanionWall
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.LocalCompanionSurface
import com.goldenageretro.launcher.LocalReducedMotion
import com.goldenageretro.launcher.LocalThorDeckBus
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.RETURN_LIBRARY
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.ThorDiscoverDeckState
import com.goldenageretro.launcher.catalog.CatalogFavorites
import com.goldenageretro.launcher.catalog.WikidataCatalog
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launchMessage
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Centralized interactive controller for one active Discover Time Machine session. */
@Stable
internal class TimeMachineSessionController(
    private val context: Context,
    internal val audio: TimeMachineAudio,
    private val scope: CoroutineScope,
    sessionId: Long,
) {
    var session by mutableStateOf(TemporalSession.startFresh(sessionId))
    var selectedPlatform by mutableStateOf<String?>(null)
    var settingsOpen by mutableStateOf(false)
    var dialAngle by mutableFloatStateOf(0f)
    var clockSec by mutableFloatStateOf(0f)
    var warpProgress by mutableFloatStateOf(0f)
    var queryResult by mutableStateOf<TemporalQueryResult?>(null)
    var committedJourneyId by mutableLongStateOf(0L)
    var committedPlatform by mutableStateOf<String?>(null)
    var fetchingPlatform by mutableStateOf<String?>(null)
    var fetchProgressText by mutableStateOf<String?>(null)
    val favoriteState = TimeMachineFavorites(
        readCatalog = { withContext(Dispatchers.IO) { CatalogFavorites(context).readChecked() } },
        toggleCatalog = { qid -> withContext(Dispatchers.IO) { CatalogFavorites(context).toggle(qid) } },
        saveLibrary = { game, want ->
            withContext(Dispatchers.IO) { LibraryShelf.open(context).favoriteStamped(game, want) }
        },
        readLibrary = { game ->
            withContext(Dispatchers.IO) {
                LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, game.platformId)
                    .firstOrNull { it.gameId == game.gameId }
            }
        },
    )
    val favorites get() = favoriteState.catalog
    var activeJourneyTrigger by mutableLongStateOf(0L)
    var activeMusic by mutableStateOf<com.goldenageretro.launcher.hop.MusicFocus?>(null)
    var activeSpotlightFocus by mutableStateOf<PocketWatchGameFocus?>(null)
    var preferAlmanacOnArrival by mutableStateOf(false)
    var resultsShowingAlmanac by mutableStateOf(true)
    var resultsFullPageView by mutableStateOf(true)
    var resultsSavedEditionKey by mutableStateOf("")
    var resultsSavedPage by mutableIntStateOf(0)
    var resultsUnfoldedKey by mutableStateOf("")
    private var activeQueryJob: Job? = null
    private var queryGeneration: Long = 0L

    init {
        scope.launch { favoriteState.load() }
    }

    fun pulse(view: View?, cue: HapticCue, cfg: TimeMachineConfig) {
        if (cfg.hapticsEnabled) {
            HapticFeedbackEngine.emitWithIntensity(view, context, cue, cfg.hapticIntensity)
        }
    }

    fun refreshTodayCeiling(today: TemporalDate = TemporalDate.today()) {
        val beforePhase = session.phase
        session = session.withPresentDate(today)
        if (beforePhase == TemporalPhase.DESTINATION_RESULTS && session.phase != TemporalPhase.DESTINATION_RESULTS) {
            activeQueryJob?.cancel()
            activeQueryJob = null
            queryGeneration++
            committedJourneyId = 0L
            queryResult = null
        }
    }

    fun stepYear(delta: Int, view: View?, cfg: TimeMachineConfig) {
        session = session.adjustYear(delta, TemporalDate.today())
        dialAngle += delta * 18f
        audio.play(TimeMachineSound.DRUM_CLICK, cfg)
        pulse(view, HapticCue.TIME_DIAL_DETENT, cfg)
    }

    fun stepDecade(delta: Int, view: View?, cfg: TimeMachineConfig) {
        session = session.adjustDecade(delta, TemporalDate.today())
        dialAngle += delta * 36f
        audio.play(TimeMachineSound.DIAL_RATCHET, cfg)
        pulse(view, HapticCue.TIME_DIAL_DETENT, cfg)
    }

    fun stepMonth(delta: Int, view: View?, cfg: TimeMachineConfig) {
        session = session.adjustMonth(delta, TemporalDate.today())
        dialAngle += delta * 24f
        audio.play(TimeMachineSound.DRUM_CLICK, cfg)
        pulse(view, HapticCue.TIME_DIAL_DETENT, cfg)
    }

    fun stepDay(delta: Int, view: View?, cfg: TimeMachineConfig) {
        session = session.adjustDay(delta, TemporalDate.today())
        dialAngle += delta * 15f
        audio.play(TimeMachineSound.DRUM_CLICK, cfg)
        pulse(view, HapticCue.TIME_DIAL_DETENT, cfg)
    }

    fun togglePower(view: View?, cfg: TimeMachineConfig) {
        val wasInFlight = session.isInFlight
        session = session.togglePower()
        if (wasInFlight) audio.stopWarpStreams()
        audio.play(TimeMachineSound.TOGGLE_SWITCH, cfg)
        pulse(view, HapticCue.TIME_SWITCH_TOGGLE, cfg)
    }

    fun cyclePrecision(view: View?, cfg: TimeMachineConfig) {
        if (session.isInFlight) return
        session = session.setPrecision(session.precision.next())
        audio.play(TimeMachineSound.RELAY_CLICK, cfg)
        pulse(view, HapticCue.TIME_DIAL_DETENT, cfg)
    }

    fun cyclePlatform(view: View?, cfg: TimeMachineConfig) {
        if (session.isInFlight) return
        val list = listOf<String?>(null) + WikidataCatalog.PLATFORMS.keys.toList()
        val idx = list.indexOf(selectedPlatform)
        selectedPlatform = list[(idx + 1) % list.size]
        audio.play(TimeMachineSound.DIAL_RATCHET, cfg)
        pulse(view, HapticCue.TIME_DIAL_DETENT, cfg)
    }

    private fun preparePendingQueryFor(journey: TemporalJourney) {
        activeQueryJob?.cancel()
        activeQueryJob = null
        queryGeneration++
        fetchProgressText = null
        favoriteState.clearNotice()
        resultsShowingAlmanac = true
        resultsFullPageView = true
        if (journey.isPreGamingAnomaly || journey.isAutomaticReturn) {
            queryResult = null
            committedPlatform = null
        } else {
            committedPlatform = selectedPlatform
            queryResult = TemporalQueryResult(
                journeyId = journey.journeyId,
                destination = journey.destination,
                precision = journey.precision,
                platformFilter = selectedPlatform,
                items = emptyList(),
                cachedPlatformsRead = 0,
                loading = true,
            )
        }
    }

    fun startWarp(view: View?, cfg: TimeMachineConfig) {
        activeMusic = null
        activeSpotlightFocus = null
        preferAlmanacOnArrival = false
        val next = session.engageWarp(easterEggsEnabled = cfg.easterEggsEnabled, today = TemporalDate.today())
        val journey = next.activeJourney ?: return
        preparePendingQueryFor(journey)
        session = next
        warpProgress = 0f
        activeJourneyTrigger = journey.journeyId
        audio.play(TimeMachineSound.WARP_BUTTON, cfg)
        pulse(view, HapticCue.TIME_WARP_ENGAGE, cfg)
    }

    /** Direct Pocket Watch launch from a Game Card straight into that game's release era newspaper. */
    fun startDirectWarp(request: TimeMachineLaunchRequest, view: View?, cfg: TimeMachineConfig) {
        activeMusic = request.musicFocus
        activeSpotlightFocus = request.spotlightFocus
        preferAlmanacOnArrival = request.openNewspaperImmediately
        val today = TemporalDate.today()
        val precision = when {
            request.targetMonth != null && request.targetDay != null -> TemporalPrecision.DAY
            request.targetMonth != null -> TemporalPrecision.MONTH
            else -> TemporalPrecision.YEAR
        }
        // For YEAR/MONTH precision, missing components stay 1 internally; precision gates UI fabrication.
        val targetDate = TemporalDate(
            request.targetYear,
            request.targetMonth ?: 1,
            request.targetDay ?: 1,
        ).normalized()
        val readyBase = session.abortJourney().let { s -> if (s.poweredOn) s else s.togglePower() }
        val prepared = readyBase.openCockpit().setPrecision(precision).selectDestination(targetDate, today)
        val next = prepared.engageWarp(easterEggsEnabled = cfg.easterEggsEnabled, today = today)
        val journey = next.activeJourney ?: run {
            session = prepared
            return
        }
        preparePendingQueryFor(journey)
        session = next
        warpProgress = 0f
        activeJourneyTrigger = journey.journeyId
        audio.play(TimeMachineSound.WARP_BUTTON, cfg)
        pulse(view, HapticCue.TIME_WARP_ENGAGE, cfg)
    }

    fun pullReturnLever(view: View?, cfg: TimeMachineConfig) {
        activeMusic = null
        activeSpotlightFocus = null
        val next = session.engageAutomaticReturn(TemporalDate.today())
        val journey = next.activeJourney ?: return
        preparePendingQueryFor(journey)
        session = next
        warpProgress = 0f
        activeJourneyTrigger = journey.journeyId
        audio.play(TimeMachineSound.RETURN_LEVER, cfg)
        pulse(view, HapticCue.TIME_WARP_ENGAGE, cfg)
    }

    fun abortWarp(view: View?, cfg: TimeMachineConfig) {
        activeQueryJob?.cancel()
        activeQueryJob = null
        queryGeneration++
        audio.stopWarpStreams()
        audio.play(TimeMachineSound.ABORT_SHUTDOWN, cfg)
        pulse(view, HapticCue.BACK_CANCEL, cfg)
        session = session.abortJourney()
        warpProgress = 0f
    }

    fun completeJourneyArrival(journey: TemporalJourney): Boolean {
        val next = session.completeArrival(journey.journeyId, TemporalDate.today())
        session = next
        if (journey.isPreGamingAnomaly) return next.phase == TemporalPhase.TEMPORAL_ANOMALY
        if (journey.isAutomaticReturn && next.phase == TemporalPhase.COCKPIT_READY) {
            committedJourneyId = 0L
            return true
        }
        if (!journey.isAutomaticReturn && next.phase == TemporalPhase.DESTINATION_RESULTS) {
            committedJourneyId = journey.journeyId
            return true
        }
        // Clock/timezone rolled backward so pending destination became future: invalidate pending query results!
        activeQueryJob?.cancel()
        activeQueryJob = null
        queryGeneration++
        if (queryResult?.journeyId == journey.journeyId) queryResult = null
        return false
    }

    fun skipWarpNow(view: View?, cfg: TimeMachineConfig) {
        val j = session.activeJourney ?: return
        audio.stopWarpStreams()
        warpProgress = 1f
        val accepted = completeJourneyArrival(j)
        if (!accepted) {
            audio.play(TimeMachineSound.ABORT_SHUTDOWN, cfg)
            pulse(view, HapticCue.BACK_CANCEL, cfg)
        } else if (j.isPreGamingAnomaly) {
            audio.play(TimeMachineSound.ANOMALY_ALARM, cfg)
            pulse(view, HapticCue.TIME_ANOMALY, cfg)
        } else {
            audio.play(TimeMachineSound.ARRIVAL_SETTLE, cfg)
            pulse(view, HapticCue.TIME_ARRIVAL, cfg)
        }
    }

    fun recoverAnomalyToPresent(view: View?, cfg: TimeMachineConfig) {
        if (session.phase != TemporalPhase.TEMPORAL_ANOMALY) return
        val j = session.activeJourney ?: return
        activeMusic = null
        activeSpotlightFocus = null
        activeQueryJob?.cancel()
        activeQueryJob = null
        queryGeneration++
        committedJourneyId = 0L
        queryResult = null
        audio.stopWarpStreams()
        audio.play(TimeMachineSound.RETURN_LEVER, cfg)
        pulse(view, HapticCue.TIME_ARRIVAL, cfg)
        session = session.recoverFromAnomalyToPresent(j.journeyId, TemporalDate.today())
    }

    fun toggleFavorite(qid: String) {
        scope.launch { favoriteState.toggle(qid) }
    }

    fun toggleLibraryFavorite(local: LibraryGamePreview) {
        val epoch = favoriteState.conflictEpoch(local.gameId)
        scope.launch { favoriteState.change(local, expectedConflictEpoch = epoch) }
    }

    fun fetchPlatform(platformId: String, onlineAllowed: Boolean = true, cacheLimitMb: Int = 100) {
        if (fetchingPlatform != null) return
        val originAtStart = session.currentOrigin
        val precisionAtStart = session.originPrecision
        val platformAtStart = committedPlatform
        val journeyIdAtStart = committedJourneyId
        fetchingPlatform = platformId
        fetchProgressText = "Contacting Wikidata..."
        scope.launch {
            try {
                val ok = TimeMachineCatalogQuery.fetchPlatformCatalog(context, platformId) { done, total ->
                    scope.launch {
                        if (fetchingPlatform == platformId) {
                            fetchProgressText = if (total > 0) "Reading $done of $total..." else "Searching..."
                        }
                    }
                }
                fetchProgressText = if (ok) null else "Wikidata unreachable right now."
                if (ok &&
                    committedJourneyId == journeyIdAtStart &&
                    session.currentOrigin == originAtStart &&
                    session.originPrecision == precisionAtStart &&
                    committedPlatform == platformAtStart
                ) {
                    launchSequencedQuery(
                        journeyId = journeyIdAtStart,
                        destination = originAtStart,
                        precision = precisionAtStart,
                        platformFilter = platformAtStart,
                        onlineAllowed = onlineAllowed,
                        cacheLimitMb = cacheLimitMb,
                    )
                }
            } finally {
                if (fetchingPlatform == platformId) {
                    fetchingPlatform = null
                }
            }
        }
    }

    fun launchOfflineQuery(journey: TemporalJourney, onlineAllowed: Boolean, cacheLimitMb: Int) {
        launchSequencedQuery(
            journeyId = journey.journeyId,
            destination = journey.destination,
            precision = journey.precision,
            platformFilter = committedPlatform,
            onlineAllowed = onlineAllowed,
            cacheLimitMb = cacheLimitMb,
        )
    }

    private fun publishIfStillOwned(
        gen: Long,
        journeyId: Long,
        destination: TemporalDate,
        precision: TemporalPrecision,
        platformFilter: String?,
        res: TemporalQueryResult,
    ) {
        val stillInFlight = session.activeJourney?.journeyId == journeyId && session.isInFlight
        val stillArrived = !session.isInFlight &&
            committedJourneyId == journeyId &&
            session.phase == TemporalPhase.DESTINATION_RESULTS &&
            session.currentOrigin == destination &&
            session.originPrecision == precision &&
            committedPlatform == platformFilter
        val existing = queryResult
        val pendingAfterTerminal = res.onlineMonthlyStatus == OnlineFetchStatus.PENDING &&
            existing != null &&
            existing.journeyId == journeyId &&
            existing.destination == destination &&
            existing.precision == precision &&
            existing.platformFilter == platformFilter &&
            existing.onlineMonthlyStatus != OnlineFetchStatus.PENDING &&
            existing.onlineMonthlyStatus != OnlineFetchStatus.NOT_REQUESTED
        if (queryGeneration == gen && (stillInFlight || stillArrived) && !pendingAfterTerminal) {
            queryResult = res
        }
    }

    private fun launchSequencedQuery(
        journeyId: Long,
        destination: TemporalDate,
        precision: TemporalPrecision,
        platformFilter: String?,
        onlineAllowed: Boolean,
        cacheLimitMb: Int,
    ) {
        val gen = ++queryGeneration
        activeQueryJob?.cancel()
        activeQueryJob = scope.launch {
            val res = TimeMachineCatalogQuery.queryOffline(
                context = context,
                journeyId = journeyId,
                destination = destination,
                precision = precision,
                platformFilter = platformFilter,
                onlineMonthlyAllowed = onlineAllowed,
                cacheLimitMb = cacheLimitMb,
                onOfflineReady = { offlineSnap ->
                    scope.launch {
                        publishIfStillOwned(gen, journeyId, destination, precision, platformFilter, offlineSnap)
                    }
                },
            )
            publishIfStillOwned(gen, journeyId, destination, precision, platformFilter, res)
        }
    }
}

/** Main Time Machine Discover host replacing the standard Discover landing screen. */
@Composable
internal fun TimeMachineDiscoverDialog(
    theme: Theme,
    initialLaunch: TimeMachineLaunchRequest? = null,
    onSwitchToClassic: () -> Unit,
    onClose: () -> Unit,
) {
    val backToHop = LocalReturnToHop.current
    val exit = backToHop ?: onClose
    val context = LocalContext.current.applicationContext
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val cfg = TimeMachineSettingsStore.rememberConfig()
    val reducedMotion = cfg.respectReducedMotion && LocalReducedMotion.current
    val audio = rememberTimeMachineAudio()
    val deckBus = LocalThorDeckBus.current
    val companion = LocalCompanionSurface.current
    val coverWallOn = CompanionWall.rememberOn()
    // Gate secondary console hosting on positive companion rendered presence + non-refusal (ASTRA-FINAL-004).
    val secondaryDisplayAvailable = deckBus != null &&
        companion != null &&
        com.goldenageretro.launcher.isCompanionDeckInteractiveReady(
            hasDisplay = companion.display != null,
            reservedForGames = companion.reservedForGames,
            coverWallOn = coverWallOn,
            detailsCount = companion.occupation.details,
            restingShown = companion.occupation.restingShown,
            restingRefused = companion.occupation.restingRefused,
        )
    val hasSecondary = secondaryDisplayAvailable && cfg.placement != TimeMachinePlacement.PRIMARY

    // Preserve committed temporal origin & Pocket Watch spotlight across Activity recreation (PW-01).
    var savedOriginYear by rememberSaveable { mutableIntStateOf(0) }
    var savedOriginMonth by rememberSaveable { mutableIntStateOf(0) }
    var savedOriginDay by rememberSaveable { mutableIntStateOf(0) }
    var savedOriginPrecision by rememberSaveable { mutableStateOf("") }
    var savedInResults by rememberSaveable { mutableStateOf(false) }
    var savedPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    var savedSpotlightFields by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }

    val sessionId = remember { SystemClock.elapsedRealtime() }
    val ctrl = remember(sessionId) {
        TimeMachineSessionController(context, audio, scope, sessionId).apply {
            if (savedOriginYear in TemporalDate.EARLIEST_VIDEO_GAME_YEAR..TemporalDate.MAX_SELECTABLE_YEAR &&
                savedOriginMonth in 1..12 && savedOriginDay in 1..31
            ) {
                val restoredOrigin = TemporalDate(savedOriginYear, savedOriginMonth, savedOriginDay).normalized()
                val restoredPrec = runCatching { TemporalPrecision.valueOf(savedOriginPrecision) }
                    .getOrDefault(TemporalPrecision.MONTH)
                selectedPlatform = savedPlatform
                committedPlatform = savedPlatform
                session = session.restoreSavedOrigin(
                    savedOrigin = restoredOrigin,
                    savedPrecision = restoredPrec,
                    savedInResults = savedInResults,
                    today = TemporalDate.today(),
                )
                if (session.phase == TemporalPhase.DESTINATION_RESULTS) {
                    activeSpotlightFocus = deserializeSpotlightFocus(savedSpotlightFields)
                    committedJourneyId = 1L
                    launchOfflineQuery(
                        TemporalJourney(
                            1L, session.currentOrigin, session.currentOrigin, restoredPrec, false, false, null,
                        ),
                        onlineAllowed = cfg.newspaperOnlineEnrichment,
                        cacheLimitMb = cfg.newspaperCacheLimitMb,
                    )
                }
            }
        }
    }

    LaunchedEffect(
        ctrl.session.currentOrigin,
        ctrl.session.originPrecision,
        ctrl.session.phase,
        ctrl.selectedPlatform,
        ctrl.activeSpotlightFocus,
    ) {
        savedOriginYear = ctrl.session.currentOrigin.year
        savedOriginMonth = ctrl.session.currentOrigin.month
        savedOriginDay = ctrl.session.currentOrigin.day
        savedOriginPrecision = ctrl.session.originPrecision.name
        savedInResults = ctrl.session.phase == TemporalPhase.DESTINATION_RESULTS
        savedPlatform = ctrl.selectedPlatform
        savedSpotlightFields = serializeSpotlightFocus(ctrl.activeSpotlightFocus)
    }

    // Rehydrate archive provenance & live library record after Activity recreation (PW-01).
    val restoredFocusId = ctrl.activeSpotlightFocus?.takeIf { it.archiveRecord == null }?.game?.gameId
    LaunchedEffect(restoredFocusId) {
        val current = ctrl.activeSpotlightFocus ?: return@LaunchedEffect
        if (restoredFocusId == null || current.game.gameId != restoredFocusId) return@LaunchedEffect
        val refreshed = withContext(Dispatchers.IO) {
            val liveGame = runCatching {
                LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, current.platformId)
                    .firstOrNull { it.gameId == current.game.gameId }
            }.getOrNull() ?: current.game
            val canonical = current.platformId?.let(SearchLibrary::canonicalSystem)
            val store = HistoricalArchiveStore(context)
            val rawTitle = current.game.title?.takeIf { it.isNotBlank() } ?: current.displayTitle
            val rec = canonical?.let { plat ->
                runCatching { store.lookupGameRelease(plat, rawTitle) }.getOrNull()
            }
            val ev = rec?.releaseId?.let { id -> runCatching { store.loadEvidence(id) }.getOrDefault(emptyList()) }
                .orEmpty()
            current.copy(game = liveGame, archiveRecord = rec, evidenceLinks = ev)
        }
        if (ctrl.activeSpotlightFocus?.game?.gameId == restoredFocusId) {
            ctrl.activeSpotlightFocus = refreshed
        }
    }

    LaunchedEffect(initialLaunch?.requestId) {
        if (initialLaunch != null) {
            ctrl.startDirectWarp(initialLaunch, view, cfg)
        }
    }

    TimeMachineEffects(ctrl, audio, view, cfg, reducedMotion)

    SideEffect {
        deckBus?.discover = ThorDiscoverDeckState(
            selectedPlatformName = ctrl.selectedPlatform?.let(SearchLibrary::systemName) ?: "TIME MACHINE",
            activeEra = ctrl.session.currentOrigin.format(ctrl.session.originPrecision),
            eras = emptyList(),
            onSelectEra = {},
            onAllPlatforms = { ctrl.selectedPlatform = null },
            onClose = exit,
            timeMachinePanel = if (hasSecondary) {
                { mod ->
                    // Read live settings & reduced-motion inside lower console so toggles apply immediately.
                    val liveCfg = TimeMachineSettingsStore.rememberConfig()
                    val liveReduced = liveCfg.respectReducedMotion && LocalReducedMotion.current
                    TimeMachineConsoleBound(
                        ctrl = ctrl,
                        view = view,
                        cfg = liveCfg,
                        reducedMotion = liveReduced,
                        compact = false,
                        onClose = exit,
                        modifier = mod,
                    )
                }
            } else null,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.discover = null } }

    Dialog(
        onDismissRequest = exit,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val dialogView = LocalView.current
        SideEffect {
            val win = (dialogView.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(win, false)
            WindowInsetsControllerCompat(win, dialogView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        com.goldenageretro.launcher.hop.HopDialogPlayer()
        BackHandler {
            when {
                ctrl.settingsOpen -> ctrl.settingsOpen = false
                ctrl.session.isInFlight -> ctrl.abortWarp(view, cfg)
                ctrl.session.phase == TemporalPhase.TEMPORAL_ANOMALY -> ctrl.recoverAnomalyToPresent(view, cfg)
                backToHop != null -> backToHop()
                ctrl.session.phase == TemporalPhase.DESTINATION_RESULTS && !hasSecondary -> ctrl.session = ctrl.session.openCockpit()
                else -> onClose()
            }
        }
        TimeMachineDialogBody(
            theme = theme,
            ctrl = ctrl,
            view = view,
            cfg = cfg,
            reducedMotion = reducedMotion,
            hasSecondary = hasSecondary,
            secondaryDisplayAvailable = secondaryDisplayAvailable,
            onSwitchToClassic = onSwitchToClassic,
            onGameSent = onClose,
            onClose = exit,
        )
    }
}

@Composable
private fun TimeMachineEffects(
    ctrl: TimeMachineSessionController,
    audio: TimeMachineAudio,
    view: View,
    cfg: TimeMachineConfig,
    reducedMotion: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, audio, ctrl) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) audio.stopWarpStreams()
            if (event == Lifecycle.Event.ON_RESUME) ctrl.refreshTodayCeiling()
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val animateClock = cfg.ambientAnimation && !reducedMotion &&
        (ctrl.session.isInFlight || ctrl.session.phase == TemporalPhase.TEMPORAL_ANOMALY || ctrl.session.phase == TemporalPhase.COCKPIT_READY)
    LaunchedEffect(animateClock) {
        if (!animateClock) return@LaunchedEffect
        val startMs = SystemClock.elapsedRealtime()
        while (true) {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                ctrl.clockSec = (SystemClock.elapsedRealtime() - startMs) / 1000f
            }
            delay(if (ctrl.session.isInFlight || ctrl.session.phase == TemporalPhase.TEMPORAL_ANOMALY) 16L else 48L)
        }
    }

    LaunchedEffect(ctrl.activeJourneyTrigger) {
        val journey = ctrl.session.activeJourney ?: return@LaunchedEffect
        val jid = journey.journeyId
        if (!journey.isPreGamingAnomaly && !journey.isAutomaticReturn) {
            ctrl.launchOfflineQuery(journey, onlineAllowed = cfg.newspaperOnlineEnrichment, cacheLimitMb = cfg.newspaperCacheLimitMb)
        }
        val effectiveMode = if (reducedMotion && cfg.cinematicMode == TimeMachineCinematicMode.FULL) {
            TimeMachineCinematicMode.REDUCED
        } else cfg.cinematicMode
        val totalMs = effectiveMode.totalWarpMs
        if (totalMs <= 0L) {
            ctrl.skipWarpNow(view, cfg)
            return@LaunchedEffect
        }
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            audio.play(TimeMachineSound.DRIVE_CHARGE, cfg)
        }
        val startedAt = SystemClock.elapsedRealtime()
        var vortexPlayed = false
        var arrivalPlayed = false
        while (ctrl.session.activeJourney?.journeyId == jid && ctrl.session.isInFlight) {
            val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            val p = ((SystemClock.elapsedRealtime() - startedAt).toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            ctrl.warpProgress = p
            when {
                p < 0.24f -> ctrl.session = ctrl.session.advancePhase(jid, if (journey.isAutomaticReturn) TemporalPhase.AUTOMATIC_RETURN else TemporalPhase.DRIVE_CHARGING)
                p < 0.42f -> ctrl.session = ctrl.session.advancePhase(jid, if (journey.isAutomaticReturn) TemporalPhase.AUTOMATIC_RETURN else TemporalPhase.TEMPORAL_ACCELERATION)
                p < 0.80f -> {
                    if (!vortexPlayed) {
                        vortexPlayed = true
                        if (foreground) audio.play(TimeMachineSound.VORTEX_RUSH, cfg)
                    }
                    ctrl.session = ctrl.session.advancePhase(jid, if (journey.isAutomaticReturn) TemporalPhase.AUTOMATIC_RETURN else TemporalPhase.TIME_WARP)
                }
                p < 1.0f -> {
                    if (!arrivalPlayed) {
                        arrivalPlayed = true
                        if (foreground) {
                            val cue = if (journey.isPreGamingAnomaly) {
                                TimeMachineSound.ANOMALY_ALARM
                            } else {
                                TimeMachineSound.ARRIVAL_SETTLE
                            }
                            audio.play(cue, cfg)
                        }
                    }
                    ctrl.session = ctrl.session.advancePhase(jid, TemporalPhase.DECELERATION)
                }
            }
            if (p >= 1f) break
            delay(16L)
        }
        if (ctrl.session.activeJourney?.journeyId == jid && ctrl.session.isInFlight) {
            val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ctrl.completeJourneyArrival(journey)
            if (journey.isPreGamingAnomaly) {
                audio.stopWarpStreams()
                if (foreground) ctrl.pulse(view, HapticCue.TIME_ANOMALY, cfg)
            } else {
                if (foreground) ctrl.pulse(view, HapticCue.TIME_ARRIVAL, cfg)
            }
        }
    }
}

@Composable
private fun TimeMachineDialogBody(
    onGameSent: () -> Unit,
    theme: Theme,
    ctrl: TimeMachineSessionController,
    view: View,
    cfg: TimeMachineConfig,
    reducedMotion: Boolean,
    hasSecondary: Boolean,
    secondaryDisplayAvailable: Boolean,
    onSwitchToClassic: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0908))
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                // Never steal L1/R1/L2/R2 from Settings, Anomaly Video, or Newspaper (AUD-02 P0!).
                if (ctrl.settingsOpen) return@onPreviewKeyEvent false
                when {
                    ctrl.session.isInFlight -> when (native.keyCode) {
                        KeyEvent.KEYCODE_BUTTON_Y -> { ctrl.skipWarpNow(view, cfg); true }
                        KeyEvent.KEYCODE_BUTTON_X -> { ctrl.abortWarp(view, cfg); true }
                        else -> false
                    }
                    ctrl.session.phase == TemporalPhase.COCKPIT_READY -> when (native.keyCode) {
                        KeyEvent.KEYCODE_BUTTON_L1 -> { ctrl.stepDecade(-1, view, cfg); true }
                        KeyEvent.KEYCODE_BUTTON_R1 -> { ctrl.stepDecade(+1, view, cfg); true }
                        KeyEvent.KEYCODE_BUTTON_L2 -> { ctrl.stepYear(-1, view, cfg); true }
                        KeyEvent.KEYCODE_BUTTON_R2 -> { ctrl.stepYear(+1, view, cfg); true }
                        KeyEvent.KEYCODE_BUTTON_Y -> { ctrl.startWarp(view, cfg); true }
                        KeyEvent.KEYCODE_BUTTON_X -> { ctrl.pullReturnLever(view, cfg); true }
                        else -> false
                    }
                    else -> false
                }
            },
    ) {
        when {
            ctrl.settingsOpen -> TimeMachineSettingsOverlay(
                theme = theme, cfg = cfg, hasSecondary = secondaryDisplayAvailable,
                onSwitchToClassic = { ctrl.settingsOpen = false; onSwitchToClassic() },
                onBack = { ctrl.settingsOpen = false },
            )
            ctrl.session.phase == TemporalPhase.TEMPORAL_ANOMALY -> PrehistoricAnomalyScene(
                kind = ctrl.session.activeJourney?.anomalyKind ?: PrehistoricAnomalyKind.CAVEMAN_CARTRIDGE,
                clockSec = ctrl.clockSec,
                reducedMotion = reducedMotion,
                soundEnabled = cfg.warpAudio || cfg.mechanicalSounds,
                soundVolume = com.goldenageretro.launcher.hop.HopHandoff.warpVolume(cfg.soundVolume),
                onReturnNow = { ctrl.recoverAnomalyToPresent(view, cfg) },
            )
            ctrl.session.isInFlight -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val portraitSingle = !hasSecondary && maxHeight > maxWidth
                if (portraitSingle) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(0.39f)) {
                            TimeMachineWindshield(
                                session = ctrl.session,
                                warpProgress = ctrl.warpProgress,
                                clockSec = ctrl.clockSec,
                                reducedMotion = reducedMotion,
                                reducedFlashing = cfg.reducedFlashing,
                                onSkip = { ctrl.skipWarpNow(view, cfg) },
                                onAbort = { ctrl.abortWarp(view, cfg) },
                                bottomSystemInset = false,
                            )
                        }
                        TimeMachineConsoleBound(
                            ctrl,
                            view,
                            cfg,
                            reducedMotion,
                            compact = false,
                            onClose = onClose,
                            modifier = Modifier.fillMaxWidth().weight(0.61f),
                        )
                    }
                } else {
                    TimeMachineWindshield(
                        session = ctrl.session,
                        warpProgress = ctrl.warpProgress,
                        clockSec = ctrl.clockSec,
                        reducedMotion = reducedMotion,
                        reducedFlashing = cfg.reducedFlashing,
                        onSkip = { ctrl.skipWarpNow(view, cfg) },
                        onAbort = { ctrl.abortWarp(view, cfg) },
                    )
                }
            }
            ctrl.session.phase == TemporalPhase.DESTINATION_RESULTS -> TimeMachineResultsView(
                theme = theme, ctrl = ctrl, cfg = cfg, hasSecondary = hasSecondary,
                onPullReturn = { ctrl.pullReturnLever(view, cfg) }, onClose = onClose, onGameSent = onGameSent,
            )
            hasSecondary -> Box(Modifier.fillMaxSize()) {
                TimeMachineWindshield(ctrl.session, 0f, ctrl.clockSec, reducedMotion, cfg.reducedFlashing, null, null)
                Row(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CockpitActionChip("SETTINGS", stringResource(R.string.tm_a11y_settings), TimeMachinePalette.BrassBright) {
                        ctrl.settingsOpen = true
                    }
                    CockpitActionChip("EXIT", stringResource(R.string.tm_a11y_exit), TimeMachinePalette.Parchment, onClose)
                }
            }
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val isPortrait = maxHeight > maxWidth
                // Preserve canopy.webp's native 695:347 (~2:1) aspect ratio + room for status bar banner
                val portraitCanopyH = (maxWidth * (347f / 695f) + 46.dp).coerceIn(210.dp, 270.dp)
                // Reserve the entire control bank on short phones, including the bottom row.
                val canopy = (maxHeight - 286.dp).coerceIn(48.dp, maxOf(48.dp, maxHeight * 0.32f))
                Column(Modifier.fillMaxSize()) {
                    Box(
                        if (isPortrait) Modifier.fillMaxWidth().height(portraitCanopyH)
                        else Modifier.fillMaxWidth().height(canopy),
                    ) {
                        TimeMachineWindshield(
                            ctrl.session, 0f, ctrl.clockSec, reducedMotion, cfg.reducedFlashing, null, null,
                        )
                    }
                    TimeMachineConsoleBound(
                        ctrl,
                        view,
                        cfg,
                        reducedMotion,
                        compact = !isPortrait,
                        onClose = onClose,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeMachineConsoleBound(
    ctrl: TimeMachineSessionController,
    view: View,
    cfg: TimeMachineConfig,
    reducedMotion: Boolean,
    compact: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TimeMachineInstrumentConsole(
        session = ctrl.session,
        selectedPlatform = ctrl.selectedPlatform,
        dialAngle = ctrl.dialAngle,
        warpProgress = ctrl.warpProgress,
        clockSec = ctrl.clockSec,
        reducedMotion = reducedMotion,
        gaugeAnimation = cfg.gaugeAnimation,
        compact = compact,
        onTogglePower = { ctrl.togglePower(view, cfg) },
        onStepDecade = { ctrl.stepDecade(it, view, cfg) },
        onStepYear = { ctrl.stepYear(it, view, cfg) },
        onStepMonth = { ctrl.stepMonth(it, view, cfg) },
        onStepDay = { ctrl.stepDay(it, view, cfg) },
        onCyclePrecision = { ctrl.cyclePrecision(view, cfg) },
        onCyclePlatform = { ctrl.cyclePlatform(view, cfg) },
        onEngageWarp = { ctrl.startWarp(view, cfg) },
        onPullReturn = { ctrl.pullReturnLever(view, cfg) },
        onAbort = { ctrl.abortWarp(view, cfg) },
        onOpenSettings = { ctrl.settingsOpen = !ctrl.settingsOpen },
        onExit = onClose,
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimeMachineInstrumentConsole(
    session: TemporalSession,
    selectedPlatform: String?,
    dialAngle: Float,
    warpProgress: Float,
    clockSec: Float,
    reducedMotion: Boolean,
    gaugeAnimation: Boolean,
    compact: Boolean,
    onTogglePower: () -> Unit,
    onStepDecade: (Int) -> Unit,
    onStepYear: (Int) -> Unit,
    onStepMonth: (Int) -> Unit,
    onStepDay: (Int) -> Unit,
    onCyclePrecision: () -> Unit,
    onCyclePlatform: () -> Unit,
    onEngageWarp: () -> Unit,
    onPullReturn: () -> Unit,
    onAbort: () -> Unit,
    onOpenSettings: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val powerLevel = when {
        !session.poweredOn -> 0.04f
        session.phase == TemporalPhase.TEMPORAL_ANOMALY -> 0.96f
        session.isInFlight -> (0.45f + warpProgress * 0.52f).coerceIn(0f, 1f)
        else -> 0.36f
    }
    val stabilityLevel = when {
        !session.poweredOn -> 0.08f
        session.phase == TemporalPhase.TEMPORAL_ANOMALY -> 0.94f
        session.isInFlight -> (0.55f - warpProgress * 0.20f).coerceIn(0.25f, 0.85f)
        else -> 0.48f
    }
    val tubeLevel = when {
        !session.poweredOn -> 0
        session.isInFlight || session.phase == TemporalPhase.TEMPORAL_ANOMALY -> 3
        session.destinationSelected -> 2
        else -> 1
    }
    val gearAngle = if (reducedMotion || !session.poweredOn) 0f else clockSec * if (session.isInFlight) 180f else 18f

    BoxWithConstraints(
        modifier
            .background(Brush.verticalGradient(listOf(Color(0xFF2B241D), Color(0xFF1A1510), Color(0xFF120E0B))))
            .border(1.5.dp, TimeMachinePalette.BrassMid.copy(alpha = 0.75f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        val tight = maxWidth < 520.dp
        val portraitRoomy = tight && maxHeight >= 360.dp
        val portraitSpacious = tight && maxHeight >= 520.dp
        val baseOriginH = when {
            portraitSpacious -> 48.dp
            portraitRoomy -> 42.dp
            compact || maxHeight < 300.dp -> 38.dp
            maxHeight >= 330.dp -> 48.dp
            else -> 44.dp
        }
        val baseDestH = when {
            portraitSpacious -> 56.dp
            portraitRoomy -> 46.dp
            compact || maxHeight < 300.dp -> 42.dp
            maxHeight >= 330.dp -> 58.dp
            else -> 50.dp
        }
        val originWheelH = if (tight && session.originPrecision == TemporalPrecision.DAY) {
            baseOriginH.coerceAtMost(42.dp)
        } else {
            baseOriginH
        }
        val destWheelH = if (tight && session.precision == TemporalPrecision.DAY) {
            baseDestH.coerceAtMost(44.dp)
        } else {
            baseDestH
        }
        val needScroll = compact || maxHeight < 520.dp

        Column(
            Modifier
                .fillMaxSize()
                .then(if (needScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(vertical = if (portraitSpacious) 6.dp else 2.dp),
            verticalArrangement = Arrangement.spacedBy(if (portraitSpacious) 10.dp else 5.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!tight) {
                    VacuumTubeAndLampCluster(tubeLevel, session.phase == TemporalPhase.TEMPORAL_ANOMALY, session.isInFlight, height = if (compact) 36.dp else 44.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BrassDateDrumBank("POINT OF ORIGIN", session.currentOrigin, session.originPrecision, false, reducedMotion, Modifier.fillMaxWidth(), wheelHeight = originWheelH)
                    BrassDateDrumBank(
                        "DESTINATION (${session.precision.label.uppercase()})", session.selectedDestination, session.precision,
                        session.poweredOn && !session.isInFlight, reducedMotion,
                        Modifier.fillMaxWidth(),
                        onAdjustYear = onStepYear, onAdjustMonth = onStepMonth, onAdjustDay = onStepDay,
                        wheelHeight = destWheelH,
                    )
                }
                if (!tight) {
                    Column(Modifier.widthIn(min = 96.dp, max = 128.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        BrassAnalogGauge("POWER", powerLevel, false, gaugeAnimation && !reducedMotion)
                        BrassAnalogGauge("STABILITY", stabilityLevel, true, gaugeAnimation && !reducedMotion)
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                BrassPowerSwitch(session.poweredOn, onTogglePower, height = if (compact) 46.dp else 50.dp)
                if (session.precision == TemporalPrecision.MONTH) {
                    BrassRotaryDial("MONTH", dialAngle * 0.7f, reducedMotion, { onStepMonth(-1) }, { onStepMonth(+1) }, size = if (compact) 38.dp else 42.dp)
                } else {
                    BrassRotaryDial("DECADE", dialAngle * 0.5f, reducedMotion, { onStepDecade(-1) }, { onStepDecade(+1) }, size = if (compact) 38.dp else 42.dp)
                }
                BrassRotaryDial("YEAR", dialAngle, reducedMotion, { onStepYear(-1) }, { onStepYear(+1) }, size = if (compact) 38.dp else 42.dp)
                if (!tight) InterlockingBrassGears(gearAngle, size = if (compact) 32.dp else 38.dp)
                BrassWarpButton(session.poweredOn, session.isInFlight || session.destinationSelected, if (session.isInFlight) onAbort else onEngageWarp, size = if (compact) 50.dp else 56.dp)
                BrassReturnLever(session.phase == TemporalPhase.AUTOMATIC_RETURN, session.poweredOn && !session.isInFlight, onPullReturn, height = if (compact) 50.dp else 54.dp)
            }
            if (tight && (!compact || portraitRoomy)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xB818130E))
                        .border(1.dp, TimeMachinePalette.BrassDeep.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = if (portraitRoomy) 8.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    VacuumTubeAndLampCluster(
                        tubeLevel = tubeLevel,
                        anomalyActive = session.phase == TemporalPhase.TEMPORAL_ANOMALY,
                        charging = session.isInFlight,
                        height = if (portraitRoomy) 48.dp else 38.dp,
                    )
                    val gaugeMaxH = if (portraitRoomy) 96.dp else 76.dp
                    BrassAnalogGauge(
                        "POWER",
                        powerLevel,
                        false,
                        gaugeAnimation && !reducedMotion,
                        Modifier.weight(1f).heightIn(max = gaugeMaxH).padding(horizontal = 4.dp),
                    )
                    BrassAnalogGauge(
                        "STABILITY",
                        stabilityLevel,
                        true,
                        gaugeAnimation && !reducedMotion,
                        Modifier.weight(1f).heightIn(max = gaugeMaxH).padding(horizontal = 4.dp),
                    )
                    InterlockingBrassGears(gearAngle, size = if (portraitRoomy) 40.dp else 32.dp)
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CockpitActionChip(session.precision.label.uppercase(), stringResource(R.string.tm_a11y_dial_next), TimeMachinePalette.BrassBright, onCyclePrecision)
                val platLabel = selectedPlatform?.let(SearchLibrary::systemName) ?: "ALL SYSTEMS"
                Box(Modifier.weight(1f)) {
                    CockpitActionChip(platLabel.uppercase(), stringResource(R.string.tm_a11y_dial_next), TimeMachinePalette.Parchment, onCyclePlatform)
                }
                CockpitActionChip("CFG", stringResource(R.string.tm_a11y_settings), TimeMachinePalette.BrassMid, onOpenSettings)
                CockpitActionChip("EXIT", stringResource(R.string.tm_a11y_exit), TimeMachinePalette.WarpRed, onExit)
            }
        }
    }
}

private data class PendingTimeMachineEmulatorPick(
    val game: LibraryGamePreview,
    val platformId: String,
    val choices: RouteChoices,
)

private suspend fun runTimeMachineEmulatorConfirm(
    launcher: GameLauncher,
    pick: PendingTimeMachineEmulatorPick,
    option: RouteOption,
    choiceScope: LaunchChoiceScope,
    resources: android.content.res.Resources,
    onSent: () -> Unit,
    onNeedsChoice: (RouteChoices) -> Unit,
    onError: (String?) -> Unit,
) {
    val command = pick.choices.command(option, choiceScope, askEveryTime = false) ?: return
    val saved = launcher.choose(command)
    if (saved !is LaunchChoiceResult.Durable) {
        onError("Could not save emulator choice. Please try again.")
        return
    }
    val target = LaunchTarget(pick.game.gameId.toString(), pick.platformId)
    val outcome = launcher.launch(
        target = target,
        returnSurface = RETURN_LIBRARY,
        returnQuery = null,
        routeId = option.routeId,
        confirmation = RouteConfirmation(command, saved),
    )
    when (outcome) {
        is LaunchOutcome.Sent -> onSent()
        is LaunchOutcome.NeedsChoice -> onNeedsChoice(outcome.choices)
        else -> onError(launchMessage(resources, outcome, SearchLibrary.systemName(pick.platformId)))
    }
}

private fun loadingYearInReview(year: Int): YearInReview = YearInReview(
    year = year,
    eraTag = "$year ARCHIVE",
    motif = "archive",
    headline = "Loading $year Historical Edition…",
    industryOut = "Preparing historical gaming archive…",
    industryUpcoming = "",
    popularSystems = emptyList(),
    prices = AlmanacPrices("—", "—", "—", "—", "—", "—"),
    boxOfficeMovies = emptyList(),
    musicVibe = "",
    hitSongs = emptyList(),
    links = emptyList(),
)

private suspend fun loadGameEvidenceAndConflicts(
    context: android.content.Context,
    item: TemporalGameMatch,
): Pair<List<HistoricalEvidenceRecord>, List<HistoricalConflictRecord>> = withContext(Dispatchers.IO) {
    val store = HistoricalArchiveStore(context)
    val ev = item.archiveReleaseId?.let(store::loadEvidence).orEmpty()
    val conf = item.archiveEntityId?.let(store::loadConflicts).orEmpty()
    ev to conf
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeMachineResultsView(
    onGameSent: () -> Unit,
    theme: Theme,
    ctrl: TimeMachineSessionController,
    cfg: TimeMachineConfig,
    hasSecondary: Boolean,
    onPullReturn: () -> Unit,
    onClose: () -> Unit,
) {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val view = LocalView.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val launcher = remember(activityContext) { GameLauncher.open(activityContext) }
    DisposableEffect(launcher) { onDispose { launcher.close() } }
    var launchingGame by remember { mutableStateOf(false) }
    val committedId = ctrl.committedJourneyId
    // Never bind stale query results from a prior journey under a new destination header (ASTRA-T03 / DEEPSEEK-001).
    val result = ctrl.queryResult?.takeIf {
        it.journeyId == committedId && it.destination == ctrl.session.currentOrigin
    }
    val isLoadingGames = result == null || result.loading
    val items = remember(result, ctrl.favoriteState.saved) {
        val matches = result?.items.orEmpty()
        if (ctrl.favoriteState.saved.isEmpty()) matches else matches.map { match ->
            val local = match.localGame
            val current = local?.let { ctrl.favoriteState.current(it) }
            if (current === local) match else match.copy(localGame = current)
        }
    }
    val arrivedYear = ctrl.session.currentOrigin.year
    val issue = NewspaperIssueDate(ctrl.session.currentOrigin, ctrl.session.originPrecision)
    val committedPlatform = result?.platformFilter ?: ctrl.committedPlatform
    val destLabel = issue.dateline
    var almanac by remember(arrivedYear) { mutableStateOf<YearInReview?>(null) }
    LaunchedEffect(arrivedYear) {
        almanac = withContext(Dispatchers.IO) { TimeMachineAlmanac.forYear(context, arrivedYear) }
    }
    val activeAlmanac = almanac ?: loadingYearInReview(arrivedYear)
    val showingAlmanac = ctrl.resultsShowingAlmanac
    val fullPageView = ctrl.resultsFullPageView
    var activeGameDetail by remember(committedId, ctrl.session.currentOrigin) {
        mutableStateOf<NewspaperClippingDetail?>(null)
    }
    var pendingPick by remember(committedId, ctrl.session.currentOrigin) {
        mutableStateOf<PendingTimeMachineEmulatorPick?>(null)
    }
    var gameNotice by remember(committedId, ctrl.session.currentOrigin) { mutableStateOf<String?>(null) }
    val almanacTabDesc = stringResource(R.string.tm_a11y_almanac_tab)
    val collapsedChrome = showingAlmanac && fullPageView

    fun playLocalGame(local: LibraryGamePreview) {
        if (launchingGame) return
        val platform = local.platformId ?: run {
            gameNotice = "Assign a platform to ${local.title} in Library before launching."
            return
        }
        launchingGame = true
        gameNotice = null
        ctrl.pulse(view, HapticCue.LAUNCH_GAME, cfg)
        scope.launch {
            try {
                val target = LaunchTarget(local.gameId.toString(), platform)
                when (val outcome = launcher.launch(target, RETURN_LIBRARY, null)) {
                    is LaunchOutcome.Sent -> { pendingPick = null; onGameSent() }
                    is LaunchOutcome.NeedsChoice ->
                        pendingPick = PendingTimeMachineEmulatorPick(local, platform, outcome.choices)
                    else -> gameNotice = launchMessage(resources, outcome, SearchLibrary.systemName(platform))
                }
            } finally {
                launchingGame = false
            }
        }
    }

    fun confirmEmulatorAndPlay(
        pick: PendingTimeMachineEmulatorPick,
        option: RouteOption,
        choiceScope: LaunchChoiceScope,
    ) {
        if (launchingGame) return
        launchingGame = true
        ctrl.pulse(view, HapticCue.LAUNCH_GAME, cfg)
        scope.launch {
            try {
                runTimeMachineEmulatorConfirm(
                    launcher = launcher, pick = pick, option = option, choiceScope = choiceScope, resources = resources,
                    onSent = { pendingPick = null; onGameSent() },
                    onNeedsChoice = { pendingPick = pick.copy(choices = it) },
                    onError = { pendingPick = null; gameNotice = it },
                )
            } finally {
                launchingGame = false
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1A1510), Color(0xFF0E0B09))))
            .statusBarsPadding()
            .padding(if (collapsedChrome) 4.dp else 12.dp),
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (collapsedChrome) 0.dp else 8.dp),
        ) {
            if (!collapsedChrome) {
                TimeMachineResultsHeader(
                    destLabel = destLabel,
                    itemsCount = items.size,
                    selectedPlatform = committedPlatform,
                    cachedPlatformsRead = result?.cachedPlatformsRead ?: 0,
                    showingAlmanac = showingAlmanac,
                    hasSecondary = hasSecondary,
                    almanacTabDesc = almanacTabDesc,
                    isSpotlightEdition = ctrl.activeSpotlightFocus != null,
                    hasExactDay = ctrl.activeSpotlightFocus?.hasExactDay == true,
                    onShowGames = { ctrl.resultsShowingAlmanac = false; ctrl.resultsFullPageView = false },
                    onShowAlmanac = { ctrl.resultsShowingAlmanac = true },
                    onFullPage = { ctrl.resultsFullPageView = true },
                    onOpenCockpit = { ctrl.session = ctrl.session.openCockpit() },
                    onPullReturn = onPullReturn,
                    onOpenSettings = { ctrl.settingsOpen = true },
                    onClose = onClose,
                )
            }
            ctrl.fetchProgressText?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            if (result?.archiveTruncated == true && !showingAlmanac) {
                Copy(
                    "Showing ${result.archiveReturnedCount} of ${result.totalArchiveMatches} archive rows " +
                        "(${items.size} distinct cards) — filter by platform to view all.",
                    theme,
                    MetricRole.CAPTION,
                    ColorRole.ACCENT,
                )
            }
            result?.error?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            ctrl.favoriteState.notice?.let { msg ->
                TimeMachineFavoriteNoticeRow(msg, theme) { ctrl.favoriteState.clearNotice() }
            }
            gameNotice?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            TimeMachineResultsContent(
                showingAlmanac = showingAlmanac,
                isLoadingGames = isLoadingGames,
                collapsedChrome = collapsedChrome,
                activeAlmanac = activeAlmanac,
                arrivedYear = arrivedYear,
                issue = issue,
                items = items,
                committedPlatform = committedPlatform,
                onlineStatus = result?.onlineMonthlyStatus ?: OnlineFetchStatus.NOT_REQUESTED,
                ctrl = ctrl,
                cfg = cfg,
                theme = theme,
                almanacTabDesc = almanacTabDesc,
                onExpandChrome = { ctrl.resultsFullPageView = false },
                onShowAlmanac = { ctrl.resultsShowingAlmanac = true },
                onOpenDetail = { item ->
                    gameNotice = null
                    activeGameDetail = TimeMachineAlmanac.detailForGame(item)
                    if (item.archiveReleaseId != null || item.archiveEntityId != null) {
                        scope.launch {
                            val (ev, conf) = loadGameEvidenceAndConflicts(context, item)
                            if (activeGameDetail?.title == item.title) {
                                activeGameDetail = TimeMachineAlmanac.detailForGame(item, ev, conf)
                            }
                        }
                    }
                },
                onPlayLocalGame = ::playLocalGame,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
        TimeMachineResultsModals(
            context = context,
            activeGameDetail = activeGameDetail,
            pendingPick = pendingPick,
            gameNotice = gameNotice,
            onNotice = { gameNotice = it },
            onCloseDetail = { activeGameDetail = null; gameNotice = null },
            onPlayLocalGame = { local -> activeGameDetail = null; playLocalGame(local) },
            onChooseEmulator = ::confirmEmulatorAndPlay,
            onClosePick = { pendingPick = null },
        )
    }
}

@Composable
private fun TimeMachineFavoriteNoticeRow(msg: String, theme: Theme, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.weight(1f)) { Copy(msg, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        CockpitActionChip(
            label = "DISMISS",
            desc = stringResource(R.string.tm_a11y_exit),
            accent = TimeMachinePalette.BrassMid,
            onClick = onDismiss,
        )
    }
}

@Composable
private fun TimeMachineResultsContent(
    showingAlmanac: Boolean,
    isLoadingGames: Boolean,
    collapsedChrome: Boolean,
    activeAlmanac: YearInReview,
    arrivedYear: Int,
    issue: NewspaperIssueDate,
    items: List<TemporalGameMatch>,
    committedPlatform: String?,
    onlineStatus: OnlineFetchStatus,
    ctrl: TimeMachineSessionController,
    cfg: TimeMachineConfig,
    theme: Theme,
    almanacTabDesc: String,
    onExpandChrome: () -> Unit,
    onShowAlmanac: () -> Unit,
    onOpenDetail: (TemporalGameMatch) -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    modifier: Modifier = Modifier,
) {
    val destLabel = issue.dateline
    val fetchPlatform: (String) -> Unit = { p ->
        ctrl.fetchPlatform(p, cfg.newspaperOnlineEnrichment, cfg.newspaperCacheLimitMb)
    }
    if (showingAlmanac) {
        val syncedFocus = remember(ctrl.activeSpotlightFocus, ctrl.favoriteState.saved) {
            ctrl.activeSpotlightFocus?.let { focus ->
                val live = ctrl.favoriteState.current(focus.game)
                if (live === focus.game) focus else focus.copy(game = live)
            }
        }
        TimeMachineYearInReviewPanel(
            almanac = activeAlmanac,
            issue = issue,
            items = items,
            isLoadingGames = isLoadingGames,
            favorites = ctrl.favorites,
            selectedPlatform = committedPlatform,
            fetchingPlatform = ctrl.fetchingPlatform,
            cfg = cfg,
            audio = ctrl.audio,
            chromeCollapsed = collapsedChrome,
            persistence = NewspaperPagePersistence(
                editionKey = ctrl.resultsSavedEditionKey,
                page = ctrl.resultsSavedPage,
                unfoldedKey = ctrl.resultsUnfoldedKey,
                onPersistPage = { key, page -> ctrl.resultsSavedEditionKey = key; ctrl.resultsSavedPage = page },
                onPersistUnfoldedKey = { ctrl.resultsUnfoldedKey = it },
            ),
            onExpandChrome = onExpandChrome,
            onFetchPlatform = fetchPlatform,
            onPlayLocalGame = onPlayLocalGame,
            onToggleCatalogFavorite = ctrl::toggleFavorite,
            onToggleLibraryFavorite = ctrl::toggleLibraryFavorite,
            musicFocus = ctrl.activeMusic,
            spotlightFocus = syncedFocus,
            modifier = modifier,
        )
    } else {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            YearInReviewTeaserStrip(
                almanac = activeAlmanac,
                isSpotlightEdition = ctrl.activeSpotlightFocus != null,
                hasExactDay = ctrl.activeSpotlightFocus?.hasExactDay == true,
                onOpenAlmanac = onShowAlmanac,
            )
            when {
                isLoadingGames ->
                    TimeMachineLoadingGamesCard(destLabel, Modifier.weight(1f).fillMaxWidth())
                items.isEmpty() -> TimeMachineEmptyGamesCard(
                    destLabel = destLabel,
                    arrivedYear = arrivedYear,
                    selectedPlatform = committedPlatform,
                    fetchingPlatform = ctrl.fetchingPlatform,
                    onlineStatus = onlineStatus,
                    theme = theme,
                    onFetchPlatform = fetchPlatform,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                else -> TimeMachineMatchingGamesList(
                    items = items,
                    favorites = ctrl.favorites,
                    theme = theme,
                    almanacTabDesc = almanacTabDesc,
                    onOpenDetail = onOpenDetail,
                    onPlayLocal = onPlayLocalGame,
                    onToggleFav = ctrl::toggleFavorite,
                    onToggleLibFav = ctrl::toggleLibraryFavorite,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun TimeMachineLoadingGamesCard(destLabel: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xCC1C1610))
            .border(1.dp, TimeMachinePalette.BrassDeep, RoundedCornerShape(10.dp))
            .padding(16.dp),
    ) {
        BasicText(
            text = "Scanning library & historical catalogs for $destLabel…",
            style = TextStyle(color = TimeMachinePalette.Parchment, fontWeight = FontWeight.Bold, fontSize = 15.sp),
        )
    }
}

@Composable
private fun TimeMachineResultsModals(
    context: Context,
    activeGameDetail: NewspaperClippingDetail?,
    pendingPick: PendingTimeMachineEmulatorPick?,
    gameNotice: String?,
    onNotice: (String?) -> Unit,
    onCloseDetail: () -> Unit,
    onPlayLocalGame: (LibraryGamePreview) -> Unit,
    onChooseEmulator: (PendingTimeMachineEmulatorPick, RouteOption, LaunchChoiceScope) -> Unit,
    onClosePick: () -> Unit,
) {
    activeGameDetail?.let { detail ->
        NewspaperClippingModal(
            detail = detail,
            notice = gameNotice,
            onOpenLink = { link ->
                val ok = TimeMachineAlmanac.openExternalLink(context, link.url)
                onNotice(if (ok) null else "No web browser available to open ${link.label}.")
            },
            onClose = onCloseDetail,
            onPlayLocalGame = onPlayLocalGame,
        )
    }
    pendingPick?.let { pick ->
        TimeMachineEmulatorChooserModal(
            pick = pick,
            onChoose = { option, choiceScope -> onChooseEmulator(pick, option, choiceScope) },
            onClose = onClosePick,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeMachineEmptyGamesCard(
    destLabel: String,
    arrivedYear: Int,
    selectedPlatform: String?,
    fetchingPlatform: String?,
    onlineStatus: OnlineFetchStatus,
    theme: Theme,
    onFetchPlatform: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val headline = when (onlineStatus) {
        OnlineFetchStatus.PENDING -> "Checking monthly releases for $destLabel…"
        OnlineFetchStatus.FAILED -> "Could not reach Wikipedia right now, and no cached games matched $destLabel."
        OnlineFetchStatus.OFFLINE_DISABLED ->
            "Offline mode: no games in your library or cached catalogs matched $destLabel yet."
        else -> "No games in your library or cached catalogs matched $destLabel yet."
    }
    Column(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xCC1C1610))
            .border(1.dp, TimeMachinePalette.BrassDeep, RoundedCornerShape(10.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            text = headline,
            style = TextStyle(color = TimeMachinePalette.Parchment, fontWeight = FontWeight.Bold, fontSize = 15.sp),
        )
        BasicText(
            text = "Tap any active $arrivedYear system below to download real verified releases from Wikidata offline (or tap Year in Review above for $arrivedYear gaming history, prices, movies & links):",
            style = TextStyle(color = TimeMachinePalette.Parchment.copy(alpha = 0.80f), fontSize = 12.sp),
        )
        val eraPlatforms = listOfNotNull(selectedPlatform).ifEmpty { eraPlatformsForYear(arrivedYear) }.take(6)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            eraPlatforms.forEach { pId ->
                Action(
                    if (fetchingPlatform == pId) "Fetching ${SearchLibrary.systemName(pId)}..." else "Fetch ${SearchLibrary.systemName(pId)}",
                    theme,
                    compact = true,
                ) { onFetchPlatform(pId) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeMachineResultsHeader(
    destLabel: String,
    itemsCount: Int,
    selectedPlatform: String?,
    cachedPlatformsRead: Int,
    showingAlmanac: Boolean,
    hasSecondary: Boolean,
    almanacTabDesc: String,
    isSpotlightEdition: Boolean = false,
    hasExactDay: Boolean = false,
    onShowGames: () -> Unit,
    onShowAlmanac: () -> Unit,
    onFullPage: () -> Unit,
    onOpenCockpit: () -> Unit,
    onPullReturn: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
) {
    val sub = buildString {
        append("$itemsCount verified titles")
        selectedPlatform?.let { append(" · ${SearchLibrary.systemName(it)}") }
        if (cachedPlatformsRead > 0) append(" · $cachedPlatformsRead cached catalogs")
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 680.dp
        val headerChips: @Composable () -> Unit = {
            CockpitActionChip(
                label = "SHOW GAMES ($itemsCount)",
                desc = almanacTabDesc,
                accent = if (!showingAlmanac) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                onClick = onShowGames,
            )
            val newspaperTabLabel = when {
                isSpotlightEdition && hasExactDay -> "DAILY NEWS"
                isSpotlightEdition -> "GAMING GAZETTE"
                else -> "YEAR IN REVIEW"
            }
            CockpitActionChip(
                label = newspaperTabLabel,
                desc = almanacTabDesc,
                accent = if (showingAlmanac) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                onClick = onShowAlmanac,
            )
            if (showingAlmanac) {
                CockpitActionChip("▲ FULL", almanacTabDesc, TimeMachinePalette.BrassBright, onFullPage)
            }
            if (!hasSecondary) {
                CockpitActionChip("COCKPIT", stringResource(R.string.tm_a11y_console), TimeMachinePalette.BrassBright, onOpenCockpit)
            }
            CockpitActionChip("PRESENT", stringResource(R.string.tm_a11y_return), TimeMachinePalette.BrassBright, onPullReturn)
            CockpitActionChip("SETTINGS", stringResource(R.string.tm_a11y_settings), TimeMachinePalette.BrassMid, onOpenSettings)
            if (LocalReturnToHop.current != null) HopReturnChip(onClose)
            else CockpitActionChip("EXIT", stringResource(R.string.tm_a11y_exit), TimeMachinePalette.WarpRed, onClose)
        }
        if (wide) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    BasicText(
                        text = destLabel.uppercase(),
                        style = TextStyle(
                            color = TimeMachinePalette.AmberGlow,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Black,
                            fontSize = 17.sp,
                            letterSpacing = 1.0.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BasicText(
                        sub,
                        style = TextStyle(color = TimeMachinePalette.Parchment.copy(alpha = 0.8f), fontSize = 12.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { headerChips() }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        text = destLabel.uppercase(),
                        style = TextStyle(
                            color = TimeMachinePalette.AmberGlow,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Black,
                            fontSize = 15.sp,
                            letterSpacing = 0.8.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    BasicText(
                        text = sub,
                        style = TextStyle(color = TimeMachinePalette.Parchment.copy(alpha = 0.8f), fontSize = 11.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    headerChips()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeMachineEmulatorChooserModal(
    pick: PendingTimeMachineEmulatorPick,
    onChoose: (RouteOption, LaunchChoiceScope) -> Unit,
    onClose: () -> Unit,
) {
    val systemName = SearchLibrary.systemName(pick.platformId)
    val openDesc = stringResource(R.string.tm_a11y_open_link)
    var saveForSystem by remember(pick.platformId) { mutableStateOf(true) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xAA0A0806))
            .clickable(onClick = onClose)
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(NewsprintPalette.PaperCard)
                .border(2.dp, NewsprintPalette.RuleDark, RoundedCornerShape(10.dp))
                .clickable(enabled = false) {}
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                BasicText(
                    text = "PLAY WITH EMULATOR · ${systemName.uppercase()}",
                    style = TextStyle(color = NewsprintPalette.StampCrimson, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 11.sp, letterSpacing = 1.0.sp),
                )
                CockpitActionChip("CLOSE", stringResource(R.string.tm_a11y_exit), TimeMachinePalette.WarpRed, onClose)
            }
            BasicText(
                text = pick.game.title.orEmpty(),
                style = TextStyle(color = NewsprintPalette.InkBlack, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 18.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            DoubleInkRule()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CockpitActionChip(
                    label = if (saveForSystem) "✓ DEFAULT FOR ALL $systemName" else "DEFAULT FOR ALL $systemName",
                    desc = openDesc,
                    accent = if (saveForSystem) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                ) { saveForSystem = true }
                CockpitActionChip(
                    label = if (!saveForSystem) "✓ THIS GAME ONLY" else "THIS GAME ONLY",
                    desc = openDesc,
                    accent = if (!saveForSystem) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassMid,
                ) { saveForSystem = false }
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                pick.choices.options.forEach { option ->
                    val tag = when {
                        option.current -> "Current · Tap to Launch"
                        option.recommended -> "Recommended · Tap to Launch"
                        else -> "Tap to Launch"
                    }
                    InteractiveNewsRow(
                        badge = "▶",
                        title = option.label,
                        subtitle = tag,
                        desc = openDesc,
                    ) {
                        val scopeChoice = if (saveForSystem) LaunchChoiceScope.System else LaunchChoiceScope.Game
                        onChoose(option, scopeChoice)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimeMachineMatchingGamesList(
    items: List<TemporalGameMatch>,
    favorites: Set<String>,
    theme: Theme,
    almanacTabDesc: String,
    onOpenDetail: (TemporalGameMatch) -> Unit,
    onPlayLocal: (LibraryGamePreview) -> Unit,
    onToggleFav: (String) -> Unit,
    onToggleLibFav: (LibraryGamePreview) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(items, key = { it.id }) { item ->
            val isFav = item.qid != null && item.qid in favorites
            val local = item.localGame
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xDD201A13))
                    .border(1.dp, if (item.inLibrary) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassDeep, RoundedCornerShape(8.dp))
                    .clickable { onOpenDetail(item) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(item.title, style = TextStyle(color = TimeMachinePalette.Parchment, fontWeight = FontWeight.Bold, fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val badge = if (item.inLibrary) "IN LIBRARY" else "DISCOVERABLE"
                    val note = if (item.yearOnlyPrecision) " (year verified)" else ""
                    val rating = item.scores.firstOrNull()?.let { " · ${it.first}: ${it.second}" }.orEmpty()
                    BasicText(
                        "${item.releaseYear}$note · ${item.platformName} · $badge$rating · Tap for History & Info",
                        style = TextStyle(color = if (item.inLibrary) TimeMachinePalette.AmberGlow else TimeMachinePalette.BrassBright, fontSize = 11.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (local != null) {
                    val playDesc = stringResource(R.string.card_play_game, item.title)
                    CockpitActionChip("▶ PLAY", playDesc, Color(0xFF4CAF50)) { onPlayLocal(local) }
                }
                val infoDesc = stringResource(R.string.tm_a11y_open_link)
                CockpitActionChip("INFO", infoDesc, TimeMachinePalette.BrassBright) { onOpenDetail(item) }
                if (local != null) {
                    Action(
                        if (local.favorite == true) "★ Favorite" else "☆ Favorite",
                        theme,
                        compact = true,
                    ) { onToggleLibFav(local) }
                } else if (item.qid != null) {
                    Action(if (isFav) "★ Saved" else "☆ Save", theme, compact = true) { onToggleFav(item.qid) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeMachineSettingsOverlay(
    theme: Theme,
    cfg: TimeMachineConfig,
    hasSecondary: Boolean,
    onSwitchToClassic: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    Column(Modifier.fillMaxSize().background(Color(0xFF14100C)).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(end = 8.dp)) {
                Copy("Time Machine Settings", theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 2)
            }
            Action("Back", theme, compact = true, action = onBack)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(if (cfg.discoverMode == DiscoverPresentationMode.TIME_MACHINE) "Discover: Time Machine" else "Discover: Classic", theme, compact = true) {
                val nextMode = cfg.discoverMode.next()
                TimeMachineSettingsStore.update(context) { it.copy(discoverMode = nextMode) }
                if (nextMode == DiscoverPresentationMode.CLASSIC_DISCOVER) onSwitchToClassic()
            }
            val cinLabel = when (cfg.cinematicMode) {
                TimeMachineCinematicMode.FULL -> "Cinematic: Full (3.9s)"
                TimeMachineCinematicMode.REDUCED -> "Cinematic: Reduced (1.8s)"
                TimeMachineCinematicMode.INSTANT -> "Cinematic: Instant"
            }
            Action(cinLabel, theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(cinematicMode = it.cinematicMode.next()) }
            }
            if (hasSecondary) {
                val plLabel = when (cfg.placement) {
                    TimeMachinePlacement.AUTO -> "Console: Lower Screen (Auto)"
                    TimeMachinePlacement.SECONDARY -> "Console: Secondary Screen"
                    TimeMachinePlacement.PRIMARY -> "Console: Primary Screen"
                }
                Action(plLabel, theme, compact = true) {
                    TimeMachineSettingsStore.update(context) { it.copy(placement = it.placement.next()) }
                }
            }
            Action(if (cfg.mechanicalSounds) "Mechanical Sounds: On" else "Mechanical Sounds: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(mechanicalSounds = !it.mechanicalSounds) }
            }
            Action(if (cfg.warpAudio) "Warp Audio: On" else "Warp Audio: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(warpAudio = !it.warpAudio) }
            }
            Action("Volume: ${(cfg.soundVolume * 100f).roundToInt()}%", theme, compact = true) {
                val nextVol = when {
                    cfg.soundVolume < 0.35f -> 0.50f
                    cfg.soundVolume < 0.65f -> 0.80f
                    cfg.soundVolume < 0.90f -> 1.00f
                    else -> 0.25f
                }
                TimeMachineSettingsStore.update(context) { it.copy(soundVolume = nextVol) }
            }
            Action(if (cfg.hapticsEnabled) "Haptics: On" else "Haptics: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(hapticsEnabled = !it.hapticsEnabled) }
            }
            Action("Haptic Strength: ${cfg.hapticIntensity.name.lowercase().replaceFirstChar { it.uppercase() }}", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(hapticIntensity = it.hapticIntensity.next()) }
            }
            Action(if (cfg.gaugeAnimation) "Gauge Animation: On" else "Gauge Animation: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(gaugeAnimation = !it.gaugeAnimation) }
            }
            Action(if (cfg.easterEggsEnabled) "Pre-1958 Easter Eggs: On" else "Pre-1958 Easter Eggs: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(easterEggsEnabled = !it.easterEggsEnabled) }
            }
            Action(if (cfg.reducedFlashing) "Reduced Flashing: On" else "Reduced Flashing: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(reducedFlashing = !it.reducedFlashing) }
            }
            Action(
                if (cfg.newspaperEditionMode == NewspaperEditionMode.YEAR_IN_REVIEW) "Newspaper: Year in Review" else "Newspaper: Point in Time",
                theme,
                compact = true,
            ) {
                TimeMachineSettingsStore.update(context) { it.copy(newspaperEditionMode = it.newspaperEditionMode.next()) }
            }
            Action(
                if (cfg.newspaperOnlineEnrichment) "Online History Wire: On" else "Online History Wire: Offline Only",
                theme,
                compact = true,
            ) {
                TimeMachineSettingsStore.update(context) { it.copy(newspaperOnlineEnrichment = !it.newspaperOnlineEnrichment) }
            }
            Action(if (cfg.newspaperPaperSounds) "Paper Sounds: On" else "Paper Sounds: Off", theme, compact = true) {
                TimeMachineSettingsStore.update(context) { it.copy(newspaperPaperSounds = !it.newspaperPaperSounds) }
            }
            val settingsScope = rememberCoroutineScope()
            var cacheKb by remember { mutableLongStateOf(0L) }
            LaunchedEffect(Unit) {
                cacheKb = withContext(Dispatchers.IO) { TimeMachineAlmanac.cacheSizeBytes(context) / 1024L }
            }
            Action("History Cache Limit: ${cfg.newspaperCacheLimitMb} MB", theme, compact = true) {
                val nextLimit = when (cfg.newspaperCacheLimitMb) {
                    25 -> 100
                    100 -> 250
                    else -> 25
                }
                TimeMachineSettingsStore.update(context) { it.copy(newspaperCacheLimitMb = nextLimit) }
                settingsScope.launch {
                    cacheKb = withContext(Dispatchers.IO) {
                        val maxRows = (nextLimit.coerceIn(25, 500) * 24).coerceIn(400, 4000)
                        TimeMachineSqlIndex(context).trimDispatches(maxRows)
                        TimeMachineAlmanac.cacheSizeBytes(context) / 1024L
                    }
                }
            }
            Action("Clear History Cache (${cacheKb} KB)", theme, compact = true) {
                settingsScope.launch {
                    cacheKb = withContext(Dispatchers.IO) {
                        TimeMachineAlmanac.clearCache(context)
                        TimeMachineAlmanac.cacheSizeBytes(context) / 1024L
                    }
                }
            }
        }
    }
}
