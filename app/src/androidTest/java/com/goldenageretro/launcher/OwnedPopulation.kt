/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * The owned Library population's write-ahead journal (baseline 181): one append-only file, each line forced to storage
 * before the operation it announces. `PLAN <visible> <hidden> <folders> <grants>` records the pre-state (folder ids and
 * fixture grants comma-separated, `-` for none); `ATTEMPT add` precedes the real Add folder and picker, `OUTCOME add
 * <folderId> <grantUri>` follows it; `ATTEMPT scan` precedes the real Scan games, `OUTCOME scan <status> <visible>`
 * follows it; `UNRESOLVED` marks a cleanup that could not finish. Never overwritten; deleted only after an exact
 * cleanup.
 */
internal class PopulationJournal(val file: File) {
    data class Plan(val visible: Long, val hidden: Long, val folders: Set<String>, val grants: Set<String>,
        val folderId: String?, val grant: String?)

    fun exists(): Boolean = file.exists()

    fun append(line: String) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use {
            it.write((line + "\n").toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
    }

    fun read(): Plan {
        val lines = file.readLines(Charsets.UTF_8).map { it.split(' ') }
        val plan = lines.firstOrNull()
        assertTrue("the journal ${file.name} opens with its plan ($plan)", plan?.size == PLAN_FIELDS && plan[0] == PLAN)
        val added = lines.lastOrNull { it.size == ADD_FIELDS && it[0] == OUTCOME && it[1] == ADD }
        val set = { text: String -> if (text == NONE) emptySet() else text.split(',').toSet() }
        return Plan(checkNotNull(plan)[1].toLong(), plan[2].toLong(), set(plan[3]), set(plan[4]), added?.get(2),
            added?.get(3))
    }

    companion object {
        const val PLAN = "PLAN"
        const val ATTEMPT = "ATTEMPT"
        const val OUTCOME = "OUTCOME"
        const val ADD = "add"
        const val SCAN = "scan"
        const val UNRESOLVED = "UNRESOLVED"
        const val NONE = "-"
        private const val PLAN_FIELDS = 5
        private const val ADD_FIELDS = 4

        fun standard(context: Context) =
            PopulationJournal(File(context.noBackupFilesDir, "instrumentation/population-181.journal"))
    }
}

/**
 * A genuine owned Library population for the populated cases (baselines 181 and 181C1): one real DocumentsUI choice of
 * ScanFixtureProvider's [CHILD] folder (exactly [ScanFixtureProvider.GAMES] generated cartridge headers), added and
 * scanned through the app's own Add folder and Scan games, journalled before each operation that can add it. Every
 * destructive entry ([seed], [cleanup]) first proves it runs in an explicitly owned qualification package on an
 * emulator; anything else is refused before any journal read, write or removal. [cleanup] removes only one root whose
 * stored identity is proven to be the fixture's exact tree and grant, decided before anything changes; it never takes
 * another folder in place of a missing recorded one, never removes when anything is ambiguous, and leaves every other
 * root as it is. Nothing is reset, wildcard-matched or deleted package-wide.
 */
internal class OwnedPopulation(
    private val context: Context,
    private val arguments: Bundle,
    val journal: PopulationJournal = PopulationJournal.standard(context),
) {
    private val selection = LibraryFolderSelection.open(context)

    private fun counts(): Pair<Long, Long> = runBlocking {
        LibraryShelf.open(context).let { it.platforms().first to it.hidden() }
    }

    private fun folderIds(): Set<String> = runBlocking { selection.folders().map { it.id }.toSet() }

    /** The app's persisted grants on the fixture provider, as exact URI strings. */
    private fun fixtureGrants(): Set<String> = context.contentResolver.persistedUriPermissions
        .filter { it.uri.authority == ScanFixtureProvider.AUTHORITY }.map { it.uri.toString() }.toSet()

    /** The ownership gate: the explicit argument names this very package, a qualification clone on an emulator. */
    fun requireOwnedClone() {
        val owned = arguments.getString(ARGUMENT)
        assertTrue("prerequisite: '$ARGUMENT' names this package (${context.packageName}, given $owned)",
            owned == context.packageName)
        assertTrue("prerequisite: a qualification clone, never the app itself (${context.packageName})",
            context.packageName !in PRODUCTION)
        assertTrue("prerequisite: a disposable emulator (${Build.FINGERPRINT})",
            Build.FINGERPRINT.contains("generic") || Build.FINGERPRINT.contains("emulator") ||
                Build.HARDWARE in EMULATOR_HARDWARE)
    }

    /**
     * True when [root] is, by its own stored identity, the fixture's exact [CHILD] tree on the fixture authority,
     * holding a grant this package still has, and that grant is [grant] when one was recorded.
     */
    private fun owns(root: StoredRoot, grant: String?): Boolean =
        root.providerAuthority == ScanFixtureProvider.AUTHORITY && root.treeDocumentId == TREE_ID &&
            root.grantUri != null && (grant == null || root.grantUri == grant) &&
            root.grantUri in fixtureGrants()

    /** Seeds the population through the real controls (see the class); an earlier journal is recovered first. */
    fun seed(addFolder: () -> Unit, scan: () -> LibraryScanStatus?) {
        requireOwnedClone()
        if (journal.exists()) cleanup()
        val (visible, hidden) = counts()
        val folders = folderIds()
        val grants = fixtureGrants()
        assertTrue("prerequisite: the owned store is empty ($visible visible, $hidden hidden, " +
            "${folders.size} folders, ${grants.size} fixture grants)",
            visible == 0L && hidden == 0L && folders.isEmpty() && grants.isEmpty())
        journal.append("${PopulationJournal.PLAN} $visible $hidden ${joined(folders)} ${joined(grants)}")
        journal.append("${PopulationJournal.ATTEMPT} ${PopulationJournal.ADD} $TREE_ID")
        addFolder()
        val added = folderIds() - folders
        val grant = fixtureGrants() - grants
        assertEquals("exactly one new folder was added ($added)", 1, added.size)
        assertEquals("exactly one new fixture grant was taken ($grant)", 1, grant.size)
        journal.append("${PopulationJournal.OUTCOME} ${PopulationJournal.ADD} ${added.single()} ${grant.single()}")
        assertEquals("the grant is the fixture's '$CHILD' tree", TREE_ID,
            DocumentsContract.getTreeDocumentId(Uri.parse(grant.single())))
        val stored = StoreRootIdentity.roots(context)[added.single()]
        assertTrue("the new root's stored identity is the fixture's tree and that grant ($stored)",
            stored != null && owns(stored, grant.single()))
        assertEquals("the folder is named '$CHILD'", CHILD,
            runBlocking { selection.folders().single { it.id == added.single() }.name })
        journal.append("${PopulationJournal.ATTEMPT} ${PopulationJournal.SCAN}")
        val status = scan()
        journal.append("${PopulationJournal.OUTCOME} ${PopulationJournal.SCAN} ${status?.javaClass?.simpleName} " +
            "${counts().first}")
        assertTrue("the scan was published ($status)", status is LibraryScanStatus.Published)
        assertEquals("the store holds exactly the owned games, none hidden",
            ScanFixtureProvider.GAMES.toLong() to 0L, counts())
    }

    /** What cleanup will remove (at most one proven root) and why it must not, decided before any change. */
    private data class Decision(val target: StoredRoot?, val problems: List<String>)

    private fun decide(plan: PopulationJournal.Plan): Decision {
        val roots = runCatching { StoreRootIdentity.roots(context) }.getOrNull()
            ?: return Decision(null, listOf("the store's root identity could not be read; nothing is removed"))
        val newer = folderIds() - plan.folders
        val recorded = plan.folderId
        val row = recorded?.let { roots[it] }
        return when {
            recorded != null && row == null ->
                Decision(null, listOf("the recorded root $recorded is not in the store; no other folder is taken"))
            row != null && row.availability == REMOVED -> Decision(null, emptyList())
            row != null && !owns(row, plan.grant) ->
                Decision(null, listOf("the recorded root $recorded is not the fixture's tree and grant ($row)"))
            row != null && newer != setOf(row.rootId) ->
                Decision(null, listOf("the new folders are $newer, not exactly the recorded root; nothing is removed"))
            row != null -> Decision(row, emptyList())
            else -> interrupted(newer, roots)
        }
    }

    /** An add interrupted before its outcome: nothing new, or exactly one new root proven to be the fixture's. */
    private fun interrupted(newer: Set<String>, roots: Map<String, StoredRoot>): Decision {
        val proven = newer.mapNotNull { roots[it] }.filter { owns(it, null) }
        return when {
            newer.isEmpty() -> Decision(null, emptyList())
            newer.size == 1 && proven.size == 1 -> Decision(proven.single(), emptyList())
            else -> Decision(null, listOf("the interrupted add left new folders $newer, ${proven.size} proven the " +
                "fixture's; nothing is removed"))
        }
    }

    /**
     * Removes exactly what the journal recorded (see the class), deciding first and changing at most one proven root;
     * then the recorded pre-state must hold again (counts, folders, grants). Only then is the journal deleted;
     * anything else keeps it, marked, and fails.
     */
    fun cleanup() {
        requireOwnedClone()
        assertTrue("prerequisite: an owned population journal exists (${journal.file.name})", journal.exists())
        val plan = journal.read()
        val decision = decide(plan)
        val problems = decision.problems.toMutableList()
        val target = decision.target
        if (problems.isEmpty() && target != null && !runBlocking { selection.remove(target.rootId) }) {
            problems += "the proven root ${target.rootId} was not removed"
        }
        if (problems.isEmpty()) problems += unrestored(plan)
        if (problems.isEmpty()) {
            assertTrue("the resolved population journal is removed", journal.file.delete())
        } else {
            journal.append("${PopulationJournal.UNRESOLVED} ${problems.size}")
            fail("cleanup: the journal ${journal.file.name} is kept; unresolved: $problems")
        }
    }

    /** Where the store differs from the recorded pre-state now. */
    private fun unrestored(plan: PopulationJournal.Plan): List<String> {
        val problems = mutableListOf<String>()
        val (visible, hidden) = counts()
        if (visible != plan.visible || hidden != plan.hidden) {
            problems += "the store holds $visible visible and $hidden hidden, not ${plan.visible}/${plan.hidden}"
        }
        if (folderIds() != plan.folders) problems += "the folders are ${folderIds()}, not ${plan.folders}"
        if (fixtureGrants() != plan.grants) problems += "the fixture grants are ${fixtureGrants()}, not ${plan.grants}"
        return problems
    }

    private fun joined(values: Set<String>) = if (values.isEmpty()) PopulationJournal.NONE else values.joinToString(",")

    companion object {
        const val ARGUMENT = "ownedPopulation"
        const val CHILD = "System 0"
        const val TREE_ID = "${ScanFixtureProvider.ROOT}/$CHILD"
        /** The store's state of a root the user removed: kept, excluded from every shown count. */
        const val REMOVED = "removed"
        /** The apps a person uses: the release app and the debug app. The isolated device-test copy is neither. */
        private val PRODUCTION = setOf("com.goldenageretro.launcher", "com.goldenageretro.launcher.debug")
        private val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
    }
}
