/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.ShellRouterState
import com.goldenageretro.theme.Theme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal val LocalHopPlayer = staticCompositionLocalOf<HopPlayer?> { null }

/** One owner for the in-app player. Never serialize a track path, live decoder or pending play command. */
internal class HopPlayer(val router: ShellRouterState) {
    var table by mutableStateOf<HopTurntable?>(null)
    var media by mutableStateOf<HopMediaSession?>(null)
    var kept by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var searchBox by mutableStateOf<Rect?>(null)
    var watch by mutableStateOf<WatchSelection?>(null)
    var played by mutableStateOf(false)
    val audible: Boolean get() = table?.let { it.motor && it.armMode == ArmMode.DOWN } == true

    fun minimize() {
        val deck = table
        kept = deck?.record != null && (played || deck.playbackRequested) && !deck.unloading
        expanded = false
        watch = null
    }

    fun stop() {
        kept = false
        played = false
        expanded = false
        watch = null
        table?.standDown()
        media?.setStopped()
        media?.setActive(false)
    }
}

/** The registered owner exists only while a deck is mounted. Older window disposal cannot clear a newer one. */
internal object HopHandoff {
    private val owner = AtomicReference<HopPlayer?>()
    private val externalReferenceBrowse = AtomicBoolean(false)
    fun attach(player: HopPlayer) { owner.set(player) }
    fun detach(player: HopPlayer) { owner.compareAndSet(player, null) }

    /**
     * Marks a validated Discovery/Time Machine external reference link launch (`INV-HOP-DISCOVER-002`) so single-screen
     * devices keep The Hop playing in the background across `ON_STOP` and return straight to the newspaper on Back.
     */
    fun beginExternalReferenceBrowse() { externalReferenceBrowse.set(true) }

    /** Clears the one-shot external reference browse flag on foreground return or game launch. */
    fun clearExternalReferenceBrowse() { externalReferenceBrowse.set(false) }

    /** True only while returning from a validated external Discovery reference browse (`INV-HOP-DISCOVER-002`). */
    fun shouldPreservePlaybackOnStop(): Boolean = externalReferenceBrowse.get()

    fun warpVolume(gain: Float): Float {
        val player = owner.get() ?: return gain
        if (!player.kept || !player.audible) return gain
        return minOf(gain * 0.18f, (player.table?.playerVolume ?: 1f) * 0.18f)
    }

    fun beforeGame() {
        externalReferenceBrowse.set(false)
        val player = owner.get() ?: return
        val table = player.table ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) player.stop()
        else Handler(Looper.getMainLooper()).post {
            if (owner.get() === player && player.table === table) player.stop()
        }
    }
}

@Composable
internal fun BindHopPlayer(player: HopPlayer, table: HopTurntable, media: HopMediaSession, visible: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, table, media, lifecycle) {
        player.table = table
        player.media = media
        HopHandoff.attach(player)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (player.kept && !HopHandoff.shouldPreservePlaybackOnStop()) player.stop()
                }
                Lifecycle.Event.ON_START -> HopHandoff.clearExternalReferenceBrowse()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            HopHandoff.detach(player)
            player.table = null
            player.media = null
            player.played = false
            player.kept = false
            player.watch = null
        }
    }
    androidx.compose.runtime.LaunchedEffect(visible) {
        if (visible) {
            player.kept = false
            player.expanded = false
        }
    }
    androidx.compose.runtime.LaunchedEffect(table.motor) {
        if (table.motor) player.played = true
    }
}

@Composable
internal fun HopHost(theme: Theme, router: ShellRouterState, player: HopPlayer) {
    // A loaded but never played disc also belongs to this visit. Keep its deck mounted without
    // starting playback or showing the mini player. A restored visit has no live deck to retain.
    if (router.hopOpen || player.kept || (router.hopVisit != null && player.table != null)) {
        HopPanel(theme, router.hopInitialTrack, router.hopInitialDeckMode, player, router.hopOpen) {
            player.minimize()
            router.hopOpen = false
            router.hopInitialTrack = null
            router.hopInitialDeckMode = null
        }
    }
    player.watch?.let { snapshot ->
        MusicWatchDialog(snapshot, onDismiss = { player.watch = null }) { focus ->
            if (router.hopOpen && player.watch === snapshot) {
                player.minimize()
                router.openMusicEdition(focus)
            }
        }
    }
    if (player.kept && router.overlayFlags().none { it }) {
        androidx.compose.runtime.key(router.page, router.overlayFlags(), router.section) {
            HopMiniPlayer(player, router)
        }
    }
}
