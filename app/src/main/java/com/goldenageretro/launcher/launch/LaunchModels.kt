/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Intent
import com.goldenageretro.persistence.LaunchSource

/** What happened to one press. Only [Sent] reached an emulator, and it means sent, never "playing" (INV-18). */
internal sealed interface LaunchOutcome {
    /**
     * Android accepted the start. [returnRecorded] false means the journal did not acknowledge the dispatch, so the
     * return from this game may not be restored; the emulator did not refuse anything (baseline 249).
     */
    data class Sent(val emulator: String, val returnRecorded: Boolean = true) : LaunchOutcome

    /**
     * [format] is the file type no offered emulator can open, for [Reason.UnsupportedFormat] only (baseline 498).
     * [emulator] names the emulator; for [Reason.CoreMissing], the RetroArch builds and cores not installed.
     */
    data class Refused(
        val reason: Reason,
        val emulator: String? = null,
        val format: String? = null,
        val platformProblem: PlatformLaunchProblem? = null,
    ) : LaunchOutcome

    /** No game was sent or journal prepared; the exact current chooser must receive a new explicit confirmation. */
    data class NeedsChoice(val choices: RouteChoices) : LaunchOutcome

    /** Another launch is already being sent; this press does nothing (INV-11 to INV-17). */
    data object Busy : LaunchOutcome

    enum class Reason {
        NoEmulator, NotInLibrary, FolderUnavailable, EmulatorRefused, NeedsDeviceStorage, NeedsTitleFolder,
        NeedsPs3Folder, NeedsPandaLibrary, NeedsConvertedJava, NeedsEmulatorPackage, NeedsSymbianLaunchFile,
        NeedsJavaJar,
        CoreMissing, CoreUnknown, Unavailable, UnsupportedFormat, TimedOut, FileMissing, Incomplete, NeedsNativeTarget,
        GraphicsPaused, BiosMissing, Encrypted,
        /** The game's network share does not answer and no copy is kept (INV-830). */
        ShareAway,
    }
}

internal sealed interface OptionsOutcome {
    data class Ready(val choices: RouteChoices) : OptionsOutcome {
        val options: List<RouteOption> get() = choices.options
    }

    data object Unavailable : OptionsOutcome
}

/** One emulator a game can be played with: its route, installed name, and whether it is the game's current one. */
internal data class RouteOption(
    val routeId: String,
    val label: String,
    val current: Boolean,
    val fingerprint: String? = null,
    val recommended: Boolean = false,
    val packageName: String = routeId,
)

/** A game to launch: its stable identity and system, captured when it was chosen. */
internal data class LaunchTarget(val gameId: String, val platformId: String)

/** Verified installation identity and route fingerprint bound to a launch option. */
internal data class RouteProof(
    val identity: String,
    val fingerprint: String,
    val corePath: String?,
    val mappingDigest: String? = null,
)

/** Combined route proof and RetroArch core presence inspection result. */
internal data class RouteInspection(val proof: RouteProof?, val core: CorePresence? = null)

/** How long after the first send the RetroArch request repeats: RetroArch closes within a second on Odin. */
internal const val RETROARCH_REPEAT_MS = 2_000L

/** Getting a game ready from press to send never takes longer (DOC-22.03, DOC-23.05; baseline 503, INV-419). */
internal const val PREPARATION_BUDGET_MS = 15_000L

/** How long a network share has to answer before Play treats it as away (INV-830). */
internal const val SHARE_ANSWER_MS = 4_000L

/** A preparation that ends the press with [outcome]. */
internal fun stop(outcome: LaunchOutcome): LaunchPreparation = LaunchPreparation.Stopped(outcome)

/** What [GameLauncher]'s preparation came to: the press stops with [Stopped.outcome], or sends what is [Ready]. */
internal sealed interface LaunchPreparation {
    class Stopped(val outcome: LaunchOutcome) : LaunchPreparation

    /** The checked game, its route and the request to send, all read within the press's deadline. */
    class Ready(
        val system: String,
        val source: LaunchSource,
        val ready: LaunchSource.Ready,
        val choices: RouteChoices,
        val option: RouteOption,
        val fingerprint: String,
        val route: EmulatorRoute,
        val name: String,
        val version: String,
        val outgoingIntent: Intent,
        /** The kept copy sent in the original's place, or null for the original's own document. */
        val keptCopy: Pair<String, String>? = null,
        /** Whether the kept copy was needed because the original is away (so no original can stand in). */
        val copyNeeded: Boolean = false,
        /** Exact original/native byte match, revalidated before final dispatch. */
        val convertedJava: ConvertedJavaGames.Target? = null,
    ) : LaunchPreparation
}
