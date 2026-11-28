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
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class ThemeDetailsCommand(val source: String, val turn: Long, val choice: String)

/** Coherent root/choice response only; private game identities never enter the protocol snapshot. */
internal data class ThemeDetailsSnapshot(val root: ThemeContextSnapshot, val choices: List<ThemeDetailsChoice>,
    val selected: String?)

/** Source proof suspends outside peer admission; only a current root and peer may synchronously select afterward. */
internal class ThemeDetailsNavigation(private val scope: CoroutineScope,
    private val current: () -> ThemeContextSnapshot?, private val failed: () -> Unit,
    private val select: (ThemeContextSnapshot) -> Unit) {
    val offers = ThemeDetailsOffers()
    var selection by mutableStateOf<ThemeDetailsSelection?>(null)
        private set
    private var token: String? = null

    fun reset() { leave(); offers.reset() }
    fun leave() { selection = null; token = null }

    fun catalog(authorized: (() -> Unit) -> Boolean): CompletableFuture<ThemeDetailsSnapshot?> = queued { result ->
        val before = current() ?: return@queued null
        val chosen = selection
        val selected = token
        val usable = before.context == ThemeContext.DETAILS && chosen != null && selected != null && chosen.permitted()
        val choices = if (usable) listOf(ThemeDetailsChoice(checkNotNull(selected), checkNotNull(chosen).label))
            else offers.choices()
        var response: ThemeDetailsSnapshot? = null
        if (!result.isCancelled && current() == before) authorized {
            if (!result.isCancelled && current() == before) {
                response = ThemeDetailsSnapshot(before, choices, selected.takeIf { usable })
            }
        }
        response
    }

    fun request(command: ThemeDetailsCommand,
        authorized: (() -> Unit) -> Boolean): CompletableFuture<ThemeDetailsSnapshot?> = queued { result ->
        val before = current()?.takeIf { it.source == command.source && it.turn == command.turn }
            ?: return@queued null
        val same = before.context == ThemeContext.DETAILS && command.choice == token
        val chosen = if (same) selection?.takeIf { it.permitted() } else offers.select(command.choice)
        chosen?.let { commitChoice(result, before, command, it, authorized) }
    }

    /** No suspension while peer admission is held; the exact root/cancellation check surrounds that admission. */
    private fun commitChoice(result: CompletableFuture<ThemeDetailsSnapshot?>, before: ThemeContextSnapshot,
        command: ThemeDetailsCommand, chosen: ThemeDetailsSelection, authorized: (() -> Unit) -> Boolean): ThemeDetailsSnapshot? {
        if (!current(result, before)) return null
        var response: ThemeDetailsSnapshot? = null
        authorized {
            if (current(result, before)) {
                val same = before.context == ThemeContext.DETAILS && command.choice == token
                if (!same) { selection = chosen; token = command.choice; select(before) }
                current()?.let {
                    response = ThemeDetailsSnapshot(it, listOf(ThemeDetailsChoice(command.choice, chosen.label)), command.choice)
                }
            }
        }
        return response
    }

    private fun current(result: CompletableFuture<ThemeDetailsSnapshot?>, before: ThemeContextSnapshot): Boolean =
        !result.isCancelled && current() == before

    private fun queued(action: suspend (CompletableFuture<ThemeDetailsSnapshot?>) -> ThemeDetailsSnapshot?):
        CompletableFuture<ThemeDetailsSnapshot?> {
        val result = CompletableFuture<ThemeDetailsSnapshot?>()
        val job = scope.launch {
            try { result.complete(action(result)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: RuntimeException) { failed(); result.complete(null) }
        }
        result.whenComplete { _, _ -> if (result.isCancelled) job.cancel() }
        job.invokeOnCompletion { if (!result.isDone) result.complete(null) }
        return result
    }
}
