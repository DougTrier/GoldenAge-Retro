/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Folder checklist and covered folders (IMPLEMENTATION-BASELINE-34). Doug: "I may want to just scan n64, ps1 and game
 * cube to start", and "if a child folder is selected and the parent is also selected then the child gets kicked out".
 */
@RunWith(AndroidJUnit4::class)
class LibraryFolderScopeTest {
    private class Provider(var answer: (String, String) -> Boolean? = { _, _ -> false },
        var folders: List<Pair<String, String>> = emptyList()) : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            if (parentDocument == childDocument) true else answer(parentDocument, childDocument)
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = folders
    }

    private class Grants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>(); val released = mutableListOf<Uri>()
        val writable = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun hasPersistedWrite(uri: Uri) = uri in writable
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { released += uri; persisted -= uri }
    }

    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val nested = RootScopeProofVerifier { first, second ->
        when (first.treeDocumentId to second.treeDocumentId) {
            "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
            "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
            else -> error("Unexpected proof")
        }
    }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture, verifier: RootScopeProofVerifier = single, evidence: Boolean = true) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = evidence, fastPath = true).scanGames()

    private fun selection(f: LibraryScanFixture, provider: Provider, grants: Grants = Grants()) =
        LibraryFolderSelection.forTesting(grants, StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, provider)) { "personal" }

    private suspend fun rootId(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }

    private suspend fun availability(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT availability FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }

    private suspend fun gameIds(f: LibraryScanFixture): Set<String> = f.store.assetTransaction {
        usePrepared("SELECT e.gameId FROM library_projection_head h JOIN library_projection_entry e ON e.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library'") { buildSet { while (it.step()) add(it.getText(0)) } }
    }

    private suspend fun lastActionRoots(f: LibraryScanFixture) = f.store.assetTransaction {
        usePrepared("SELECT count(*) FROM scan_action_root WHERE actionId=(SELECT actionId FROM scan_action ORDER BY rowid DESC LIMIT 1)") {
            check(it.step()); it.getLong(0)
        }
    }

    private fun systems() = (0..2).map { "root-0-dir-System $it" to "System $it" }

    @Test fun ticksLimitTheWalkToTheTickedSubfoldersAndSelectAllRestoresTheWholeFolder() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0..2).flatMap { s -> (0..2).map { "System $s/Game $s-$it.gbc" to bytes } }.toMap() + ("loose.gbc" to bytes))
            f.roots(1)
            val provider = Provider(folders = systems())
            val folders = selection(f, provider)
            val id = rootId(f, "root-0")
            assertTrue(folders.subfolders(id)!!.all { it.ticked })
            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            assertTrue(folders.setTicked(id, "root-0-dir-System 2", false))
            assertEquals("the last ticked folder cannot be unticked", false, folders.setTicked(id, "root-0-dir-System 0", false))
            assertEquals(listOf(true, false, false), folders.subfolders(id)!!.map { it.ticked })
            assertEquals(1, folders.folders().single().chosenFolders)
            val chosen = scan(f)
            assertEquals("only the ticked system's three games; the loose top-level file is left out", 3L,
                (chosen as LibraryScanStatus.Published).gameCount)
            assertTrue(folders.selectAll(id))
            assertEquals(0, folders.folders().single().chosenFolders)
            val whole = scan(f)
            assertEquals("the whole folder again, a tick change never taken as up to date", 10L, (whole as LibraryScanStatus.Published).gameCount)
        }
    }

    /**
     * INV-267, found on the Odin (Sega 32x unticked and scanned, its 15 games still shown). Doug: "They should hide and
     * you shouild not see them". Unticking takes a subfolder's games out of search and every count at once, a scan keeps
     * them out, and ticking again brings back exactly the same games.
     */
    @Test fun anUntickedSubfoldersGamesLeaveEveryViewAtOnceStayOutAfterAScanAndComeBackWhenTicked() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0..2).flatMap { s -> (0..2).map { "System $s/Game $s-$it.gbc" to bytes } }.toMap())
            f.roots(1)
            val folders = selection(f, Provider(folders = systems()))
            val id = rootId(f, "root-0")
            assertTrue(scan(f) is LibraryScanStatus.Published); publishBrowse(f)
            val all = shownIds(f)
            assertEquals(9, all.size)
            assertEquals(9L, LibraryShelf.forTesting(f.store).platforms().first)

            assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
            val out = LibraryBrowseCatalog.forTesting(f.store, "en-US").outOfViewGames()
            assertEquals("exactly System 1's three games, at once and without a scan", 3, out.size)
            assertEquals(6, shownIds(f).size)
            assertEquals(all - out, shownIds(f))
            assertEquals("the platform counts agree with what is shown", 6L, LibraryShelf.forTesting(f.store).platforms().first)

            assertTrue(scan(f) is LibraryScanStatus.Published); publishBrowse(f)
            assertEquals("a scan with the folder unticked keeps its games out of view", all - out, shownIds(f))
            assertEquals(6L, LibraryShelf.forTesting(f.store).platforms().first)

            assertTrue(folders.selectAll(id))
            assertEquals("ticking again brings back the same games", all, shownIds(f))
            assertEquals(9L, LibraryShelf.forTesting(f.store).platforms().first)
        }
    }

    /**
     * INV-269 (found 2026-09-29: the rule scanned every browse entry of every retained build, 3.5 s cold on a 2.3 GB
     * library, and the folder page waited behind it). The plan starts from the one shown list, never scans the entry
     * table, asks for ticks first and checks a game's folder before any of its walk records.
     */
    @Test fun theUntickedRuleReadsOnlyTheShownListAndChecksTicksFirst() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val plan = f.store.assetTransaction {
                usePrepared("EXPLAIN QUERY PLAN ${LibraryFolderScopeQueries.UNTICKED_GAMES}") {
                    buildList { while (it.step()) add(it.getText(3)) }
                }
            }
            assertTrue("never a scan of every build's entries: $plan", plan.none { it.startsWith("SCAN") && ("library_browse_entry" in it || it.startsWith("SCAN e ") || it == "SCAN e") })
            val tables = plan.filter { it.startsWith("SCAN") || it.startsWith("SEARCH") }
            assertTrue("it starts from the shown list: $plan", "library_browse_head" in tables.first())
            val first = plan.indexOfFirst { "scan_observation" in it }
            assertTrue("ticks are asked before any walk record: $plan", plan.indexOfFirst { "library_root_include" in it } in 0 until first)
            assertTrue("a game's folder is checked before its walk records: $plan",
                plan.indexOfFirst { "scan_generation" in it } < first && plan.indexOfFirst { "IN-OPERATOR" in it } < first)
        }
    }

    private suspend fun shownIds(f: LibraryScanFixture): Set<String> =
        (SearchLibrary.read(LibraryBrowseCatalog.forTesting(f.store, "en-US")) as SearchLibraryRead.Ready).games.map { it.gameId }.toSet()

    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    @Test fun ticksAreFrozenWhenAScanBeginsSoALaterChangeNeverBlendsIntoIt() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.treeFiles = mapOf("root-0" to (0..2).associate { "System $it/Game.gbc" to bytes })
            f.roots(1)
            val folders = selection(f, Provider(folders = systems()))
            val id = rootId(f, "root-0")
            folders.setTicked(id, "root-0-dir-System 2", false)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val frozen = f.count("scan_generation_include")
            assertEquals(2L, frozen)
            folders.setTicked(id, "root-0-dir-System 1", false)
            assertEquals("the finished scan's frozen ticks are unchanged", frozen, f.count("scan_generation_include"))
        }
    }

    @Test fun aFolderInsideAnotherIsCoveredAndItsGamesKeepTheirIdentities() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap = true; f.extraOrdinaryDocuments = 3
            f.roots(2)
            assertTrue(scan(f, nested, evidence = false) is LibraryScanStatus.Published)
            val before = gameIds(f)
            assertEquals(2L, lastActionRoots(f))
            val folders = selection(f, Provider(answer = { parent, child -> parent == "root-0" && child == "root-1" }))
            assertTrue(folders.refresh())
            assertEquals("covered", availability(f, "root-1"))
            assertEquals(LibraryFolderReadiness.Ready(1), StoreLibraryFolderRoots(f.store).readiness())
            assertEquals(LibraryFolderState.Included("name-root-0"), folders.folders().single { it.id == rootId(f, "root-1") }.state)
            assertEquals("the covered root retains its own selected directory", "content://fixture/tree/root-1",
                folders.folders().single { it.id == rootId(f, "root-1") }.location)
            assertTrue(scan(f, nested, evidence = false) is LibraryScanStatus.Published)
            assertEquals("the covered folder is not scanned separately", 1L, lastActionRoots(f))
            assertEquals("every game keeps its identity through the parent", before, gameIds(f))
        }
    }

    @Test fun anUnknownContainmentAnswerKeepsBothFolders() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap = true; f.roots(2)
            // The provider cannot say whether the outer folder contains the inner one; the reverse is a clear no.
            assertTrue(selection(f, Provider(answer = { parent, child -> if (parent == "root-0" && child == "root-1") null else false })).refresh())
            assertEquals("available", availability(f, "root-1"))
            assertEquals(LibraryFolderReadiness.Ready(2), StoreLibraryFolderRoots(f.store).readiness())
        }
    }

    @Test fun removingTheParentReactivatesTheCoveredChildAndReleasesOnlyItsGrant() = runBlocking {
        withLibraryScanFixture { f ->
            f.overlap = true; f.roots(2)
            val grants = Grants()
            val folders = selection(f, Provider(answer = { parent, child -> parent == "root-0" && child == "root-1" }), grants)
            folders.refresh()
            assertEquals("covered", availability(f, "root-1"))
            assertTrue(folders.remove(rootId(f, "root-0")))
            assertEquals("removed", availability(f, "root-0"))
            assertEquals("available", availability(f, "root-1"))
            assertEquals(listOf(Uri.parse("content://fixture/tree/root-0")), grants.released)
            assertEquals(listOf(rootId(f, "root-1")), folders.folders().map { it.id })
            assertEquals(LibraryFolderReadiness.Ready(1), StoreLibraryFolderRoots(f.store).readiness())
        }
    }

    @Test fun removingLegacyEmulatorRootsKeepsEvenReadOnlyGrantsForCoreVerification() = runBlocking {
        withLibraryScanFixture { f ->
            val grants = Grants()
            val folders = selection(f, Provider(), grants)
            val registry = StoreLibraryFolderRoots(f.store)
            val arm = "com.retroarch.aarch64"
            for ((authority, id) in listOf(
                "$arm.documents" to "/data/user/0/$arm/cores",
                "$arm.documents" to "/data/user/0/$arm",
                "org.dolphinemu.dolphinemu.user" to "root",
            )) {
                val tree = DocumentsContract.buildTreeDocumentUri(authority, id)
                grants.persisted += tree
                val root = LibraryFolderCandidate(tree.toString(), "personal", authority, id)
                assertEquals(LibraryFolderRegistration(false), registry.register(root))
                assertEquals(LibraryFolderSelectionResult.EmulatorData, folders.accept(pick(tree)))
                assertTrue(folders.remove(folders.folders().single().id))
                assertEquals("removed", availability(f, id))
                assertTrue(folders.folders().isEmpty())
                assertTrue(grants.hasPersistedRead(tree))
            }
            assertTrue(grants.released.isEmpty())
        }
    }

    @Test fun removingGamesRetainsAnExactSharedControllerGrantAcquiredAfterSelection() = runBlocking {
        withLibraryScanFixture { f ->
            val grants = Grants()
            val folders = selection(f, Provider(), grants)
            val authority = "com.android.externalstorage.documents"
            val memoryStick = DocumentsContract.buildTreeDocumentUri(authority, "primary:Games/PSP")
            val games = DocumentsContract.buildTreeDocumentUri(authority, "primary:Games/PSP2")
            assertEquals(LibraryFolderSelectionResult.Ready(false), folders.accept(pick(memoryStick)))
            assertEquals(LibraryFolderSelectionResult.Ready(false), folders.accept(pick(games)))
            grants.writable += memoryStick
            assertTrue(folders.remove(rootId(f, "primary:Games/PSP2")))
            assertTrue(folders.remove(rootId(f, "primary:Games/PSP")))
            assertTrue(folders.folders().isEmpty())
            assertEquals(setOf(memoryStick), grants.persisted)
            assertEquals(listOf(games), grants.released)
        }
    }

    @Test fun anExactReadOnlyOwnerSurvivesLibraryRemovalButASimilarlyNamedSiblingDoesNot() = runBlocking {
        withLibraryScanFixture { f ->
            val grants = Grants()
            var owner: Uri? = null
            val folders = LibraryFolderSelection.forTesting(grants, StoreLibraryFolderRoots(f.store),
                LibraryFolderScopes(f.store, Provider()), otherReadOwner = { it == owner }) { "personal" }
            val authority = "com.android.externalstorage.documents"
            val bios = DocumentsContract.buildTreeDocumentUri(authority, "primary:Games/System")
            val sibling = DocumentsContract.buildTreeDocumentUri(authority, "primary:Games/System2")
            assertEquals(LibraryFolderSelectionResult.Ready(false), folders.accept(pick(bios)))
            assertEquals(LibraryFolderSelectionResult.Ready(false), folders.accept(pick(sibling)))
            owner = bios
            assertTrue(folders.remove(rootId(f, "primary:Games/System")))
            assertTrue(folders.remove(rootId(f, "primary:Games/System2")))
            assertTrue(folders.folders().isEmpty())
            assertEquals(setOf(bios), grants.persisted)
            assertEquals(listOf(sibling), grants.released)
        }
    }

    @Test fun addingAFolderAlreadyInsideASelectedOneIsDeclined() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val grants = Grants()
            val folders = selection(f, Provider(answer = { parent, child -> parent == "root-0" && child == "root-1" }), grants)
            val tree = DocumentsContract.buildTreeDocumentUri("fixture", "root-1")
            val pick = Intent().setData(tree).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            assertEquals(LibraryFolderSelectionResult.AlreadyIncluded("name-root-0"), folders.accept(pick))
            assertEquals("the grant taken only for this pick is given back", listOf(tree), grants.released)
            assertEquals(1L, f.count("library_root"))
        }
    }

    /** Found on the Odin: choosing a folder already in the list said "ready" and changed nothing. It says so instead. */
    @Test fun choosingAFolderAlreadyInTheListSaysSoAndChangesNothing() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val grants = Grants()
            val folders = selection(f, Provider(), grants)
            val tree = DocumentsContract.buildTreeDocumentUri("fixture", "root-0")
            // A folder in the list holds its access, as it does on a device; a lost one is the case below (INV-420).
            grants.persisted += tree
            val pick = Intent().setData(tree).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            assertEquals(LibraryFolderSelectionResult.AlreadyAdded("name-root-0"), folders.accept(pick))
            assertEquals("the folder keeps its access", emptyList<android.net.Uri>(), grants.released)
            assertEquals(1L, f.count("library_root"))
        }
    }

    private fun pick(tree: Uri) = Intent().setData(tree)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)

    /**
     * IMP-06.02, INV-06, INV-420: a folder whose Android read grant is gone is marked unavailable and left out of scans,
     * instead of every scan failing on it; a folder whose grant is held is untouched.
     */
    @Test fun aFolderWhoseGrantIsGoneIsMarkedUnavailableAndLeftOutOfScans() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(2)
            val gone = DocumentsContract.buildTreeDocumentUri("fixture", "root-1")
            val scopes = LibraryFolderScopes(f.store, Provider()) { it != gone }
            // The scan re-proves its folders through refreshCoverage before it captures them; that is where marking runs.
            scopes.refreshCoverage()
            assertEquals(LibraryFolderScopes.PERMISSION_LOST, availability(f, "root-1"))
            assertEquals(LibraryFolderScopes.AVAILABLE, availability(f, "root-0"))
            val listed = LibraryFolderSelection.forTesting(Grants(), StoreLibraryFolderRoots(f.store), scopes) { "personal" }.folders()
            assertEquals(setOf(LibraryFolderState.Active, LibraryFolderState.Unavailable), listed.map { it.state }.toSet())
            assertEquals("only the folder with access is scanned", 1L,
                f.count("library_root", "availability='${LibraryFolderScopes.AVAILABLE}'"))
            assertEquals("marking again changes nothing", 0, scopes.markLostAccess())
        }
    }

    /** IMP-06.02, INV-06, INV-420: the same folder chosen again after its access was lost is reconnected in place. */
    @Test fun aLostFolderChosenAgainIsReconnected() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val tree = DocumentsContract.buildTreeDocumentUri("fixture", "root-0")
            val grants = Grants()
            val scopes = LibraryFolderScopes(f.store, Provider()) { it in grants.persisted }
            assertEquals(1, scopes.markLostAccess())
            val folders = LibraryFolderSelection.forTesting(grants, StoreLibraryFolderRoots(f.store), scopes) { "personal" }
            assertEquals(LibraryFolderSelectionResult.Ready(reconnected = true), folders.accept(pick(tree)))
            assertEquals(LibraryFolderScopes.AVAILABLE, availability(f, "root-0"))
            assertEquals("still one folder", 1L, f.count("library_root"))
            assertEquals("its access is held again", 0, scopes.markLostAccess())
        }
    }

    /**
     * INV-420: a folder still listed as available whose access was lost since the last scan, chosen again, had its access
     * restored by that choice: it says reconnected, never "nothing changed" (found 2026-10-10 by reading the code).
     */
    @Test fun aListedFolderWhoseAccessWasLostSaysReconnectedWhenChosen() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val tree = DocumentsContract.buildTreeDocumentUri("fixture", "root-0")
            val grants = Grants()
            assertEquals(LibraryFolderSelectionResult.Ready(reconnected = true), selection(f, Provider(), grants).accept(pick(tree)))
            assertTrue("the choice restored its access", tree in grants.persisted)
            assertEquals(1L, f.count("library_root"))
        }
    }

    /** IMP-06.02: a held grant, and a folder on Goldenage's own provider (which needs no grant), are never marked. */
    @Test fun aHeldGrantOrGoldenagesOwnFolderIsNeverMarked() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            assertEquals(0, LibraryFolderScopes(f.store, Provider()) { true }.markLostAccess())
            val own = "com.goldenageretro.launcher.debug.ownedfolders"
            checkNotNull(StoreLibraryFolderRoots(f.store).register(
                LibraryFolderCandidate("content://$own/tree/internal%3A", "personal", own, "internal:")))
            assertEquals("only the fixture folder lacks a grant", 1, LibraryFolderScopes(f.store, Provider()) { false }.markLostAccess())
            assertEquals(LibraryFolderScopes.AVAILABLE, availability(f, "internal:"))
        }
    }

    /** Reachability answers given explicitly per folder: anything not named is available. */
    private fun reach(vararg answers: Pair<String, SafRootReachabilityResult>) = FolderReachability { _, document ->
        answers.toMap()[document] ?: SafRootReachabilityResult.Available
    }

    /**
     * IMP-06.02, INV-06, INV-428: a folder that cannot be read now (a removed card, a provider not answering) is set aside
     * before a scan, listed as unavailable and kept, and returns by itself once it can be read again.
     */
    @Test fun aFolderThatCannotBeReadIsSetAsideAndReturnsByItself() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(2)
            var answers = reach("root-1" to SafRootReachabilityResult.TemporaryUnavailable)
            val scopes = LibraryFolderScopes(f.store, Provider(), { tree, document -> answers.check(tree, document) })
            scopes.refreshCoverage()
            assertEquals(LibraryFolderScopes.TEMPORARY_UNAVAILABLE, availability(f, "root-1"))
            assertEquals(LibraryFolderScopes.AVAILABLE, availability(f, "root-0"))
            assertEquals("set aside, never removed", 2L, f.count("library_root"))
            assertEquals("only the readable folder is scanned", 1L,
                f.count("library_root", "availability='${LibraryFolderScopes.AVAILABLE}'"))
            assertEquals("asking again changes nothing", 0, scopes.markReachability())
            answers = reach()
            scopes.refreshCoverage()
            assertEquals("readable again, it returns by itself", LibraryFolderScopes.AVAILABLE, availability(f, "root-1"))
        }
    }

    /** IMP-06.02, INV-420, INV-428: a refusal by permission while a folder is read marks its permission lost. */
    @Test fun aRefusalWhileReadingIsAPermissionLost() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val scopes = LibraryFolderScopes(f.store, Provider(), reach("root-0" to SafRootReachabilityResult.PermissionLost))
            assertEquals(1, scopes.markReachability())
            assertEquals(LibraryFolderScopes.PERMISSION_LOST, availability(f, "root-0"))
        }
    }

    /**
     * IMP-06.02, INV-06, INV-428: a folder whose lost grant is held again and that can be read returns to the scan; one
     * whose grant is still gone stays lost even when its provider answers.
     */
    @Test fun aLostFolderWhoseGrantIsHeldAgainReturns() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(2)
            val held = mutableSetOf<String>()
            val scopes = LibraryFolderScopes(f.store, Provider(), reach()) {
                android.provider.DocumentsContract.getTreeDocumentId(it) in held
            }
            scopes.refreshCoverage()
            assertEquals(LibraryFolderScopes.PERMISSION_LOST, availability(f, "root-0"))
            assertEquals(LibraryFolderScopes.PERMISSION_LOST, availability(f, "root-1"))
            held += "root-0"
            scopes.refreshCoverage()
            assertEquals("held again and readable", LibraryFolderScopes.AVAILABLE, availability(f, "root-0"))
            assertEquals("still not held", LibraryFolderScopes.PERMISSION_LOST, availability(f, "root-1"))
        }
    }

    /** IMP-06.02: without a reachability check (choosing a folder, outside a scan) no folder is asked or changed. */
    @Test fun withoutACheckNoFolderIsAsked() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            assertEquals(0, LibraryFolderScopes(f.store, Provider()).markReachability())
            assertEquals(LibraryFolderScopes.AVAILABLE, availability(f, "root-0"))
        }
    }
}
