/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import com.goldenageretro.persistence.LibraryProjectionQueries.sum
import com.goldenageretro.persistence.LibraryProjectionQueries.uuid
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Published counts, not current access or launch authority. User edits retain their independent revisions. */
internal data class LibraryPublishedSnapshot(val storeGeneration: UUID, val buildId: UUID,
    val headRevision: Long, val projectionVersion: Long, val all: LibraryProjectionCountRow,
    val reviewObservations: Long, val completeScope: Boolean, val needsReview: Long)

/**
 * Source file label is preserved exactly; it is not an identified title or launch authority. [sourceParentDocumentId]
 * is the source's folder in the same historical observation, for Needs review grouping (baseline 22).
 */
internal data class LibraryPublishedCard(val entry: LibraryProjectionSelections.Effective,
    val sourceDisplayName: String?, val sourceParentDocumentId: String? = null)

internal sealed interface LibraryPublishedResult {
    /** [ignoredEntries] are listed non-game files on this page: never Library cards, never counted, never hidden (INV-155). */
    data class Page(val snapshot: LibraryPublishedSnapshot, val entries: List<LibraryProjectionSelections.Effective>,
        val scannedEntries: Int, val nextToken: UUID?, val cards: List<LibraryPublishedCard>,
        val lastScannedGameId: String?,
        val ignoredEntries: List<LibraryProjectionSelections.Effective> = emptyList(),
        /** The same ignored files with their source labels, for the Ignored files list (baseline 24). */
        val ignoredCards: List<LibraryPublishedCard> = emptyList()) : LibraryPublishedResult
    data object NoSnapshot : LibraryPublishedResult
    data object InvalidSnapshot : LibraryPublishedResult
    data object StoreChanged : LibraryPublishedResult
    data object Unavailable : LibraryPublishedResult
    data object Cancelled : LibraryPublishedResult
    data object Closed : LibraryPublishedResult
    data object Busy : LibraryPublishedResult
    data object Changed : LibraryPublishedResult
}

/** Bounded historical browsing. One pin, no writes/provider calls, and no live scan fence across pages. */
internal class LibraryPublishedReader private constructor(private val store: DurableStore, private val generation: UUID,
    private val beforeRead: suspend () -> Unit, private val checkpoint: suspend (PooledConnection) -> Unit) {
    private class Rejected(val result: LibraryPublishedResult) : RuntimeException()
    private data class Pin(val build: LibraryProjectionBuildRow, val snapshot: LibraryPublishedSnapshot,
        val review: LibraryProjectionCountRow)
    private data class Totals(val scanned: Long=0, val visible: Long=0, val unavailable: Long=0, val unclassified: Long=0)
    private data class Progress(val pin: Pin, val after: String, val totals: Totals, val token: UUID)
    private data class Read(val page: LibraryPublishedResult.Page, val next: Progress?)
    private val lifecycle=Any()
    private var started=false
    private var closed=false
    private var running=false
    private var progress: Progress?=null

    suspend fun begin(): LibraryPublishedResult = read(true,null)
    suspend fun next(token: UUID): LibraryPublishedResult = read(false,token)
    fun close() = synchronized(lifecycle) { closed=true; progress=null }

    private fun claim(begin: Boolean, token: UUID?): Progress? = synchronized(lifecycle) {
        if(closed) reject(LibraryPublishedResult.Closed)
        if(running) reject(LibraryPublishedResult.Busy)
        val prior=if(begin) {
            if(started) reject(LibraryPublishedResult.Closed)
            started=true
            null
        } else progress?.takeIf { it.token==token } ?: reject(LibraryPublishedResult.Changed)
        running=true
        prior
    }

    private suspend fun read(begin: Boolean, token: UUID?): LibraryPublishedResult {
        var admitted=false
        try {
            val prior=claim(begin,token)
            admitted=true
            val caller=currentCoroutineContext()
            fun live() {
                caller.ensureActive()
                if(synchronized(lifecycle) { closed }) throw CancellationException("Published reader closed")
            }
            live(); beforeRead(); live()
            val result=store.assetTransaction {
                live(); LibraryProjectionQueries.owner(this,generation)
                val changes=LibraryProjectionQueries.totalChanges(this)
                val pin=prior?.pin ?: pin(this)
                exact(this,pin)
                val page=page(this,pin,prior,::live)
                checkpoint(this); live()
                LibraryProjectionQueries.owner(this,generation)
                exact(this,pin)
                if(LibraryProjectionQueries.totalChanges(this)!=changes) reject(LibraryPublishedResult.InvalidSnapshot)
                live()
                page
            }
            // No suspension under this boundary; close cannot race a late pin back into existence.
            synchronized(lifecycle) {
                live()
                progress=result.next
                if(result.next==null) closed=true
            }
            return result.page
        } catch(failure: Rejected) {
            if(admitted) close()
            return failure.result
        } catch(failure: LibraryProjectionRejected) {
            close()
            return if(failure.result==LibraryProjectionResult.StoreChanged) LibraryPublishedResult.StoreChanged
                else LibraryPublishedResult.InvalidSnapshot
        } catch(_: ObservedOutcomeInvalid) {
            close(); return LibraryPublishedResult.InvalidSnapshot
        } catch(_: CancellationException) {
            close(); return LibraryPublishedResult.Cancelled
        } catch(_: android.database.SQLException) {
            close(); return LibraryPublishedResult.Unavailable
        } catch(_: java.io.IOException) {
            close(); return LibraryPublishedResult.Unavailable
        } finally {
            if(admitted) synchronized(lifecycle) { running=false }
        }
    }

    private suspend fun pin(db: PooledConnection): Pin {
        val head=LibraryProjectionQueries.head(db) ?: reject(LibraryPublishedResult.NoSnapshot)
        val build=LibraryProjectionQueries.read(db,uuid(head.buildId)) ?: invalid()
        if(build.ownerGeneration!=generation.toString()) reject(LibraryPublishedResult.StoreChanged)
        if(head.revision!=sum(build.priorHeadRevision,1)) invalid()
        val all=LibraryProjectionCounts.read(db,build.buildId,"all") ?: invalid()
        val review=LibraryProjectionCounts.read(db,build.buildId,"review") ?: invalid()
        if(all.entryCount>build.entryCount || review.reviewObservationCount!=build.reviewCount) invalid()
        val needsReview = LibraryProjectionCounts.needsReview(db, build.buildId,
            includeRetained = build.isDirectPartialPublication())
        return Pin(build,LibraryPublishedSnapshot(generation,uuid(build.buildId),head.revision,
            build.projectionVersion,all,review.reviewObservationCount,build.completeScope==1L,
            needsReview), review)
    }

    private suspend fun exact(db: PooledConnection, pin: Pin) {
        if(LibraryProjectionQueries.read(db,pin.snapshot.buildId)!=pin.build) invalid()
        if(LibraryProjectionCounts.read(db,pin.build.buildId,"all")!=pin.snapshot.all) invalid()
        if(LibraryProjectionCounts.read(db,pin.build.buildId,"review")!=pin.review) invalid()
    }

    private suspend fun page(db: PooledConnection, pin: Pin, prior: Progress?, live: () -> Unit): Read {
        val build=pin.build
        val games: List<String>
        val items=if(build.projectionVersion==1L) {
            games=LibraryProjectionQueries.entryPage(db,build.buildId,prior?.after,PAGE_SIZE+1).map { it.gameId }
            games.take(PAGE_SIZE).map { game -> live(); LibraryProjectionSelections.effective(db,build,game) ?: invalid() }
        } else {
            // One read per kind per page, not per game: about four queries per game were most of this read (baseline 51).
            val selected=LibraryProjectionSelections.page(db,build.buildId,prior?.after,PAGE_SIZE+1)
            games=selected.map { it.gameId }
            LibraryProjectionSelections.effectivePage(db,build,selected.take(PAGE_SIZE),live)
        }
        val totals=accumulate(prior?.totals ?: Totals(),items)
        val finished=games.size<=PAGE_SIZE
        validateTotals(pin,totals,finished)
        val token=if(finished) null else UUID.randomUUID()
        val visible=items.filter { it.disposition !in NOT_CARDS }
        val ignored=items.filter { it.disposition=="ignored" }
        val labels=sourceLabels(db,visible+ignored,live)
        fun card(entry: LibraryProjectionSelections.Effective): LibraryPublishedCard {
            val label=labels[entry.base.generationId to entry.base.documentId] ?: invalid()
            return LibraryPublishedCard(entry,label.first,label.second)
        }
        val page=LibraryPublishedResult.Page(pin.snapshot,visible,items.size,token,visible.map(::card),items.lastOrNull()?.base?.gameId,
            ignored,ignored.map(::card))
        val next=token?.let { Progress(pin,games[PAGE_SIZE-1],totals,it) }
        return Read(page,next)
    }

    private suspend fun sourceLabels(db: PooledConnection, entries: List<LibraryProjectionSelections.Effective>,
        live: () -> Unit): Map<Pair<String,String>, Pair<String?,String?>> {
        if(entries.isEmpty()) return emptyMap()
        val keys=entries.map { it.base.generationId to it.base.documentId }.distinct()
        val where="(generationId,documentId) IN (${keys.joinToString(",") { "(?,?)" }})"
        val rows=ObservedOutcomeRows(db,currentCoroutineContext()).read("scan_observation",listOf(
            ObservedOutcomeRows.text("generationId",36),ObservedOutcomeRows.text("documentId"),
            ObservedOutcomeRows.text("displayName",nullable=true,allowEmpty=true),
            ObservedOutcomeRows.text("parentDocumentId",nullable=true)),where,
            keys.flatMap { listOf(it.first,it.second) },keys.size)
        live()
        val labels=rows.associate { row -> (row.text(0) to row.text(1)) to (row.optionalText(2) to row.optionalText(3)) }
        if(labels.size!=keys.size || labels.keys!=keys.toSet()) invalid()
        return labels
    }

    private fun accumulate(prior: Totals, items: List<LibraryProjectionSelections.Effective>): Totals {
        val visible=items.filter { it.disposition !in NOT_CARDS }
        return Totals(sum(prior.scanned,items.size.toLong()),sum(prior.visible,visible.size.toLong()),
            sum(prior.unavailable,visible.count { it.unavailable==1L }.toLong()),
            sum(prior.unclassified,visible.count { it.base.platformId==null }.toLong()))
    }

    private fun validateTotals(pin: Pin, totals: Totals, finished: Boolean) {
        val actual=listOf(totals.scanned,totals.visible,totals.unavailable,totals.unclassified)
        val expected=listOf(pin.build.entryCount,pin.snapshot.all.entryCount,
            pin.snapshot.all.unavailableCount,pin.snapshot.all.unclassifiedCount)
        if(actual.zip(expected).any { (a,e) -> a>e || finished && a!=e }) invalid()
    }

    private fun invalid(): Nothing = reject(LibraryPublishedResult.InvalidSnapshot)

    /** Relation members and listed non-game files are published but are not Library cards. */
    private val NOT_CARDS=setOf("suppressed","ignored")
    private fun reject(result: LibraryPublishedResult): Nothing = throw Rejected(result)

    companion object {
        internal const val PAGE_SIZE=32
        suspend fun forStore(store: DurableStore) = LibraryPublishedReader(store,store.snapshot().generation,{}, {})
        internal suspend fun forTesting(store: DurableStore, beforeRead: suspend () -> Unit = {},
            checkpoint: suspend (PooledConnection) -> Unit = {}) =
            LibraryPublishedReader(store,store.snapshot().generation,beforeRead,checkpoint)
    }
}
