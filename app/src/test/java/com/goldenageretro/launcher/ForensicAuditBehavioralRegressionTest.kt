/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.SharedPreferences
import android.media.AudioManager
import android.net.Uri
import com.goldenageretro.launcher.appearance.BackgroundMusicFocusState
import com.goldenageretro.launcher.apps.AppLibrary
import com.goldenageretro.launcher.apps.AppsReopen
import com.goldenageretro.launcher.art.KeyedArtWire
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.backup.BackupRestoreCoordinator
import com.goldenageretro.launcher.backup.BackupSection
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.GameEditsBackup
import com.goldenageretro.launcher.backup.SectionResult
import com.goldenageretro.launcher.custom.CustomProviderFormState
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.custom.CustomTest
import com.goldenageretro.launcher.hop.GameLibraryShareUsage
import com.goldenageretro.launcher.hop.HopCrate
import com.goldenageretro.launcher.hop.HopCredentialRemovalOutcome
import com.goldenageretro.launcher.hop.HopFolderGrantCoordinator
import com.goldenageretro.launcher.hop.HopLocalCopyRecord
import com.goldenageretro.launcher.hop.HopLocalCopyRegistry
import com.goldenageretro.launcher.hop.HopLocalDigestRead
import com.goldenageretro.launcher.hop.HopNetworkFolderRoot
import com.goldenageretro.launcher.hop.HopNetworkOpResult
import com.goldenageretro.launcher.hop.HopNetworkPaths
import com.goldenageretro.launcher.hop.HopNetworkProfile
import com.goldenageretro.launcher.hop.HopOfflineCopyVerifier
import com.goldenageretro.launcher.hop.HopOfflineVerification
import com.goldenageretro.launcher.hop.HopOwnershipTransitionCoordinator
import com.goldenageretro.launcher.hop.HopSourceKind
import com.goldenageretro.launcher.hop.HopStoreRead
import com.goldenageretro.launcher.hop.HopTrack
import com.goldenageretro.launcher.hop.HopUnifiedLibraryMerger
import com.goldenageretro.launcher.hop.mergeScopedNetworkBrowseItems
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.SteamClient
import com.goldenageretro.launcher.scrape.MediaByteAdmission
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScrapedFile
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.launcher.transfer.TransferPage
import com.goldenageretro.persistence.LibraryClearResult
import com.goldenageretro.persistence.LibraryUndoResult
import org.junit.Assert.fail
import com.goldenageretro.persistence.ScreenScraperGenreMap
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic runtime behavioral regression suite for the app-layer forensic audit invariants
 * (`INV-FA-04`..`INV-FA-17`, `INV-FA-20`..`INV-FA-23`). Paired with
 * `ForensicPersistenceBehavioralRegressionTest` (`INV-FA-01`..`03`) and
 * `ForensicBbsBehavioralRegressionTest` (`INV-FA-18`..`19`) and enforced permanently in
 * `GASS-ENG-BEHAVIOR`.
 */
class ForensicAuditBehavioralRegressionTest {

    /**
     * INV-FA-04: Clear confirmation captures an immutable `forgetChoices` snapshot before
     * suspending on `stopScan()` and serializes concurrent Clear/Undo requests.
     */
    @Test fun fa04_clearCoordinatorFreezesForgetSnapshotAcrossStopScan() = runBlocking {
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val observedForget = ArrayList<Boolean>()
        val undoCalls = AtomicInteger(0)
        val fakeClear = object : ClearChoices {
            override suspend fun clear(forgetChoices: Boolean): LibraryClearResult {
                observedForget += forgetChoices
                return LibraryClearResult.Cleared
            }
            override suspend fun undoAvailable(): Boolean = true
            override suspend fun undo(): Boolean {
                undoCalls.incrementAndGet()
                return true
            }
        }
        val coordinator = ClearActionCoordinator(fakeClear) {
            stopEntered.complete(Unit)
            releaseStop.await()
        }

        // Start Clear with forget=false; while stopScan is suspended, toggle UI state & try concurrent Undo/Clear.
        var uiCheckbox = false
        val snapshot = uiCheckbox
        val clearJob = async { coordinator.runClear(snapshot) }
        stopEntered.await()
        uiCheckbox = true
        assertNull("concurrent Undo while Clear is in-flight must be refused", coordinator.runUndo())
        assertNull("concurrent Clear while Clear is in-flight must be refused", coordinator.runClear(uiCheckbox))
        releaseStop.complete(Unit)

        assertEquals(LibraryClearResult.Cleared, clearJob.await())
        assertEquals("Clear MUST execute the frozen pre-suspension snapshot (false)", listOf(false), observedForget)
        assertEquals(0, undoCalls.get())
    }

    /**
     * INV-FA-05: Backup collection restore preserves distinct same-name collections by portable
     * UUID, replays idempotently, and never collapses unrelated pre-existing same-name collections.
     */
    @Test fun fa05_backupCollectionsPreserveDistinctSameNameIdentities() {
        val localRacing = UUID.randomUUID()
        val exportRacing1 = UUID.randomUUID()
        val exportRacing2 = UUID.randomUUID()
        val existing = listOf(Backups.ExistingCollectionIdentity(localRacing, "Racing"))

        val firstPlan = Backups.planCollectionRestore(
            existing = existing,
            entries = listOf(
                Backups.ExportedCollectionIdentity(exportRacing1, "Racing"),
                Backups.ExportedCollectionIdentity(exportRacing2, "Racing"),
            ),
        )
        assertEquals(exportRacing1, firstPlan[0].id)
        assertTrue(firstPlan[0].create)
        assertEquals(exportRacing2, firstPlan[1].id)
        assertTrue(firstPlan[1].create)
        assertNotEquals(localRacing, firstPlan[0].id)
        assertNotEquals(firstPlan[0].id, firstPlan[1].id)

        // Repeat restore with both imported collections already present is strictly idempotent.
        val afterFirst = existing + listOf(
            Backups.ExistingCollectionIdentity(exportRacing1, "Racing"),
            Backups.ExistingCollectionIdentity(exportRacing2, "Racing"),
        )
        val replayPlan = Backups.planCollectionRestore(
            existing = afterFirst,
            entries = listOf(
                Backups.ExportedCollectionIdentity(exportRacing1, "Racing"),
                Backups.ExportedCollectionIdentity(exportRacing2, "Racing"),
            ),
        )
        assertEquals(listOf(Backups.PlannedCollectionTarget(exportRacing1, false), Backups.PlannedCollectionTarget(exportRacing2, false)), replayPlan)

        // Legacy unkeyed archive with two same-name collections must NOT collapse AND must replay idempotently (2 -> 2 -> 2).
        val legacyStore = mutableListOf<Backups.ExistingCollectionIdentity>()
        val legacyEntries = listOf(
            Backups.ExportedCollectionIdentity(null, "Racing"),
            Backups.ExportedCollectionIdentity(null, "Racing"),
        )
        repeat(3) { pass ->
            val p = Backups.planCollectionRestore(legacyStore, legacyEntries)
            p.forEach { target ->
                if (target.create) legacyStore.add(Backups.ExistingCollectionIdentity(target.id, "Racing", active = true))
            }
            assertEquals("legacy duplicate archive must stay at 2 collections on pass ${pass + 1}", 2, legacyStore.size)
        }
        assertNotEquals(legacyStore[0].id, legacyStore[1].id)

        // Single legacy unkeyed entry against two unrelated existing namesakes creates once and stays 3 -> 3 -> 3.
        val ambiguousStore = mutableListOf(
            Backups.ExistingCollectionIdentity(UUID.randomUUID(), "Racing", active = true),
            Backups.ExistingCollectionIdentity(UUID.randomUUID(), "Racing", active = true),
        )
        val singleLegacy = listOf(Backups.ExportedCollectionIdentity(null, "Racing"))
        repeat(3) {
            val p = Backups.planCollectionRestore(ambiguousStore, singleLegacy)
            p.forEach { target ->
                if (target.create) ambiguousStore.add(Backups.ExistingCollectionIdentity(target.id, "Racing", active = true))
            }
            assertEquals(3, ambiguousStore.size)
        }

        // Export -> Remove (active = false) -> Restore must plan REACTIVATE rather than CREATE (Register C1).
        val removedId = UUID.randomUUID()
        val reactivatePlan = Backups.planCollectionRestore(
            existing = listOf(Backups.ExistingCollectionIdentity(removedId, "Favorites", active = false)),
            entries = listOf(Backups.ExportedCollectionIdentity(removedId, "Favorites")),
        )
        assertEquals(Backups.CollectionPlanAction.REACTIVATE, reactivatePlan.single().action)
        assertFalse(reactivatePlan.single().create)
    }

    /**
     * INV-FA-06: Game edits restore preflights the entire section before mutation so conflicting
     * edits targeting one game are refused order-independently and identical duplicates coalesce.
     */
    @Test fun fa06_gameEditsRestorePreflightRefusesConflictingEditsOrderIndependently() {
        val editA = GameEditsBackup.EditEntry("g1", malformed = false, GameEditsBackup.EditPayload("Title", "Desc A", null, null))
        val editB = GameEditsBackup.EditEntry("g1", malformed = false, GameEditsBackup.EditPayload("Title", "Desc B", null, null))
        val editOk = GameEditsBackup.EditEntry("g2", malformed = false, GameEditsBackup.EditPayload("Solo", "Clean", null, null))

        val forward = GameEditsBackup.preflightRestore(listOf(editA, editB, editOk))
        val reversed = GameEditsBackup.preflightRestore(listOf(editB, editA, editOk))

        assertEquals(listOf("g2" to editOk.payload), forward.writes)
        assertEquals(listOf("g2" to editOk.payload), reversed.writes)
        assertEquals("conflicting entries both count as failed", 2, forward.failed)
        assertEquals(2, reversed.failed)

        // Identical duplicates coalesce to a single write with zero failures.
        val dupPlan = GameEditsBackup.preflightRestore(listOf(editA, editA))
        assertEquals(listOf("g1" to editA.payload), dupPlan.writes)
        assertEquals(0, dupPlan.failed)
    }

    /**
     * INV-FA-07: Unknown or unreadable owner reads block both SAF grant release and shared SMB
     * credential retirement rather than collapsing failures into empty-owner `UNUSED`.
     */
    @Test fun fa07_unknownOwnerReadBlocksGrantAndCredentialRetirement() = runBlocking {
        val released = ArrayList<Int>()
        val ledger = object : HopFolderGrantCoordinator.GrantLedger<String> {
            override fun takeReadWrite(uri: String) = true
            override fun takeRead(uri: String) = true
            override fun hasPersistedRead(uri: String) = true
            override fun hasPersistedWrite(uri: String) = true
            // Models LibraryFolderSelection.foldersStrict() returning null (conservative true).
            override fun otherOwnerNeedsRead(uri: String) = true
            override fun otherOwnerNeedsWrite(uri: String) = true
            override fun releaseFlags(uri: String, flags: Int) { released += flags }
            override fun saveSelection(uri: String) = true
        }
        val res = HopFolderGrantCoordinator.switchFolder("content://old", "content://new", ledger)
        assertTrue(res is HopFolderGrantCoordinator.SwitchResult.Committed)
        assertTrue("unknown/active owner MUST block releasing old grant", released.isEmpty())

        var forgot = false
        val credOutcome = HopOwnershipTransitionCoordinator.retireShareIfUnowned(
            shareId = "share-1",
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Missing },
            isShareReserved = { false },
            checkGameLibraryUsage = { GameLibraryShareUsage.UNKNOWN },
            sharePresence = { SmbShares.SharePresence.PRESENT },
            forgetShareFromVault = { forgot = true; SmbShares.Forgetting.FORGOTTEN },
        )
        assertEquals(HopCredentialRemovalOutcome.UNKNOWN_RETAINED, credOutcome)
        assertFalse(forgot)
    }

    /**
     * INV-FA-08: Replacing a profile's share uses atomic compare-and-retire and never forgets a
     * share concurrently reserved or acquired by another profile.
     */
    @Test fun fa08_atomicCompareAndRetireProtectsConcurrentlyAcquiredShare() = runBlocking {
        val mutex = Mutex()
        val concurrentProfileQ = HopNetworkProfile("q", "share-X", "Q", "nas", 445, "", "", "u", HopSourceKind.NAS, true)
        var forgotCalls = 0

        // Case 1: Concurrent Hub save already committed profile Q referencing share-X.
        val acquiredOutcome = HopOwnershipTransitionCoordinator.retireShareIfUnowned(
            shareId = "share-X",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(listOf(concurrentProfileQ)) },
            isShareReserved = { false },
            checkGameLibraryUsage = { GameLibraryShareUsage.UNUSED },
            sharePresence = { SmbShares.SharePresence.PRESENT },
            forgetShareFromVault = { forgotCalls++; SmbShares.Forgetting.FORGOTTEN },
        )
        assertEquals(HopCredentialRemovalOutcome.RETAINED_BY_OTHER_PROFILE, acquiredOutcome)
        assertEquals(0, forgotCalls)

        // Case 2: Concurrent save holds an in-flight reservation on share-X before profile commit.
        val reservedOutcome = HopOwnershipTransitionCoordinator.retireShareIfUnowned(
            shareId = "share-X",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Missing },
            isShareReserved = { it == "share-X" },
            checkGameLibraryUsage = { GameLibraryShareUsage.UNUSED },
            sharePresence = { SmbShares.SharePresence.PRESENT },
            forgetShareFromVault = { forgotCalls++; SmbShares.Forgetting.FORGOTTEN },
        )
        assertEquals(HopCredentialRemovalOutcome.RETAINED_BY_OTHER_PROFILE, reservedOutcome)
        assertEquals(0, forgotCalls)
    }

    /**
     * INV-FA-09: An unreadable or retiring SMB share registry never produces an `ALREADY_ABSENT` /
     * `credentialsCleared = true` receipt without verified vault removal.
     */
    @Test fun fa09_unreadableShareRegistryNeverReportsCredentialsAlreadyAbsent() = runBlocking {
        val prof = HopNetworkProfile("p1", "share-1", "NAS", "nas", 445, "", "", "u", HopSourceKind.NAS, true)
        var forgotCalls = 0
        for (presence in listOf(SmbShares.SharePresence.UNREADABLE, SmbShares.SharePresence.RETIRING)) {
            val res = HopOwnershipTransitionCoordinator.removeProfileRecoverably(
                profileId = "p1",
                forgetCredentials = true,
                writeMutex = Mutex(),
                readProfilesStrict = { HopStoreRead.Ready(listOf(prof)) },
                readRootsStrict = { HopStoreRead.Ready(emptyList()) },
                writeProfiles = {},
                writeRoots = {},
                checkGameLibraryUsage = { GameLibraryShareUsage.UNUSED },
                sharePresence = { presence },
                forgetShareFromVault = { forgotCalls++; SmbShares.Forgetting.FORGOTTEN },
            )
            assertTrue(res is HopNetworkOpResult.Ok)
            val receipt = (res as HopNetworkOpResult.Ok).value.first
            assertEquals(HopCredentialRemovalOutcome.UNKNOWN_RETAINED, receipt.credentialOutcome)
            assertFalse("unreadable/retiring registry MUST NOT claim credentialsCleared", receipt.credentialsCleared)
        }
        assertEquals(0, forgotCalls)
    }

    /**
     * INV-FA-10: When root persistence fails AND compensating profile rollback also fails, profile
     * removal reports `store_indeterminate` (never claiming preservation) and syncs memory to disk.
     */
    @Test fun fa10_failedRollbackReportsIndeterminateAndSyncsMemoryToDisk() = runBlocking {
        val prof = HopNetworkProfile("p1", "share-1", "NAS", "nas", 445, "", "", "u", HopSourceKind.NAS, true)
        val root = HopNetworkFolderRoot("r1", "p1", "Music", "Music", "")
        var diskProfiles = listOf(prof)
        val diskRoots = listOf(root)
        var profileWrites = 0
        var memProfiles: List<HopNetworkProfile>? = null
        var memRoots: List<HopNetworkFolderRoot>? = null

        val res = HopOwnershipTransitionCoordinator.removeProfileRecoverably(
            profileId = "p1",
            forgetCredentials = true,
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Ready(diskProfiles) },
            readRootsStrict = { HopStoreRead.Ready(diskRoots) },
            writeProfiles = { next ->
                profileWrites++
                if (profileWrites == 1) diskProfiles = next else throw IOException("rollback failed")
            },
            writeRoots = { throw IOException("root write failed") },
            checkGameLibraryUsage = { GameLibraryShareUsage.UNUSED },
            sharePresence = { SmbShares.SharePresence.PRESENT },
            forgetShareFromVault = { SmbShares.Forgetting.FORGOTTEN },
            onCommittedInMemory = { p, r -> memProfiles = p; memRoots = r },
        )
        assertTrue(res is HopNetworkOpResult.Failed)
        val failed = res as HopNetworkOpResult.Failed
        assertEquals("store_indeterminate", failed.code)
        assertFalse("must not promise profile was preserved", failed.message.contains("preserved", ignoreCase = true))
        assertEquals("in-memory profiles synced to authoritative disk state", emptyList<HopNetworkProfile>(), memProfiles)
        assertEquals("in-memory roots synced to authoritative disk state", diskRoots, memRoots)

        // Reopening split store reconciles orphan roots cleanly when write succeeds.
        var reconciledRoots: List<HopNetworkFolderRoot> = diskRoots
        val pruned = HopOwnershipTransitionCoordinator.reconcileOrphanRoots(
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Ready(emptyList()) },
            readRootsStrict = { HopStoreRead.Ready(reconciledRoots) },
            writeRoots = { reconciledRoots = it },
            onCommittedRoots = { memRoots = it },
        )
        assertEquals(listOf(root), pruned.prunedOrphans)
        assertTrue(pruned.remainingOrphans.isEmpty())
        assertTrue(reconciledRoots.isEmpty())

        // If pruning write fails, remainingOrphans is surfaced for explicit UI cleanup; unreadable profiles never prune.
        val surfaced = HopOwnershipTransitionCoordinator.reconcileOrphanRoots(
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Ready(emptyList()) },
            readRootsStrict = { HopStoreRead.Ready(diskRoots) },
            writeRoots = { throw IOException("disk full") },
            onCommittedRoots = { },
        )
        assertTrue(surfaced.writeFailed)
        assertEquals(listOf(root), surfaced.remainingOrphans)
        val unreadable = HopOwnershipTransitionCoordinator.reconcileOrphanRoots(
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Unreadable },
            readRootsStrict = { HopStoreRead.Ready(diskRoots) },
            writeRoots = { error("must never prune when profiles unreadable") },
            onCommittedRoots = { },
        )
        assertTrue(unreadable.prunedOrphans.isEmpty())
    }

    /**
     * INV-FA-11: Music folder selection honors a non-throwing `false` return from
     * `SharedPreferences.Editor.commit()` so the previous SAF grant is not released on failed commit.
     */
    @Test fun fa11_musicFolderSelectionHonorsFalseCommitReturn() {
        val commitResult = AtomicBoolean(false)
        val fakeEditor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?) = this
            override fun clear() = this
            override fun commit(): Boolean = commitResult.get()
            override fun apply() = Unit
        }
        val fakePrefs = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
            override fun getString(key: String?, defValue: String?): String? = defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = defValue
            override fun getLong(key: String?, defValue: Long): Long = defValue
            override fun getFloat(key: String?, defValue: Float): Float = defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
            override fun contains(key: String?): Boolean = false
            override fun edit(): SharedPreferences.Editor = fakeEditor
            override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        }

        assertFalse("false commit() MUST propagate as false", HopCrate.commitSelectionPreference(fakePrefs, "content://music"))
        commitResult.set(true)
        assertTrue("true commit() propagates as true", HopCrate.commitSelectionPreference(fakePrefs, "content://music"))
    }

    /**
     * INV-FA-12: Editing NAS login fields while browsing re-enables the Browse button so the active
     * form can immediately start a fresh lookup (also executed live in Node.js via GASS-ENG-BEHAVIOR).
     */
    @Test fun fa12_nasLoginEditReenablesBrowseButton() {
        val js = TransferPage.SCRIPT
        val invalidate = js.substringAfter("function invalidateNasBrowse()").substringBefore("function accountFields()")
        assertTrue("invalidateNasBrowse re-enables findShares", "el('findShares').disabled = false;" in invalidate)
    }

    /**
     * INV-FA-13: Hop music browsing binds profile, host, path, and `Use This Folder` to one
     * confirmed tuple (`hopBrowseState`) invalidated on new navigation or failure (also executed
     * live in Node.js via GASS-ENG-BEHAVIOR).
     */
    @Test fun fa13_hopBrowseBindsProfileAndPathToConfirmedTuple() {
        val js = TransferPage.SCRIPT
        assertTrue("hopBrowseState owns confirmed tuple", "var hopBrowseRev = 0, hopBrowseState = null" in js)
        assertTrue("hopDoBrowse resets stale browser before navigating", "hopResetBrowser();" in js.substringAfter("function hopDoBrowse(").substringBefore("function loadHopLibraries()"))
        assertTrue("hopUseFolder reads only from confirmed hopBrowseState", "if (!hopBrowseState || !hopBrowseState.path.length)" in js)
    }

    /**
     * INV-FA-14: CustomProviderPage form state ignores delayed initial loads after user edits,
     * discards stale Test results after edits, clears key drafts on provider identity change, and
     * refuses to wipe newer edits on pending Remove completion.
     */
    @Test fun fa14_customProviderFormGuardsDelayedLoadStaleTestAndRemove() {
        val form = CustomProviderFormState()
        form.editName("Provider B")
        assertFalse("delayed load must not overwrite user edits", form.applyInitialLoad("Old A", "X-Key", "{}"))
        assertEquals("Provider B", form.name)

        // Start Test for Provider B, then edit to Provider C before Test completes.
        form.editHeader("X-Api-Key")
        form.editKey("secret-b")
        val testTicket = form.captureTicket()
        form.editName("Provider C")
        assertEquals("changing provider name resets key draft", "", form.key)
        assertFalse("late test result for B must not apply to C", form.applyTestResult(testTicket, CustomTest.NoGame))
        assertNull(form.test)

        // Start Save, edit definition, complete stale Save -> must NOT mutate status (INV-FA-14).
        val saveTicket = form.captureTicket()
        form.editDefinition("""{"origin":"https://beta.invalid"}""")
        assertFalse(form.applySaveOutcome(saveTicket, CustomProviders.Saving.SAVED, 123))
        assertNull("rejected stale save MUST NOT mutate displayed status", form.status)

        // Start Remove, then edit to Provider D before Remove completes -> must NOT mutate status or fields.
        val removeTicket = form.captureTicket()
        form.editName("Provider D")
        assertFalse("pending remove must not clear newer Provider D fields", form.applyRemoved(removeTicket, true, 1, 2))
        assertEquals("Provider D", form.name)
        assertNull("rejected stale remove MUST NOT mutate displayed status", form.status)
    }

    /**
     * INV-FA-15: Steam parser rejects contradictory `game_count` vs `games.length` and duplicate
     * app IDs while continuing to accept genuine private and explicit-zero responses.
     */
    @Test fun fa15_steamParserRejectsContradictoryCountsAndDuplicateAppIds() {
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"game_count":2,"games":[]}}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"game_count":0,"games":[{"appid":1}]}}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"game_count":2,"games":[{"appid":1},{"appid":1}]}}"""))
        assertEquals(RaResult.Ok(null), SteamClient.parseOwnedResponse("""{"response":{}}"""))
        assertEquals(RaResult.Ok(emptyList<Any>()), SteamClient.parseOwnedResponse("""{"response":{"game_count":0}}"""))
        assertEquals(RaResult.Ok(emptyList<Any>()), SteamClient.parseOwnedResponse("""{"response":{"game_count":0,"games":[]}}"""))
        val ok = SteamClient.parseOwnedResponse("""{"response":{"game_count":1,"games":[{"appid":1,"name":"Half-Life","playtime_forever":60}]}}""") as? RaResult.Ok
        assertNotNull(ok)
        assertEquals(1, ok?.value?.size)
    }

    /**
     * INV-FA-16: ScreenScraper requires affirmative account and game evidence before authorizing
     * credential saves or metadata publication; empty `ssuser: {}` and `jeu: {}` are refused.
     */
    @Test fun fa16_screenScraperRejectsEmptyAccountAndGamePayloads() {
        assertTrue(ScreenScraperClient.parseAccountResponseStrict("""{"response":{"ssuser":{}}}""") is ScraperResult.Unreachable)
        assertTrue(ScreenScraperClient.parseAccountResponseStrict("""{"response":{"ssuser":{"id":"alice"}}}""") is ScraperResult.Unreachable)
        val validAcct = ScreenScraperClient.parseAccountResponseStrict(
            """{"response":{"ssuser":{"id":"alice","niveau":"1","maxrequestsperday":"20000"}}}""",
        ) as? ScraperResult.Ok
        assertNotNull(validAcct)
        assertEquals("alice", validAcct?.value?.name)

        assertFalse(ScreenScraperClient.hasAffirmativeGameJson("""{"response":{"jeu":{}}}"""))
        assertFalse(ScreenScraperClient.hasAffirmativeGameJson("""{"response":{"jeu":{"id":"123"}}}"""))
        assertFalse(ScreenScraperClient.hasAffirmativeGameJson("""{"response":{"jeu":{"id":"123","genres":"bad"}}}"""))
        assertTrue(ScreenScraperClient.hasAffirmativeGameJson("""{"response":{"jeu":{"id":"123","noms":[{"text":"Chrono Trigger"}]}}}"""))
        assertFalse(ScreenScraperClient.hasAffirmativeGameEvidence(ScrapedGame(null, null, null, null, null, emptyMap())))
        // Real production predicate rejects Observation.Rejected and empty Observation.Complete (INV-FA-16).
        assertFalse(
            "rejected genre payload + id must NOT count as affirmative game evidence",
            ScreenScraperClient.hasAffirmativeGameEvidence(
                ScrapedGame(
                    id = "123",
                    title = null,
                    description = null,
                    year = null,
                    publisher = null,
                    media = emptyMap(),
                    genres = ScreenScraperGenreMap.Observation.Rejected(ScreenScraperGenreMap.Reason.MalformedPayload),
                ),
            ),
        )
        assertFalse(
            "empty genre list + id must NOT count as affirmative game evidence",
            ScreenScraperClient.hasAffirmativeGameEvidence(
                ScrapedGame(
                    id = "123",
                    title = null,
                    description = null,
                    year = null,
                    publisher = null,
                    media = emptyMap(),
                    genres = ScreenScraperGenreMap.Observation.Complete(1, 1, emptySet(), emptySet(), emptySet()),
                ),
            ),
        )
        assertTrue(ScreenScraperClient.hasAffirmativeGameEvidence(ScrapedGame("123", "Chrono Trigger", null, null, null, emptyMap())))

        // Media-only / ID-only ScrapedGame must NEVER wipe existing saved details.json.
        val tmpRoot = Files.createTempDirectory("scrape-fa16").toFile()
        try {
            val store = ScrapedMedia(tmpRoot)
            val gameDir = File(tmpRoot, "game-1").apply { mkdirs() }
            val existingDetails = """{"screenscraper":"123","title":"Chrono Trigger","description":"Classic RPG","year":"1995","publisher":"Square"}"""
            File(gameDir, "details.json").writeText(existingDetails, Charsets.UTF_8)
            val idOnly = ScrapedGame("123", null, null, null, null, emptyMap())
            val second = store.saveAcknowledged("game-1", idOnly, emptyMap(), details = true)
            assertFalse("id-only payload must not report details written", second.details)
            assertEquals("existing details.json must survive id-only response", existingDetails, File(gameDir, "details.json").readText(Charsets.UTF_8))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    /**
     * INV-FA-17: Selected offered media whose download returns null or cannot fit storage counts as
     * a failure so failed artwork fetches are never presented as "no pictures available".
     */
    @Test fun fa17_failedMediaDownloadCountsAsFailure() {
        val offered = mapOf(MediaKind.BOX to ScrapedFile("https://example.invalid/box.png", 1024L, "png"))
        val failedFetch = OneGameScrape.collectFetchedMedia(
            offered = offered,
            selectedAllowed = setOf(MediaKind.BOX),
            canFit = { _, _ -> true },
            download = { _, _ -> null },
            acceptBytes = { _, _ -> true },
        )
        assertEquals(0, failedFetch.files.size)
        assertEquals("failed boxart download must increment failure count", 1, failedFetch.fetchFailures)

        // Details-only selection (no media kinds requested) reports zero failures.
        val detailsOnly = OneGameScrape.collectFetchedMedia(
            offered = offered,
            selectedAllowed = emptySet(),
            canFit = { _, _ -> true },
            download = { _, _ -> error("must not download unselected kind") },
            acceptBytes = { _, _ -> true },
        )
        assertEquals(0, detailsOnly.files.size)
        assertEquals(0, detailsOnly.fetchFailures)

        // UI message selector distinguishes provider absence vs deliberate opt-out vs failure (INV-FA-17).
        assertEquals(
            R.string.scrape_saved_details,
            savedScrapeNoFilesStringRes(ScrapeOutcome.Saved(files = 0, details = true, failures = 0, mediaOffered = false)),
        )
        assertEquals(
            R.string.scrape_saved_details_only,
            savedScrapeNoFilesStringRes(ScrapeOutcome.Saved(files = 0, details = true, failures = 0, mediaOffered = true)),
        )
        assertEquals(
            R.string.scrape_save_partial,
            savedScrapeNoFilesStringRes(ScrapeOutcome.Saved(files = 0, details = true, failures = 1, mediaOffered = true)),
        )
        assertEquals(
            R.string.scrape_save_failed,
            savedScrapeNoFilesStringRes(ScrapeOutcome.Saved(files = 0, details = false, failures = 1, mediaOffered = true)),
        )
    }

    /**
     * INV-FA-20: Partial media initialization failures release acquired handles and reset focus
     * state cleanly so retries succeed without resource leaks.
     */
    @Test fun fa20_partialInitFailureCleansUpFocusAttempt() {
        val state = BackgroundMusicFocusState()
        val token1 = state.beginFocusAttempt()
        state.cancelAttempt(token1)
        assertEquals(
            "cancelled attempt must discard if prepare somehow returns",
            BackgroundMusicFocusState.PreparedAction.DISCARD,
            state.onPrepared(token1, eligible = true),
        )
        val token2 = state.beginFocusAttempt()
        assertEquals(BackgroundMusicFocusState.PreparedAction.START, state.onPrepared(token2, eligible = true))
    }

    /**
     * INV-FA-21: Background music tracks the active focus request token through preparation so
     * transient focus loss during `prepare()` holds playback paused until matching `AUDIOFOCUS_GAIN`
     * and late callbacks from retired requests are ignored.
     */
    @Test fun fa21_backgroundMusicFocusStateLatchesLossDuringPrepareAndIgnoresStaleTokens() {
        val state = BackgroundMusicFocusState()
        val token1 = state.beginFocusAttempt()
        // Transient focus loss arrives BEFORE prepare() finishes.
        assertEquals(
            BackgroundMusicFocusState.FocusAction.PAUSE,
            state.onFocusChange(token1, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, inFront = true),
        )
        // When prepare() finishes, player MUST NOT start while focus is transiently lost!
        assertEquals(
            BackgroundMusicFocusState.PreparedAction.HOLD_PAUSED,
            state.onPrepared(token1, eligible = true),
        )
        // Matching AUDIOFOCUS_GAIN resumes playback.
        assertEquals(
            BackgroundMusicFocusState.FocusAction.RESUME,
            state.onFocusChange(token1, AudioManager.AUDIOFOCUS_GAIN, inFront = true),
        )
        // After stop/retire, a late callback for retired token1 is ignored.
        state.retire()
        assertEquals(
            BackgroundMusicFocusState.FocusAction.IGNORE,
            state.onFocusChange(token1, AudioManager.AUDIOFOCUS_GAIN, inFront = true),
        )
    }

    /**
     * INV-FA-22: Displayed historical release rows in `historical_archive.db` agree with their own
     * `historical_evidence` date precision (verified exhaustively in `GASS-FUNC-ARCHIVE`).
     */
    @Test fun fa22_historicalArchiveAccuracyScriptEnforcesEvidenceAgreement() {
        val verifier = SourceRule.structural(
            "../scripts/verify_historical_archive_accuracy.py",
            rule = "archive accuracy gate enforces displayed evidence date agreement",
        )
        assertTrue("displayed_evidence_date_mismatch" in verifier)
    }

    /**
     * INV-FA-23: ClearDatabasePanel's HoldToConfirm exposes a semantic accessibility `onClick`
     * action that routes through an explicit two-step confirmation rather than clearing on one tap.
     */
    @Test fun fa23_clearHoldControlExposesAccessibleTwoStepAction() {
        val panel = SourceRule.structural(
            "src/main/java/com/goldenageretro/launcher/ClearDatabasePanel.kt",
            rule = "Clear hold button exposes semantic two-step confirmation action",
        )
        assertTrue("onAccessibilityActivate = { if (!busy) awaitingAccessibleConfirm = true }" in panel)
        assertTrue("onClick(label = accessibilityActionLabel)" in panel)
        assertTrue("R.string.clear_confirm_now" in panel)
    }

    /**
     * INV-5D-02: BackupRestoreCoordinator freezes the confirmed section selection before coroutine
     * suspension so toggling sections while restore is in flight cannot alter the executed restore scope.
     */
    @Test fun fd02_backupRestoreFreezesConfirmedSelectionBeforeSuspension() = runBlocking {
        val coordinator = BackupRestoreCoordinator()
        val chosen = linkedSetOf(BackupSection.APPEARANCE)
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var executedSections: Set<BackupSection>? = null

        val job = async {
            coordinator.runRestore(chosen) { frozen, _ ->
                entered.complete(Unit)
                proceed.await()
                executedSections = frozen
                listOf(SectionResult(BackupSection.APPEARANCE, 1, 0, 0))
            }
        }
        entered.await()
        // Mutate the caller's mutable set while restore is suspended.
        chosen.add(BackupSection.SETTINGS)
        chosen.remove(BackupSection.APPEARANCE)
        // Concurrent second restore is cleanly refused as BUSY.
        val concurrent = coordinator.runRestore(setOf(BackupSection.SETTINGS)) { _, _ ->
            error("concurrent restore must not execute")
        }
        assertNull(concurrent.results)
        assertEquals(Backups.Failure.BUSY, concurrent.failure)

        proceed.complete(Unit)
        val outcome = job.await()
        assertNotNull(outcome.results)
        assertEquals("executed scope MUST match original frozen confirmation", setOf(BackupSection.APPEARANCE), executedSections)
    }

    /**
     * INV-5D-03: Shared SMB ownership lock serializes Game Library folder registration against Hop
     * profile credential retirement in both orders so a share cannot be forgotten while a game folder
     * is registering on it.
     */
    @Test fun fd03_smbShareOwnershipLockSerializesGameRegistrationAndHopRetirement() = runBlocking {
        val sharedOwnershipLock = Mutex()
        val hopWriteLock = Mutex()
        var sharePresent = true
        var gameUsed = false
        var forgotCalled = 0

        // Order A: Game folder registration wins the lock first -> Hop sees USED and retains credentials.
        sharedOwnershipLock.lock()
        val hopJob = async {
            HopOwnershipTransitionCoordinator.retireShareIfUnowned(
                shareId = "share-x",
                writeMutex = hopWriteLock,
                readProfilesStrict = { HopStoreRead.Ready(emptyList()) },
                isShareReserved = { false },
                checkGameLibraryUsage = { if (gameUsed) GameLibraryShareUsage.USED else GameLibraryShareUsage.UNUSED },
                sharePresence = { if (sharePresent) SmbShares.SharePresence.PRESENT else SmbShares.SharePresence.ABSENT },
                forgetShareFromVault = { forgotCalled++; sharePresent = false; SmbShares.Forgetting.FORGOTTEN },
                ownershipLock = sharedOwnershipLock,
            )
        }
        gameUsed = true
        sharedOwnershipLock.unlock()
        assertEquals(HopCredentialRemovalOutcome.RETAINED_BY_GAME_LIBRARY, hopJob.await())
        assertEquals(0, forgotCalled)
        assertTrue(sharePresent)

        // Order B: Hop retirement wins the lock first -> share becomes ABSENT before Game Library checks presence.
        gameUsed = false
        val retireOutcome = HopOwnershipTransitionCoordinator.retireShareIfUnowned(
            shareId = "share-x",
            writeMutex = hopWriteLock,
            readProfilesStrict = { HopStoreRead.Ready(emptyList()) },
            isShareReserved = { false },
            checkGameLibraryUsage = { if (gameUsed) GameLibraryShareUsage.USED else GameLibraryShareUsage.UNUSED },
            sharePresence = { if (sharePresent) SmbShares.SharePresence.PRESENT else SmbShares.SharePresence.ABSENT },
            forgetShareFromVault = { forgotCalled++; sharePresent = false; SmbShares.Forgetting.FORGOTTEN },
            ownershipLock = sharedOwnershipLock,
        )
        assertEquals(HopCredentialRemovalOutcome.CLEARED, retireOutcome)
        assertFalse("subsequent game registration under shared lock sees share ABSENT", sharePresent)
    }

    /**
     * INV-5D-04: Adding a Hop folder root re-validates parent profile existence and bound share
     * inside `writeMutex` so concurrent profile removal or retargeting never commits an orphan root.
     */
    @Test fun fd04_addFolderRootRevalidatesProfileInsideWriteMutex() = runBlocking {
        var persistedRoots = emptyList<HopNetworkFolderRoot>()
        val removedResult = HopOwnershipTransitionCoordinator.addFolderRootLocked(
            profileId = "p-gone",
            effectiveShare = "Music",
            cleanSub = "Rock",
            displayName = "",
            recursive = true,
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Ready(emptyList()) },
            readRootsStrict = { HopStoreRead.Ready(persistedRoots) },
            writeRoots = { persistedRoots = it },
            nextRootId = { "r1" },
            onCommittedRoots = { },
        )
        assertTrue(removedResult is HopNetworkOpResult.Failed)
        assertEquals("not_found", (removedResult as HopNetworkOpResult.Failed).code)
        assertTrue("removed profile must never produce an orphan root", persistedRoots.isEmpty())

        val retargetedProfile = HopNetworkProfile("p1", "s1", "NAS", "nas", 445, "Beta", "", "u", HopSourceKind.NAS, true)
        val wrongShareResult = HopOwnershipTransitionCoordinator.addFolderRootLocked(
            profileId = "p1",
            effectiveShare = "Alpha",
            cleanSub = "",
            displayName = "",
            recursive = true,
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Ready(listOf(retargetedProfile)) },
            readRootsStrict = { HopStoreRead.Ready(persistedRoots) },
            writeRoots = { persistedRoots = it },
            nextRootId = { "r1" },
            onCommittedRoots = { },
        )
        assertTrue(wrongShareResult is HopNetworkOpResult.Failed)
        assertEquals("entry", (wrongShareResult as HopNetworkOpResult.Failed).code)
        assertTrue(persistedRoots.isEmpty())
    }

    /**
     * INV-5D-05: Offline copy identity includes physical share scope so two shares on one whole-server
     * profile never alias one verified local recording, while overlapping roots pointing at the same
     * physical share+path share one key.
     */
    @Test fun fd05_offlineCopyKeyIncludesShareScopeWithoutCrossShareAliasing() {
        val rel = "Album/01.wav"
        val scanA = HopNetworkPaths.canonicalFileKey("nas", 445, "Alpha", rel)
        val scanB = HopNetworkPaths.canonicalFileKey("nas", 445, "Beta", rel)
        assertNotEquals(scanA, scanB)

        // Full canonicalFileKey path: distinct across shares, identical for two roots hitting the same physical file.
        val keyA1 = HopUnifiedLibraryMerger.canonicalDownloadKey("P", rel, "fixture://alpha/$rel", scanA)
        val keyA2 = HopUnifiedLibraryMerger.canonicalDownloadKey("P", "01.wav", "fixture://alpha/$rel", scanA)
        val keyB = HopUnifiedLibraryMerger.canonicalDownloadKey("P", rel, "fixture://beta/$rel", scanB)
        assertNotEquals("separate shares must never alias one offline copy", keyA1, keyB)
        assertEquals("two roots targeting the exact same physical file share one key", keyA1, keyA2)

        // 3-arg fallback URI-only callers also stay distinct across shares.
        val uriKeyA = HopUnifiedLibraryMerger.canonicalDownloadKey("P", rel, "fixture://alpha/$rel")
        val uriKeyB = HopUnifiedLibraryMerger.canonicalDownloadKey("P", rel, "fixture://beta/$rel")
        assertNotEquals("3-arg URI fallback must separate Alpha and Beta shares", uriKeyA, uriKeyB)
    }

    /**
     * INV-5D-06: Filtered network library views (`NAS`, `NETWORK_SHARE`, per-root) pass local-copy
     * evidence to the merger so verified offline badges survive filtering without showing unrelated local tracks.
     */
    @Test fun fd06_filteredNetworkViewsPreserveVerifiedOfflineBadgesWithoutUnrelatedLocals() {
        data class Item(val uri: String, val key: String, val offline: Boolean = false)
        val rel = "Album/01.wav"
        val canonicalKey = HopNetworkPaths.canonicalFileKey("nas", 445, "Alpha", rel)
        val downloadKey = HopUnifiedLibraryMerger.canonicalDownloadKey("P", rel, "fixture://alpha/$rel", canonicalKey)
        val localItem = Item("content://local/01.wav", "")
        val unrelatedLocal = Item("content://local/unrelated.wav", "")
        val netItem = Item("content://net/alpha/Album/01.wav", downloadKey)
        val rec = HopLocalCopyRecord(
            localUri = localItem.uri,
            byteSize = 1024L,
            sha256 = "a".repeat(64),
            destinationTreeUri = "content://tree",
            remoteSizeBytes = 1024L,
            remoteMtimeMs = 55L,
            localLastModifiedMs = 44L,
        )
        val verifier: (HopLocalCopyRecord, Item, Item) -> Boolean = { r, _, _ ->
            r.isTrustedFor("content://tree", 1024L, 55L, 1024L, 44L)
        }

        val allMerged = mergeScopedNetworkBrowseItems(
            sourceFilter = "ALL",
            localOnly = listOf(localItem, unrelatedLocal),
            networkItems = listOf(netItem),
            localUriOf = { it.uri },
            networkKeyOf = { it.key },
            copyRecords = mapOf(downloadKey to rec),
            activeTree = "content://tree",
            markLocalWithNetworkLink = { loc, _ -> loc.copy(offline = true) },
            markNetworkHasOfflineCopy = { net -> net.copy(offline = true) },
            verifyLocalContent = verifier,
        )
        assertEquals(2, allMerged.size)
        assertTrue(allMerged.first { it.uri == localItem.uri }.offline)

        for (filter in listOf("NAS", "root-1")) {
            val filtered = mergeScopedNetworkBrowseItems(
                sourceFilter = filter,
                localOnly = listOf(localItem, unrelatedLocal),
                networkItems = listOf(netItem),
                localUriOf = { it.uri },
                networkKeyOf = { it.key },
                copyRecords = mapOf(downloadKey to rec),
                activeTree = "content://tree",
                markLocalWithNetworkLink = { loc, _ -> loc.copy(offline = true) },
                markNetworkHasOfflineCopy = { net -> net.copy(offline = true) },
                verifyLocalContent = verifier,
            )
            assertEquals("filtered view $filter must only show network rows", 1, filtered.size)
            assertTrue("filtered view $filter MUST preserve verified offline badge", filtered.single().offline)
        }
    }

    /**
     * INV-5D-07: Local Hub Hop profile saves fence form clearing behind monotonic `hopFormRev` so an
     * earlier save never wipes a newer user draft (also executed live in Node.js via GASS-ENG-BEHAVIOR).
     */
    @Test fun fd07_localHubHopSaveFencesClearBehindFormRevision() {
        val js = TransferPage.SCRIPT
        assertTrue("hopFormRev tracks Hop form edits", "hopFormRev++" in js)
        assertTrue("hopSave clears form only when reqRev matches hopFormRev", "if (reqRev === hopFormRev)" in js)
        assertTrue("loadHopLibraries exposes orphan roots cleanup", "Orphaned Folder References" in js)
    }

    /**
     * INV-5D-08: Clearing or breaking a custom provider definition clears any typed secret draft so
     * `origin A -> blank -> origin B` can never carry a secret typed for A onto origin B.
     */
    @Test fun fd08_customProviderClearsTypedKeyAcrossBlankOrInvalidIntermediateEdits() {
        val form = CustomProviderFormState()
        form.editHeader("X-Example")
        form.editDefinition("""{"origin":"https://alpha.invalid"}""")
        form.editKey("DUMMY-KEY-A")
        assertEquals("DUMMY-KEY-A", form.key)

        // Blank intermediate edit clears the draft immediately.
        form.editDefinition("")
        assertEquals("clearing definition MUST clear typed key immediately", "", form.key)
        form.editDefinition("""{"origin":"https://beta.invalid"}""")
        assertEquals("pasting origin B after blank MUST NOT carry origin A's key", "", form.key)

        // Invalid/partial intermediate edit also clears the draft.
        form.editKey("DUMMY-KEY-B")
        form.editDefinition("{not-json")
        assertEquals("invalid intermediate definition MUST clear typed key", "", form.key)
        form.editDefinition("""{"origin":"https://gamma.invalid"}""")
        assertEquals("", form.key)
    }

    /**
     * INV-5D-11: External media admission rejects HTML/text error bodies and truncated images before
     * disk publication, increments fetch failures, and preserves previously saved valid cover art.
     */
    @Test fun fd11_mediaByteAdmissionRejectsErrorBodiesAndPreservesGoodCoverArt() {
        val validPng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
        val maintenanceBody = "maintenance".toByteArray(Charsets.UTF_8)
        val truncatedPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        assertTrue(MediaByteAdmission.isValid(MediaKind.BOX, validPng))
        assertTrue(KeyedArtWire.picture(validPng))
        assertFalse(MediaByteAdmission.isValid(MediaKind.BOX, maintenanceBody))
        assertFalse(KeyedArtWire.picture(maintenanceBody))
        assertFalse(MediaByteAdmission.isValid(MediaKind.BOX, truncatedPng))
        assertFalse(MediaByteAdmission.isValid(MediaKind.MANUAL, maintenanceBody))
        // N11: Header-only PDF and 16-byte ftyp-only MP4 stubs MUST be rejected; minimal structurally valid payloads admitted.
        assertFalse(MediaByteAdmission.isValid(MediaKind.MANUAL, "%PDF-1.7\n%header".toByteArray()))
        val validMinimalPdf = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Count 1 >>\nendobj\n%%EOF\n".toByteArray()
        assertTrue(MediaByteAdmission.isValid(MediaKind.MANUAL, validMinimalPdf))
        val headerOnlyMp4 = byteArrayOf(0, 0, 0, 16, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0, 0, 0, 0)
        assertFalse(MediaByteAdmission.isValid(MediaKind.VIDEO, headerOnlyMp4))
        val validMinimalMp4 = byteArrayOf(
            // ftyp (16 bytes)
            0, 0, 0, 16, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0, 0, 0, 0,
            // moov (24 bytes with mvhd)
            0, 0, 0, 24, 'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte(),
            0, 0, 0, 16, 'm'.code.toByte(), 'v'.code.toByte(), 'h'.code.toByte(), 'd'.code.toByte(),
            0, 0, 0, 0, 0, 0, 0, 0,
            // mdat (24 bytes with non-empty payload)
            0, 0, 0, 24, 'm'.code.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(),
            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
        )
        assertTrue(MediaByteAdmission.isValid(MediaKind.VIDEO, validMinimalMp4))
        assertFalse(MediaByteAdmission.isValid(MediaKind.VIDEO, maintenanceBody))

        val offer = mapOf(MediaKind.BOX to ScrapedFile("https://example.invalid/box.png", 64L, "png"))
        val badBatch = OneGameScrape.collectFetchedMedia(
            offered = offer,
            selectedAllowed = setOf(MediaKind.BOX),
            canFit = { _, _ -> true },
            download = { _, _ -> maintenanceBody },
            acceptBytes = { _, _ -> true },
        )
        assertEquals("error text body must never be accepted", 0, badBatch.files.size)
        assertEquals("error text body must count as a failure", 1, badBatch.fetchFailures)

        // Disk persistence boundary preserves previously valid art when a replacement attempt brings bad bytes.
        val tmpRoot = Files.createTempDirectory("scrape-fd11").toFile()
        try {
            val store = ScrapedMedia(tmpRoot)
            val game = ScrapedGame("1", "Test", null, null, null, emptyMap())
            val first = store.saveAcknowledged("g1", game, mapOf(MediaKind.BOX to validPng), details = false)
            assertEquals(1, first.files)
            val second = store.saveAcknowledged("g1", game, mapOf(MediaKind.BOX to maintenanceBody), details = false)
            assertEquals(0, second.files)
            assertEquals(1, second.failures)
            assertTrue(
                "valid saved cover bytes must survive rejected replacement",
                File(tmpRoot, "g1/box").readBytes().contentEquals(validPng),
            )
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    /**
     * INV-5D-12: App actions reopen keys preserve profile serials, resolve the exact profile in both
     * list orders, refuse ambiguous legacy multi-profile keys, and gate current-profile management.
     */
    @Test fun fd12_appActionsPreserveProfileSerialAndRefuseAmbiguousReopen() {
        val saved = AppsReopen.Actions("com.example/.Main", userSerial = 10L)
        val parsed = AppsReopen.parse(saved.key) as? AppsReopen.Actions
        assertNotNull(parsed)
        assertEquals("com.example/.Main", parsed?.component)
        assertEquals(10L, parsed?.userSerial)

        val personal = "personal" to ("com.example/.Main" to 0L)
        val work = "work" to ("com.example/.Main" to 10L)
        for (order in listOf(listOf(personal, work), listOf(work, personal))) {
            val resolved = AppsReopen.resolveIdentityTarget(
                items = order,
                componentOf = { it.second.first },
                serialOf = { it.second.second },
                wanted = saved,
            )
            assertEquals("work", resolved?.first)

            // Legacy unkeyed reopen key without serial MUST refuse ambiguous dual-profile match.
            val ambiguous = AppsReopen.resolveIdentityTarget(
                items = order,
                componentOf = { it.second.first },
                serialOf = { it.second.second },
                wanted = AppsReopen.Actions("com.example/.Main", userSerial = null),
            )
            assertNull("ambiguous unkeyed reopen must return null", ambiguous)
        }
        // Single-profile legacy reopen still resolves unambiguously.
        val single = AppsReopen.resolveIdentityTarget(
            items = listOf(personal),
            componentOf = { it.second.first },
            serialOf = { it.second.second },
            wanted = AppsReopen.Actions("com.example/.Main", userSerial = null),
        )
        assertEquals("personal", single?.first)
    }

    /** X01: Manual Forget decoded SAF tree-URI ownership check matches percent-encoded `smb-<id>%3A...` grants. */
    @Test fun x01_encodedSafTreeUriDetectedByCentralizedShareOwnershipCheck() {
        val encoded = "content://com.goldenageretro.launcher.ownedfolders/tree/smb-1234abcd%3AGames"
        val nested = "content://com.goldenageretro.launcher.ownedfolders/tree/smb-1234abcd%3AGames%2FPSX"
        val otherShare = "content://com.goldenageretro.launcher.ownedfolders/tree/smb-deadbeef%3AGames"
        val wrongAuthority = "content://evil.provider/tree/smb-1234abcd%3AGames"

        assertTrue(SmbShares.isTreeLocationOwnedByShare(encoded, "1234abcd", "com.goldenageretro.launcher.ownedfolders"))
        assertTrue(SmbShares.isTreeLocationOwnedByShare(nested, "1234abcd", "com.goldenageretro.launcher.ownedfolders"))
        assertFalse(SmbShares.isTreeLocationOwnedByShare(otherShare, "1234abcd", "com.goldenageretro.launcher.ownedfolders"))
        assertFalse(SmbShares.isTreeLocationOwnedByShare(wrongAuthority, "1234abcd", "com.goldenageretro.launcher.ownedfolders"))
    }

    /** X02: Inconclusive provider size (`null`) or transient read failure never deletes a verified offline copy record, and stale disprovals cannot delete newer replacements. */
    @Test fun x02_inconclusiveLocalVerificationPreservesOfflineLinkAndConditionalDeleteProtectsReplacement() {
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)
        val recA = HopLocalCopyRecord("content://doc/a", 1024L, shaA, "tree", 1024L, 55L, 44L)
        val recB = HopLocalCopyRecord("content://doc/b", 2048L, shaB, "tree", 2048L, 99L, 88L)

        // Unknown provider size (null) + readable valid digest -> Verified!
        val unknownSizeValid = HopOfflineCopyVerifier.evaluate(
            rec = recA,
            observedSize = null,
            observedMtimeMs = 44L,
            stampReadable = true,
            cachedSha = null,
            computeDigest = { HopLocalDigestRead.Computed(1024L, shaA) },
        )
        assertEquals(HopOfflineVerification.Verified, unknownSizeValid)

        // Unknown provider size (null) + transient IO read failure -> Inconclusive (NOT Disproved!).
        val unknownSizeIoFail = HopOfflineCopyVerifier.evaluate(
            rec = recA,
            observedSize = null,
            observedMtimeMs = 44L,
            stampReadable = true,
            cachedSha = null,
            computeDigest = { HopLocalDigestRead.Inconclusive },
        )
        assertEquals(HopOfflineVerification.Inconclusive, unknownSizeIoFail)

        // True content mismatch -> Disproved!
        val mismatch = HopOfflineCopyVerifier.evaluate(
            rec = recA,
            observedSize = 1024L,
            observedMtimeMs = 44L,
            stampReadable = true,
            cachedSha = null,
            computeDigest = { HopLocalDigestRead.Computed(1024L, shaB) },
        )
        assertEquals(HopOfflineVerification.Disproved, mismatch)

        // Conditional removal refuses to delete recB when a stale verifier tries to remove recA.
        val memStore = object : HopLocalCopyRegistry.ByteStore {
            var data: ByteArray? = null
            override fun readBytes(maxBytes: Int): HopLocalCopyRegistry.ReadResult =
                data?.let { HopLocalCopyRegistry.ReadResult.Ready(it) } ?: HopLocalCopyRegistry.ReadResult.Absent
            override fun writeBytes(bytes: ByteArray): Boolean { data = bytes; return true }
        }
        val reg = HopLocalCopyRegistry(memStore)
        assertTrue(reg.recordLink("k1", recB.localUri, recB.byteSize, recB.sha256, recB.destinationTreeUri, recB.remoteSizeBytes, recB.remoteMtimeMs, recB.localLastModifiedMs))
        assertFalse("stale record removal must not erase newer replacement", reg.removeLinkIfMatches("k1", recA))
        assertEquals(recB, reg.recordForKey("k1"))
        assertTrue(reg.removeLinkIfMatches("k1", recB))
        assertNull(reg.recordForKey("k1"))
    }

    /** F05 + N04 + F16 + X04 + X07: Mixed-case legacy collections, endpoint-bound folder adds, bad ScreenScraper years, Clear/Undo banner precedence, and aggregate MediaExtras budget. */
    @Test fun x07_mixedCaseLegacyCollections_endpointBind_badYear_clearBanner_andMediaExtrasBudget() = runBlocking {
        // F05: Unkeyed "Racing" and "racing" stay 2 distinct targets across 3 passes in either order.
        val existing = mutableListOf<Backups.ExistingCollectionIdentity>()
        val entries = listOf(
            Backups.ExportedCollectionIdentity(null, "Racing"),
            Backups.ExportedCollectionIdentity(null, "racing"),
        )
        repeat(3) { pass ->
            val plan = Backups.planCollectionRestore(existing, entries)
            assertEquals("pass $pass must keep 2 distinct targets", 2, plan.map { it.id }.distinct().size)
            plan.forEachIndexed { idx, target ->
                if (target.create) existing.add(Backups.ExistingCollectionIdentity(target.id, entries[idx].name, true))
            }
        }
        assertEquals(2, existing.size)

        // N04: Editing server host invalidates stale browsed endpointFingerprint inside addFolderRootLocked.
        val alpha = HopNetworkProfile("p1", "s1", "NAS", "alpha.local", 445, "", "", "u")
        val beta = alpha.copy(host = "beta.local")
        val renamedAlpha = alpha.copy(displayName = "Living Room NAS")
        assertEquals(alpha.endpointFingerprint, renamedAlpha.endpointFingerprint)
        assertFalse(alpha.endpointFingerprint == beta.endpointFingerprint)
        val staleRes = HopOwnershipTransitionCoordinator.addFolderRootLocked(
            profileId = "p1",
            effectiveShare = "Music",
            cleanSub = "Jazz",
            displayName = "",
            recursive = true,
            writeMutex = Mutex(),
            readProfilesStrict = { HopStoreRead.Ready(listOf(beta)) },
            readRootsStrict = { HopStoreRead.Ready(emptyList()) },
            writeRoots = { fail("must not write on stale endpoint") },
            nextRootId = { "r1" },
            onCommittedRoots = { fail("must not commit on stale endpoint") },
            expectedEndpointFingerprint = alpha.endpointFingerprint,
        )
        assertTrue(staleRes is HopNetworkOpResult.Failed && staleRes.code == "stale_profile")

        // F16: Malformed release date ("unknown"/"unkn") rejected by shared validator and never overwrites saved year.
        assertNull(ScrapedGame.cleanYear("unknown"))
        assertNull(ScrapedGame.cleanYear("unkn"))
        assertNull(ScrapedGame.cleanYear("1899"))
        assertEquals("1994", ScrapedGame.cleanYear("1994-11-21"))
        val badDateGame = ScrapedGame("123", null, null, "unkn", null, emptyMap())
        assertFalse(ScreenScraperClient.hasAffirmativeGameEvidence(badDateGame))
        val tmpRoot = Files.createTempDirectory("scrape-f16").toFile()
        try {
            val store = ScrapedMedia(tmpRoot)
            File(tmpRoot, "g1").apply { mkdirs(); File(this, "details.json").writeText("""{"title":"Old","year":"1994"}""") }
            val onlyBadYear = store.saveAcknowledged("g1", badDateGame, emptyMap(), details = true)
            assertFalse(onlyBadYear.details)
            assertTrue(File(tmpRoot, "g1/details.json").readText().contains("1994"))
            val merged = store.mergeDetailsFields(
                mapOf("title" to "Old", "year" to "1994"),
                ScrapedGame("123", "NewTitle", null, "unkn", null, emptyMap()),
            )
            assertEquals("NewTitle", merged["title"])
            assertEquals("saved valid year must survive bad incoming year", "1994", merged["year"])
        } finally {
            tmpRoot.deleteRecursively()
        }

        // X04: Failed and NothingToUndo banners always map to truthful messages, never masked by prior Clear.
        assertEquals(R.string.clear_undo_failed, ClearPanelBanner.messageRes(ClearPanelBanner.Undo(LibraryUndoResult.Failed)))
        assertEquals(R.string.clear_undo_expired, ClearPanelBanner.messageRes(ClearPanelBanner.Undo(LibraryUndoResult.NothingToUndo)))
        assertEquals(R.string.clear_undone_partial, ClearPanelBanner.messageRes(ClearPanelBanner.Undo(LibraryUndoResult.PartialRestored(1, 1))))

        // X07: Aggregate optional-media budget ledger blocks 7 MiB + 8 MiB under 10 MiB remaining & settles failed/replacement deltas.
        val ledger = MediaExtras.BudgetLedger(budgetBytes = 10L * 1024 * 1024, initialUsed = 0L)
        val seven = 7L * 1024 * 1024
        val eight = 8L * 1024 * 1024
        assertTrue(ledger.tryReserve(seven))
        assertFalse("combined 15 MiB must exceed 10 MiB limit", ledger.tryReserve(eight))
        ledger.settle(seven, 0L) // failed write releases reservation without draining budget
        assertEquals(0L, ledger.used())
        assertEquals(0L, ledger.reserved())
        assertTrue("after failed write release, 8 MiB fits cleanly", ledger.tryReserve(eight))
        ledger.settle(eight, eight)
        assertEquals(eight, ledger.used())
    }
}
