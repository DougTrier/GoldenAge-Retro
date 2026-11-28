/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

private const val MAX_MARKER_BYTES = 16
private const val MAX_MARKER_NAME = 512
private const val MAX_MARKER_BATCH = 256
private const val STEAM_MARKER_SUFFIX = ".steam"

/** One installed-game export observation. A filename change cannot change its Steam identity. */
data class SteamMarker(val appId: Int, val observedTitle: String) {
    init {
        require(appId > 0)
        require(observedTitle.isNotBlank() && observedTitle.length <= MAX_MARKER_NAME)
    }
}

/** A presence-only batch. GameNative does not export an authoritative resync-completion marker. */
data class SteamMarkerBatch(val observed: List<SteamMarker>) {
    val absenceAuthoritative: Boolean = false
}

/** Parses public frontend export data; never reads GameNative databases or executes marker text. */
object SteamGameNativeExports {
    /** Null means rejected input, not a missing/uninstalled game or a successful empty import. */
    fun parse(basename: String, payload: ByteArray): SteamMarker? {
        val validName = basename.length <= MAX_MARKER_NAME && basename.endsWith(STEAM_MARKER_SUFFIX) &&
            basename.none { it == '/' || it == '\\' || it.isISOControl() }
        val validPayload = payload.isNotEmpty() && payload.size <= MAX_MARKER_BYTES &&
            payload.all { it >= '0'.code && it <= '9'.code } && payload.first() != '0'.code.toByte()
        if (!validName || !validPayload) return null
        val title = basename.removeSuffix(STEAM_MARKER_SUFFIX)
        val appId = payload.toString(Charsets.US_ASCII).toIntOrNull()
        return if (title.isNotBlank() && appId != null && appId > 0) SteamMarker(appId, title) else null
    }

    /** Bounded deterministic deduplication inside one provider instance; title equality is never an identity key. */
    fun batch(markers: List<SteamMarker>): SteamMarkerBatch {
        require(markers.size <= MAX_MARKER_BATCH) { "Steam marker batch exceeds admission bound" }
        val unique = markers.sortedWith(compareBy({ it.appId }, { it.observedTitle })).distinctBy { it.appId }
        return SteamMarkerBatch(unique)
    }
}

/** A Steam title executed locally through GameNative in one explicit Android profile. */
data class GameNativeSteamLocator(val appId: Int, val userSerial: Long) : GameProviderLocator {
    override val kind = GameProviderKind("steam")
    init {
        require(appId > 0)
        require(userSerial >= 0)
    }
}

/** Two typed public extras only; there is no container override or arbitrary executable request. */
class GameNativeSteamRequest internal constructor(val appId: Int, val userSerial: Long) {
    init {
        require(appId > 0)
        require(userSerial >= 0)
    }
    val packageName: String = "app.gamenative"
    val activityName: String = "app.gamenative.MainActivity"
    val action: String = "app.gamenative.LAUNCH_GAME"
    val integerExtras: Map<String, Int> = mapOf("app_id" to appId)
    val stringExtras: Map<String, String> = mapOf("game_source" to "STEAM")
}

/** A request description is not dispatch, stream start or gameplay qualification. */
object SteamGameNativeLaunch {
    /** Refuses unavailable, unsupported, unqualified or foreign targets before constructing any route. */
    fun describe(candidate: ProviderCandidate): GameNativeSteamRequest? {
        val locator = candidate.target.locator as? GameNativeSteamLocator
        val eligible = candidate.supported && candidate.qualified &&
            candidate.availability == ProviderAvailability.Ready
        val sameItem = locator != null && candidate.target.itemId == locator.appId.toString()
        return if (eligible && sameItem) GameNativeSteamRequest(locator.appId, locator.userSerial) else null
    }
}
