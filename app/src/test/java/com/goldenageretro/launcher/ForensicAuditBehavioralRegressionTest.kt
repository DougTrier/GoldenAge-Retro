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
import com.goldenageretro.launcher.appearance.BackgroundMusicFocusState
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.GameEditsBackup
import com.goldenageretro.launcher.custom.CustomProviderFormState
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.custom.CustomTest
import com.goldenageretro.launcher.hop.GameLibraryShareUsage
import com.goldenageretro.launcher.hop.HopCrate
import com.goldenageretro.launcher.hop.HopCredentialRemovalOutcome
import com.goldenageretro.launcher.hop.HopFolderGrantCoordinator
import com.goldenageretro.launcher.hop.HopNetworkFolderRoot
import com.goldenageretro.launcher.hop.HopNetworkOpResult
import com.goldenageretro.launcher.hop.HopNetworkProfile
import com.goldenageretro.launcher.hop.HopOwnershipTransitionCoordinator
import com.goldenageretro.launcher.hop.HopSourceKind
import com.goldenageretro.launcher.hop.HopStoreRead
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.SteamClient
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapedFile
import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.launcher.transfer.TransferPage
import com.goldenageretro.persistence.LibraryClearResult
import java.io.IOException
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

        // Legacy unkeyed archive with two same-name collections must NOT merge them into one collection.
        val legacyPlan = Backups.planCollectionRestore(
            existing = existing,
            entries = listOf(
                Backups.ExportedCollectionIdentity(null, "Racing"),
                Backups.ExportedCollectionIdentity(null, "Racing"),
            ),
        )
        assertTrue(legacyPlan[0].create)
        assertTrue(legacyPlan[1].create)
        assertNotEquals(legacyPlan[0].id, legacyPlan[1].id)
        assertNotEquals(localRacing, legacyPlan[0].id)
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
        assertTrue("hopBrowseState owns confirmed tuple", "var hopBrowseRev = 0, hopBrowseState = null;" in js)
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

        // Start Remove, then edit to Provider D before Remove completes.
        val removeTicket = form.captureTicket()
        form.editName("Provider D")
        assertFalse("pending remove must not clear newer Provider D fields", form.applyRemoved(removeTicket, true, 1, 2))
        assertEquals("Provider D", form.name)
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
        assertTrue(ScreenScraperClient.hasAffirmativeGameJson("""{"response":{"jeu":{"id":"123","noms":[{"text":"Chrono Trigger"}]}}}"""))
        assertFalse(ScreenScraperClient.hasAffirmativeGameEvidence(ScrapedGame(null, null, null, null, null, emptyMap())))
        assertTrue(ScreenScraperClient.hasAffirmativeGameEvidence(ScrapedGame("123", "Chrono Trigger", null, null, null, emptyMap())))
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
}
