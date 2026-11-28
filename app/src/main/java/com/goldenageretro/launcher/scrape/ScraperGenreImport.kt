/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreRead
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreScope
import com.goldenageretro.persistence.SourceGenreWrite
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Why no genre import was attempted for one scrape; never a payload, title or credential (435). */
internal enum class ScraperGenreSkip {
    /** The user did not choose details, so no genre write is made. */
    DETAILS_NOT_CHOSEN,
    /** The old string lookup route: it carries no canonical preview and cannot authorize an import. */
    LEGACY_ROUTE,
    /** The source preference is off (the default) or not currently authorized. */
    DISABLED,
    /** No current scope: the game is not published at that link, or the source changed while preparing. */
    NOT_CURRENT,
    /** Source metadata is structurally unreadable; never presented as an empty observation. */
    UNREADABLE,
    /** The store could not be read while preparing; not the same as disabled. */
    UNAVAILABLE,
    /** The fetch named a different game than the one the scope was frozen for. */
    WRONG_GAME,
}

/**
 * The source scope frozen for one canonical preview before its fingerprint or network work (435). It is carried only
 * beside the offer it was made for, never inside the raw [ScrapedGame], and is never refreshed after the answer.
 */
internal sealed interface ScraperGenreScope {
    /** The facade's current scope at preparation time; the facade revalidates it again at write time. */
    data class Frozen(val scope: SourceGenreScope) : ScraperGenreScope
    /** No scope, and why; no import will be attempted for this offer. */
    data class None(val reason: ScraperGenreSkip) : ScraperGenreScope
}

/**
 * What a scrape's genre import came to, independent of its media outcome. Only [Durable] means the genres are stored;
 * every other case says nothing was stored by this scrape.
 */
internal sealed interface ScraperGenreOutcome {
    /** The facade's post-commit acknowledgment, or the exact retained receipt of this same command. */
    data class Durable(val revision: Long) : ScraperGenreOutcome
    /** The facade's own refusal: absent, invalid, unmapped, stale, conflicting, unauthorized or unreadable. */
    data class Refused(val reason: SourceGenreWrite.Reason) : ScraperGenreOutcome
    /** No write was attempted. */
    data class NotAttempted(val reason: ScraperGenreSkip) : ScraperGenreOutcome
    /** The store failed and this command's receipt could not prove it was kept. */
    data object Unavailable : ScraperGenreOutcome
}

/** One immutable import command: the frozen scope, one operation ID, the lookup's observation and its time. */
internal class ScraperGenreCommand internal constructor(internal val request: SourceGenreRequest) {
    override fun toString() = "ScraperGenreCommand"
}

/**
 * Scraped genres into the accepted source facade (baselines 434/435; INV-47/48/89–96/152/157/159/166/332). [prepare]
 * freezes the facade's scope for a canonical preview before any fingerprint or request; [import] writes only that
 * scope's lookup observation, once, under one operation ID. A failed or lost reply is inspected read-only for exactly
 * the same command, never rebuilt with a new ID, scope or time. Source metadata is neither vault nor network authority:
 * the actual request is still admitted by [ScraperLogin.request]. Nothing here enables the source preference.
 * Cancellation always propagates; storage failures become typed unavailable outcomes, never success or empty genres.
 * Each generic catch is an explicit typed boundary (Root C1): it checks for cancellation before yielding an unavailable
 * outcome or beginning receipt inspection, so a cancellation arriving with another failure is never swallowed.
 *
 * [write] is the one facade write, defaulting directly to [SourceGameGenres.set]; a test may wrap that real write to
 * lose its reply after commit. It is not a second writer or state owner.
 */
internal class ScraperGenreImport(facade: () -> SourceGameGenres, private val clock: () -> Long = System::currentTimeMillis,
    private val write: suspend SourceGameGenres.(SourceGenreRequest) -> SourceGenreWrite = { set(it) }) {
    private val source by lazy(facade)

    /**
     * The scope for [gameId] at [identityLinkRevision], read now. Unreadable metadata, an off preference, a game that is
     * not current and a store failure stay distinct; none falls back to a newer scope later.
     */
    suspend fun prepare(gameId: UUID, identityLinkRevision: Long): ScraperGenreScope = try {
        when (val current = source.read(gameId, identityLinkRevision)) {
            SourceGenreRead.Unreadable -> ScraperGenreScope.None(ScraperGenreSkip.UNREADABLE)
            is SourceGenreRead.Ready -> if (!current.state.authorized) ScraperGenreScope.None(ScraperGenreSkip.DISABLED)
                else source.scope(gameId, identityLinkRevision)?.let { ScraperGenreScope.Frozen(it) }
                    ?: ScraperGenreScope.None(ScraperGenreSkip.NOT_CURRENT)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The core's storage and structural exceptions are not app-visible types; the case stays typed, not empty.
        currentCoroutineContext().ensureActive()
        ScraperGenreScope.None(ScraperGenreSkip.UNAVAILABLE)
    }

    /**
     * Whether a scrape of [gameId] would add genres it lacks (INV-777): the source preference on and authorized, and no
     * current observation for the game at [identityLinkRevision]. False when the store is unreadable or unavailable, so a
     * run never spends a request on an unknown state.
     */
    suspend fun lacksGenres(gameId: UUID, identityLinkRevision: Long): Boolean = try {
        val current = source.read(gameId, identityLinkRevision)
        current is SourceGenreRead.Ready && current.state.authorized && current.observation == null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

    /**
     * The command for [offer] when it may import at all: details chosen, a frozen scope, and that scope's own game
     * [gameId]. Null with the reason otherwise. The observation is the lookup's own, unchanged.
     */
    fun command(offer: ScrapeLookup.Found, gameId: String, details: Boolean): Pair<ScraperGenreCommand?, ScraperGenreSkip?> {
        if (!details) return null to ScraperGenreSkip.DETAILS_NOT_CHOSEN
        val frozen = when (val scope = offer.genreScope) {
            is ScraperGenreScope.Frozen -> scope.scope
            is ScraperGenreScope.None -> return null to scope.reason
        }
        if (frozen.gameId.toString() != gameId) return null to ScraperGenreSkip.WRONG_GAME
        return ScraperGenreCommand(SourceGenreRequest(frozen, UUID.randomUUID(), offer.game.genres, clock())) to null
    }

    /** [command] for [offer] and imported, or why not. */
    suspend fun import(offer: ScrapeLookup.Found, gameId: String, details: Boolean): ScraperGenreOutcome {
        val (command, skipped) = command(offer, gameId, details)
        return if (command == null) ScraperGenreOutcome.NotAttempted(checkNotNull(skipped)) else import(command)
    }

    /** One attempt of exactly [command]; a repeat of the same command is the facade's historical answer, not a new write. */
    suspend fun import(command: ScraperGenreCommand): ScraperGenreOutcome {
        currentCoroutineContext().ensureActive()
        val written = try {
            source.write(command.request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return inspect(command)
        }
        return when (written) {
            is SourceGenreWrite.Durable -> ScraperGenreOutcome.Durable(written.revision)
            is SourceGenreWrite.Refused -> ScraperGenreOutcome.Refused(written.reason)
        }
    }

    /**
     * Read-only receipt of exactly [command] after a failed or lost reply: its own acknowledged revision, or
     * [ScraperGenreOutcome.Unavailable]. It grants no current source or fetch authority and never writes.
     */
    private suspend fun inspect(command: ScraperGenreCommand): ScraperGenreOutcome = try {
        source.receipt(command.request)?.let { ScraperGenreOutcome.Durable(it.revision) } ?: ScraperGenreOutcome.Unavailable
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        ScraperGenreOutcome.Unavailable
    }

    companion object {
        /** The process-shared ordinary store, opened on first use (off Main, inside a scrape) and never closed here. */
        fun open(context: Context): ScraperGenreImport {
            val app = context.applicationContext
            return ScraperGenreImport({ ProviderStore.open(app, STORE).sourceGenres() })
        }

        private const val STORE = "goldenage-retro.db"
    }
}
