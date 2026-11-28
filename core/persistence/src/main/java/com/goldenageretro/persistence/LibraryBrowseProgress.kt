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
import androidx.sqlite.SQLiteStatement
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

internal sealed interface LibraryBrowseResult {
    data class Published(val browseId: UUID, val source: LibraryPublishedSnapshot, val visibleCount: Long) : LibraryBrowseResult
    data class RestartRequired(val activeId: UUID, val revision: Long) : LibraryBrowseResult
    data object NoSource : LibraryBrowseResult
    data object SourceChanged : LibraryBrowseResult
    data object InvalidSnapshot : LibraryBrowseResult
    data object LimitReached : LibraryBrowseResult
    data object PublicationUncertain : LibraryBrowseResult
    data object Cancelled : LibraryBrowseResult
    data object Busy : LibraryBrowseResult
    data object Closed : LibraryBrowseResult
    data object Changed : LibraryBrowseResult
}

/** Explicit user-triggered, bounded-page source-label view build. Old browse heads stay readable until final commit. */
internal class LibraryBrowseProgress private constructor(private val store: DurableStore,
    private val titles: LibraryBrowseTitles, private val beforeCommit: suspend (Int) -> Unit) {
    private class Rejected(val result: LibraryBrowseResult) : RuntimeException()
    internal data class Restart(val activeId: UUID, val revision: Long)
    private data class Draft(val entry: LibraryProjectionSelections.Effective, val title: LibraryBrowseTitles.Title)
    private val lifecycle=Any()
    private var started=false

    suspend fun publish(restart: Restart? = null): LibraryBrowseResult {
        synchronized(lifecycle) { if(started) return LibraryBrowseResult.Closed; started=true }
        val reader=try { LibraryPublishedReader.forStore(store) }
            catch(_: IOException) { return LibraryBrowseResult.PublicationUncertain }
        val id=UUID.randomUUID()
        var previous: LibraryBrowseBuildRow?=null
        var pageNumber=0
        var finalAttempted=false
        try {
            var result=ScanTrace.time("browse.read") { reader.begin() }
            while(result is LibraryPublishedResult.Page) {
                currentCoroutineContext().ensureActive()
                if(result.scannedEntries !in 0..LibraryPublishedReader.PAGE_SIZE || result.cards.size>result.scannedEntries ||
                    (result.scannedEntries==0)!=(result.lastScannedGameId==null) ||
                    result.cards.map { it.entry }!=result.entries) reject(LibraryBrowseResult.InvalidSnapshot)
                val drafts=ScanTrace.time("browse.titles") { result.cards.map { Draft(it.entry,titles.source(it.sourceDisplayName)) } }
                beforeCommit(pageNumber)
                if(result.nextToken==null) finalAttempted=true
                val next=ScanTrace.time("browse.commit") { commit(id,result,drafts,previous,if(pageNumber==0) restart else null) }
                previous=next
                if(result.nextToken==null) return LibraryBrowseResult.Published(id,result.snapshot,next.visibleCount)
                pageNumber=Math.addExact(pageNumber,1)
                yield()
                result=ScanTrace.time("browse.read") { reader.next(requireNotNull(result.nextToken)) }
            }
            return when(result) {
                LibraryPublishedResult.NoSnapshot -> LibraryBrowseResult.NoSource
                LibraryPublishedResult.StoreChanged,LibraryPublishedResult.Changed -> LibraryBrowseResult.SourceChanged
                LibraryPublishedResult.Cancelled,LibraryPublishedResult.Closed -> LibraryBrowseResult.Cancelled
                LibraryPublishedResult.Unavailable,LibraryPublishedResult.Busy -> LibraryBrowseResult.PublicationUncertain
                else -> LibraryBrowseResult.InvalidSnapshot
            }
        } catch(failure: Rejected) { return failure.result }
        catch(_: LibraryBrowseTitles.LimitReached) { return LibraryBrowseResult.LimitReached }
        catch(_: ObservedOutcomeInvalid) { return LibraryBrowseResult.InvalidSnapshot }
        catch(failure: LibraryProjectionRejected) {
            return if(failure.result==LibraryProjectionResult.StoreChanged) LibraryBrowseResult.SourceChanged
                else LibraryBrowseResult.InvalidSnapshot
        } catch(_: ArithmeticException) { return LibraryBrowseResult.LimitReached }
        catch(_: CancellationException) {
            return if(finalAttempted) LibraryBrowseResult.PublicationUncertain else LibraryBrowseResult.Cancelled
        }
        catch(_: android.database.SQLException) { return LibraryBrowseResult.PublicationUncertain }
        catch(_: IOException) { return LibraryBrowseResult.PublicationUncertain }
        finally { reader.close() }
    }

    private suspend fun commit(id: UUID, page: LibraryPublishedResult.Page, drafts: List<Draft>,
        previous: LibraryBrowseBuildRow?, restart: Restart?): LibraryBrowseBuildRow = store.assetTransaction {
        val caller=currentCoroutineContext()
        caller.ensureActive()
        val snapshot=page.snapshot
        LibraryProjectionQueries.owner(this,snapshot.storeGeneration)
        source(this,snapshot)
        if(previous!=null && (previous.sourceBuildId!=snapshot.buildId.toString() ||
            previous.sourceHeadRevision!=snapshot.headRevision ||
            previous.ownerGeneration!=snapshot.storeGeneration.toString()))
            reject(LibraryBrowseResult.SourceChanged)
        val prior=candidate(this,id,snapshot,previous,restart)
        val choiceCounts=LibraryBrowseChoiceCounts.read(this,id.toString(),"all") ?: reject(LibraryBrowseResult.InvalidSnapshot)
        if(LibraryGameStateEpoch.current(this)!=choiceCounts.choiceEpoch)
            reject(LibraryBrowseResult.Changed)
        val scanned=plus(prior.scannedCount,page.scannedEntries.toLong())
        val visible=plus(prior.visibleCount,drafts.size.toLong())
        val unavailable=plus(prior.unavailableCount,drafts.count { it.entry.unavailable==1L }.toLong())
        val unclassified=plus(prior.unclassifiedCount,drafts.count { it.entry.base.platformId==null }.toLong())
        val after=page.lastScannedGameId ?: prior.afterGameId
        if(page.scannedEntries>0 && (after==null || prior.afterGameId?.let { after<=it }==true))
            reject(LibraryBrowseResult.InvalidSnapshot)
        for(draft in drafts) { caller.ensureActive(); insert(this,id,draft) }
        readback(this,id,drafts)
        LibraryBrowseChoiceCounts.page(this,id.toString(),drafts.map { it.entry.base.gameId },choiceCounts.choiceEpoch)
        val terminal=page.nextToken==null
        if(terminal) {
            val sourceBuild=LibraryProjectionQueries.read(this,snapshot.buildId) ?: reject(LibraryBrowseResult.InvalidSnapshot)
            if(scanned!=sourceBuild.entryCount || visible!=snapshot.all.entryCount ||
                unavailable!=snapshot.all.unavailableCount || unclassified!=snapshot.all.unclassifiedCount)
                reject(LibraryBrowseResult.InvalidSnapshot)
            val counted=LibraryBrowseChoiceCounts.read(this,id.toString(),"all") ?: reject(LibraryBrowseResult.InvalidSnapshot)
            if(counted.choiceEpoch!=choiceCounts.choiceEpoch || counted.sourceCount!=visible ||
                counted.sourceUnavailable!=unavailable || counted.sourceUnclassified!=unclassified ||
                LibraryGameStateEpoch.current(this)!=choiceCounts.choiceEpoch)
                reject(LibraryBrowseResult.InvalidSnapshot)
        }
        val rowCount=usePrepared("SELECT COUNT(*) FROM library_browse_entry WHERE browseId=?") {
            it.bindText(1,id.toString()); check(it.step()); it.getLong(0)
        }
        if(rowCount!=visible) reject(LibraryBrowseResult.InvalidSnapshot)
        val clock=LibraryBrowseEpoch.current(this) ?: reject(LibraryBrowseResult.InvalidSnapshot)
        val expected=plus(clock,if(terminal) 2 else 1)
        usePrepared("UPDATE library_browse_build SET phase=?,activeSlot=?,afterGameId=?,buildRevision=?,outputRevision=?,scannedCount=?,visibleCount=?,unavailableCount=?,unclassifiedCount=? WHERE browseId=? AND buildRevision=? AND outputRevision=? AND phase='building' AND activeSlot=1") {
            it.bindText(1,if(terminal) "published" else "building")
            if(terminal) it.bindNull(2) else it.bindLong(2,1)
            if(after==null) it.bindNull(3) else it.bindText(3,after)
            it.bindLong(4,plus(prior.buildRevision,1)); it.bindLong(5,expected)
            it.bindLong(6,scanned); it.bindLong(7,visible); it.bindLong(8,unavailable); it.bindLong(9,unclassified)
            it.bindText(10,id.toString()); it.bindLong(11,prior.buildRevision); it.bindLong(12,prior.outputRevision); it.step()
        }
        one(this)
        if(terminal) publishHead(this,id)
        val updated=LibraryBrowseQueries.read(this,id) ?: reject(LibraryBrowseResult.InvalidSnapshot)
        val expectedRow=prior.copy(phase=if(terminal) "published" else "building",
            activeSlot=if(terminal) null else 1,afterGameId=after,buildRevision=plus(prior.buildRevision,1),
            outputRevision=expected,scannedCount=scanned,visibleCount=visible,
            unavailableCount=unavailable,unclassifiedCount=unclassified)
        if(updated!=expectedRow)
            reject(LibraryBrowseResult.InvalidSnapshot)
        if(LibraryBrowseEpoch.current(this)!=expected) reject(LibraryBrowseResult.InvalidSnapshot)
        if(terminal && LibraryBrowseQueries.head(this)?.browseId!=id.toString())
            reject(LibraryBrowseResult.InvalidSnapshot)
        source(this,snapshot)
        caller.ensureActive()
        updated
    }

    private suspend fun candidate(db: PooledConnection, id: UUID, snapshot: LibraryPublishedSnapshot,
        previous: LibraryBrowseBuildRow?, restart: Restart?): LibraryBrowseBuildRow {
        var clock=LibraryBrowseEpoch.current(db) ?: reject(LibraryBrowseResult.InvalidSnapshot)
        val active=LibraryBrowseQueries.active(db)
        if(previous!=null) {
            if(active!=previous || active.browseId!=id.toString() || active.outputRevision!=clock)
                reject(LibraryBrowseResult.Changed)
            return active
        }
        if(active!=null) {
            if(restart==null) reject(LibraryBrowseResult.RestartRequired(UUID.fromString(active.browseId),active.buildRevision))
            if(active.browseId!=restart.activeId.toString() || active.buildRevision!=restart.revision)
                reject(LibraryBrowseResult.Changed)
            if(active.outputRevision!=clock) reject(LibraryBrowseResult.InvalidSnapshot)
            db.usePrepared("UPDATE library_browse_build SET phase='abandoned',activeSlot=NULL,buildRevision=?,outputRevision=? WHERE browseId=? AND buildRevision=? AND phase='building' AND activeSlot=1") {
                it.bindLong(1,plus(active.buildRevision,1)); it.bindLong(2,plus(clock,1))
                it.bindText(3,active.browseId); it.bindLong(4,active.buildRevision); it.step()
            }
            one(db); clock=LibraryBrowseEpoch.current(db) ?: reject(LibraryBrowseResult.InvalidSnapshot)
            if(clock!=plus(active.outputRevision,1)) reject(LibraryBrowseResult.InvalidSnapshot)
        } else if(restart!=null) reject(LibraryBrowseResult.Changed)
        val seed=LibraryBrowseBuildRow(id.toString(),snapshot.storeGeneration.toString(),
            snapshot.buildId.toString(),snapshot.headRevision,titles.locale.toLanguageTag(),
            titles.sortVersion,titles.normalizerVersion,"building",1,null,1,plus(clock,1),0,0,0,0)
        db.usePrepared("INSERT INTO library_browse_build VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)") {
            it.bindText(1,id.toString()); it.bindText(2,snapshot.storeGeneration.toString())
            it.bindText(3,snapshot.buildId.toString()); it.bindLong(4,snapshot.headRevision)
            it.bindText(5,titles.locale.toLanguageTag()); it.bindText(6,titles.sortVersion)
            it.bindLong(7,titles.normalizerVersion); it.bindText(8,"building"); it.bindLong(9,1)
            it.bindNull(10); it.bindLong(11,1); it.bindLong(12,plus(clock,1))
            for(index in 13..16) it.bindLong(index,0)
            it.step()
        }
        one(db)
        LibraryBrowseChoiceCounts.initialize(db,id.toString(),LibraryGameStateEpoch.current(db)
            ?: reject(LibraryBrowseResult.InvalidSnapshot))
        val started=LibraryBrowseQueries.read(db,id) ?: reject(LibraryBrowseResult.InvalidSnapshot)
        clock=LibraryBrowseEpoch.current(db) ?: reject(LibraryBrowseResult.InvalidSnapshot)
        if(started!=seed || started.outputRevision!=clock) reject(LibraryBrowseResult.InvalidSnapshot)
        return started
    }

    private suspend fun source(db: PooledConnection, snapshot: LibraryPublishedSnapshot) {
        val head=LibraryProjectionQueries.head(db) ?: reject(LibraryBrowseResult.SourceChanged)
        if(head.buildId!=snapshot.buildId.toString() || head.revision!=snapshot.headRevision)
            reject(LibraryBrowseResult.SourceChanged)
        val build=LibraryProjectionQueries.read(db,snapshot.buildId) ?: reject(LibraryBrowseResult.InvalidSnapshot)
        if(build.phase!="published" || build.ownerGeneration!=snapshot.storeGeneration.toString() ||
            build.completeScope!=(if(snapshot.completeScope) 1L else 0L) ||
            LibraryProjectionCounts.read(db,build.buildId,"all")!=snapshot.all)
            reject(LibraryBrowseResult.InvalidSnapshot)
    }

    private suspend fun insert(db: PooledConnection, id: UUID, draft: Draft) {
        val entry=draft.entry.base; val title=draft.title
        db.usePrepared("INSERT INTO library_browse_entry VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)") {
            it.bindText(1,id.toString()); it.bindText(2,entry.gameId); it.bindText(3,entry.buildId)
            it.bindText(4,entry.generationId); it.bindText(5,entry.documentId)
            if(entry.platformId==null) it.bindNull(6) else it.bindText(6,entry.platformId)
            it.bindText(7,entry.classification); it.bindLong(8,draft.entry.unavailable)
            if(title.display==null) it.bindNull(9) else it.bindText(9,title.display)
            it.bindText(10,title.origin)
            if(title.normalized==null) it.bindNull(11) else it.bindText(11,title.normalized)
            if(title.alphaGroup==null) it.bindNull(12) else it.bindText(12,title.alphaGroup)
            it.bindLong(13,title.unknownOrder)
            if(title.sortKey==null) it.bindNull(14) else it.bindBlob(14,title.sortKey)
            it.step()
        }
        one(db)
    }

    private suspend fun readback(db: PooledConnection, id: UUID, drafts: List<Draft>) {
        if(drafts.isEmpty()) return
        val ordered=drafts.sortedBy { it.entry.base.gameId }
        val marks=ordered.joinToString(",") { "?" }
        db.usePrepared("SELECT gameId,originBuildId,sourceGenerationId,sourceDocumentId,platformId,classification,unavailable,displayTitle,titleOrigin,normalizedTitle,alphaGroup,unknownOrder,sortKey,typeof(sortKey) FROM library_browse_entry WHERE browseId=? AND gameId IN ($marks) ORDER BY gameId") { statement ->
            statement.bindText(1,id.toString())
            ordered.forEachIndexed { index,draft -> statement.bindText(index+2,draft.entry.base.gameId) }
            for(draft in ordered) {
                if(!statement.step() || !matches(statement,draft)) reject(LibraryBrowseResult.InvalidSnapshot)
            }
            if(statement.step()) reject(LibraryBrowseResult.InvalidSnapshot)
        }
    }

    private fun matches(row: SQLiteStatement, draft: Draft): Boolean {
        val base=draft.entry.base; val title=draft.title
        fun optional(index: Int, expected: String?): Boolean =
            if(expected==null) row.isNull(index) else !row.isNull(index) && row.getText(index)==expected
        val source=row.getText(0)==base.gameId && row.getText(1)==base.buildId &&
            row.getText(2)==base.generationId && row.getText(3)==base.documentId
        val presentation=optional(4,base.platformId) && row.getText(5)==base.classification &&
            row.getLong(6)==draft.entry.unavailable
        val label=optional(7,title.display) && row.getText(8)==title.origin &&
            optional(9,title.normalized) && optional(10,title.alphaGroup) &&
            row.getLong(11)==title.unknownOrder
        val key=if(title.sortKey==null) row.isNull(12) && row.getText(13)=="null"
            else row.getText(13)=="blob" && row.getBlob(12).contentEquals(title.sortKey)
        return source && presentation && label && key
    }

    private suspend fun publishHead(db: PooledConnection, id: UUID) {
        val prior=LibraryBrowseQueries.head(db)
        val revision=plus(prior?.revision ?: 0,1)
        if(prior==null) db.usePrepared("INSERT INTO library_browse_head VALUES ('local_library',?,?)") {
            it.bindText(1,id.toString()); it.bindLong(2,revision); it.step()
        } else db.usePrepared("UPDATE library_browse_head SET browseId=?,revision=? WHERE scopeKind='local_library' AND browseId=? AND revision=?") {
            it.bindText(1,id.toString()); it.bindLong(2,revision)
            it.bindText(3,prior.browseId); it.bindLong(4,prior.revision); it.step()
        }
        one(db)
        if(LibraryBrowseQueries.head(db)!=LibraryBrowseHeadRow("local_library",id.toString(),revision))
            reject(LibraryBrowseResult.InvalidSnapshot)
    }

    private suspend fun one(db: PooledConnection) {
        if(!db.usePrepared("SELECT changes()") { it.step() && it.getLong(0)==1L && !it.step() })
            reject(LibraryBrowseResult.InvalidSnapshot)
    }

    private fun plus(a: Long,b: Int): Long = try { Math.addExact(a,b.toLong()) }
        catch(_: ArithmeticException) { reject(LibraryBrowseResult.LimitReached) }
    private fun plus(a: Long,b: Long): Long = try { Math.addExact(a,b) }
        catch(_: ArithmeticException) { reject(LibraryBrowseResult.LimitReached) }
    private fun reject(result: LibraryBrowseResult): Nothing = throw Rejected(result)

    companion object {
        fun forStore(store: DurableStore, localeTag: String) = LibraryBrowseProgress(store,LibraryBrowseTitles(localeTag),{})
        internal fun forTesting(store: DurableStore, localeTag: String, beforeCommit: suspend (Int) -> Unit) =
            LibraryBrowseProgress(store,LibraryBrowseTitles(localeTag),beforeCommit)
    }
}
