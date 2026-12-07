/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.res.Resources
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ReelSystemsEditor
import com.goldenageretro.persistence.ReelSystemsFailure
import com.goldenageretro.persistence.ReelSystemsOpen
import com.goldenageretro.persistence.ReelSystemsStatus
import com.goldenageretro.persistence.ReelSystemsView
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One game the slot machine can land on: playable now (its file available, its system known) and not hidden. */
internal data class ReelGame(val id: String, val title: String, val platformId: String, val identityLinkRevision: Long,
    val preview: LibraryGamePreview? = null)

/** The four reels (approved design, LAUNCHER-PARITY-DECISIONS §5). */
internal enum class Reel { Generation, Platform, Genre, Title }

/** Each system's console generation, the Generation reel's value; a system missing here shows "Other". */
internal object Generations {
    private val BY_SYSTEM: Map<String, Int> = buildMap {
        listOf("atari-2600", "atari-7800", "nes", "famicom-disk", "master-system", "sg-1000", "gameboy", "gameboy-color",
            "game-gear").forEach { put(it, R.string.reel_gen_8bit) }
        listOf("super-nintendo", "mega-drive", "pc-engine", "pc-engine-cd", "sega-cd", "atari-lynx", "neo-geo-pocket",
            "neo-geo-pocket-color", "wonderswan", "wonderswan-color").forEach { put(it, R.string.reel_gen_16bit) }
        listOf("playstation", "saturn", "nintendo-64", "sega-32x", "atari-jaguar", "virtual-boy", "gameboy-advance")
            .forEach { put(it, R.string.reel_gen_32bit) }
        listOf("dreamcast", "playstation-2", "gamecube", "nintendo-ds", "psp").forEach { put(it, R.string.reel_gen_128bit) }
        listOf("wii", "nintendo-3ds", "ps-vita", "switch").forEach { put(it, R.string.reel_gen_modern) }
        put("arcade", R.string.reel_gen_arcade)
        put("dos", R.string.reel_gen_pc)
    }

    @StringRes fun of(platformId: String): Int = BY_SYSTEM[SearchLibrary.canonicalSystem(platformId)] ?: R.string.reel_gen_other
}

/** What the reels show after a spin, or why none could land. */
internal sealed interface SpinResult {
    data class Landed(val game: ReelGame, @StringRes val generation: Int, val genre: String?) : SpinResult
    data object AllOff : SpinResult
    data object AllExcluded : SpinResult
}

/** How the library read for the reels went (INV-887). */
internal sealed interface CensusRead {
    data class Read(val census: LibraryCensus) : CensusRead
    /** The library changed while it was read; it is read again from the start. */
    data object Changed : CensusRead
    /** The library could not be read whole now. */
    data object Unavailable : CensusRead
}

/**
 * The slot machine's engine draws valid library entries independently of Play (INV-580).
 * A game without a genre is still eligible and shows "Unknown genre".
 */
internal object RandomGameEngine {
    private const val MAX_GAMES = 100_000
    /** How often a library that changed under the read is read again from the start before it counts as unavailable. */
    private const val CENSUS_TRIES = 3

    /** The library's visible games with an identified system; empty when the library cannot be read. */
    suspend fun pool(context: Context): List<ReelGame> = (census(context) as? CensusRead.Read)?.census?.pool.orEmpty()

    /**
     * The visible library paged once into a [LibraryCensus] (baseline 681), whole or not at all (INV-887): a library
     * that changed under the read (a scan published) is read again from the start; one that cannot be read is
     * Unavailable, never a part of it taken for the whole or an empty library.
     */
    suspend fun census(context: Context): CensusRead {
        repeat(CENSUS_TRIES) {
            val catalog = LibraryBrowseCatalog.open(context)
            val read = try {
                censusOf({ catalog.allVisible(MAX_GAMES) }, { LibraryBrowseView.InvalidView })
            } finally {
                catalog.close()
            }
            if (read != CensusRead.Changed) return read
        }
        return CensusRead.Unavailable
    }

    /**
     * One pass over the pages [first] and [next] give (INV-887): Read only when every page came, or no library is
     * published yet (an empty one); Changed when the library moved under the read; Unavailable for any other answer.
     */
    internal suspend fun censusOf(first: suspend () -> LibraryBrowseView,
        next: suspend (UUID) -> LibraryBrowseView): CensusRead {
        val games = ArrayList<LibraryGamePreview>()
        var view = first()
        if (view == LibraryBrowseView.NoView) return CensusRead.Read(LibraryCensus.of(emptyList()))
        while (view is LibraryBrowseView.Page) {
            games += view.games
            val token = view.nextToken
            if (games.size > MAX_GAMES || (games.size == MAX_GAMES && token != null)) return CensusRead.Unavailable
            if (token == null) return CensusRead.Read(LibraryCensus.of(games))
            view = next(token)
        }
        currentCoroutineContext().ensureActive()
        return when (view) {
            LibraryBrowseView.Changed, LibraryBrowseView.StoreChanged -> CensusRead.Changed
            else -> CensusRead.Unavailable
        }
    }

    /** Selects from the existing dealer without asking about emulators, cores or individual games. */
    suspend fun spin(systems: Map<String, List<ReelGame>>, genreOf: suspend (ReelGame) -> String?,
        dealer: Dealer, off: Set<String>, excluded: Set<String>): SpinResult {
        val enabled = systems.keys - off
        if (enabled.isEmpty()) return SpinResult.AllOff
        val system = dealer.system(enabled - excluded) ?: return SpinResult.AllExcluded
        val game = dealer.game(system, systems.getValue(system))
        return SpinResult.Landed(game, Generations.of(game.platformId), genreOf(game))
    }

    /**
     * The game's genre label for the Slot Machine reel (INV-776): authoritative effective genres first (user choice,
     * verified offline ROM hash, ScreenScraper), then any local `gamelist.xml` `<genre>` tag, and finally offline
     * franchise/keyword inference for the reel display only (never mutating authoritative Library search genres).
     */
    suspend fun genreLabel(context: Context, resources: Resources, game: ReelGame): String? = try {
        val storedOrGamelist = withTimeoutOrNull(GENRE_IO_BUDGET_MS) {
            val effective = LibraryEffectiveGenreSearchInput.genresOf(
                context, UUID.fromString(game.id), game.identityLinkRevision)?.firstOrNull()
            if (effective != null) return@withTimeoutOrNull effective
            val rawGenre = try {
                GameArt.shared(context).gamelistGenre(game.id)
            } catch (cancelled: CancellationException) {
                if (cancelled is TimeoutCancellationException || !currentCoroutineContext().isActive) throw cancelled
                null
            } catch (_: Exception) {
                null
            }
            rawGenre?.let(SlotGenreInference::mapExternalGenre)
        }
        val genreId = storedOrGamelist ?: SlotGenreInference.inferFromTitle(game.title)
        genreId?.let { resources.getString(GenreLabels.resource(it)) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        SlotGenreInference.inferFromTitle(game.title)?.let { resources.getString(GenreLabels.resource(it)) }
    }

    /** Caps per-spin genre I/O under the 170 ms lever-pull animation so the reels always start spinning at once. */
    private const val GENRE_IO_BUDGET_MS = 150L
}

/**
 * How the reels deal (baseline 680, INV-583): systems take turns like cards from a shuffled deck, so every system that
 * can play here comes up once before any comes up again, and never the same system twice running while another can
 * play; within a system its games come up in a shuffled order, none twice before all have come up. Doug: "I spun it like
 * 20 times and landed on 3ds or Switch 70% of the time".
 */
internal class Dealer(private val random: Random) {
    private val systems = ArrayDeque<String>()
    private val games = HashMap<String, ArrayDeque<ReelGame>>()
    private var last: String? = null

    /** The next system in turn among [ready]; a new shuffled round when the round is spent. */
    fun system(ready: Set<String>): String? {
        systems.removeAll { it !in ready }
        if (systems.isEmpty()) {
            systems.addAll(ready.shuffled(random))
            if (systems.size > 1 && systems.first() == last) systems.addLast(systems.removeFirst())
        }
        return systems.removeFirstOrNull()?.also { last = it }
    }

    /** The next of [system]'s games in its shuffled order; a new order once every one has come up. */
    fun game(system: String, members: List<ReelGame>): ReelGame {
        val deck = games.getOrPut(system) { ArrayDeque() }
        if (deck.isEmpty()) deck.addAll(members.shuffled(random))
        return deck.removeFirst()
    }

}

/** What a landed spin shows on each reel, as a person reads it (INV-572): the system's name and the game's clean title. */
internal object ReelLabels {
    /** "Nintendo 3DS", never the internal key ("nintendo-3ds"). */
    fun platform(platformId: String): String = SearchLibrary.systemName(platformId)

    /** "Rayman 3D", never the file name ("Rayman 3D (Europe).3ds"). */
    fun title(title: String): String = GameTitles.split(title).first.ifBlank { title }

    /** The name a platform badge carries: the short name players use ("SNES", "Genesis"), else the first full name. */
    fun shortPlatform(platformId: String): String =
        SHORT_NAMES[SearchLibrary.canonicalSystem(platformId)] ?: SearchLibrary.systemName(platformId).substringBefore(" / ")

    private val SHORT_NAMES = mapOf("nes" to "NES", "famicom-disk" to "FDS", "super-nintendo" to "SNES",
        "nintendo-64" to "N64", "gameboy-color" to "GBC", "gameboy-advance" to "GBA", "nintendo-ds" to "DS",
        "nintendo-3ds" to "3DS", "switch" to "Switch", "mega-drive" to "Genesis", "master-system" to "Master System",
        "sega-cd" to "Sega CD", "sega-32x" to "32X", "playstation" to "PS1", "playstation-2" to "PS2",
        "playstation-3" to "PS3", "pc-engine" to "TG-16", "pc-engine-cd" to "TG-CD", "neo-geo-pocket" to "NGP",
        "neo-geo-pocket-color" to "NGPC", "wonderswan-color" to "WS Color", "atari-8bit" to "Atari 8-bit",
        "windows" to "PC")
}

/**
 * The reel symbols (Doug's art, baseline 677, INV-579): one per generation and one per top-level genre, a sub-genre
 * showing its parent's and an unknown genre the question gem; a platform shows its short name on a badge in its maker's
 * colour (red Nintendo, blue Sega, black the rest), never a console maker's logo.
 */
internal object ReelSymbols {
    private val GENERATIONS = mapOf(R.string.reel_gen_8bit to R.drawable.sym_gen_8bit,
        R.string.reel_gen_16bit to R.drawable.sym_gen_16bit, R.string.reel_gen_32bit to R.drawable.sym_gen_32bit,
        R.string.reel_gen_128bit to R.drawable.sym_gen_128bit, R.string.reel_gen_modern to R.drawable.sym_gen_modern,
        R.string.reel_gen_arcade to R.drawable.sym_gen_arcade, R.string.reel_gen_pc to R.drawable.sym_gen_pc,
        R.string.reel_gen_other to R.drawable.sym_gen_other)
    private val GENRES = mapOf("action" to R.drawable.sym_genre_action, "adventure" to R.drawable.sym_genre_adventure,
        "fighting" to R.drawable.sym_genre_fighting, "platform" to R.drawable.sym_genre_platform,
        "shooter" to R.drawable.sym_genre_shooter, "racing" to R.drawable.sym_genre_racing,
        "sports" to R.drawable.sym_genre_sports, "role-playing" to R.drawable.sym_genre_role_playing,
        "strategy" to R.drawable.sym_genre_strategy, "puzzle" to R.drawable.sym_genre_puzzle,
        "simulation" to R.drawable.sym_genre_simulation, "music" to R.drawable.sym_genre_music,
        "pinball" to R.drawable.sym_genre_pinball, "board-card" to R.drawable.sym_genre_board_card,
        "party" to R.drawable.sym_genre_party, "educational" to R.drawable.sym_genre_educational,
        "compilation" to R.drawable.sym_genre_compilation)
    /** Every generation label the Generation reel can show. */
    val generationLabels: Set<Int> get() = GENERATIONS.keys

    @DrawableRes fun generation(@StringRes label: Int): Int = GENERATIONS[label] ?: R.drawable.sym_gen_other

    @DrawableRes fun genre(genreId: String?): Int {
        val row = GenreLabels.rows.firstOrNull { it.id == genreId } ?: return R.drawable.sym_genre_unknown
        return GENRES[row.parent ?: row.id] ?: R.drawable.sym_genre_unknown
    }

    @DrawableRes fun badge(platformId: String): Int = when (SearchLibrary.systemMaker(platformId)) {
        "Nintendo" -> R.drawable.slot_badge_red
        "Sega" -> R.drawable.slot_badge_blue
        else -> R.drawable.slot_badge_black
    }
}

/** How a reel row is drawn when it has art: a [symbol] with its [caption] beneath, or the [caption] on a [badge]. */
internal class RowArt(val symbol: ImageBitmap? = null, val badge: ImageBitmap? = null, val caption: String)

/**
 * The machine's chasing lights (INV-573), the side panel's words: while the reels turn the light steps one word every
 * [STEP_MS], so each word comes on once a cycle and nothing flashes three times a second (WCAG 2.3.1); at rest every
 * word is lit, still. With Reduce motion they never move.
 */
internal object MarqueeLights {
    const val COUNT = 4
    const val STEP_MS = 400L

    /** Whether light [index] is lit at chase [step]; [chasing] false gives the still rest pattern, every light lit. */
    fun lit(index: Int, step: Int, chasing: Boolean): Boolean = if (chasing) (index - step).mod(COUNT) == 0 else true

    /** The most times a second any one light turns on while chasing. */
    fun flashesPerSecond(): Double = 1000.0 / (STEP_MS * COUNT)
}

/**
 * The reel drums' geometry: a row [p] places from the payline (negative above, positive below) sits on a drum turned
 * [STEP_RADIANS] per row, so it is drawn at [offset] half-heights from the centre, squashed to [scale], and hidden once
 * it has turned past the drum's edge. Rows above and below the payline show, as on a real reel.
 */
internal object DrumGeometry {
    const val STEP_RADIANS = 0.7

    fun visible(p: Float): Boolean = kotlin.math.abs(p * STEP_RADIANS) < kotlin.math.PI / 2

    fun offset(p: Float): Float = kotlin.math.sin(p * STEP_RADIANS).toFloat()

    fun scale(p: Float): Float = kotlin.math.cos(p * STEP_RADIANS).toFloat().coerceAtLeast(0f)
}

/**
 * One reel's strip for a spin: the row below and the value showing now, the values passing, the result and the row
 * above it. A strip is read from the bottom up, so the result rolls in from above, as on a real reel; [landing] is the
 * result's index, the position at which it sits on the payline.
 */
internal data class ReelStrip(val rows: List<String>) {
    val landing: Int get() = rows.size - 2

    companion object {
        fun forSpin(below: String, now: String, passing: List<String>, result: String, above: String) =
            ReelStrip(listOf(below, now) + passing + listOf(result, above))

        /** A reel at rest on [value] between [below] and [above]. */
        fun resting(below: String, value: String, above: String) = ReelStrip(listOf(below, value, above))
    }
}

/**
 * A system's decade, for its reel filler (Doug's period sprites, baseline 679): the 1970s consoles by name, the rest by
 * their generation (8-bit and arcade the 80s, 16-bit to 64-bit and PC the 90s, 128-bit and later the 2000s).
 */
internal enum class Decade(val key: String) {
    Seventies("70s"), Eighties("80s"), Nineties("90s"), Noughties("00s");

    companion object {
        private val SEVENTIES = setOf("atari-2600", "channel-f", "odyssey-2", "intellivision", "astrocade")

        fun of(platformId: String): Decade {
            if (SearchLibrary.canonicalSystem(platformId) in SEVENTIES) return Seventies
            return when (Generations.of(platformId)) {
                R.string.reel_gen_16bit, R.string.reel_gen_32bit, R.string.reel_gen_pc -> Nineties
                R.string.reel_gen_128bit, R.string.reel_gen_modern -> Noughties
                else -> Eighties
            }
        }
    }
}

/**
 * The reels' filler (INV-582): the rows that roll past are period sprites from every decade, and the rows around a
 * landed result are two different sprites of its own decade, as a real reel strip carries symbols. No card is ever
 * shown twice in a row (Doug: "on the stopped Wheel it repeated cards they should all be different").
 */
internal object ReelFiller {
    private const val MARK = '\u0001'
    const val PER_DECADE = 18

    /** Doug's sprite sheets, one per decade, in their sheets' order. */
    val SPRITES: Map<Decade, List<Int>> = mapOf(
        Decade.Seventies to listOf(R.drawable.era_70s_01, R.drawable.era_70s_02, R.drawable.era_70s_03, R.drawable.era_70s_04, R.drawable.era_70s_05, R.drawable.era_70s_06, R.drawable.era_70s_07, R.drawable.era_70s_08, R.drawable.era_70s_09, R.drawable.era_70s_10, R.drawable.era_70s_11, R.drawable.era_70s_12, R.drawable.era_70s_13, R.drawable.era_70s_14, R.drawable.era_70s_15, R.drawable.era_70s_16, R.drawable.era_70s_17, R.drawable.era_70s_18),
        Decade.Eighties to listOf(R.drawable.era_80s_01, R.drawable.era_80s_02, R.drawable.era_80s_03, R.drawable.era_80s_04, R.drawable.era_80s_05, R.drawable.era_80s_06, R.drawable.era_80s_07, R.drawable.era_80s_08, R.drawable.era_80s_09, R.drawable.era_80s_10, R.drawable.era_80s_11, R.drawable.era_80s_12, R.drawable.era_80s_13, R.drawable.era_80s_14, R.drawable.era_80s_15, R.drawable.era_80s_16, R.drawable.era_80s_17, R.drawable.era_80s_18),
        Decade.Nineties to listOf(R.drawable.era_90s_01, R.drawable.era_90s_02, R.drawable.era_90s_03, R.drawable.era_90s_04, R.drawable.era_90s_05, R.drawable.era_90s_06, R.drawable.era_90s_07, R.drawable.era_90s_08, R.drawable.era_90s_09, R.drawable.era_90s_10, R.drawable.era_90s_11, R.drawable.era_90s_12, R.drawable.era_90s_13, R.drawable.era_90s_14, R.drawable.era_90s_15, R.drawable.era_90s_16, R.drawable.era_90s_17, R.drawable.era_90s_18),
        Decade.Noughties to listOf(R.drawable.era_00s_01, R.drawable.era_00s_02, R.drawable.era_00s_03, R.drawable.era_00s_04, R.drawable.era_00s_05, R.drawable.era_00s_06, R.drawable.era_00s_07, R.drawable.era_00s_08, R.drawable.era_00s_09, R.drawable.era_00s_10, R.drawable.era_00s_11, R.drawable.era_00s_12, R.drawable.era_00s_13, R.drawable.era_00s_14, R.drawable.era_00s_15, R.drawable.era_00s_16, R.drawable.era_00s_17, R.drawable.era_00s_18)
    )

    fun row(decade: Decade, index: Int): String = "$MARK${decade.key}:$index"

    /** The sprite a filler row names, or null for a real value. */
    fun sprite(row: String): Pair<Decade, Int>? {
        if (row.isEmpty() || row[0] != MARK) return null
        val decade = Decade.entries.firstOrNull { row.startsWith("$MARK${it.key}:") } ?: return null
        return decade to (row.substringAfter(':').toIntOrNull() ?: return null)
    }

    /** [count] rows to roll past after [after], from every decade, never the same twice in a row nor ending on [before]. */
    fun passing(count: Int, after: String, before: String, random: Random): List<String> {
        val rows = ArrayList<String>(count)
        var last = after
        repeat(count) { index ->
            var next: String
            do {
                next = row(Decade.entries[random.nextInt(Decade.entries.size)], random.nextInt(PER_DECADE))
            } while (next == last || (index == count - 1 && next == before))
            rows += next
            last = next
        }
        return rows
    }

    /** The rows below and above a result of [decade]: two different sprites of its decade. */
    fun around(decade: Decade, random: Random): Pair<String, String> {
        val first = random.nextInt(PER_DECADE)
        var second = random.nextInt(PER_DECADE - 1)
        if (second >= first) second++
        return row(decade, first) to row(decade, second)
    }

    /**
     * A spin's strip, read bottom up: the row below and the value showing now, [count] filler rows, then the result
     * between two sprites of its [decade]. No two neighbouring rows are the same.
     */
    fun strip(below: String, now: String, result: String, decade: Decade, count: Int, random: Random): ReelStrip {
        val (under, over) = around(decade, random)
        return ReelStrip.forSpin(below, now, passing(count, after = now, before = under, random = random) + under, result, over)
    }

    /**
     * The sprite drawn for strip row [index] in place of a center-only value: the center row alone carries meaning, so a
     * value like "Unknown genre" never shows above or below it, or rolling past (Doug, 2026-11-03; INV-766). Neighbouring
     * rows get different sprites.
     */
    fun standIn(index: Int): String =
        row(Decade.entries[Math.floorMod(index, Decade.entries.size)], Math.floorMod(index * 5, PER_DECADE))
}

/**
 * The machine's rules apart from its drawing (Doug, October 15, 2026): a spin only chooses, so people can spin as often
 * as they like; nothing launches until Play, and Play takes only a game that has landed. Every spin is a fresh pick from
 * the whole library: the machine holds no reel (Doug: "We can probally get rid of the hold buttons since it is not a
 * continus spin").
 */
internal class SlotMachine(private val pool: List<ReelGame>, private val genreOf: suspend (ReelGame) -> String?,
    random: Random = Random.Default) {
    private val dealer = Dealer(random)
    private val bySystem by lazy { pool.groupBy { SearchLibrary.canonicalSystem(it.platformId) } }

    var result by mutableStateOf<SpinResult?>(null)
        private set
    var spinning by mutableStateOf(false)
        private set
    /** Manual preferences and device-local exclusions are independent inputs. */
    var off by mutableStateOf<Set<String>>(emptySet())
    var excluded by mutableStateOf<Set<String>>(emptySet())

    /** Starts a spin and chooses its result from the whole library; null while a spin is already turning. */
    suspend fun pull(claimed: Boolean = false): SpinResult? {
        if (pool.isEmpty()) return null
        if (!claimed) {
            if (spinning) return null
            spinning = true
        }
        return try {
            RandomGameEngine.spin(bySystem, genreOf, dealer, off, excluded)
        } catch (failed: Exception) {
            spinning = false
            throw failed
        }
    }

    /** The reels have stopped on [shown]: it becomes the result. */
    fun settle(shown: SpinResult) {
        result = shown
        spinning = false
    }

    /**
     * Admits one pull, on the caller's (main) thread, before its work starts anywhere else (INV-908): false while a
     * spin turns, so a second press never runs a second pull beside the first. The pull is then made with
     * `pull(claimed = true)`.
     */
    fun claim(): Boolean {
        if (spinning || pool.isEmpty()) return false
        spinning = true
        return true
    }

    fun cancelSpin() { spinning = false }

    fun clearExhaustedSelection() {
        if (!spinning && (result == SpinResult.AllOff || result == SpinResult.AllExcluded)) result = null
    }

    /** The game Play launches: the landed result once the reels stand still, never a value rolling past. */
    fun playable(): ReelGame? = if (spinning) null else (result as? SpinResult.Landed)?.game
}

/** The reels' stop times after a pull, left to right (a real cabinet's staggered stop), and their passing rows. */
private val REEL_STOPS_MS = intArrayOf(1100, 1450, 1800, 2200)
private const val PASSING_PER_SECOND = 14
private const val KICK_MS = 120
private const val KICK_ROWS = 0.22f
private const val OVERSHOOT_ROWS = 0.18f

/** Past this many lines at the body size a reel row takes the caption size, up to [LONG_LINES] lines. */
private const val BODY_LINES = 2
private const val LONG_LINES = 3
private const val LAYOUT_CACHE = 160
/** The width the Game reel's cover is read at: sharp at the drum's size on these screens. */
private const val COVER_PX = 360
/** How much larger a disc prize is drawn than its tray, so its name reads (INV-774). */
internal const val DISC_GROWTH = 1.5f

/** The handle's travel as a share of its height, and how far down a drag must go to pull it. */
private const val HANDLE_TRAVEL = 0.55f
private const val HANDLE_PULLS_AT = 0.45f

/** The belly glass shows when the window is at least this tall; the button deck stands beside the reels from this width. */
private val BELLY_HEIGHT = 370.dp
private val DECK_WIDTH = 600.dp
private val SIDE_PANEL_WIDTH = 760.dp

/** One reel drum's motion: its strip and the strip position on the payline. */
internal class Drum {
    var strip by mutableStateOf(ReelStrip.resting("", REST_SYMBOL, ""))
    val position = Animatable(1f)
    var rolling by mutableStateOf(false)
    /** A row's art, when its reel has symbols or badges; null draws the row as text. */
    var look: ((String) -> RowArt?)? = null
    /** The landed game's cover art, on the Game reel only, once the Library has read it; null for none. */
    var cover by mutableStateOf<ImageBitmap?>(null)
    /** Values shown only on the stopped center ("Unknown genre"); anywhere else a period sprite stands in (INV-766). */
    var centerOnly: ((String) -> Boolean)? = null
    val shown: String get() = strip.rows.getOrElse(position.value.roundToInt()) { "" }
}

/**
 * Random game: a classic chrome slot-machine cabinet with four reels, Generation, Platform, Genre and Game (approved
 * design, LAUNCHER-PARITY-DECISIONS §5; Doug's reference of a chrome cabinet, October 15, 2026). Spin, A or the handle,
 * tapped or pulled down, turns the reels; they kick back, roll and stop left to right with a settle. A spin never
 * launches: people spin until they like the result, then Play launches it through the normal Play path and its Play with
 * choice. No coins, credits or winning: it picks a game (INV-573). The Systems panel switches systems off and on the
 * reels, kept without a Save step (INV-585). With Android's animations off (Reduce motion) the result appears at once and
 * nothing moves.
 */
@Composable
internal fun RandomGamePanel(theme: Theme, onHelp: (String) -> Unit = {}, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The library, the machine, each system's status, the Systems panel, the last launch message and the open chooser.
    val state = remember { RandomGamePanelState() }
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) state.retirePlay()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // The person's switches (baseline 682, INV-585): read-only until a switch; null while reading, false when unreadable.
    // Which opening, the editor once opened, and whether they could be read, with Retry's rule (INV-869).
    val switches = remember { ReelSwitchesRead<ReelSystemsEditor>() }
    val reelsRead by switches::readable
    LaunchedEffect(switches.attempt) {
        var acquired: ReelSystemsEditor? = null
        var adopted = false
        try {
            withContext(Dispatchers.IO) {
                val opened = ReelSystemsEditor.open(app)
                if (opened is ReelSystemsOpen.Opened) acquired = opened.editor
            }
            ensureActive()
            switches.opened(acquired)
            adopted = true
        } finally {
            if (!adopted) acquired?.close()
        }
    }
    val reelEditor = switches.editor
    DisposableEffect(reelEditor) { onDispose { reelEditor?.close() } }
    val reelView: ReelSystemsView? = reelEditor?.state?.collectAsState()?.value
    // The shown set, saved or not: a spin follows what the person sees; unreadable switches leave every system on, and say so.
    val off = reelView?.off.orEmpty()
    val exclusions = remember { ReelExclusions(app) }
    val exclusionChanges = remember { Mutex() }
    var pendingExclusionWrites by remember { mutableIntStateOf(0) }
    var recovery by remember { mutableStateOf<ReelGame?>(null) }
    var viewing by remember { mutableStateOf<LibraryGamePreview?>(null) }
    var exclusionsReady by remember { mutableStateOf(false) }
    var exclusionsWarning by remember { mutableStateOf(false) }
    var exclusionsAttempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(exclusionsAttempt) {
        exclusionChanges.withLock {
            val read = withContext(Dispatchers.IO) { exclusions.read() }
            exclusionsWarning = read == null
            if (read != null) state.exclusions = read
            exclusionsReady = true
        }
    }

    fun saveExclusion(system: String, problem: PlatformLaunchProblem?) {
        pendingExclusionWrites++
        scope.launch {
            try {
                exclusionChanges.withLock {
                    val updated = withContext(Dispatchers.IO) { exclusions.change(system, problem) }
                    if (updated != null) state.exclusions = updated
                    exclusionsWarning = updated == null
                }
            } finally {
                pendingExclusionWrites--
            }
        }
    }
    LaunchedEffect(off, state.exclusions) { state.machine?.clearExhaustedSelection() }
    val drums = remember { Reel.entries.associateWith { Drum() } }
    val launcher = remember { GameLauncher.open(context) }
    val art = remember(app) { GameArt.shared(app) }
    var sounds by remember { mutableStateOf<SlotSounds?>(null) }
    DisposableEffect(Unit) {
        val making = scope.launch {
            val made = withContext(NonCancellable + Dispatchers.IO) { runCatching { SlotSounds(app) }.getOrNull() }
            if (isActive) sounds = made else made?.close()
        }
        onDispose { making.cancel(); sounds?.close(); sounds = null }
    }
    val handle = remember { Animatable(0f) }
    val spinFocus = remember { FocusRequester() }
    val reduceMotion = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    // The library, read whole or said to be unreadable (INV-887); Spin reads it again after a failed read.
    LaunchedEffect(state.readAttempt) {
        val outcome = withContext(Dispatchers.IO) {
            try { RandomGameEngine.census(app) } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { CensusRead.Unavailable }
        }
        val read = (outcome as? CensusRead.Read)?.census ?: return@LaunchedEffect state.readFailed()
        val games = read.pool
        state.ready(read, SlotMachine(games, genreOf = { RandomGameEngine.genreLabel(app, resources, it) }))
        val pictures = withContext(Dispatchers.IO) {
            (ReelSymbols.generationLabels.map(ReelSymbols::generation) + GenreLabels.rows.map { ReelSymbols.genre(it.id) } +
                ReelSymbols.genre(null) + listOf(R.drawable.slot_badge_red, R.drawable.slot_badge_blue, R.drawable.slot_badge_black) +
                ReelFiller.SPRITES.values.flatten())
                .distinct().associateWith { runCatching { ImageBitmap.imageResource(resources, it) }.getOrNull() }
        }
        val generations = ReelSymbols.generationLabels.associateBy { resources.getString(it) }
        val genreIds = GenreLabels.rows.associate { resources.getString(it.resource) to it.id }
        val unknown = resources.getString(R.string.reel_unknown_genre)
        val systems = games.associate { ReelLabels.platform(it.platformId) to it.platformId }
        drums.getValue(Reel.Generation).look = { text ->
            generations[text]?.let { label -> pictures[ReelSymbols.generation(label)]?.let { RowArt(symbol = it, caption = text) } }
        }
        drums.getValue(Reel.Genre).centerOnly = { it == unknown }
        drums.getValue(Reel.Genre).look = { text ->
            if (text == unknown || text in genreIds) pictures[ReelSymbols.genre(genreIds[text])]?.let {
                // Keep the unknown label for reel identity and accessibility; the retro question gem needs no caption.
                RowArt(symbol = it, caption = if (text == unknown) "" else text)
            }
            else null
        }
        drums.getValue(Reel.Platform).look = { text ->
            systems[text]?.let { id -> pictures[ReelSymbols.badge(id)]?.let { RowArt(badge = it, caption = ReelLabels.shortPlatform(id)) } }
        }
        // Every reel carries Doug's period sprites as filler between its real values (INV-582).
        fun filler(text: String): RowArt? = ReelFiller.sprite(text)?.let { (decade, index) ->
            pictures[ReelFiller.SPRITES.getValue(decade)[index]]?.let { RowArt(symbol = it, caption = "") }
        }
        Reel.entries.forEach { reel ->
            val drum = drums.getValue(reel)
            val own = drum.look
            drum.look = { text -> filler(text) ?: own?.invoke(text) }
            // At rest: a star on the payline between two different sprites, until the first pull.
            val (under, over) = ReelFiller.around(Decade.entries.random(), Random.Default)
            drum.strip = ReelStrip.resting(under, REST_SYMBOL, over)
        }
    }
    @Composable
    fun systemsPanel(read: LibraryCensus, immersive: Boolean) {
        val done = { state.systemsOpen = false }
        SystemsModalWindow(immersive, done) {
            SystemsPanel(theme, read, shown(state.statuses, off), off, reelView, unreadable = reelsRead == false,
                exclusionsWarning = exclusionsWarning, recheckExclusions = { exclusionsAttempt++ },
                onReEnable = { system -> saveExclusion(system, null) },
                onSwitch = { system, on -> reelEditor?.let { scope.launch { it.switch(system, on) } } },
                onRetry = {
                    if (switches.retry() == ReelRetry.RetryEditor) reelEditor?.let { scope.launch { it.retry() } }
                },
                onUseSaved = { reelEditor?.let { scope.launch { it.useCurrent() } } }, onClose = done)
        }
    }

    fun shownOn(reel: Reel, landed: SpinResult.Landed): String = when (reel) {
        Reel.Generation -> resources.getString(landed.generation)
        Reel.Platform -> ReelLabels.platform(landed.game.platformId)
        Reel.Genre -> landed.genre ?: resources.getString(R.string.reel_unknown_genre)
        Reel.Title -> ReelLabels.title(landed.game.title)
    }

    fun spin() {
        if (!exclusionsReady || pendingExclusionWrites != 0) return
        val slot = when (val gate = state.spinGate(reelsRead)) {
            SpinGate.NotReady -> return
            // The library could not be read: Spin reads it again (INV-887).
            SpinGate.ReadAgain -> { state.readAgain(); return }
            SpinGate.Bounce -> {
                scope.launch { handle.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 260f)) }
                return
            }
            is SpinGate.Go -> gate.slot
        }
        // One pull at a time, admitted here on the main thread (INV-908), and counted before it starts elsewhere: an
        // older Play is retired at once (INV-888).
        if (!slot.claim()) return
        slot.off = off
        slot.excluded = state.exclusions.keys.toSet()
        state.spinBegun()
        val admittedSpin = state.spins
        state.status = null
        recovery = null
        scope.launch {
            sounds?.play(SlotCue.Ratchet)
            // The handle swings and springs back on its own; the result never waits for it.
            launch {
                if (reduceMotion) return@launch
                handle.animateTo(1f, tween(170, easing = FastOutSlowInEasing))
                handle.animateTo(0f, spring(dampingRatio = 0.32f, stiffness = 260f))
            }
            try {
                val shown = withContext(Dispatchers.IO) { slot.pull(claimed = true) } ?: return@launch
                val landed = shown as? SpinResult.Landed
                if (landed != null) {
                    // Every reel kicks back, rolls and stops, left to right.
                    coroutineScope {
                        Reel.entries.forEach { reel ->
                            launch {
                                val drum = drums.getValue(reel)
                                val now = drum.shown
                                val rows = if (reduceMotion) 0 else REEL_STOPS_MS[reel.ordinal] * PASSING_PER_SECOND / 1000
                                drum.strip = ReelFiller.strip(drum.strip.rows.getOrElse(drum.position.value.roundToInt() - 1) { "" },
                                    now, shownOn(reel, landed), Decade.of(landed.game.platformId), rows, Random.Default)
                                drum.position.snapTo(1f)
                                drum.cover = null
                                // The cover is read alongside; the reels never wait for it.
                                if (reel == Reel.Title) scope.launch {
                                val picture = art.cardOrEmpty(landed.game.id, COVER_PX).picture
                                if (state.spins == admittedSpin) drum.cover = picture
                            }
                                val landing = drum.strip.landing.toFloat()
                                if (reduceMotion) {
                                    drum.position.snapTo(landing)
                                    return@launch
                                }
                                drum.rolling = true
                                drum.position.animateTo(1f - KICK_ROWS, tween(KICK_MS, easing = FastOutSlowInEasing))
                                // Each row that passes the payline ticks, as a reel strip's edge clicks past the window.
                                var row = 1
                                drum.position.animateTo(landing + OVERSHOOT_ROWS,
                                    tween(REEL_STOPS_MS[reel.ordinal], easing = CubicBezierEasing(0.45f, 0f, 0.2f, 1f))) {
                                    val now = value.toInt()
                                    if (now != row) {
                                        row = now
                                        // Loudness, not pitch, varies: a changed rate loses the low-latency path.
                                        sounds?.play(SlotCue.Tick, volume = 0.28f + Random.nextFloat() * 0.14f)
                                    }
                                }
                                drum.rolling = false
                                sounds?.play(SlotCue.Clunk, volume = 0.9f)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                drum.position.animateTo(landing, spring(dampingRatio = 0.42f, stiffness = 520f))
                            }
                        }
                    }
                }
                if (landed != null) sounds?.play(SlotCue.Chime, volume = 0.7f)
                slot.settle(shown)
            } finally {
                slot.cancelSpin()
            }
        }
    }

    /** An owned failure may change future choices while leaving this game's selection in place. */
    fun said(outcome: LaunchOutcome?, game: ReelGame) {
        if (outcome is LaunchOutcome.Sent) {
            onClose()
            return
        }
        val problem = (outcome as? LaunchOutcome.Refused)?.platformProblem
        if (problem != null) saveExclusion(SearchLibrary.canonicalSystem(game.platformId), problem)
        state.status = when {
            problem == PlatformLaunchProblem.NoRoute ->
                resources.getString(R.string.reels_launch_no_route, ReelLabels.platform(game.platformId))
            outcome is LaunchOutcome.NeedsChoice -> resources.getString(R.string.reels_status_retroarch)
            outcome != null -> launchMessage(resources, outcome, ReelLabels.platform(game.platformId))
            else -> null
        }
        if (state.status != null) recovery = game
    }

    fun play() {
        // While the reels turn, the payline shows a passing value, never the result (INV-43: motion is never the input).
        val landed = state.landed() ?: return
        val game = landed.game
        if (state.playWith != null) return
        // This press owns its launch only while its landing is still the one shown and Goldenage is in front: a newer
        // spin (counted at the press), the Systems panel or the chooser retires it before it is sent, closing the panel
        // cancels it, and a late answer is not shown (INV-888).
        val turnAtPress = state.playTurn
        // Once lost, ownership stays lost (INV-909): closing Systems or coming back does not revive an older press.
        val owns = stickyOwnership {
            state.owns(landed, turnAtPress) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        scope.launch {
            // The emulator the person chose is used (INV-841); with none chosen, the chooser opens over the cabinet.
            val outcome = launcher.launch(LaunchTarget(game.id, game.platformId), RETURN_LIBRARY, null,
                ownsInput = owns)
            if (outcome is LaunchOutcome.Sent) said(outcome, game)
            else if (!owns()) return@launch
            else if (outcome is LaunchOutcome.NeedsChoice && outcome.choices.options.isNotEmpty()) {
                state.showPlayWith(SlotPlayWith(game, outcome.choices))
            } else said(outcome, game)
        }
    }
    fun closePlayWith() = state.closePlayWith()
    fun confirmPlayWith(sheet: SlotPlayWith, rendered: Any) {
        if (state.playWith !== sheet || sheet.job?.isActive == true) return
        val target = LaunchTarget(sheet.game.id, sheet.game.platformId)
        val turnAtPress = state.playTurn
        val owns = stickyOwnership {
            state.playWith === sheet && state.playTurn == turnAtPress &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        sheet.job = scope.launch {
            confirmSlotChoice(sheet, rendered, choose = { launcher.choose(it) },
                send = { option, confirmation ->
                    // The chooser's own launch is owned only while that chooser is the open one and Goldenage is
                    // in front.
                    launcher.launch(target, RETURN_LIBRARY, null, option.routeId, confirmation,
                        ownsInput = owns)
                }) { sent ->
                val accepted = sent is LaunchOutcome.Sent || owns()
                if (!state.finishPlayWith(sheet)) return@confirmSlotChoice
                if (accepted) said(sent, sheet.game)
            }
        }
    }
    val deckBus = LocalThorDeckBus.current
    val landedGame = state.landed()
    val poolSize = state.census?.pool?.size ?: 0
    val enabledSystems = state.census?.systems?.keys?.count { it !in off && it !in state.exclusions } ?: 0
    val totalSystems = state.census?.systems?.size ?: 0
    val systemsSummary = if (totalSystems > 0) "$enabledSystems of $totalSystems systems active" else "Loading systems…"
    val isSpinning = state.machine?.spinning == true
    val winnerMeta = landedGame?.let { pick ->
        listOfNotNull(resources.getString(pick.generation), pick.genre).joinToString(" · ")
    }
    androidx.compose.runtime.SideEffect {
        deckBus?.random = ThorRandomDeckState(
            poolSize = poolSize,
            activeSystemsText = systemsSummary,
            spinning = isSpinning,
            winnerGameId = landedGame?.game?.id,
            winnerPlatformId = landedGame?.game?.platformId,
            winnerTitle = landedGame?.let { ReelLabels.title(it.game.title) },
            winnerSystem = landedGame?.let { ReelLabels.platform(it.game.platformId) },
            winnerMeta = winnerMeta,
            art = art,
            onSpin = { spin() },
            onPlayWinner = if (landedGame != null && !isSpinning) ({ play() }) else null,
            onExit = onClose,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.random = null } }
    @Composable
    fun playWithDialog() {
        val sheet = state.playWith ?: return
        SlotPlayWithDialog(theme, ReelLabels.title(sheet.game.title), sheet,
            onPick = { rendered, option -> sheet.pick(rendered, option)?.let(sheet::show) },
            onConfirm = { rendered -> confirmPlayWith(sheet, rendered) },
            onScope = { rendered, scope -> (sheet.state as? LibraryPlayWithState.Review)?.takeIf { rendered === sheet.token }
                ?.let { sheet.show(it.copy(scope = scope)) } },
            onAsk = { rendered -> (sheet.state as? LibraryPlayWithState.Review)?.takeIf { rendered === sheet.token }
                ?.let { sheet.show(it.copy(askEveryTime = !it.askEveryTime)) } },
            // Refresh reads the emulators again from the start, as a fresh Play.
            onRetryRead = { rendered -> if (rendered === sheet.token) { closePlayWith(); play() } },
            // Verifying RetroArch's cores asks Android's folder picker from the game's Play with in the Library.
            onCoreAccess = { rendered -> if (rendered === sheet.token) {
                closePlayWith()
                said(LaunchOutcome.Refused(LaunchOutcome.Reason.CoreUnknown), sheet.game)
            } },
            onClose = { closePlayWith() })
    }

    @Composable
    fun recoveryDialog() {
        val game = recovery ?: return
        val close = { recovery = null }
        CompanionDialog(onDismissRequest = close) {
            LibraryDialogInput()
            val focus = remember { FocusRequester() }
            Column(Modifier.widthIn(max = 600.dp).themedSurface(theme).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Copy(ReelLabels.title(game.title), theme, color = ColorRole.TEXT, weight = 700)
                state.status?.let { Copy(it, theme, color = ColorRole.ACCENT) }
                if (exclusionsWarning) {
                    Copy(stringResource(R.string.reels_exclusions_unreadable), theme, color = ColorRole.ACCENT)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pendingExclusionWrites == 0) {
                        CabinetButton(stringResource(R.string.reels_spin_again), theme, ColorRole.LEVER, ColorRole.REEL) {
                            close()
                            spin()
                        }
                    }
                    game.preview?.let { preview ->
                        CabinetButton(stringResource(R.string.reels_view_game), theme, ColorRole.TRIM, ColorRole.CABINET) {
                            close()
                            viewing = preview
                        }
                    }
                    CabinetButton(stringResource(R.string.help_resources), theme, ColorRole.TRIM, ColorRole.CABINET) {
                        close()
                        onHelp("manual.game_launch")
                    }
                    CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                        Modifier.focusRequester(focus), action = close)
                }
            }
            LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
        }
    }

    @Composable
    fun pickedGameDialog() {
        val game = viewing ?: return
        val close = { viewing = null }
        CompanionDialog(onDismissRequest = close) {
            LibraryDialogInput()
            val focus = remember { FocusRequester() }
            Column(Modifier.widthIn(max = 700.dp).themedSurface(theme).padding(12.dp)) {
                // Details already scrolls its own controls and needs the remaining viewport height.
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    GameDetailsPreview(theme, game, art, showControls = false)
                }
                CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                    Modifier.focusRequester(focus), action = close)
            }
            LaunchedEffect(focus) { runCatching { focus.requestFocus() } }
        }
    }

    val window = LocalWindowInfo.current.containerSize
    val photo = theme.image(ImageRole.CABINET) == "neon" && CabinetArt.fits(window.width, window.height)
    if (photo) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false)) {
            RegisterLocalCompanionInput()
            LibraryDialogInput()
            FullScreen()
            val slot = state.machine
            val notice = state.notice?.let { stringResource(it) } ?: state.status
            val on = state.systemsOn(off)
            PhotoCabinet(theme, drums, slot, state.pool?.size, notice, art, handle, motion = !reduceMotion, spinFocus,
                systems = on to state.census?.systems?.size, onSystems = { state.systemsOpen = true },
                onSpin = { spin() }, onPlay = { play() }, onClose = onClose)
            BackHandler(enabled = state.systemsOpen) { state.systemsOpen = false }
            state.census?.takeIf { state.systemsOpen }?.let { systemsPanel(it, immersive = true) }
            playWithDialog()
            recoveryDialog()
            pickedGameDialog()
        }
        return
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        BoxWithConstraints(Modifier.widthIn(max = 880.dp).padding(6.dp)) {
            val narrow = maxWidth < DECK_WIDTH
            val belly = maxHeight >= BELLY_HEIGHT
            val side = maxWidth >= SIDE_PANEL_WIDTH
            val slot = state.machine
            // The button deck: Spin, then Play once a game has landed, Systems, and Close.
            val deck: @Composable (Modifier) -> Unit = { each ->
                CabinetButton(stringResource(R.string.reel_spin), theme, ColorRole.LEVER, ColorRole.REEL,
                    each.focusRequester(spinFocus), big = true) { spin() }
                LaunchedEffect(spinFocus) { runCatching { spinFocus.requestFocus() } }
                if (slot?.playable() != null) {
                    CabinetButton(stringResource(R.string.reel_play), theme, ColorRole.TRIM, ColorRole.CABINET, each) { play() }
                }
                CabinetButton(stringResource(R.string.reels_systems), theme, ColorRole.REEL, ColorRole.CABINET, each) {
                    state.systemsOpen = true
                }
                CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET, each,
                    action = onClose)
            }
            Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Cabinet(theme, Modifier.weight(1f)) {
                    Marquee(theme, narrow = narrow)
                    state.notice?.let { Notice(theme, stringResource(it)) }
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (side) {
                            SidePanel(theme, chasing = slot?.spinning == true && !reduceMotion,
                                Modifier.width(92.dp).fillMaxHeight())
                        }
                        ReelBank(theme, drums, narrow, Modifier.weight(1f))
                        if (!narrow) {
                            Column(Modifier.width(132.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                deck(Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (narrow) {
                        // Wraps on a phone held upright: in one row the last button, Close, was cut to "CLOS" and, once
                        // Play joined, squeezed toward nothing (INV-880).
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            deck(Modifier)
                        }
                    }
                    state.status?.let { Notice(theme, it) }
                    if (belly) BellyGlass(theme, art, slot?.playable(), motion = !reduceMotion, narrow = narrow)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Handle(theme, handle, enabled = !state.pool.isNullOrEmpty(), narrow = narrow, onPull = { spin() })
                    if (!narrow) HandlePlate(theme)
                }
            }
            BackHandler(enabled = state.systemsOpen) { state.systemsOpen = false }
            state.census?.takeIf { state.systemsOpen }?.let { systemsPanel(it, immersive = false) }
            playWithDialog()
            recoveryDialog()
            pickedGameDialog()
        }
    }
}

/**
 * Where everything sits on the bundled cabinet picture (Doug's art, October 15, 2026), in the picture's own pixels
 * (1672 x 941): the four painted drums the live reels turn in, the marquee's empty sky, the side glasses, the belly glass
 * for the logo and the buttons, the tray, and the handle's knob, pivot and reach.
 */
internal object CabinetArt {
    const val WIDTH = 1672f
    const val HEIGHT = 941f
    val drums = listOf(Rect(279f, 298f, 442f, 602f), Rect(537f, 298f, 704f, 602f), Rect(809f, 298f, 963f, 602f),
        Rect(1065f, 298f, 1331f, 602f))
    val sky = Rect(600f, 50f, 1490f, 206f)
    val leftGlass = Rect(66f, 278f, 176f, 622f)
    val rightGlass = Rect(1437f, 278f, 1549f, 622f)
    val logo = Rect(150f, 672f, 640f, 816f)
    val deck = Rect(668f, 688f, 1318f, 790f)
    val tray = Rect(1372f, 720f, 1578f, 884f)
    /** The red base bar under the buttons, left of the tray, where the landed game's name is written (Doug's mark). */
    val titleStrip = Rect(351f, 832f, 1168f, 883f)
    val handle = Rect(1556f, 96f, 1672f, 700f)
    val knob = Offset(1619f, 173f)
    val pivot = Offset(1615f, 440f)
    /** The handle swings toward the viewer and down: this far past upright, in degrees, at a full pull. */
    const val SWING = 140f

    /** The knob's centre and size at [pull] (0 up, 1 fully pulled), in picture pixels: lower and nearer as it swings. */
    fun knobAt(pull: Float): Pair<Offset, Float> {
        val angle = Math.toRadians((pull.coerceIn(0f, 1f) * SWING).toDouble())
        val reach = pivot.y - knob.y
        return Offset(knob.x, pivot.y - reach * kotlin.math.cos(angle).toFloat()) to (1f + 0.28f * kotlin.math.sin(angle).toFloat())
    }

    /** Whether the cabinet picture fits a window this shape: landscape enough that its reels read at their size. */
    fun fits(width: Int, height: Int): Boolean = height > 0 && width.toFloat() / height >= 1.45f
}

/**
 * The cabinet as Doug's picture of a real machine (baseline 677): the art fills the screen, and the live parts sit on
 * it where the picture leaves room: the reels in its drums, the title in its marquee sky, the motto words and the
 * library count in its side glasses, the logo and the buttons on its belly glass, the cartridge in its tray, and the
 * handle, lifted out of the picture so it can swing.
 */
@Composable
private fun PhotoCabinet(theme: Theme, drums: Map<Reel, Drum>, slot: SlotMachine?, poolSize: Int?, notice: String?,
    art: GameArt, handle: Animatable<Float, AnimationVector1D>, motion: Boolean, spinFocus: FocusRequester,
    systems: Pair<Int?, Int?>, onSystems: () -> Unit, onSpin: () -> Unit, onPlay: () -> Unit, onClose: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        // One picture pixel in dp: the picture as large as the screen allows, whole.
        val unit = minOf(maxWidth / CabinetArt.WIDTH, maxHeight / CabinetArt.HEIGHT)
        fun Modifier.at(area: Rect) = offset(unit * area.left, unit * area.top).size(unit * area.width, unit * area.height)
        val density = LocalDensity.current
        fun artSp(pixels: Float) = with(density) { (unit * pixels).toSp() }
        Box(Modifier.size(unit * CabinetArt.WIDTH, unit * CabinetArt.HEIGHT)) {
            Image(painterResource(R.drawable.slot_cabinet), contentDescription = null, Modifier.fillMaxSize())
            Column(Modifier.at(CabinetArt.sky).semantics { heading() }, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = (unit.value * 2.05f).coerceIn(0.5f, 1.4f))
                val motto = theme.typography(TypeRole.TITLE).copy(weight = 700)
                val cyan = theme.ink(ColorRole.FOCUS)
                BasicText((notice ?: stringResource(R.string.reel_motto)).uppercase(), style = TextStyle(color = cyan,
                    fontSize = artSp(24f), fontFamily = fontFamily(motto), fontWeight = FontWeight(motto.weight),
                    letterSpacing = artSp(3f), textAlign = TextAlign.Center, shadow = Shadow(cyan, Offset.Zero, 10f)),
                    maxLines = 2)
            }
            Reel.entries.forEachIndexed { index, reel ->
                val area = CabinetArt.drums[index]
                ReelDrum(theme, drums.getValue(reel), stringResource(reelName(reel)), narrow = false, Modifier.at(area),
                    painted = true, game = reel == Reel.Title)
            }
            SideWords(theme, chasing = slot?.spinning == true && motion, Modifier.at(CabinetArt.leftGlass), artSp(20f))
            SystemsGlass(theme, systems.first, systems.second, Modifier.at(CabinetArt.rightGlass), artSp(20f), artSp(40f),
                onOpen = onSystems)
            Image(painterResource(R.drawable.slot_logo), contentDescription = null, Modifier.at(CabinetArt.logo),
                contentScale = ContentScale.Fit)
            Row(Modifier.at(CabinetArt.deck), horizontalArrangement = Arrangement.spacedBy(unit * 14f),
                verticalAlignment = Alignment.CenterVertically) {
                val cap = Modifier.weight(1f).height(unit * 96f)
                CapButton(stringResource(R.string.reel_spin), theme, R.drawable.slot_cap_red, ColorRole.REEL,
                    cap.focusRequester(spinFocus), textSize = artSp(34f)) { onSpin() }
                LaunchedEffect(spinFocus) { runCatching { spinFocus.requestFocus() } }
                when {
                    slot?.playable() != null -> CapButton(stringResource(R.string.reel_play), theme, R.drawable.slot_cap_gold,
                        ColorRole.NIGHT, cap, textSize = artSp(34f)) { onPlay() }
                    else -> Spacer(cap)
                }
                CapButton(stringResource(R.string.reel_close), theme, R.drawable.slot_cap_chrome, ColorRole.NIGHT, cap,
                    textSize = artSp(34f), action = onClose)
            }
            Box(Modifier.at(CabinetArt.tray), contentAlignment = Alignment.BottomCenter) {
                slot?.playable()?.let { prize ->
                    key(prize.id) { Prize(theme, art, prize, motion) }
                }
            }
            PrizeTitlePlate(theme, slot?.playable()?.let { ReelLabels.title(it.title) }, unit, Modifier.at(CabinetArt.titleStrip))
            PhotoHandle(handle, unit, enabled = poolSize != null && poolSize > 0, onPull = onSpin)
        }
    }
}

/**
 * The landed game's clean title on a night nameplate across the cabinet's base (INV-840; Doug, 2026-11-05: "some of these
 * cartridges tha have busy labels are hard to read so I was thinking maybe we list across the botton the clear title of
 * the game"). The plate keeps the bar's neon tube from crossing the letters; the bulb colour on night is a pair the theme
 * already holds to 4.5:1. One line, shortened only when the name cannot fit; nothing while the reels turn.
 */
@Composable
internal fun PrizeTitlePlate(theme: Theme, title: String?, unit: Dp, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (title.isNullOrBlank()) return@Box
        val face = theme.typography(TypeRole.TITLE).copy(weight = 700)
        // An explicit line, centred: the title face's own line is taller than the bar (found by PrizeTitlePlate1153Test).
        val (size, line) = with(LocalDensity.current) { (unit * 30f).toSp() to (unit * 40f).toSp() }
        val shape = RoundedCornerShape(percent = 50)
        Box(Modifier.fillMaxHeight().background(theme.ink(ColorRole.NIGHT), shape)
            .border(unit * 2f, theme.ink(ColorRole.TRIM), shape).padding(horizontal = unit * 22f),
            contentAlignment = Alignment.Center) {
            BasicText(title, style = TextStyle(color = theme.ink(ColorRole.BULB), fontSize = size, lineHeight = line,
                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                    androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                    androidx.compose.ui.text.style.LineHeightStyle.Trim.None),
                fontFamily = fontFamily(face), fontWeight = FontWeight(face.weight), textAlign = TextAlign.Center),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A button cap from Doug's art (red, gold or chrome) with its word on it, pressing in when touched and ringed in the
 * focus colour for a controller. [touch] can reach past the drawn cap, so it is never smaller than the action height.
 */
@Composable
private fun CapButton(label: String, theme: Theme, @DrawableRes cap: Int, text: ColorRole, modifier: Modifier,
    textSize: TextUnit, touch: Modifier = modifier, action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val presses = remember { MutableInteractionSource() }
    val pressed by presses.collectIsPressedAsState()
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val ink = theme.ink(text)
    Box(touch.onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = presses, indication = null, role = Role.Button, onClick = action),
        contentAlignment = Alignment.BottomCenter) {
        Box(modifier.graphicsLayer { val s = if (pressed) 0.95f else 1f; scaleX = s; scaleY = s }
            .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
                RoundedCornerShape(percent = 50)) else Modifier),
            contentAlignment = Alignment.Center) {
            Image(painterResource(cap), contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds,
                colorFilter = if (pressed) ColorFilter.tint(Color.Black.copy(alpha = 0.18f), BlendMode.SrcAtop) else null)
            BasicText(label.uppercase(), style = TextStyle(color = ink, fontSize = textSize, fontFamily = fontFamily(type),
                fontWeight = FontWeight(type.weight), letterSpacing = 1.sp,
                shadow = Shadow(lerp(ink, Color.Black, 0.6f).copy(alpha = 0.6f), Offset(0f, 2f), 3f)), maxLines = 1)
        }
    }
}

/** The left glass's motto in neon, lit word by word while the reels turn and all lit at rest (INV-573). */
@Composable
private fun SideWords(theme: Theme, chasing: Boolean, modifier: Modifier, size: TextUnit) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(chasing) {
        if (!chasing) return@LaunchedEffect
        while (true) { delay(MarqueeLights.STEP_MS); step++ }
    }
    val neon = theme.ink(ColorRole.NEON)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val words = listOf(R.string.reel_side_spin, R.string.reel_side_discover, R.string.reel_side_play, R.string.reel_side_repeat)
    Column(modifier.clearAndSetSemantics { }, verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally) {
        words.forEachIndexed { index, word ->
            val lit = MarqueeLights.lit(index, step, chasing)
            BasicText(stringResource(word).uppercase(), style = TextStyle(color = neon.copy(alpha = if (lit) 1f else 0.3f),
                fontSize = size, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                shadow = if (lit) Shadow(neon, Offset.Zero, 12f) else null), maxLines = 1)
        }
    }
}

/** One system's games in the library: reachable now, and in folders not reachable now (baseline 681). */
internal data class SystemCount(val reachable: Int, val away: Int)

/** The library as the reels see it: the pool, each system's counts, and how many visible games still need a system. */
internal class LibraryCensus(val pool: List<ReelGame>, val systems: Map<String, SystemCount>, val unsorted: Int) {
    companion object {
        /** Counts [games] (a library page's previews, hidden ones already left out) into a census (INV-584). */
        fun of(games: List<LibraryGamePreview>): LibraryCensus {
            val pool = ArrayList<ReelGame>()
            val reachable = HashMap<String, Int>()
            val away = HashMap<String, Int>()
            var unsorted = 0
            for (game in games) {
                if (game.hidden == true) continue
                val platform = game.platformId
                if (platform == null) {
                    unsorted++
                    continue
                }
                val system = SearchLibrary.canonicalSystem(platform)
                if (game.unavailable) {
                    away.merge(system, 1, Int::plus)
                } else {
                    reachable.merge(system, 1, Int::plus)
                }
                pool += ReelGame(game.gameId.toString(), game.title ?: "", system, game.identityLinkRevision, game)
            }
            val systems = (reachable.keys + away.keys).associateWith { SystemCount(reachable[it] ?: 0, away[it] ?: 0) }
            return LibraryCensus(pool, systems, unsorted)
        }
    }
}

/** Selection status from the library and confirmed Play exclusions, with no route probes. */
internal enum class ReelStatus(@StringRes val label: Int) {
    OnReels(R.string.reels_status_on),
    NoEmulator(R.string.reels_status_no_emulator), CoreMissing(R.string.reels_status_core),
    NoRoute(R.string.reels_status_no_route), SwitchedOff(R.string.reels_status_switched_off);

    val excluded: Boolean get() = this == NoEmulator || this == CoreMissing || this == NoRoute

    companion object {
        fun of(problem: PlatformLaunchProblem?): ReelStatus = when (problem) {
            PlatformLaunchProblem.NoEmulator -> NoEmulator
            PlatformLaunchProblem.CoreMissing -> CoreMissing
            PlatformLaunchProblem.NoRoute -> NoRoute
            null -> OnReels
        }
    }
}

/**
 * The statuses as shown: a system that could be on the reels but that the person switched off says so (baseline 682);
 * one that cannot play here keeps its own reason, whatever its switch.
 */
internal fun shown(statuses: Map<String, ReelStatus>, off: Set<String>): Map<String, ReelStatus> =
    statuses.mapValues { (system, status) -> if (status == ReelStatus.OnReels && system in off) ReelStatus.SwitchedOff else status }

/** The right glass: how many systems are on the reels of all the library's systems; touched, it opens the Systems panel. */
@Composable
private fun SystemsGlass(theme: Theme, on: Int?, total: Int?, modifier: Modifier, label: TextUnit, digits: TextUnit,
    onOpen: () -> Unit) {
    val gold = theme.ink(ColorRole.BULB)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val terminal = theme.typography(TypeRole.TERMINAL)
    val name = stringResource(R.string.reels_systems)
    var focused by remember { mutableStateOf(false) }
    Column(modifier.onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
            RoundedCornerShape(8.dp)) else Modifier)
        .clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = name, onClick = onOpen),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(name.uppercase(), style = TextStyle(color = theme.ink(ColorRole.TRIM), fontSize = label,
            fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight)), maxLines = 1)
        BasicText(if (on == null || total == null) "—" else "$on/$total", style = TextStyle(color = gold, fontSize = digits,
            fontFamily = fontFamily(terminal), shadow = Shadow(gold, Offset.Zero, 10f)), maxLines = 1)
    }
}

/**
 * The Systems panel (INV-584): every system in the library with its games and why it is or is not on the reels, those on
 * the reels first; and how many games still need a system. Each known system's row is its switch (baseline 682,
 * INV-585): A or a tap switches it off or on the reels, kept without a Save step; the panel says while a switch is being
 * kept, when one is not kept (Try again, or Use saved), and when the switches cannot be read (every system stays on).
 * Back or Close returns to the machine.
 */
@Composable
private fun SystemsPanel(theme: Theme, census: LibraryCensus, statuses: Map<String, ReelStatus>, off: Set<String>,
    view: ReelSystemsView?, unreadable: Boolean, exclusionsWarning: Boolean, recheckExclusions: () -> Unit,
    onReEnable: (String) -> Unit, onSwitch: (String, Boolean) -> Unit, onRetry: () -> Unit,
    onUseSaved: () -> Unit, onClose: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val close = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
    val night = theme.ink(ColorRole.NIGHT)
    val title = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val number = java.text.NumberFormat.getIntegerInstance()
    // The order is fixed when the panel opens, so a row never jumps away from the focus as it is switched.
    val rows = remember(census) {
        census.systems.entries.sortedWith(compareBy<Map.Entry<String, SystemCount>>(
            { statuses[it.key] != ReelStatus.OnReels }, { -(it.value.reachable + it.value.away) }, { it.key }))
    }
    val onWord = stringResource(R.string.reels_switch_on)
    val offWord = stringResource(R.string.reels_switch_off)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val compact = maxWidth < 600.dp || LocalDensity.current.fontScale >= 1.5f
        Column(Modifier.fillMaxWidth(if (compact) 0.94f else 0.72f).fillMaxHeight(0.88f)
            .background(chrome(theme), RoundedCornerShape(14.dp))
            .padding(4.dp).background(night, RoundedCornerShape(11.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicText(stringResource(R.string.reels_title), Modifier.semantics { heading() }, style = TextStyle(
                color = theme.ink(ColorRole.TRIM), fontSize = theme.metric(MetricRole.HEAD).sp, fontFamily = fontFamily(title),
                fontWeight = FontWeight(title.weight)))
            SwitchesNotice(theme, view, unreadable, onRetry, onUseSaved)
            if (exclusionsWarning) {
                Copy(stringResource(R.string.reels_exclusions_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                CabinetButton(stringResource(R.string.reels_retry), theme, ColorRole.TRIM, ColorRole.CABINET,
                    compact = true, action = recheckExclusions)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { (system, count) ->
                    val status = statuses[system] ?: ReelStatus.OnReels
                    val games = resources.getQuantityString(R.plurals.reels_games, count.reachable + count.away,
                        number.format(count.reachable + count.away))
                    val away = if (count.away > 0) " · " + resources.getQuantityString(
                        R.plurals.reels_away, count.away, number.format(count.away)) else ""
                    val switchable = view != null && ReelSystemsEditor.switchable(system)
                    val on = system !in off
                    var focused by remember { mutableStateOf(false) }
                    val row = Modifier.fillMaxWidth().background(lerp(night, Color.White, 0.06f), RoundedCornerShape(8.dp))
                        .onFocusChanged { focused = it.isFocused }
                        .then(if (focused) Modifier.border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.FOCUS),
                            RoundedCornerShape(8.dp)) else Modifier)
                    Row((if (switchable) row.semantics { stateDescription = if (on) onWord else offWord }
                        .toggleable(value = on, interactionSource = null, indication = null, role = Role.Switch) {
                            onSwitch(system, it)
                        } else row.focusable())
                        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val statusColor = if (status == ReelStatus.OnReels) ColorRole.FOCUS else ColorRole.ACCENT
                        Column(Modifier.weight(1f)) {
                            Copy(ReelLabels.platform(system), theme, MetricRole.BODY, ColorRole.TEXT, weight = 700,
                                maxLines = if (compact) Int.MAX_VALUE else 1)
                            Copy(games + away, theme, MetricRole.CAPTION, ColorRole.MUTED,
                                maxLines = if (compact) Int.MAX_VALUE else 1)
                            if (compact) Copy(stringResource(status.label), theme, MetricRole.CAPTION, statusColor)
                        }
                        if (!compact) Box(Modifier.weight(1.3f), contentAlignment = Alignment.CenterEnd) {
                            Copy(stringResource(status.label), theme, MetricRole.CAPTION, statusColor, maxLines = 2)
                        }
                        if (switchable) SwitchLamp(theme, on, if (on) onWord else offWord)
                    }
                    if (status.excluded) {
                        CabinetButton(stringResource(if (on) R.string.reels_reenable else R.string.reels_clear_exclusion),
                            theme, ColorRole.TRIM, ColorRole.CABINET,
                            compact = true, action = { onReEnable(system) })
                    }
                }
            }
            if (census.unsorted > 0) {
                Copy(resources.getQuantityString(R.plurals.reels_unsorted, census.unsorted, number.format(census.unsorted)),
                    theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                CabinetButton(stringResource(R.string.reel_close), theme, ColorRole.CHROME, ColorRole.CABINET,
                    Modifier.focusRequester(close), action = onClose)
            }
        }
    }
}

/** A real modal input boundary; the existing scrim handles blank taps without becoming a keyboard target. */
@Composable
private fun SystemsModalWindow(immersive: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = false, decorFitsSystemWindows = !immersive)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        if (immersive) FullScreen()
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            val previous = window?.attributes?.dimAmount
            window?.setDimAmount(0f)
            onDispose { if (window != null && previous != null) window.setDimAmount(previous) }
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) { content() }
    }
}

/** A row's switch as a lit or dark cabinet lamp with its word; the row itself is the control. */
@Composable
private fun SwitchLamp(theme: Theme, on: Boolean, word: String) {
    val lamp = if (on) theme.ink(ColorRole.BULB) else lerp(theme.ink(ColorRole.NIGHT), Color.White, 0.18f)
    Row(Modifier.width(72.dp).clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        Box(Modifier.size(14.dp).drawBehind {
            if (on) drawCircle(lamp.copy(alpha = 0.35f), radius = size.minDimension * 0.9f)
            drawCircle(lamp)
        })
        Copy(word.uppercase(), theme, MetricRole.CAPTION, if (on) ColorRole.TEXT else ColorRole.MUTED, weight = 700, maxLines = 1)
    }
}

/**
 * Whether the switches are kept (INV-585): nothing while they are; "Keeping your switch" while one is pending; when one is
 * not kept, why, with Try again and Use saved; and when they cannot be read, that every system stays on, with Try again.
 */
@Composable
private fun SwitchesNotice(theme: Theme, view: ReelSystemsView?, unreadable: Boolean, onRetry: () -> Unit,
    onUseSaved: () -> Unit) {
    // The message has the panel's whole width and its buttons go under it: beside them, on a narrow panel, it was
    // squeezed to a letter a line and pushed every switch out of sight (SystemsConflict816Test, INV-880).
    @Composable
    fun Notice(message: Int, buttons: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(stringResource(message), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically) { buttons() }
    }
    when {
        unreadable -> Notice(R.string.reels_switches_unreadable) {
            CabinetButton(stringResource(R.string.reels_retry), theme, ColorRole.TRIM, ColorRole.CABINET, compact = true,
                action = onRetry)
        }
        view == null -> Unit
        view.status == ReelSystemsStatus.Pending ->
            Copy(stringResource(R.string.reels_keeping), theme, MetricRole.CAPTION, ColorRole.MUTED)
        view.status == ReelSystemsStatus.Failed -> Notice(switchFailure(view.failure)) {
            CabinetButton(stringResource(R.string.reels_retry), theme, ColorRole.TRIM, ColorRole.CABINET, compact = true,
                action = onRetry)
            CabinetButton(stringResource(R.string.reels_use_saved), theme, ColorRole.CHROME, ColorRole.CABINET, compact = true,
                action = onUseSaved)
        }
    }
}

/** Why a switch was not kept, in the person's words; never a technical key or stored value. */
@StringRes
internal fun switchFailure(failure: ReelSystemsFailure?): Int = when (failure) {
    ReelSystemsFailure.Conflict -> R.string.reels_failed_conflict
    ReelSystemsFailure.Busy -> R.string.reels_failed_busy
    ReelSystemsFailure.Unknown, null -> R.string.reels_failed_unknown
    ReelSystemsFailure.Unavailable, ReelSystemsFailure.Closed, ReelSystemsFailure.Invalid -> R.string.reels_failed
}

/**
 * The handle, drawn from the picture's own knob and shaft: tapped, or dragged down past [HANDLE_PULLS_AT] of its swing,
 * it pulls; it swings toward the viewer and down, the knob growing as it nears, and springs back. A screen reader hears
 * it as the Spin button.
 */
@Composable
private fun PhotoHandle(pull: Animatable<Float, AnimationVector1D>, unit: Dp, enabled: Boolean, onPull: () -> Unit) {
    val scope = rememberCoroutineScope()
    val spin = stringResource(R.string.reel_spin)
    val knob = ImageBitmap.imageResource(R.drawable.slot_knob)
    val shaft = ImageBitmap.imageResource(R.drawable.slot_shaft)
    Canvas(Modifier.fillMaxSize()) {
        val scale = unit.toPx()
        val (centre, near) = CabinetArt.knobAt(pull.value)
        val pivot = CabinetArt.pivot
        // The shaft runs from the hub to the knob: up from its top while upright, down across its face once past level.
        val from = if (centre.y < pivot.y) pivot.y - 36f else pivot.y
        val top = minOf(from, centre.y)
        val length = kotlin.math.abs(from - centre.y)
        if (length > 4f) {
            val width = shaft.width * near
            drawImage(shaft, dstOffset = IntOffset(((pivot.x - width / 2) * scale).roundToInt(), (top * scale).roundToInt()),
                dstSize = IntSize((width * scale).roundToInt().coerceAtLeast(1), (length * scale).roundToInt()))
        }
        val w = knob.width * near
        val h = knob.height * near
        drawImage(knob, dstOffset = IntOffset(((centre.x - w / 2) * scale).roundToInt(), ((centre.y - h / 2) * scale).roundToInt()),
            dstSize = IntSize((w * scale).roundToInt(), (h * scale).roundToInt()))
    }
    val area = CabinetArt.handle
    val travel = with(LocalDensity.current) { (unit * (CabinetArt.pivot.y - CabinetArt.knob.y) * 1.8f).toPx() }
    Box(Modifier.offset(unit * area.left, unit * area.top).size(unit * area.width, unit * area.height)
        .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button, onClickLabel = spin,
            onClick = onPull)
        .semantics { contentDescription = spin }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectVerticalDragGestures(
                onDragEnd = { if (pull.value >= HANDLE_PULLS_AT) onPull() else scope.launch { pull.animateTo(0f, spring()) } },
                onDragCancel = { scope.launch { pull.animateTo(0f, spring()) } },
            ) { change, dragged ->
                change.consume()
                scope.launch { pull.snapTo((pull.value + dragged / travel).coerceIn(0f, 1f)) }
            }
        })
}

/** Makes the dialog's window the whole screen, the system bars hidden until a swipe brings them back. */
@Composable
private fun FullScreen() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window?.let { shown ->
            WindowCompat.getInsetsController(shown, shown.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }
}

/** The polished chrome every edge of the cabinet is made of: bright and dark bands, as chrome reflects a room. */
private fun chrome(theme: Theme, horizontal: Boolean = false): Brush {
    val light = theme.ink(ColorRole.CHROME)
    val dark = theme.ink(ColorRole.CHROME_SHADE)
    val bands = listOf(0f to light, 0.38f to dark, 0.52f to light, 0.7f to lerp(light, dark, 0.45f), 1f to dark)
    return if (horizontal) Brush.horizontalGradient(*bands.toTypedArray()) else Brush.verticalGradient(*bands.toTypedArray())
}

/** The cabinet: a chrome bezel around the painted body, lit from above. */
@Composable
private fun Cabinet(theme: Theme, modifier: Modifier, content: @Composable () -> Unit) {
    val outer = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp, bottomStart = 14.dp, bottomEnd = 14.dp)
    val inner = RoundedCornerShape(topStart = 31.dp, topEnd = 31.dp, bottomStart = 10.dp, bottomEnd = 10.dp)
    val body = theme.ink(ColorRole.CABINET)
    Column(modifier.background(chrome(theme), outer).padding(6.dp)
        .background(Brush.verticalGradient(listOf(lerp(body, Color.White, 0.1f), body, lerp(body, Color.Black, 0.4f))), inner)
        .border(1.dp, lerp(body, Color.Black, 0.5f), inner)
        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** A short message on the cabinet, in gold on the paint. */
@Composable
private fun Notice(theme: Theme, text: String) =
    Copy(text, theme, MetricRole.CAPTION, ColorRole.TRIM, centred = true)

/** The reel window: four drums behind glass in a chrome frame, the payline arrows between them. */
@Composable
private fun ReelBank(theme: Theme, drums: Map<Reel, Drum>, narrow: Boolean, modifier: Modifier) {
    val frame = RoundedCornerShape(10.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Reel.entries.forEach { reel ->
                Box(Modifier.weight(weight(reel)), contentAlignment = Alignment.Center) {
                    Copy(stringResource(reelName(reel)).uppercase(), theme, MetricRole.CAPTION, ColorRole.TRIM,
                        weight = 700, maxLines = 1, centred = true, scale = 0.85f)
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(chrome(theme), frame).padding(5.dp)
            .background(Color.Black, RoundedCornerShape(6.dp)).padding(4.dp)
            .drawWithContent {
                drawContent()
                // The glass: a soft diagonal glare across the whole window.
                drawRect(Brush.linearGradient(0f to Color.Transparent, 0.42f to Color.White.copy(alpha = 0.10f),
                    0.5f to Color.White.copy(alpha = 0.16f), 0.58f to Color.Transparent,
                    start = Offset.Zero, end = Offset(size.width, size.height)))
            }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Reel.entries.forEach { reel ->
                ReelDrum(theme, drums.getValue(reel), stringResource(reelName(reel)), narrow, Modifier.weight(weight(reel)),
                    game = reel == Reel.Title)
            }
        }
    }
}

private fun weight(reel: Reel) = if (reel == Reel.Title) 1.6f else 1f

/**
 * One reel drum: its rows drawn round a turning cylinder in the reel's paper and ink, shaded at the top and bottom,
 * streaked while it spins fast. A screen reader hears the reel's name and the value on the payline.
 */
@Composable
internal fun ReelDrum(theme: Theme, drum: Drum, name: String, narrow: Boolean, modifier: Modifier,
    painted: Boolean = false, game: Boolean = false) {
    val measurer = rememberTextMeasurer()
    val paper = theme.ink(ColorRole.REEL)
    val ink = theme.ink(ColorRole.REEL_TEXT)
    val type = theme.typography(TypeRole.BODY).copy(weight = 700)
    val body = TextStyle(color = ink, fontSize = theme.metric(MetricRole.BODY).sp, fontFamily = fontFamily(type),
        fontWeight = FontWeight(type.weight), textAlign = TextAlign.Center)
    val caption = body.copy(fontSize = theme.metric(MetricRole.CAPTION).sp)
    val trim = theme.ink(ColorRole.TRIM)
    val badge = theme.ink(ColorRole.LEVER)
    val lit = theme.ink(ColorRole.REEL)
    val payline = theme.ink(ColorRole.PAYLINE)
    val night = theme.ink(ColorRole.NIGHT)
    val neon = theme.ink(ColorRole.NEON)
    // 1980s chrome for a landed title: sky over a hard horizon, then sunset gold into pink, like the belly's logo.
    val chromeTop = theme.ink(ColorRole.FOCUS)
    val chromeLow = theme.ink(ColorRole.BULB)
    val glow = theme.ink(ColorRole.BULB)
    val onBadge = theme.ink(ColorRole.REEL)
    val landedSymbolPaint = remember { Paint() }
    var last by remember { mutableStateOf(drum.position.value) }
    /**
     * One row with art: a symbol (larger and glowing on the payline once landed, its name beneath), or a badge with the
     * short name on it. It turns with the drum like any row.
     */
    fun DrawScope.rowArt(look: RowArt, centreY: Float, squash: Float, landed: Boolean, fade: Float) {
        scale(1f, squash, Offset(size.width / 2, centreY)) {
            val badge = look.badge
            val symbol = look.symbol
            if (badge != null) {
                val w = size.width * if (landed) 0.96f else 0.88f
                val h = w * badge.height / badge.width
                val at = Offset((size.width - w) / 2, centreY - h / 2)
                if (landed) drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.55f), Color.Transparent),
                    Offset(size.width / 2, centreY), w * 0.62f), w * 0.62f, Offset(size.width / 2, centreY), alpha = fade)
                drawImage(badge, dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()), alpha = fade, filterQuality = FilterQuality.Medium)
                if (landed) {
                    val room = (size.width * 0.74f).toInt()
                    val natural = measurer.measure(look.caption, caption, maxLines = 1, softWrap = false)
                    val style = if (natural.size.width <= room) caption else caption.copy(
                        fontSize = caption.fontSize * maxOf(0.6f, room.toFloat() / natural.size.width))
                    val label = measurer.measure(look.caption, style, TextOverflow.Ellipsis, maxLines = 1,
                        constraints = Constraints(maxWidth = room))
                    drawText(label, color = onBadge, alpha = fade,
                        topLeft = Offset((size.width - label.size.width) / 2, centreY - label.size.height / 2f))
                }
            } else if (symbol != null) {
                val artSide = minOf(size.width * 0.6f, size.height * 0.33f)
                val middle = Offset(size.width / 2, centreY)
                val label = if (landed && look.caption.isNotEmpty())
                    measurer.measure(look.caption, caption, maxLines = 1, softWrap = false) else null
                val pad = Offset(5.dp.toPx(), 1.dp.toPx())
                val plate = if (label == null) Size.Zero else Size(label.size.width + pad.x * 2, label.size.height + pad.y * 2)
                // Fit the symbol and padded caption together between the halfway points to the adjacent rows.
                val rowHeight = size.height * DrumGeometry.offset(0.5f)
                val labelScale = if (label == null) 0f else
                    minOf(1f, rowHeight * 0.45f / plate.height, size.width * 0.92f / plate.width)
                val gap = if (label == null) 0f else minOf(1.dp.toPx(), rowHeight * 0.05f)
                val captionHeight = plate.height * labelScale
                val belowSymbol = gap + captionHeight
                val side = if (label == null) artSide else minOf(artSide, rowHeight - belowSymbol)
                val symbolY = centreY - belowSymbol / 2
                if (landed) drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.6f), Color.Transparent), middle,
                    artSide * 0.8f), artSide * 0.8f, middle, alpha = fade)
                fun DrawScope.drawSymbol() {
                    val at = IntOffset((middle.x - side / 2).roundToInt(), (symbolY - side / 2).roundToInt())
                    drawImage(symbol, dstOffset = at, dstSize = IntSize(side.roundToInt(), side.roundToInt()),
                        alpha = fade, filterQuality = FilterQuality.Medium)
                    if (label != null) {
                        val plateCenter = Offset(middle.x, symbolY + side / 2 + gap + captionHeight / 2)
                        scale(labelScale, labelScale, plateCenter) {
                            val plateTopLeft = plateCenter - Offset(plate.width / 2, plate.height / 2)
                            drawRoundRect(paper.copy(alpha = 0.94f), plateTopLeft, plate, CornerRadius(5.dp.toPx()))
                            drawText(label, color = ink, alpha = fade, topLeft = plateTopLeft + pad)
                        }
                    }
                }
                if (landed) {
                    // Adjacent sprites keep their own draw operations when the stopped caption changes.
                    val band = Rect(0f, centreY - rowHeight / 2, size.width, centreY + rowHeight / 2)
                    clipRect(band.left, band.top, band.right, band.bottom) {
                        drawContext.canvas.withSaveLayer(band, landedSymbolPaint) { drawSymbol() }
                    }
                } else {
                    drawSymbol()
                }
            }
        }
    }
    val shown = if (drum.rolling) "" else drum.shown
    // Each row's text, measured once per size: the payline row whole, at the body size when every word fits, else the
    // caption size on up to three lines; the rows above and below one caption line, so they never crowd the payline.
    val layouts = remember(theme) { HashMap<String, TextLayoutResult>() }
    fun measured(text: String, payline: Boolean, width: Int): TextLayoutResult {
        if (layouts.size > LAYOUT_CACHE) layouts.clear()
        return layouts.getOrPut("$payline|$width|$text") {
            val bounds = Constraints(maxWidth = width)
            if (!payline) return@getOrPut measurer.measure(text, caption, TextOverflow.Ellipsis, softWrap = false,
                maxLines = 1, constraints = bounds)
            val big = measurer.measure(text, body, constraints = bounds, maxLines = BODY_LINES + 1)
            val wordsFit = text.split(' ').all { measurer.measure(it, body).size.width <= width }
            if (wordsFit && big.lineCount <= BODY_LINES) big
            else measurer.measure(text, caption, TextOverflow.Ellipsis, maxLines = LONG_LINES, constraints = bounds)
        }
    }
    Canvas(modifier.then(if (painted) Modifier else Modifier.height(if (narrow) 104.dp else 116.dp)).clipToBounds()
        .semantics { contentDescription = if (shown.isEmpty()) name else "$name: $shown" }) {
        if (!painted) drawRect(paper)
        val position = drum.position.value
        val speed = kotlin.math.abs(position - last)
        last = position
        val width = (size.width - 8.dp.toPx()).toInt().coerceAtLeast(1)
        val first = kotlin.math.floor(position).toInt() - 2
        for (index in first..first + 4) {
            val raw = drum.strip.rows.getOrNull(index) ?: continue
            val text = if ((drum.rolling || index != drum.strip.landing) && drum.centerOnly?.invoke(raw) == true)
                ReelFiller.standIn(index) else raw
            val p = position - index
            if (text.isEmpty() || !DrumGeometry.visible(p)) continue
            val centreY = size.height / 2 + DrumGeometry.offset(p) * size.height / 2
            val squash = DrumGeometry.scale(p)
            if (drum.look != null && text != REST_SYMBOL) {
                drum.look?.invoke(text)?.let { look ->
                    rowArt(look, centreY, squash, landed = !drum.rolling && index == drum.strip.landing,
                        fade = if (painted) squash * squash else 1f)
                    continue
                }
            }
            // Missing decoration art must not become a metadata label; the real center retains its fallback.
            if ((drum.rolling || index != drum.strip.landing) && text != REST_SYMBOL) continue
            val layout = measured(text, payline = !drum.rolling && kotlin.math.abs(p) < 0.5f, width = width)
            val topLeft = Offset((size.width - layout.size.width) / 2, centreY - layout.size.height / 2f)
            val cover = drum.cover
            if (game && cover != null && index == drum.strip.landing) {
                // The landed game's own cover, framed in gold, turning in with the drum.
                val fit = minOf(size.width * 0.84f / cover.width, size.height * 0.64f / cover.height)
                val w = cover.width * fit
                val h = cover.height * fit
                scale(1f, squash, Offset(size.width / 2, centreY)) {
                    val at = Offset((size.width - w) / 2, centreY - h / 2)
                    drawRect(Color.Black.copy(alpha = 0.35f), at + Offset(0f, 3.dp.toPx()), Size(w, h))
                    drawImage(cover, dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
                        dstSize = IntSize(w.roundToInt(), h.roundToInt()))
                    drawRect(trim, at, Size(w, h), style = Stroke(2.dp.toPx()))
                }
                continue
            }
            if (game && !drum.rolling && index == drum.strip.landing && text != REST_SYMBOL) {
                // No cover: the title in chrome lettering on a night badge with a neon rim.
                val pad = Offset(6.dp.toPx(), 4.dp.toPx())
                val box = Size(layout.size.width + pad.x * 2, layout.size.height + pad.y * 2)
                drawRoundRect(night, topLeft - pad, box, CornerRadius(8.dp.toPx()))
                drawRoundRect(neon, topLeft - pad, box, CornerRadius(8.dp.toPx()), style = Stroke(2.dp.toPx()))
                val line = layout.size.height.toFloat() / layout.lineCount
                val shine = Brush.verticalGradient(0f to Color.White, 0.44f to chromeTop, 0.5f to lerp(chromeTop, night, 0.5f),
                    0.56f to chromeLow, 1f to neon, startY = 0f, endY = line, tileMode = TileMode.Repeated)
                drawText(layout, brush = shine, topLeft = topLeft)
                continue
            }
            if (!drum.rolling && index == drum.strip.landing && text != REST_SYMBOL) {
                // The landed value lights up on the payline as a badge, as a winning line does.
                val pad = Offset(6.dp.toPx(), 3.dp.toPx())
                drawRoundRect(lerp(badge, Color.Black, 0.4f), topLeft - pad + Offset(0f, 2.dp.toPx()),
                    Size(layout.size.width + pad.x * 2, layout.size.height + pad.y * 2), CornerRadius(10.dp.toPx()))
                drawRoundRect(Brush.verticalGradient(listOf(lerp(badge, Color.White, 0.25f), badge), topLeft.y - pad.y,
                    topLeft.y + layout.size.height + pad.y), topLeft - pad,
                    Size(layout.size.width + pad.x * 2, layout.size.height + pad.y * 2), CornerRadius(10.dp.toPx()))
                drawText(layout, color = lit, topLeft = topLeft)
                continue
            }
            // Fast rows streak: faint copies trail the row in the direction it turns.
            val streaks = if (speed > 0.12f) 2 else 0
            for (streak in streaks downTo 0) {
                val trail = streak * speed * size.height * 0.12f
                // On a painted drum a row dims as it turns away, the way the paint's own shading darkens.
                val turn = if (painted) squash * squash else 1f
                scale(1f, squash, Offset(size.width / 2, centreY)) {
                    drawText(layout, topLeft = topLeft - Offset(0f, trail), alpha = (if (streak == 0) 1f else 0.22f) * turn)
                }
            }
        }
        // The drum's curve: dark where it turns away at the top and bottom, a soft highlight across its middle. A
        // painted drum already has its curve, so the rows only fade into it.
        if (painted) return@Canvas
        drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.62f), 0.24f to Color.Transparent,
            0.76f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.62f)))
        drawRect(Brush.verticalGradient(0.3f to Color.Transparent, 0.44f to Color.White.copy(alpha = 0.16f),
            0.56f to Color.Transparent))
        drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.25f), 0.07f to Color.Transparent,
            0.93f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.25f)))
        // The payline's arrows, pointing in from both sides of the drum.
        val y = size.height / 2
        val point = 7.dp.toPx()
        drawPath(Path().apply { moveTo(0f, y - point); lineTo(point, y); lineTo(0f, y + point); close() }, payline)
        drawPath(Path().apply { moveTo(size.width, y - point); lineTo(size.width - point, y); lineTo(size.width, y + point); close() },
            payline)
    }
}

/** What a reel shows on its payline before the first pull. */
private const val REST_SYMBOL = "★"

/**
 * A cabinet push-button: a domed [fill] with [text] on it that presses down when touched, lit like a lamp when [lit],
 * ringed in the focus colour for a controller. Its touch and focus target stays at least the action height (INV-51).
 */
@Composable
private fun CabinetButton(label: String, theme: Theme, fill: ColorRole, text: ColorRole, modifier: Modifier = Modifier,
    big: Boolean = false, compact: Boolean = false, lit: Boolean = false, action: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val presses = remember { MutableInteractionSource() }
    val pressed by presses.collectIsPressedAsState()
    val colour = theme.ink(fill)
    val shape = RoundedCornerShape(if (compact) 10.dp else 14.dp)
    val touch = theme.metric(MetricRole.ACTION).dp
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    Box(modifier.defaultMinSize(minWidth = touch, minHeight = touch)
        .onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = presses, indication = null, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Box(Modifier.offset { IntOffset(0, if (pressed) 2.dp.roundToPx() else 0) }
            .then(if (lit) Modifier.drawBehind {
                drawRoundRect(colour.copy(alpha = 0.45f), Offset(-6.dp.toPx(), -6.dp.toPx()),
                    Size(size.width + 12.dp.toPx(), size.height + 12.dp.toPx()), CornerRadius(18.dp.toPx()))
            } else Modifier)
            .background(lerp(colour, Color.Black, 0.45f), shape)
            .padding(bottom = if (pressed) 1.dp else 3.dp)
            .background(Brush.verticalGradient(listOf(lerp(colour, Color.White, 0.35f), colour, lerp(colour, Color.Black, 0.18f))),
                shape)
            .border(if (focused) theme.metric(MetricRole.OUTLINE).dp * 1.5f else 1.dp,
                if (focused) theme.ink(ColorRole.FOCUS) else lerp(colour, Color.Black, 0.35f), shape)
            .padding(horizontal = if (big) 26.dp else if (compact) 14.dp else 18.dp,
                vertical = if (big) 10.dp else if (compact) 5.dp else 8.dp),
            contentAlignment = Alignment.Center) {
            BasicText(label.uppercase(), style = TextStyle(color = theme.ink(text),
                fontSize = theme.metric(if (compact) MetricRole.CAPTION else MetricRole.BODY).sp * if (big) 1.1f else 1f,
                fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight), letterSpacing = 1.sp), maxLines = 1)
        }
    }
}

/**
 * The cabinet's handle: a chrome arm with a red knob beside the machine. Tapped, or dragged down past
 * [HANDLE_PULLS_AT] of its travel, it pulls; it snaps back up with a spring, as a real one does. A screen reader hears it
 * as the Spin button.
 */
@Composable
private fun Handle(theme: Theme, pull: Animatable<Float, AnimationVector1D>, enabled: Boolean, narrow: Boolean,
    onPull: () -> Unit) {
    val scope = rememberCoroutineScope()
    val spin = stringResource(R.string.reel_spin)
    val knob = theme.ink(ColorRole.LEVER)
    var focused by remember { mutableStateOf(false) }
    val focus = theme.ink(ColorRole.FOCUS)
    val width = if (narrow) 40.dp else 54.dp
    Box(Modifier.padding(top = 56.dp).width(width).height(if (narrow) 180.dp else 210.dp)
        .onFocusChanged { focused = it.isFocused }
        .clickable(enabled = enabled, interactionSource = null, indication = null, role = Role.Button,
            onClickLabel = spin, onClick = onPull)
        .semantics { contentDescription = spin }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectVerticalDragGestures(
                onDragEnd = { if (pull.value >= HANDLE_PULLS_AT) onPull() else scope.launch { pull.animateTo(0f, spring()) } },
                onDragCancel = { scope.launch { pull.animateTo(0f, spring()) } },
            ) { change, dragged ->
                change.consume()
                scope.launch { pull.snapTo((pull.value + dragged / (size.height * HANDLE_TRAVEL)).coerceIn(0f, 1f)) }
            }
        }
        .drawBehind {
            val radius = size.width * 0.36f
            val mount = Offset(size.width / 2, size.height * 0.78f)
            val top = radius + 2.dp.toPx()
            val knobAt = Offset(size.width / 2, top + pull.value * size.height * HANDLE_TRAVEL)
            // The mount on the cabinet's side, then the chrome arm from it to the knob.
            drawRoundRect(chrome(theme, horizontal = true), Offset(size.width * 0.18f, mount.y - 14.dp.toPx()),
                Size(size.width * 0.64f, 30.dp.toPx()), CornerRadius(6.dp.toPx()))
            val arm = 7.dp.toPx()
            drawRect(chrome(theme, horizontal = true), Offset(size.width / 2 - arm / 2, knobAt.y),
                Size(arm, (mount.y - knobAt.y).coerceAtLeast(0f)))
            drawCircle(Brush.radialGradient(listOf(lerp(knob, Color.White, 0.55f), knob, lerp(knob, Color.Black, 0.45f)),
                knobAt + Offset(-radius * 0.35f, -radius * 0.35f), radius * 1.4f), radius, knobAt)
            drawCircle(Color.White.copy(alpha = 0.75f), radius * 0.22f, knobAt + Offset(-radius * 0.38f, -radius * 0.4f))
            if (focused) drawCircle(focus, radius + 3.dp.toPx(), knobAt, style = Stroke(theme.metric(MetricRole.OUTLINE).dp.toPx()))
        })
}

/**
 * The marquee (Doug's target, October 15, 2026): the GoldenAge Retro title over a synthwave sunset with palms and a
 * glowing grid, the machine's motto beneath, in a neon-edged glass.
 */
@Composable
private fun Marquee(theme: Theme, narrow: Boolean) {
    val neon = theme.ink(ColorRole.NEON)
    val name = stringResource(R.string.reel_title)
    val motto = theme.typography(TypeRole.TITLE).copy(weight = 700)
    Box(Modifier.fillMaxWidth().height(if (narrow) 62.dp else 72.dp)
        .background(chrome(theme), RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 6.dp, bottomEnd = 6.dp))
        .padding(3.dp)
        .clip(RoundedCornerShape(topStart = 19.dp, topEnd = 19.dp, bottomStart = 4.dp, bottomEnd = 4.dp))
        .drawBehind {
            synthwave(theme, horizon = size.height * 0.7f, sunX = size.width * 0.17f, palms = listOf(0.04f to 1f, 0.31f to -1f))
            drawRect(neon, style = Stroke(2.dp.toPx()))
        }
        .semantics { heading(); contentDescription = name },
        // The title stands to the right of the sunset, as on the target's marquee.
        contentAlignment = if (narrow) Alignment.Center else Alignment.CenterEnd) {
        Column(Modifier.padding(end = if (narrow) 0.dp else 18.dp).clearAndSetSemantics { },
            horizontalAlignment = Alignment.CenterHorizontally) {
            BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = if (narrow) 0.7f else 1f)
            BasicText(stringResource(R.string.reel_motto).uppercase(), style = TextStyle(color = theme.ink(ColorRole.FOCUS),
                fontSize = theme.metric(MetricRole.CAPTION).sp * if (narrow) 0.8f else 0.9f, fontFamily = fontFamily(motto),
                fontWeight = FontWeight(motto.weight), letterSpacing = 2.sp,
                shadow = Shadow(theme.ink(ColorRole.FOCUS), Offset.Zero, 10f)), maxLines = 1)
        }
    }
}

/**
 * A synthwave picture: the sky from night through the neon's glow to the sun's colour at [horizon], a sun setting at
 * [sunX] cut by sky-coloured bands, a city skyline against it, a glowing grid running to the horizon, and neon palms at
 * the given shares of the width, each leaning one way or the other.
 */
private fun DrawScope.synthwave(theme: Theme, horizon: Float, sunX: Float, palms: List<Pair<Float, Float>>) {
    val night = theme.ink(ColorRole.NIGHT)
    val neon = theme.ink(ColorRole.NEON)
    val sun = theme.ink(ColorRole.BULB)
    val red = theme.ink(ColorRole.PAYLINE)
    val glow = lerp(night, neon, 0.5f)
    val low = lerp(neon, sun, 0.3f)
    fun sky(at: Float): Color = if (at < 0.55f) lerp(night, glow, at / 0.55f) else lerp(glow, low, (at - 0.55f) / 0.45f)
    drawRect(night)
    drawRect(Brush.verticalGradient(0f to night, 0.55f to glow, 1f to low, endY = horizon), size = Size(size.width, horizon))
    val radius = horizon * 0.62f
    drawCircle(Brush.verticalGradient(listOf(sun, lerp(sun, red, 0.7f)), horizon - radius, horizon), radius, Offset(sunX, horizon))
    repeat(5) { band ->
        val y = horizon - radius * (0.1f + band * 0.12f)
        val thick = radius * (0.075f - band * 0.012f)
        drawRect(sky(y / horizon), Offset(sunX - radius, y - thick / 2), Size(radius * 2, thick))
    }
    val city = lerp(night, Color.Black, 0.35f)
    val block = size.width / SKYLINE.size
    SKYLINE.forEachIndexed { index, rise ->
        val tall = rise * horizon * 0.6f
        drawRect(city, Offset(index * block, horizon - tall), Size(block * 0.86f, tall))
    }
    drawRect(night, Offset(0f, horizon), Size(size.width, size.height - horizon))
    val line = neon.copy(alpha = 0.55f)
    val width = 1.dp.toPx()
    for (row in 1..4) {
        val y = horizon + (size.height - horizon) * (row / 4f) * (row / 4f)
        drawLine(line, Offset(0f, y), Offset(size.width, y), width)
    }
    for (column in -12..12) {
        drawLine(line, Offset(size.width / 2 + column * size.width * 0.03f, horizon),
            Offset(size.width / 2 + column * size.width * 0.12f, size.height), width)
    }
    drawLine(neon, Offset(0f, horizon), Offset(size.width, horizon), 1.5.dp.toPx())
    palms.forEach { (at, lean) -> palm(Offset(size.width * at, horizon + 2.dp.toPx()), horizon * 0.9f, theme.ink(ColorRole.FOCUS), lean) }
}

/** The skyline's buildings, left to right, as a share of the picture's sky. */
private val SKYLINE = floatArrayOf(0.12f, 0.2f, 0.15f, 0.3f, 0.18f, 0.24f, 0.14f, 0.34f, 0.2f, 0.16f, 0.28f, 0.13f,
    0.22f, 0.32f, 0.17f, 0.25f, 0.12f, 0.3f, 0.19f, 0.14f, 0.26f, 0.15f, 0.21f, 0.33f)

/** A neon palm [tall] high from [base], leaning by [lean]: a curved trunk and drooping fronds, glowing. */
private fun DrawScope.palm(base: Offset, tall: Float, colour: Color, lean: Float) {
    val top = base + Offset(lean * tall * 0.18f, -tall)
    val path = Path().apply {
        moveTo(base.x, base.y)
        quadraticTo(base.x - lean * tall * 0.04f, base.y - tall * 0.55f, top.x, top.y)
        listOf(-1f, -0.6f, -0.25f, 0.25f, 0.6f, 1f).forEach { reach ->
            moveTo(top.x, top.y)
            quadraticTo(top.x + reach * tall * 0.22f, top.y - tall * 0.16f,
                top.x + reach * tall * 0.42f, top.y + tall * (0.06f + 0.16f * kotlin.math.abs(reach)))
        }
    }
    drawPath(path, colour.copy(alpha = 0.3f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
    drawPath(path, colour, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
}

/** A five-pointed star of radius [r] at [centre]. */
private fun DrawScope.star(centre: Offset, r: Float, colour: Color) {
    val path = Path()
    repeat(10) { point ->
        val angle = -Math.PI / 2 + Math.PI * point / 5
        val reach = if (point % 2 == 0) r else r * 0.45f
        val at = centre + Offset((reach * kotlin.math.cos(angle)).toFloat(), (reach * kotlin.math.sin(angle)).toFloat())
        if (point == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
    }
    path.close()
    drawPath(path, colour)
}

/**
 * The side panel's motto, Spin, Discover, Play, Repeat, in neon down a dark glass. At rest every word is lit; while the
 * reels turn the light steps from word to word, one step every [MarqueeLights.STEP_MS], never three flashes a second
 * (INV-573). With Reduce motion it never moves.
 */
@Composable
private fun SidePanel(theme: Theme, chasing: Boolean, modifier: Modifier) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(chasing) {
        if (!chasing) return@LaunchedEffect
        while (true) { delay(MarqueeLights.STEP_MS); step++ }
    }
    val neon = theme.ink(ColorRole.NEON)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val words = listOf(R.string.reel_side_spin, R.string.reel_side_discover, R.string.reel_side_play, R.string.reel_side_repeat)
    Column(modifier.background(chrome(theme), RoundedCornerShape(8.dp)).padding(3.dp)
        .background(theme.ink(ColorRole.NIGHT), RoundedCornerShape(6.dp)).padding(vertical = 8.dp, horizontal = 4.dp)
        .clearAndSetSemantics { }, verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally) {
        words.forEachIndexed { index, word ->
            val lit = MarqueeLights.lit(index, step, chasing)
            BasicText(stringResource(word).uppercase(), style = TextStyle(color = neon.copy(alpha = if (lit) 1f else 0.3f),
                fontSize = theme.metric(MetricRole.CAPTION).sp, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                shadow = if (lit) Shadow(neon, Offset.Zero, 14f) else null), maxLines = 1)
            if (index < words.lastIndex) Box(Modifier.size(4.dp).background(neon.copy(alpha = 0.6f), CircleShape))
        }
    }
}

/**
 * The belly glass under the reels (Doug's target, October 15, 2026): "Nostalgia Jackpot" in 1980s chrome lettering
 * between neon stripes and stars; beside it the tray, where the landed game's cartridge drops as the prize.
 */
@Composable
private fun BellyGlass(theme: Theme, art: GameArt, prize: ReelGame?, motion: Boolean, narrow: Boolean) {
    val neon = theme.ink(ColorRole.NEON)
    val cyan = theme.ink(ColorRole.FOCUS)
    val gold = theme.ink(ColorRole.BULB)
    val red = theme.ink(ColorRole.LEVER)
    val night = theme.ink(ColorRole.NIGHT)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    // 1980s chrome: sky above a hard horizon, then sunset gold into red.
    val letters = Brush.verticalGradient(0f to Color.White, 0.42f to cyan, 0.5f to night, 0.53f to gold, 1f to red)
    val sign = TextStyle(brush = letters, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
        fontStyle = FontStyle.Italic, fontSize = (theme.metric(MetricRole.HEAD) * if (narrow) 0.85f else 1.05f).sp,
        letterSpacing = 2.sp, lineHeight = (theme.metric(MetricRole.HEAD) * 1.02f).sp,
        shadow = Shadow(neon, Offset(0f, 3f), 8f), textAlign = TextAlign.Center)
    Row(Modifier.fillMaxWidth().height(if (narrow) 58.dp else 62.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f).fillMaxHeight().background(chrome(theme), RoundedCornerShape(8.dp)).padding(3.dp)
            .background(night, RoundedCornerShape(6.dp)).clipToBounds().drawBehind {
                // Neon stripes running out from the sign to both edges, and a star at each end of the lettering.
                listOf(neon, cyan, neon).forEachIndexed { line, colour ->
                    val y = size.height * (0.36f + line * 0.14f)
                    val stroke = 2.dp.toPx()
                    drawLine(colour.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width * 0.24f, y), stroke * 3)
                    drawLine(colour, Offset(0f, y), Offset(size.width * 0.24f, y), stroke)
                    drawLine(colour.copy(alpha = 0.3f), Offset(size.width * 0.76f, y), Offset(size.width, y), stroke * 3)
                    drawLine(colour, Offset(size.width * 0.76f, y), Offset(size.width, y), stroke)
                }
                val r = size.height * 0.2f
                listOf(0.2f, 0.8f).forEach { at ->
                    star(Offset(size.width * at, size.height / 2), r * 1.15f, gold)
                    star(Offset(size.width * at, size.height / 2), r * 0.7f, red)
                }
            }, contentAlignment = Alignment.Center) {
            // Each line carries its own chrome, sky above the horizon and sunset below, as 1980s lettering does.
            Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText(stringResource(R.string.reel_belly_first).uppercase(), style = sign, maxLines = 1)
                BasicText(stringResource(R.string.reel_belly_second).uppercase(), style = sign, maxLines = 1)
            }
        }
        PrizeTray(theme, art, prize, motion, Modifier.width(if (narrow) 104.dp else 132.dp).fillMaxHeight())
    }
}

/**
 * The prize tray: a chrome-lipped well where the landed game's own cartridge or disc drops and settles, its cover on the
 * label. It empties when the next spin starts.
 */
@Composable
private fun PrizeTray(theme: Theme, art: GameArt, prize: ReelGame?, motion: Boolean, modifier: Modifier) {
    val well = lerp(theme.ink(ColorRole.CABINET), Color.Black, 0.75f)
    Box(modifier.background(chrome(theme), RoundedCornerShape(8.dp)).padding(3.dp)
        .background(Brush.verticalGradient(listOf(Color.Black, well)), RoundedCornerShape(6.dp)).clipToBounds(),
        contentAlignment = Alignment.BottomCenter) {
        if (prize != null) key(prize.id) { Prize(theme, art, prize, motion) }
    }
}

/** Where a disc's printed label sits: its centre and inner and outer radii, as shares of the image's width. */
internal class DiscLabel(val cx: Float, val cy: Float, val inner: Float, val outer: Float)

/**
 * A game's prize media (Doug's art, baseline 678): its picture, its width over its height, and where its label sits:
 * a cartridge's label rectangle or a disc's label ring, as shares of the picture.
 */
internal class PrizeMedia(@DrawableRes val image: Int, val aspect: Float, val label: Rect? = null, val disc: DiscLabel? = null) {
    /** Where a cartridge prints the game's name when it has no cover: its label (INV-769). */
    fun titleArea(): Rect? = label

    /**
     * Where a disc with no cover gets its name: written across its face the way a blank CD-R was marked by hand (Doug,
     * 2026-11-03: "lets try it in the form of how we use to mark CDs with a marker"; INV-775). The face is a light ring
     * from the hub to the rim in the theme's reel paper, so the dark ink reads on a silver, blue or black disc alike
     * (Doug: "the contrast difference between the CD color and the text color"). The name runs in straight rows, up to
     * two above the hub and two below, as wide as the disc allows at each row. Rim-arc lettering (INV-773) read too
     * small and too faint on the Thor ("still not readable to me").
     */
    fun discFace(): DiscFace? = disc?.let { d ->
        DiscFace(edge = minOf(d.cx, 1f - d.cx, d.cy, 1f - d.cy) * 0.97f, hub = d.inner * 1.08f)
    }
}

/**
 * A disc's printable face and its marker rows, as shares of the picture's width (INV-775): [edge] is the radius of its
 * rim, [hub] the radius it leaves clear round the centre.
 */
internal class DiscFace(val edge: Float, val hub: Float) {
    /**
     * The rows a name may be written in at [lineHeight], top to bottom, each as its offset from the disc's centre (the
     * row's middle) and its width: up to two above the hub and two below, each kept inside the rim where it is narrowest
     * with a margin, and none narrower than a fifth of the disc.
     */
    fun rows(lineHeight: Float): List<MarkerRow> {
        fun side(sign: Float) = (0 until 2).mapNotNull { k ->
            val far = hub + (k + 1) * lineHeight
            if (far >= edge * 0.97f) return@mapNotNull null
            val width = 2f * kotlin.math.sqrt(edge * edge - far * far) * 0.9f
            if (width < edge * 0.4f) null else MarkerRow(sign * (hub + (k + 0.5f) * lineHeight), width)
        }
        return side(-1f).reversed() + side(1f)
    }

    /**
     * The row sets a name is tried in, as it was written by hand: one row just above the hub, then two above, then a
     * row below as well, then all four (each set top to bottom, only rows that exist at [lineHeight]).
     */
    fun choices(lineHeight: Float): List<List<MarkerRow>> {
        val all = rows(lineHeight)
        val above = all.filter { it.offset < 0f }
        val below = all.filter { it.offset > 0f }
        return listOf(above.takeLast(1), above, above + below.take(1), above + below).filter { it.isNotEmpty() }.distinct()
    }

    companion object {
        /**
         * The name broken into [rows] at word boundaries, filling the rows above the hub first: the lines, or null when
         * a word is wider than its row or words are left over (the caller writes smaller). Never breaks inside a word.
         */
        fun fit(title: String, rows: List<MarkerRow>, widthOf: (String) -> Float): List<String>? {
            val words = title.split(' ').filter { it.isNotEmpty() }
            val lines = mutableListOf<String>()
            var next = 0
            for (row in rows) {
                if (next == words.size) break
                var line = words[next]
                if (widthOf(line) > row.width) return null
                next++
                while (next < words.size && widthOf(line + " " + words[next]) <= row.width) line += " " + words[next++]
                lines += line
            }
            return if (next == words.size) lines else null
        }
    }
}

/** One marker row on a disc's face (INV-775): its middle's offset from the disc's centre and its width. */
internal class MarkerRow(val offset: Float, val width: Float)

/**
 * The jackpot is the game itself (Doug: "the jackpot prizes are the game cartridges"): the landed game drops into the tray
 * as its system's own media, a cartridge or a disc, with the game's cover on its label (INV-580). A system without its
 * own media drops the plain black cartridge.
 */
internal object PrizeShelf {
    private val MEDIA = mapOf(
        "nes" to PrizeMedia(R.drawable.prize_cart_nes, 0.971f, label = Rect(0.419f, 0.021f, 0.839f, 0.704f)),
        "famicom" to PrizeMedia(R.drawable.prize_cart_famicom, 1.530f, label = Rect(0.102f, 0.163f, 0.898f, 0.747f)),
        "snes" to PrizeMedia(R.drawable.prize_cart_snes, 1.463f, label = Rect(0.212f, 0.042f, 0.791f, 0.474f)),
        "sfc" to PrizeMedia(R.drawable.prize_cart_sfc, 1.424f, label = Rect(0.103f, 0.087f, 0.897f, 0.462f)),
        "n64" to PrizeMedia(R.drawable.prize_cart_n64, 1.508f, label = Rect(0.270f, 0.113f, 0.730f, 0.898f)),
        "genesis" to PrizeMedia(R.drawable.prize_cart_genesis, 1.497f, label = Rect(0.168f, 0.060f, 0.828f, 0.850f)),
        "master_system" to PrizeMedia(R.drawable.prize_cart_master_system, 1.114f, label = Rect(0.080f, 0.500f, 0.920f, 0.900f)),
        "game_gear" to PrizeMedia(R.drawable.prize_cart_game_gear, 0.995f, label = Rect(0.130f, 0.244f, 0.875f, 0.722f)),
        "black_card" to PrizeMedia(R.drawable.prize_cart_black_card, 0.961f, label = Rect(0.201f, 0.225f, 0.780f, 0.915f)),
        "vita" to PrizeMedia(R.drawable.prize_cart_vita, 0.977f, label = Rect(0.183f, 0.482f, 0.781f, 0.821f)),
        "hucard" to PrizeMedia(R.drawable.prize_cart_hucard, 0.658f, label = Rect(0.052f, 0.419f, 0.987f, 0.983f)),
        "grey_box" to PrizeMedia(R.drawable.prize_cart_grey_box, 1.111f, label = Rect(0.127f, 0.291f, 0.878f, 0.779f)),
        "gameboy" to PrizeMedia(R.drawable.prize_cart_gameboy, 0.928f, label = Rect(0.150f, 0.304f, 0.850f, 0.840f)),
        "gameboy_color" to PrizeMedia(R.drawable.prize_cart_gameboy_color, 0.913f, label = Rect(0.167f, 0.354f, 0.828f, 0.900f)),
        "gba" to PrizeMedia(R.drawable.prize_cart_gba, 1.778f, label = Rect(0.165f, 0.268f, 0.835f, 0.843f)),
        "ds" to PrizeMedia(R.drawable.prize_cart_ds, 0.943f, label = Rect(0.137f, 0.098f, 0.874f, 0.814f)),
        "n3ds" to PrizeMedia(R.drawable.prize_cart_n3ds, 1.070f, label = Rect(0.116f, 0.102f, 0.819f, 0.871f)),
        "switch" to PrizeMedia(R.drawable.prize_cart_switch, 0.718f, label = Rect(0.095f, 0.195f, 0.905f, 0.814f)),
        "silver" to PrizeMedia(R.drawable.prize_disc_silver, 1.003f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "blue" to PrizeMedia(R.drawable.prize_disc_blue, 1.009f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "black" to PrizeMedia(R.drawable.prize_disc_black, 1.000f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "mini_purple" to PrizeMedia(R.drawable.prize_disc_mini_purple, 1.000f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f)),
        "umd" to PrizeMedia(R.drawable.prize_disc_umd, 0.992f, disc = DiscLabel(0.486f, 0.488f, 0.000f, 0.206f)),
        "mini_silver" to PrizeMedia(R.drawable.prize_disc_mini_silver, 0.995f, disc = DiscLabel(0.500f, 0.500f, 0.160f, 0.360f))
    )

    private val SYSTEMS = mapOf(
        "nes" to "nes", "famicom-disk" to "famicom", "super-nintendo" to "snes", "satellaview" to "sfc",
        "sufami-turbo" to "sfc", "nintendo-64" to "n64", "nintendo-64dd" to "n64", "gamecube" to "mini_purple",
        "wii" to "silver", "wii-u" to "silver", "switch" to "switch", "gameboy" to "gameboy",
        "gameboy-color" to "gameboy_color", "gameboy-advance" to "gba", "nintendo-ds" to "ds",
        "nintendo-3ds" to "n3ds", "sg-1000" to "master_system", "master-system" to "master_system",
        "game-gear" to "game_gear", "mega-drive" to "genesis", "sega-32x" to "genesis", "sega-pico" to "genesis",
        "sega-cd" to "silver", "saturn" to "silver", "dreamcast" to "silver", "playstation" to "black",
        "playstation-2" to "blue", "playstation-3" to "silver", "psp" to "umd", "ps-vita" to "vita",
        "xbox" to "silver", "xbox-360" to "silver", "pc-engine" to "hucard", "supergrafx" to "hucard",
        "pc-engine-cd" to "silver", "pc-fx" to "silver", "neo-geo-cd" to "silver", "3do" to "silver",
        "cd-i" to "silver", "amiga-cd32" to "silver", "cdtv" to "silver", "fm-towns" to "silver",
        "wonderswan" to "grey_box", "wonderswan-color" to "grey_box", "neo-geo-pocket" to "grey_box",
        "neo-geo-pocket-color" to "grey_box", "atari-jaguar-cd" to "silver", "laseractive" to "silver",
        "pokemon-mini" to "black_card"
    )
    fun of(platformId: String): PrizeMedia =
        MEDIA.getValue(SYSTEMS[SearchLibrary.canonicalSystem(platformId)] ?: "black_card")
}

/**
 * The prize in the tray: the landed game's cartridge or disc, dropped in with a bounce (a disc spinning as it lands),
 * the game's cover on its label, or on a cartridge without a cover its title printed on the label.
 */
/** Centered blank cartridge or hand-labeled CD-R with the game title printed on it when no cover art exists. */
@Composable
internal fun RandomBlankMediaPreview(theme: Theme, art: GameArt, platformId: String, title: String) {
    Prize(theme, art, ReelGame(id = "", title = title, platformId = platformId, identityLinkRevision = 0L),
        motion = false, showCover = false, centered = true)
}

@Composable
private fun Prize(theme: Theme, art: GameArt, game: ReelGame, motion: Boolean,
    showCover: Boolean = true, centered: Boolean = false) = BoxWithConstraints(Modifier.fillMaxSize(),
    contentAlignment = if (centered) Alignment.Center else Alignment.BottomCenter) {
    val box = if (centered) Size(constraints.maxWidth * 0.90f, constraints.maxHeight * 0.90f)
        else Size(constraints.maxWidth * 0.86f, constraints.maxHeight * 0.94f)
    val media = remember(game.platformId) { PrizeShelf.of(game.platformId) }
    val fall = remember { Animatable(if (motion) -1f else 0f) }
    LaunchedEffect(Unit) { fall.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 320f)) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(game.id, showCover) {
        picture = if (showCover) art.cardOrEmpty(game.id, COVER_PX).picture else null
    }
    val measurer = rememberTextMeasurer()
    val ink = theme.ink(ColorRole.REEL_TEXT)
    val paper = theme.ink(ColorRole.REEL)
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    val title = ReelLabels.title(game.title)
    val disc = media.disc
    // As large as the tray allows, in the media's own shape; a disc half again larger, rising out of the tray, so the name
    // round its edge can be read at arm's length (Doug, 2026-11-03: "about 50% bigger ... the CD size in the shoot needs to
    // be bigger in general"; INV-774).
    val width = if (centered) minOf(box.width, box.height * media.aspect)
        else minOf(box.width, box.height * media.aspect) * (if (disc != null) DISC_GROWTH else 1f)
    val density = LocalDensity.current
    val wrapModifier = if (centered) Modifier.wrapContentSize(Alignment.Center)
        else Modifier.wrapContentSize(Alignment.BottomCenter, unbounded = true).padding(bottom = 4.dp)
    Box(wrapModifier
        .requiredSize(with(density) { width.toDp() }, with(density) { (width / media.aspect).toDp() })
        .graphicsLayer {
            translationY = fall.value * size.height * 1.3f
            rotationZ = if (centered) 0f else if (disc != null) fall.value * 200f else -4f
        }
        .clearAndSetSemantics { }) {
        Image(painterResource(media.image), contentDescription = null, Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            val cover = picture
            val label = media.label
            // No cover: the title printed in [area], as large as fits, on a cartridge's label or a disc's ring (INV-769).
            fun printTitle(area: Rect) {
                var style = TextStyle(color = ink, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                    fontSize = (area.height / 3.2f).toSp(), textAlign = TextAlign.Center)
                var printed = measurer.measure(title, style, TextOverflow.Ellipsis, maxLines = 3,
                    constraints = Constraints(maxWidth = (area.width * 0.9f).toInt()))
                // Smaller until it fits with every word whole, never broken mid-word.
                fun widest() = title.split(' ').maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width }
                while ((printed.size.height > area.height * 0.9f || widest() > area.width * 0.9f) && style.fontSize.value > 6f) {
                    style = style.copy(fontSize = style.fontSize * 0.85f)
                    printed = measurer.measure(title, style, TextOverflow.Ellipsis, maxLines = 3,
                        constraints = Constraints(maxWidth = (area.width * 0.9f).toInt()))
                }
                drawText(printed, topLeft = Offset(area.center.x - printed.size.width / 2f, area.center.y - printed.size.height / 2f))
            }
            val face = media.discFace()
            if (label != null) {
                val area = Rect(label.left * size.width, label.top * size.height, label.right * size.width, label.bottom * size.height)
                if (cover != null) {
                    clipRect(area.left, area.top, area.right, area.bottom) { drawCover(cover, area) }
                } else printTitle(area)
            } else if (disc != null && cover == null && face != null) {
                // Marked by hand like a blank CD-R (INV-775): a light face from the hub to the rim, the name in dark ink in
                // straight rows above and below the hub, as large as fits, shortened only when even small ink won't hold it.
                val centre = Offset(disc.cx * size.width, disc.cy * size.height)
                val edge = face.edge * size.width
                val hub = face.hub * size.width
                drawCircle(paper, radius = (edge + hub) / 2f, center = centre, style = Stroke(width = edge - hub))
                var style = TextStyle(color = ink, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
                    fontSize = (edge * 0.3f).toSp(), textAlign = TextAlign.Center)
                fun measure(text: String) = measurer.measure(text, style, maxLines = 1, softWrap = false)
                fun choices() = face.choices(measure("Ag").size.height / size.width)
                fun fit() = choices().firstNotNullOfOrNull { set ->
                    DiscFace.fit(title, set) { measure(it).size.width / size.width }?.let { it to set }
                }
                var fitted = fit()
                while (fitted == null && style.fontSize.toPx() > edge * 0.12f) {
                    style = style.copy(fontSize = style.fontSize * 0.9f)
                    fitted = fit()
                }
                val rows = fitted?.second ?: choices().last()
                val written = fitted?.first ?: run {
                    // Even small ink won't hold it: the rows filled word by word, the last ending in an ellipsis.
                    val words = title.split(' ').toMutableList()
                    rows.map { row ->
                        var line = ""
                        while (words.isNotEmpty() && measure((line + " " + words.first()).trim()).size.width <= row.width * size.width) {
                            line = (line + " " + words.removeAt(0)).trim()
                        }
                        line
                    }.toMutableList().also { all ->
                        if (words.isNotEmpty()) {
                            var last = all.last()
                            while (last.isNotEmpty() && measure("$last…").size.width > rows.last().width * size.width) last = last.dropLast(1)
                            all[all.lastIndex] = last.trimEnd() + "…"
                        }
                    }.filter { it.isNotEmpty() }
                }
                written.zip(rows).forEach { (line, row) ->
                    val printed = measure(line)
                    val y = centre.y + row.offset * size.width
                    drawText(printed, topLeft = Offset(centre.x - printed.size.width / 2f, y - printed.size.height / 2f))
                }
            } else if (disc != null && cover != null) {
                // The cover printed on the disc's label ring, the hub and the shining rim left bare.
                val centre = Offset(disc.cx * size.width, disc.cy * size.height)
                val outer = disc.outer * size.width
                val inner = disc.inner * size.width
                val ring = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addOval(Rect(centre, outer))
                    if (inner > 0f) addOval(Rect(centre, inner))
                }
                clipPath(ring) {
                    drawCover(cover, Rect(centre, outer))
                    drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.18f), Color.Transparent), centre, outer))
                }
            }
        }
    }
}

/** [cover] filling [area], cropped to its shape from the middle, as a printed label shows art. */
private fun DrawScope.drawCover(cover: ImageBitmap, area: Rect) {
    val scale = maxOf(area.width / cover.width, area.height / cover.height)
    val w = (area.width / scale).roundToInt().coerceIn(1, cover.width)
    val h = (area.height / scale).roundToInt().coerceIn(1, cover.height)
    drawImage(cover, srcOffset = IntOffset((cover.width - w) / 2, (cover.height - h) / 2), srcSize = IntSize(w, h),
        dstOffset = IntOffset(area.left.roundToInt(), area.top.roundToInt()),
        dstSize = IntSize(area.width.roundToInt(), area.height.roundToInt()), filterQuality = FilterQuality.Medium)
}

/** The plate under the handle, as a cabinet labels its handle. */
@Composable
private fun HandlePlate(theme: Theme) {
    val type = theme.typography(TypeRole.TITLE).copy(weight = 700)
    Box(Modifier.padding(top = 8.dp).width(60.dp).background(chrome(theme), RoundedCornerShape(6.dp)).padding(2.dp)
        .background(theme.ink(ColorRole.REEL), RoundedCornerShape(5.dp)).padding(vertical = 6.dp, horizontal = 2.dp)
        .clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        BasicText(stringResource(R.string.reel_handle_plate).uppercase(), style = TextStyle(color = theme.ink(ColorRole.CABINET),
            fontSize = theme.metric(MetricRole.CAPTION).sp * 0.8f, fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight),
            textAlign = TextAlign.Center))
    }
}

@StringRes
private fun reelName(reel: Reel): Int = when (reel) {
    Reel.Generation -> R.string.reel_generation
    Reel.Platform -> R.string.reel_platform
    Reel.Genre -> R.string.reel_genre
    Reel.Title -> R.string.reel_game
}
