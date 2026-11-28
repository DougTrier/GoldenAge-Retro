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

/**
 * Candidate page accumulation and active-head choice maintenance. [LibraryBrowseFilteredCounts]
 * consumes these rows only when it can prove them current against the published build and the
 * guarded user-state epoch; otherwise it uses the exact joined aggregate.
 */
internal object LibraryBrowseChoiceCounts {
    private const val COLUMNS="browseId,scopeKind,scopeId,choiceEpoch,sourceCount,sourceUnavailable," +
        "sourceUnclassified,favoriteCount,favoriteUnavailable,favoriteUnclassified,hiddenCount," +
        "hiddenUnavailable,hiddenUnclassified,favoriteHiddenCount,favoriteHiddenUnavailable," +
        "favoriteHiddenUnclassified"

    suspend fun read(db: PooledConnection, browseId: String, kind: String, scopeId: String=""):
        LibraryBrowseChoiceCountRow? = db.usePrepared(
            "SELECT $COLUMNS FROM library_browse_choice_count WHERE browseId=? AND scopeKind=? AND scopeId=? LIMIT 2") {
        it.bindText(1,browseId); it.bindText(2,kind); it.bindText(3,scopeId)
        if(!it.step()) null else row(it).also { found ->
            if(it.step() || found.browseId!=browseId || found.scopeKind!=kind || found.scopeId!=scopeId)
                throw ObservedOutcomeInvalid()
        }
    }

    suspend fun initialize(db: PooledConnection, browseId: String, epoch: Long) {
        if(epoch<0 || read(db,browseId,"all")!=null) throw ObservedOutcomeInvalid()
        write(db,LibraryBrowseChoiceCountRow(browseId,"all","",epoch,0,0,0,0,0,0,0,0,0,0,0,0),false)
    }

    suspend fun page(db: PooledConnection, browseId: String, gameIds: List<String>, epoch: Long) {
        require(gameIds.size<=32 && gameIds.size==gameIds.distinct().size)
        val all=read(db,browseId,"all") ?: throw ObservedOutcomeInvalid()
        if(all.choiceEpoch!=epoch || LibraryGameStateEpoch.current(db)!=epoch) throw ObservedOutcomeInvalid()
        if(gameIds.isEmpty()) return
        val marks=gameIds.joinToString(",") { "?" }
        fun sum(predicate: String)="COALESCE(SUM(CASE WHEN $predicate THEN 1 ELSE 0 END),0)"
        val favorite="s.favorite=1"; val hidden="s.hidden=1"
        val sql="SELECT e.platformId,COUNT(*),"+sum("e.unavailable=1")+","+
            sum("e.platformId IS NULL")+","+sum(favorite)+","+
            sum("$favorite AND e.unavailable=1")+","+
            sum("$favorite AND e.platformId IS NULL")+","+sum(hidden)+","+
            sum("$hidden AND e.unavailable=1")+","+
            sum("$hidden AND e.platformId IS NULL")+","+
            sum("$favorite AND $hidden")+","+
            sum("$favorite AND $hidden AND e.unavailable=1")+","+
            sum("$favorite AND $hidden AND e.platformId IS NULL")+","+
            sum(LibraryBrowseFilteredCounts.invalidPredicate())+" " +
            "FROM library_browse_entry e LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            "WHERE e.browseId=? AND e.gameId IN ($marks) GROUP BY e.platformId"
        val deltas=db.usePrepared(sql) { statement ->
            statement.bindText(1,browseId)
            gameIds.forEachIndexed { index,id -> statement.bindText(index+2,id) }
            buildList {
                while(statement.step()) {
                    val platform=if(statement.isNull(0)) null else {
                        if(statement.getColumnType(0)!=3) throw ObservedOutcomeInvalid()
                        statement.getText(0).also {
                            if(it.isEmpty() || it.toByteArray(Charsets.UTF_8).size>256) throw ObservedOutcomeInvalid()
                        }
                    }
                    if(statement.getColumnType(13)!=1 || statement.getLong(13)!=0L)
                        throw ObservedOutcomeInvalid()
                    val numbers=(1..12).map { column ->
                        if(statement.getColumnType(column)!=1) throw ObservedOutcomeInvalid()
                        statement.getLong(column)
                    }
                    add(LibraryBrowseChoiceCountRow(browseId,if(platform==null) "all" else "platform",
                        platform ?: "",epoch,numbers[0],numbers[1],numbers[2],numbers[3],
                        numbers[4],numbers[5],numbers[6],numbers[7],numbers[8],numbers[9],
                        numbers[10],numbers[11]))
                }
            }
        }
        if(deltas.sumOf { it.sourceCount }!=gameIds.size.toLong()) throw ObservedOutcomeInvalid()
        var nextAll=all
        for(delta in deltas) {
            nextAll=add(nextAll,delta.copy(scopeKind="all",scopeId=""))
            if(delta.scopeKind=="platform") {
                val prior=read(db,browseId,"platform",delta.scopeId)
                val next=add(prior ?: delta.copy(sourceCount=0,sourceUnavailable=0,
                    sourceUnclassified=0,favoriteCount=0,favoriteUnavailable=0,favoriteUnclassified=0,
                    hiddenCount=0,hiddenUnavailable=0,hiddenUnclassified=0,favoriteHiddenCount=0,
                    favoriteHiddenUnavailable=0,favoriteHiddenUnclassified=0),delta)
                write(db,next,prior!=null)
            }
        }
        write(db,nextAll,true)
        if(LibraryGameStateEpoch.current(db)!=epoch) throw ObservedOutcomeInvalid()
    }

    /**
     * Keep the active head coherent with one already-written authoritative choice and guarded clock.
     * A game with no local head or no local entry is accepted only when the caller's [meta] exists and
     * the fixed unified admission proves that exact game (baseline 300); it changes no local subtotal.
     * Without that proof, the original refusal stands.
     */
    suspend fun choice(db: PooledConnection, gameId: String, beforeEpoch: Long,
        beforeFavorite: Boolean?, beforeHidden: Boolean?, afterFavorite: Boolean?, afterHidden: Boolean?,
        meta: StoreMeta?=null) {
        val afterEpoch=Math.addExact(beforeEpoch,1)
        if(LibraryGameStateEpoch.current(db)!=afterEpoch) throw ObservedOutcomeInvalid()
        val head=LibraryBrowseQueries.head(db)
        if(head==null) {
            if(!unifiedOnly(db,meta,gameId)) throw ObservedOutcomeInvalid()
            if(LibraryGameStateEpoch.current(db)!=afterEpoch) throw ObservedOutcomeInvalid()
            return // No local head holds a local cache for this provider-only choice.
        }
        val build=LibraryBrowseQueries.read(db,java.util.UUID.fromString(head.browseId))
            ?: throw ObservedOutcomeInvalid()
        if(build.phase!="published" || build.activeSlot!=null) throw ObservedOutcomeInvalid()
        val all=read(db,head.browseId,"all")
        if(all==null) {
            val stray=db.usePrepared("SELECT 1 FROM library_browse_choice_count WHERE browseId=? LIMIT 1") {
                it.bindText(1,head.browseId); it.step()
            }
            if(stray) throw ObservedOutcomeInvalid()
            return // A schema42 head retains the exact joined-query fallback until rebuilt.
        }
        if(all.choiceEpoch!=beforeEpoch || all.sourceCount!=build.visibleCount ||
            all.sourceUnavailable!=build.unavailableCount ||
            all.sourceUnclassified!=build.unclassifiedCount) throw ObservedOutcomeInvalid()
        val entry=db.usePrepared(
            "SELECT platformId,unavailable FROM library_browse_entry WHERE browseId=? AND gameId=? LIMIT 2") { s ->
            s.bindText(1,head.browseId); s.bindText(2,gameId)
            if(!s.step()) return@usePrepared null
            val platform=if(s.isNull(0)) null else {
                if(s.getColumnType(0)!=3) throw ObservedOutcomeInvalid()
                s.getText(0)
            }
            if(s.getColumnType(1)!=1 || s.getLong(1) !in 0L..1L) throw ObservedOutcomeInvalid()
            (platform to (s.getLong(1)==1L)).also { if(s.step()) throw ObservedOutcomeInvalid() }
        }
        if(entry==null) {
            if(!unifiedOnly(db,meta,gameId)) throw ObservedOutcomeInvalid()
            // Every local subtotal is unchanged; only the all-scope epoch follows the guarded clock. Platform
            // rows keep their epoch, so the reader uses the exact joined fallback until a local edit advances them.
            write(db,all.copy(choiceEpoch=afterEpoch),true,beforeEpoch)
            if(LibraryGameStateEpoch.current(db)!=afterEpoch) throw ObservedOutcomeInvalid()
            return
        }
        val nextAll=changed(all,afterEpoch,entry.first==null,entry.second,
            beforeFavorite,beforeHidden,afterFavorite,afterHidden)
        write(db,nextAll,true,beforeEpoch)
        val platformId=entry.first
        if(platformId!=null) {
            val platform=read(db,head.browseId,"platform",platformId)
                ?: throw ObservedOutcomeInvalid()
            val nextPlatform=changed(platform,afterEpoch,false,entry.second,
                beforeFavorite,beforeHidden,afterFavorite,afterHidden)
            write(db,nextPlatform,true,platform.choiceEpoch)
        }
        if(LibraryGameStateEpoch.current(db)!=afterEpoch) throw ObservedOutcomeInvalid()
    }

    /** The fixed unified admission's proof for this exact canonical game; never a guess from absence. */
    private suspend fun unifiedOnly(db: PooledConnection, meta: StoreMeta?, gameId: String): Boolean =
        meta!=null && GameProviderCommands.canonicalUuid(gameId) &&
            UnifiedLibraryGameAdmission.published(db,meta,java.util.UUID.fromString(gameId))

    private fun changed(row: LibraryBrowseChoiceCountRow, epoch: Long, unclassified: Boolean,
        unavailable: Boolean, beforeFavorite: Boolean?, beforeHidden: Boolean?,
        afterFavorite: Boolean?, afterHidden: Boolean?): LibraryBrowseChoiceCountRow {
        fun delta(before: Boolean, after: Boolean)=(if(after) 1L else 0L)-(if(before) 1L else 0L)
        val favorite=delta(beforeFavorite==true,afterFavorite==true)
        val hidden=delta(beforeHidden==true,afterHidden==true)
        val overlap=delta(beforeFavorite==true && beforeHidden==true,
            afterFavorite==true && afterHidden==true)
        fun advance(value: Long,change: Long)=Math.addExact(value,change)
        return row.copy(choiceEpoch=epoch,
            favoriteCount=advance(row.favoriteCount,favorite),
            favoriteUnavailable=advance(row.favoriteUnavailable,if(unavailable) favorite else 0),
            favoriteUnclassified=advance(row.favoriteUnclassified,if(unclassified) favorite else 0),
            hiddenCount=advance(row.hiddenCount,hidden),
            hiddenUnavailable=advance(row.hiddenUnavailable,if(unavailable) hidden else 0),
            hiddenUnclassified=advance(row.hiddenUnclassified,if(unclassified) hidden else 0),
            favoriteHiddenCount=advance(row.favoriteHiddenCount,overlap),
            favoriteHiddenUnavailable=advance(row.favoriteHiddenUnavailable,if(unavailable) overlap else 0),
            favoriteHiddenUnclassified=advance(row.favoriteHiddenUnclassified,if(unclassified) overlap else 0))
    }

    private fun add(a: LibraryBrowseChoiceCountRow, b: LibraryBrowseChoiceCountRow): LibraryBrowseChoiceCountRow {
        if(a.browseId!=b.browseId || a.scopeKind!=b.scopeKind || a.scopeId!=b.scopeId ||
            a.choiceEpoch!=b.choiceEpoch) throw ObservedOutcomeInvalid()
        fun plus(x: Long,y: Long)=Math.addExact(x,y)
        return a.copy(sourceCount=plus(a.sourceCount,b.sourceCount),
            sourceUnavailable=plus(a.sourceUnavailable,b.sourceUnavailable),
            sourceUnclassified=plus(a.sourceUnclassified,b.sourceUnclassified),
            favoriteCount=plus(a.favoriteCount,b.favoriteCount),
            favoriteUnavailable=plus(a.favoriteUnavailable,b.favoriteUnavailable),
            favoriteUnclassified=plus(a.favoriteUnclassified,b.favoriteUnclassified),
            hiddenCount=plus(a.hiddenCount,b.hiddenCount),
            hiddenUnavailable=plus(a.hiddenUnavailable,b.hiddenUnavailable),
            hiddenUnclassified=plus(a.hiddenUnclassified,b.hiddenUnclassified),
            favoriteHiddenCount=plus(a.favoriteHiddenCount,b.favoriteHiddenCount),
            favoriteHiddenUnavailable=plus(a.favoriteHiddenUnavailable,b.favoriteHiddenUnavailable),
            favoriteHiddenUnclassified=plus(a.favoriteHiddenUnclassified,b.favoriteHiddenUnclassified))
    }

    private fun row(s: SQLiteStatement): LibraryBrowseChoiceCountRow {
        if((0..2).any { s.getColumnType(it)!=3 } || (3..15).any { s.getColumnType(it)!=1 })
            throw ObservedOutcomeInvalid()
        val values=(3..15).map(s::getLong)
        val row=LibraryBrowseChoiceCountRow(s.getText(0),s.getText(1),s.getText(2),values[0],
            values[1],values[2],values[3],values[4],values[5],values[6],values[7],values[8],
            values[9],values[10],values[11],values[12])
        if(row.choiceEpoch<0 || row.scopeKind !in setOf("all","platform") ||
            (row.scopeKind=="all")!=(row.scopeId.isEmpty()) ||
            values.any { it<0 } || row.sourceUnavailable>row.sourceCount ||
            row.sourceUnclassified>row.sourceCount || row.favoriteCount>row.sourceCount ||
            row.hiddenCount>row.sourceCount || row.favoriteHiddenCount>minOf(row.favoriteCount,row.hiddenCount) ||
            row.favoriteUnavailable>row.favoriteCount || row.hiddenUnavailable>row.hiddenCount ||
            row.favoriteUnavailable>row.sourceUnavailable || row.hiddenUnavailable>row.sourceUnavailable ||
            row.favoriteHiddenUnavailable>row.favoriteHiddenCount ||
            row.favoriteHiddenUnavailable>minOf(row.favoriteUnavailable,row.hiddenUnavailable) ||
            row.favoriteUnclassified>row.favoriteCount || row.hiddenUnclassified>row.hiddenCount ||
            row.favoriteUnclassified>row.sourceUnclassified || row.hiddenUnclassified>row.sourceUnclassified ||
            row.favoriteHiddenUnclassified>row.favoriteHiddenCount ||
            row.favoriteHiddenUnclassified>minOf(row.favoriteUnclassified,row.hiddenUnclassified) ||
            row.scopeKind=="platform" && listOf(row.sourceUnclassified,row.favoriteUnclassified,
                row.hiddenUnclassified,row.favoriteHiddenUnclassified).any { it!=0L })
            throw ObservedOutcomeInvalid()
        return row
    }

    private suspend fun write(db: PooledConnection, row: LibraryBrowseChoiceCountRow, update: Boolean,
        expectedEpoch: Long=row.choiceEpoch) {
        val values=listOf(row.browseId,row.scopeKind,row.scopeId,row.choiceEpoch,row.sourceCount,
            row.sourceUnavailable,row.sourceUnclassified,row.favoriteCount,row.favoriteUnavailable,
            row.favoriteUnclassified,row.hiddenCount,row.hiddenUnavailable,row.hiddenUnclassified,
            row.favoriteHiddenCount,row.favoriteHiddenUnavailable,row.favoriteHiddenUnclassified)
        val sql=if(update) "UPDATE library_browse_choice_count SET " +
            COLUMNS.substringAfter("scopeId,").split(',').joinToString(",") { "$it=?" } +
            " WHERE browseId=? AND scopeKind=? AND scopeId=? AND choiceEpoch=?"
            else "INSERT INTO library_browse_choice_count ($COLUMNS) VALUES (${List(16) { "?" }.joinToString(",")})"
        db.usePrepared(sql) { s ->
            val bound=if(update) values.drop(3)+values.take(3)+expectedEpoch else values
            bound.forEachIndexed { index,value -> if(value is String) s.bindText(index+1,value)
                else s.bindLong(index+1,value as Long) }
            s.step()
        }
        if(!db.usePrepared("SELECT changes()") { it.step() && it.getLong(0)==1L && !it.step() } ||
            read(db,row.browseId,row.scopeKind,row.scopeId)!=row) throw ObservedOutcomeInvalid()
    }
}
