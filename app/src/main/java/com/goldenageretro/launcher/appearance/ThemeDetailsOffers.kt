/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException

/** Native presentation only; neither a LibraryGamePreview nor a label proves source access. */
internal data class ThemeDetailsCandidate(val game: LibraryGamePreview, val label: String) {
    fun allowed(): Boolean = label.isNotBlank() && label.length <= 256 && !game.unavailable &&
        game.hidden != true && game.hasCurrentLocalSource &&
        game.providerKinds.none { it == GameProviderKind.ANDROID || it == GameProviderKind.APP_SHORTCUT }
}

/** Only these two fields may become browser choice metadata; the native game identity stays private. */
internal data class ThemeDetailsChoice(val choice: String, val label: String)

/** The selected native value retains its live source proof, independently of its former offer composition. */
internal class ThemeDetailsSelection internal constructor(val game: LibraryGamePreview, val label: String,
    proof: suspend () -> Boolean) {
    private class Proof(val check: suspend () -> Boolean)
    private val current = AtomicReference(Proof(proof))

    suspend fun permitted(): Boolean {
        val before = current.get()
        return detailsProof(before.check) && current.get() === before
    }

    /** Only native Ready/stamp certification renews this selected value; every publication has a new identity. */
    fun certify(proof: suspend () -> Boolean) { current.set(Proof(proof)) }
    fun withhold() { current.set(Proof { false }) }
}

/** One bounded native producer; no file, launch, persistence, root-session or HTTP authority lives here. */
internal class ThemeDetailsOffers {
    private data class Entry(val token: String, val candidate: ThemeDetailsCandidate)
    private data class State(val owner: Any?, val entries: List<Entry>, val proof: (suspend () -> Boolean)?)
    private val state = AtomicReference(State(null, emptyList(), null))

    @Synchronized fun reset() { state.set(State(null, emptyList(), null)) }

    @Synchronized fun producer(): Producer {
        val owner = Any()
        state.set(State(owner, emptyList(), null))
        return Producer(owner)
    }

    suspend fun choices(): List<ThemeDetailsChoice> = checked(state.get())?.entries.orEmpty().map {
        ThemeDetailsChoice(it.token, it.candidate.label)
    }

    suspend fun select(token: String): ThemeDetailsSelection? {
        val before = state.get()
        val entry = before.entries.firstOrNull { it.token == token } ?: return null
        return checked(before)?.let {
            ThemeDetailsSelection(entry.candidate.game, entry.candidate.label, checkNotNull(it.proof))
        }
    }

    private suspend fun checked(before: State): State? {
        val proof = before.proof ?: return null
        val permitted = detailsProof(proof)
        return before.takeIf { state.get() === before && permitted }
    }

    private @Synchronized fun publish(owner: Any, candidates: List<ThemeDetailsCandidate>,
        proof: suspend () -> Boolean) {
        if (state.get().owner !== owner) return
        val safe = candidates.size <= MAX_CHOICES && candidates.map { it.game.gameId }.distinct().size == candidates.size &&
            candidates.all(ThemeDetailsCandidate::allowed)
        val entries = if (!safe) emptyList() else candidates.map {
            Entry(UUID.randomUUID().toString().replace("-", ""),
                it.copy(game = it.game.copy(providerKinds = it.game.providerKinds.toList())))
        }
        state.set(State(owner, entries, proof.takeIf { safe }))
    }

    private @Synchronized fun retire(owner: Any) {
        if (state.get().owner === owner) state.set(State(null, emptyList(), null))
    }

    /** Old publishers and old disposal cannot affect a successor, even when it offers the same game. */
    inner class Producer internal constructor(private val owner: Any) : AutoCloseable {
        fun publish(candidates: List<ThemeDetailsCandidate>, proof: suspend () -> Boolean) {
            this@ThemeDetailsOffers.publish(owner, candidates, proof)
        }
        override fun close() { retire(owner) }
    }

    private companion object {
        const val MAX_CHOICES = 40
    }
}

/** Cancellation is not a source refusal; all other failed proofs deny without returning private metadata. */
private suspend fun detailsProof(proof: suspend () -> Boolean): Boolean = try { proof() }
    catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
