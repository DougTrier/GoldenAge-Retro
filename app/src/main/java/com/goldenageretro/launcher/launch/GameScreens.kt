/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementResolver
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.GameScreenPlacement
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.persistence.GameScreenOrders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The screen a game is sent to on two screens (IMP-05.02; LIVE-SWAP-INTERFACES-551 §6.3, INV-77): the confirmed
 * arrangement's games screen, or its library screen when the game's own order is swapped. It reads only: the saved
 * arrangement for these screens and the game's order, then the resolver and [GameScreenPlacement]. Null, which keeps
 * the caller's screen as before, when there are not exactly two usable screens, nothing is saved for them, the screens
 * are not settled, or anything cannot be read: a read failure never moves a game or blocks its start.
 */
internal object GameScreens {
    /** Systems whose games show two views; their emulator needs the other screen able to hold the second one. */
    private val TWO_VIEW_SYSTEMS = setOf("nintendo-ds", "nintendo-3ds")

    suspend fun forGame(context: Context, orders: GameScreenOrders, gameId: String, system: String): Int? =
        withContext(Dispatchers.IO) {
            try {
                val observation = AndroidCapabilityObserver(context).observe()
                val usable = UsableSurfaces.usable(observation)
                if (usable.size < 2) return@withContext null
                val pair = activePair(context, usable) ?: return@withContext null
                val ids = pair.map { it.sessionId }
                // A two-view game starts where its second view can appear (Doug's call 16c, LIVE-SWAP-INTERFACES-551
                // §6.2): on the screen whose partner can show it. When only one screen qualifies it wins over the
                // arrangement; when both or neither do, the arrangement decides.
                val dualView = if (system in TWO_VIEW_SYSTEMS) {
                    ids.filter { id -> presentable(context, ids.single { it != id }) }.singleOrNull()
                } else null
                if (dualView != null) return@withContext dualView
                val digest = DisplayArrangements.configurationDigest(
                    Arrangement.configurationKey(pair.map(DisplaySignature::of)))
                val saved = DisplayArrangements.open(context).read(digest) ?: return@withContext null
                val arrangement = ArrangementCodec.decode(saved.encoded) ?: return@withContext null
                val resolution = ArrangementResolver.resolve(observation, listOf(arrangement), gameplayActive = false)
                // A game with no order row is not swapped; only a stored "swapped" moves it to the library's screen.
                val swapped = try { orders.read(gameId).swapped } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { false }
                GameScreenPlacement.gamesDisplay(resolution, swapped)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    /**
     * The arrangement's games screen for no game in particular (the capture control's other screen, baseline 616), or
     * null when fewer than two usable screens exist, nothing is saved, or anything cannot be read.
     */
    suspend fun arranged(context: Context): Int? = withContext(Dispatchers.IO) {
        try {
            val observation = AndroidCapabilityObserver(context).observe()
            val usable = UsableSurfaces.usable(observation)
            if (usable.size < 2) return@withContext null
            val pair = activePair(context, usable) ?: return@withContext null
            val digest = DisplayArrangements.configurationDigest(Arrangement.configurationKey(pair.map(DisplaySignature::of)))
            val saved = DisplayArrangements.open(context).read(digest) ?: return@withContext null
            val arrangement = ArrangementCodec.decode(saved.encoded) ?: return@withContext null
            GameScreenPlacement.gamesDisplay(ArrangementResolver.resolve(observation, listOf(arrangement), gameplayActive = false),
                swapped = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Returns the two usable displays directly when 2 exist, or the saved/presentable primary pair when 3+ exist. */
    private suspend fun activePair(
        context: Context,
        usable: List<com.goldenageretro.hardware.DisplayObservation>,
    ): List<com.goldenageretro.hardware.DisplayObservation>? {
        if (usable.size == 2) return usable
        val store = DisplayArrangements.open(context)
        for (i in usable.indices) {
            for (j in i + 1 until usable.size) {
                val candidate = listOf(usable[i], usable[j])
                val digest = DisplayArrangements.configurationDigest(
                    Arrangement.configurationKey(candidate.map(DisplaySignature::of)),
                )
                if (store.read(digest) != null) return candidate
            }
        }
        return null
    }

    /**
     * Whether an app may show a second view on [displayId]: the built-in default screen, or one Android marks for
     * presentations (the same reading the companion uses, baseline 406).
     */
    private fun presentable(context: Context, displayId: Int): Boolean {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId) ?: return false
        return display.isValid && display.state != Display.STATE_OFF &&
            (display.displayId == Display.DEFAULT_DISPLAY || display.flags and Display.FLAG_PRESENTATION != 0)
    }
}
