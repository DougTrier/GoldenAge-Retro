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
        listOf("atari-2600", "atari-7800", "nes", "famicom-disk", "master-system", "sg-1000",
            "gameboy", "gameboy-color",
            "game-gear").forEach { put(it, R.string.reel_gen_8bit) }
        listOf("super-nintendo", "mega-drive", "pc-engine", "pc-engine-cd", "sega-cd", "atari-lynx", "neo-geo-pocket",
            "neo-geo-pocket-color", "wonderswan", "wonderswan-color").forEach { put(it, R.string.reel_gen_16bit) }
        listOf("playstation", "saturn", "nintendo-64", "sega-32x", "atari-jaguar", "virtual-boy", "gameboy-advance")
            .forEach { put(it, R.string.reel_gen_32bit) }
        listOf("dreamcast", "playstation-2", "gamecube", "nintendo-ds", "psp")
            .forEach { put(it, R.string.reel_gen_128bit) }
        listOf("wii", "nintendo-3ds", "ps-vita", "switch").forEach { put(it, R.string.reel_gen_modern) }
        put("arcade", R.string.reel_gen_arcade)
        put("dos", R.string.reel_gen_pc)
    }

    @StringRes fun of(platformId: String): Int = BY_SYSTEM[SearchLibrary.canonicalSystem(platformId)] ?:
        R.string.reel_gen_other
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
 * play; within a system its games come up in a shuffled order, none twice before all have come up. Doug: "I spun it
 * like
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

/**
 * What a landed spin shows on each reel, as a person reads it (INV-572): the system's name and the game's clean
 * title.
 */
internal object ReelLabels {
    /** "Nintendo 3DS", never the internal key ("nintendo-3ds"). */
    fun platform(platformId: String): String = SearchLibrary.systemName(platformId)

    /** "Rayman 3D", never the file name ("Rayman 3D (Europe).3ds"). */
    fun title(title: String): String = GameTitles.split(title).first.ifBlank { title }

    /** The name a platform badge carries: the short name players use ("SNES", "Genesis"), else the first full name. */
    fun shortPlatform(platformId: String): String =
        SHORT_NAMES[SearchLibrary.canonicalSystem(platformId)] ?:
            SearchLibrary.systemName(platformId).substringBefore(" / ")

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
        Decade.Seventies to listOf(R.drawable.era_70s_01, R.drawable.era_70s_02, R.drawable.era_70s_03,
            R.drawable.era_70s_04, R.drawable.era_70s_05, R.drawable.era_70s_06, R.drawable.era_70s_07,
                R.drawable.era_70s_08, R.drawable.era_70s_09, R.drawable.era_70s_10, R.drawable.era_70s_11,
                    R.drawable.era_70s_12, R.drawable.era_70s_13, R.drawable.era_70s_14, R.drawable.era_70s_15,
                        R.drawable.era_70s_16, R.drawable.era_70s_17, R.drawable.era_70s_18),
        Decade.Eighties to listOf(R.drawable.era_80s_01, R.drawable.era_80s_02, R.drawable.era_80s_03,
            R.drawable.era_80s_04, R.drawable.era_80s_05, R.drawable.era_80s_06, R.drawable.era_80s_07,
                R.drawable.era_80s_08, R.drawable.era_80s_09, R.drawable.era_80s_10, R.drawable.era_80s_11,
                    R.drawable.era_80s_12, R.drawable.era_80s_13, R.drawable.era_80s_14, R.drawable.era_80s_15,
                        R.drawable.era_80s_16, R.drawable.era_80s_17, R.drawable.era_80s_18),
        Decade.Nineties to listOf(R.drawable.era_90s_01, R.drawable.era_90s_02, R.drawable.era_90s_03,
            R.drawable.era_90s_04, R.drawable.era_90s_05, R.drawable.era_90s_06, R.drawable.era_90s_07,
                R.drawable.era_90s_08, R.drawable.era_90s_09, R.drawable.era_90s_10, R.drawable.era_90s_11,
                    R.drawable.era_90s_12, R.drawable.era_90s_13, R.drawable.era_90s_14, R.drawable.era_90s_15,
                        R.drawable.era_90s_16, R.drawable.era_90s_17, R.drawable.era_90s_18),
        Decade.Noughties to listOf(R.drawable.era_00s_01, R.drawable.era_00s_02, R.drawable.era_00s_03,
            R.drawable.era_00s_04, R.drawable.era_00s_05, R.drawable.era_00s_06, R.drawable.era_00s_07,
                R.drawable.era_00s_08, R.drawable.era_00s_09, R.drawable.era_00s_10, R.drawable.era_00s_11,
                    R.drawable.era_00s_12, R.drawable.era_00s_13, R.drawable.era_00s_14, R.drawable.era_00s_15,
                        R.drawable.era_00s_16, R.drawable.era_00s_17, R.drawable.era_00s_18)
    )

    fun row(decade: Decade, index: Int): String = "$MARK${decade.key}:$index"

    /** The sprite a filler row names, or null for a real value. */
    fun sprite(row: String): Pair<Decade, Int>? {
        if (row.isEmpty() || row[0] != MARK) return null
        val decade = Decade.entries.firstOrNull { row.startsWith("$MARK${it.key}:") } ?: return null
        return decade to (row.substringAfter(':').toIntOrNull() ?: return null)
    }

    /**
     * [count] rows to roll past after [after], from every decade, never the same twice in a row nor ending on
     * [before].
     */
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
        return ReelStrip.forSpin(below, now, passing(count, after = now, before = under, random = random) + under,
            result, over)
    }

    /**
     * The sprite drawn for strip row [index] in place of a center-only value: the center row alone carries meaning,
     * so a
     * value like "Unknown genre" never shows above or below it, or rolling past (Doug, 2026-11-03; INV-766).
     * Neighbouring
     * rows get different sprites.
     */
    fun standIn(index: Int): String =
        row(Decade.entries[Math.floorMod(index, Decade.entries.size)], Math.floorMod(index * 5, PER_DECADE))
}

/**
 * The machine's rules apart from its drawing (Doug, October 15, 2026): a spin only chooses, so people can spin as often
 * as they like; nothing launches until Play, and Play takes only a game that has landed. Every spin is a fresh pick
 * from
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
internal val REEL_STOPS_MS = intArrayOf(1100, 1450, 1800, 2200)
internal const val PASSING_PER_SECOND = 14
internal const val KICK_MS = 120
internal const val KICK_ROWS = 0.22f
internal const val OVERSHOOT_ROWS = 0.18f

/** Past this many lines at the body size a reel row takes the caption size, up to [LONG_LINES] lines. */
internal const val BODY_LINES = 2
internal const val LONG_LINES = 3
internal const val LAYOUT_CACHE = 160
/** The width the Game reel's cover is read at: sharp at the drum's size on these screens. */
internal const val COVER_PX = 360
/** How much larger a disc prize is drawn than its tray, so its name reads (INV-774). */
internal const val DISC_GROWTH = 1.5f

/** The handle's travel as a share of its height, and how far down a drag must go to pull it. */
internal const val HANDLE_TRAVEL = 0.55f
internal const val HANDLE_PULLS_AT = 0.45f

/**
 * The belly glass shows when the window is at least this tall; the button deck stands beside the reels from this
 * width.
 */
internal val BELLY_HEIGHT = 370.dp
internal val DECK_WIDTH = 600.dp
internal val SIDE_PANEL_WIDTH = 760.dp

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
