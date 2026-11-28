/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.goldenageretro.launcher.Page
import com.goldenageretro.theme.ThemeElement

/** Selection only: this type cannot express a launcher action, key, coordinate, path or Intent. */
internal enum class ThemeContext(val key: String, val page: Page, val section: String) {
    CONTROLS("controls", Page.SETTINGS, "appearance"), LIBRARY("library", Page.LIBRARY, ""),
    DETAILS("details", Page.SETTINGS, "appearance")
}

internal data class ThemeContextSnapshot(val source: String, val turn: Long, val context: ThemeContext,
    val companion: ThemeCompanionScene = ThemeCompanionScene.DEFAULT, val companionAvailable: Boolean = false,
    val element: ThemeElement = ThemeElement.PRIMARY_BUTTON)
internal data class ThemeContextCommand(val source: String, val turn: Long, val context: ThemeContext)
internal data class ThemeElementCommand(val source: String, val turn: Long, val element: ThemeElement)

/** One native root's UI scope, never retained across session Stop, recreation or root replacement. */
internal class ThemeContextHost(private val scope: CoroutineScope, private val live: () -> Boolean,
    val rootIdentity: Any? = null, private val select: (ThemeContext) -> Unit) {
    val libraryPrivacy = ThemeViewPrivacy()
    private val state = AtomicReference<ThemeContextSnapshot?>(null)
    val companionPreview = ThemeCompanionPreview(state::get, state::set)
    val detailsPreview = ThemeDetailsNavigation(scope, ::snapshot, failed = {
        retire(); ComputerThemeEditor.stop()
    }) { before -> change(before, ThemeContext.DETAILS) }
    var previewElement by mutableStateOf(ThemeElement.PRIMARY_BUTTON)
        private set
    var retained by mutableStateOf(false)
        private set

    fun activate() {
        retained = false
        detailsPreview.reset()
        previewElement = ThemeElement.PRIMARY_BUTTON
        companionPreview.reset()
        state.set(ThemeContextSnapshot(UUID.randomUUID().toString().replace("-", ""), 0, ThemeContext.CONTROLS))
    }

    fun retire() {
        state.set(null); companionPreview.reset(); detailsPreview.reset()
        previewElement = ThemeElement.PRIMARY_BUTTON; retained = false
    }
    fun invalidate() { state.get()?.let { state.set(it.copy(turn = it.turn + 1)) } }
    fun snapshot(): ThemeContextSnapshot? = state.get().takeIf { live() }
    fun keepOnDispose(): Boolean = retained && snapshot()?.context == ThemeContext.LIBRARY
    fun recordsLibrary(context: ThemeContext?): Boolean = retained && context == ThemeContext.LIBRARY &&
        snapshot()?.context == ThemeContext.LIBRARY

    /** Native navigation also advances the turn; a delayed PC request cannot redirect the newer screen. */
    fun observe(context: ThemeContext?) {
        val before = state.get() ?: return
        if (before.context == ThemeContext.DETAILS && context == ThemeContext.CONTROLS && detailsPreview.selection != null) return
        if (context == null) { retire(); ComputerThemeEditor.stop() }
        else if (before.context != context) {
            ThemeViewSources.registry.retire(ScreenScope.MAIN)
            detailsPreview.leave()
            state.set(before.copy(turn = before.turn + 1, context = context))
        }
    }

    fun request(command: ThemeContextCommand,
        authorized: (() -> Unit) -> Boolean): CompletableFuture<ThemeContextSnapshot?> =
        requestThemeSelection(scope) { result ->
            if (command.context == ThemeContext.DETAILS) { result.complete(null); return@requestThemeSelection }
            selectCurrent(command.source, command.turn, result, authorized) { before ->
                if (before.context != command.context) change(before, command.context)
                true
            }
        }

    fun request(command: ThemeCompanionCommand,
        authorized: (() -> Unit) -> Boolean): CompletableFuture<ThemeContextSnapshot?> =
        requestThemeSelection(scope) { result ->
            selectCurrent(command.source, command.turn, result, authorized) { before ->
                companionPreview.select(before, command.scene)
            }
        }

    fun request(command: ThemeElementCommand,
        authorized: (() -> Unit) -> Boolean): CompletableFuture<ThemeContextSnapshot?> =
        requestThemeSelection(scope) { result ->
            selectCurrent(command.source, command.turn, result, authorized) { before ->
                if (before.context != ThemeContext.CONTROLS || before.element != command.element) {
                    ThemeViewSources.registry.retire(ScreenScope.MAIN)
                    previewElement = command.element
                    change(before.copy(element = command.element), ThemeContext.CONTROLS)
                }
                true
            }
        }

    private fun selectCurrent(source: String, turn: Long, result: CompletableFuture<ThemeContextSnapshot?>,
        authorized: (() -> Unit) -> Boolean, selection: (ThemeContextSnapshot) -> Boolean) {
        try {
            val before = snapshot()
            val matches = before != null && before.source == source && before.turn == turn
            var accepted = false
            if (!result.isCancelled && matches && authorized {
                accepted = selection(checkNotNull(before))
            }) {
                result.complete(snapshot().takeIf { accepted })
            } else result.complete(null)
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: RuntimeException) { retire(); ComputerThemeEditor.stop(); result.complete(null) }
    }

    /** The session guard holds peer admission only across this synchronous native state selection. */
    private fun change(before: ThemeContextSnapshot, context: ThemeContext) {
        ThemeViewSources.registry.retire(ScreenScope.MAIN)
        if (context != ThemeContext.DETAILS) detailsPreview.leave()
        retained = true
        state.set(before.copy(turn = before.turn + 1, context = context))
        select(context)
    }
}

/** The same bounded native queue/cancellation path for both fixed scene-command families. */
private fun requestThemeSelection(scope: CoroutineScope,
    selection: (CompletableFuture<ThemeContextSnapshot?>) -> Unit): CompletableFuture<ThemeContextSnapshot?> {
    val result = CompletableFuture<ThemeContextSnapshot?>()
    val job = scope.launch { selection(result) }
    result.whenComplete { _, _ -> if (result.isCancelled) job.cancel() }
    job.invokeOnCompletion { if (!result.isDone) result.complete(null) }
    return result
}

/** One exact root registration; identity cannot revive when the same host is registered a second time. */
internal class ThemeContextRegistration(val host: ThemeContextHost) {
    val wallPrivacy = ThemeViewPrivacy()
}

/** Registry membership is native identity, not peer authorization. Every route checks both. */
internal class ThemeContextRegistry {
    private val root = AtomicReference<ThemeContextRegistration?>(null)
    private val published = MutableStateFlow<ThemeContextRegistration?>(null)
    val registrations = published.asStateFlow()

    fun register(next: ThemeContextHost): AutoCloseable {
        val registration = ThemeContextRegistration(next)
        root.getAndSet(registration)?.host?.takeIf { it !== next }?.retire()
        next.activate()
        published.value = registration
        return AutoCloseable {
            if (root.compareAndSet(registration, null)) { next.retire(); published.value = null }
        }
    }
    fun current(): ThemeContextHost? = root.get()?.host?.takeIf { it.snapshot() != null }
    fun owns(candidate: ThemeContextHost): Boolean = root.get()?.host === candidate && candidate.snapshot() != null
    fun registered(candidate: ThemeContextRegistration): Boolean = root.get() === candidate
    fun owns(candidate: ThemeContextRegistration): Boolean = registered(candidate) && candidate.host.snapshot() != null
}

internal object ThemeContexts { val registry = ThemeContextRegistry() }
