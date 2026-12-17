/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import com.goldenageretro.launcher.bios.BiosIdentity
import com.goldenageretro.launcher.bios.BiosScan
import com.goldenageretro.launcher.capture.CaptureShortcut
import com.goldenageretro.launcher.capture.ComputerDestinationMatch
import com.goldenageretro.launcher.capture.StreamDestination
import com.goldenageretro.launcher.capture.StreamService
import com.goldenageretro.launcher.capture.matchComputerDestination
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.RetroAchievementsClient
import com.goldenageretro.launcher.keys.SteamClient
import com.goldenageretro.launcher.keys.SteamRefreshPlan
import com.goldenageretro.launcher.keys.planSteamRefresh
import com.goldenageretro.launcher.shortcuts.GameStreamHost
import com.goldenageretro.launcher.shortcuts.LeftRunning
import com.goldenageretro.launcher.shortcuts.VerifiedQuitOutcome
import com.goldenageretro.launcher.transfer.TransferAccounts
import com.goldenageretro.launcher.transfer.TransferFolderPage1200
import com.goldenageretro.launcher.transfer.TransferPage
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic runtime behavioral regression suite for the twelve exploratory audit invariants
 * (`INV-EX-01`..`INV-EX-12`), codifying three release-wide architectural rules:
 * 1. Ambiguity never authorizes an operation (`INV-EX-02`, `INV-EX-05`, `INV-EX-08`).
 * 2. Every operation remains bound to its original target; selection edits invalidate stale
 *    requests and responses (`INV-EX-01`, `INV-EX-03`, `INV-EX-09`, `INV-EX-10`, `INV-EX-11`, `INV-EX-12`).
 * 3. Partial success never masquerades as complete success, and previously valid data survives
 *    incomplete scans and indeterminate provider responses (`INV-EX-04`, `INV-EX-06`, `INV-EX-07`).
 */
class ExploratoryAuditBehavioralRegressionTest {

    /**
     * INV-EX-01: Switching streaming services on the Local Hub clears and re-masks the stream-key
     * draft and custom server URL so a key entered for one service is never sent under another.
     */
    @Test fun ex01_streamKeyDraftClearsAndRemasksOnServiceChange() {
        val js = TransferPage.SCRIPT
        val onChange = js.substringAfter("el('service').onchange = function () {").substringBefore("};")
        assertTrue("service change bumps stream revision", "streamRev++" in onChange)
        assertTrue("service change clears and re-masks stream key", "resetStreamSecret()" in onChange)
        assertTrue("service change clears custom server draft", "el('server').value = ''" in onChange)
        assertTrue("resetStreamSecret masks field back to password", "el('streamKey').type = 'password'" in js)
    }

    /**
     * INV-EX-02: Computer-sent stream keys replace an existing destination automatically only when
     * exactly one saved destination matches `(service, server)` (or an explicit destination ID is
     * given); multiple matching destinations are refused as ambiguous without overwriting any key.
     */
    @Test fun ex02_streamDestinationsRefuseAmbiguousMultiDestinationOverwrite() {
        val url = requireNotNull(StreamService.YouTube.server)
        val first = StreamDestination(UUID.randomUUID(), StreamService.YouTube, url, selected = true)
        val second = StreamDestination(UUID.randomUUID(), StreamService.YouTube, url, selected = false)
        val twitch = StreamDestination(UUID.randomUUID(), StreamService.Twitch, requireNotNull(StreamService.Twitch.server), selected = true)

        assertEquals(ComputerDestinationMatch.None, matchComputerDestination(listOf(twitch), StreamService.YouTube, url))
        assertEquals(ComputerDestinationMatch.Unique(first), matchComputerDestination(listOf(first, twitch), StreamService.YouTube, url))
        assertEquals(
            "multiple YouTube destinations must refuse ambiguous overwrite",
            ComputerDestinationMatch.Ambiguous,
            matchComputerDestination(listOf(first, second), StreamService.YouTube, url),
        )
        assertEquals(
            "explicit destination UUID resolves ambiguity safely",
            ComputerDestinationMatch.Unique(second),
            matchComputerDestination(listOf(first, second), StreamService.YouTube, url, targetId = second.id),
        )
        assertEquals(
            "unknown explicit destination UUID refuses rather than falling back to first match",
            ComputerDestinationMatch.Ambiguous,
            matchComputerDestination(listOf(first, second), StreamService.YouTube, url, targetId = UUID.randomUUID()),
        )
    }

    /**
     * INV-EX-03: Local Hub NAS browsing binds displayed paths and in-flight browse replies to a
     * monotonic browse revision and host snapshot; editing server/login fields invalidates stale
     * browse state and out-of-order replies are discarded.
     */
    @Test fun ex03_nasBrowserInvalidatesOnServerEditAndDiscardsStaleReplies() {
        val js = TransferPage.SCRIPT
        assertTrue("NAS browse increments monotonic revision", "var rev = ++nasBrowseRev" in js)
        assertTrue("NAS browse discards out-of-order replies", "if (rev !== nasBrowseRev || acctRev !== accountRev) return;" in js)
        assertTrue(
            "editing host/domain invalidates browse state",
            "el('accountHost').oninput" in js && "el('accountDomain').oninput" in js && "invalidateNasBrowse()" in js,
        )
        assertTrue("Use this folder verifies host matches browsed host", "el('accountHost').value.trim() !== nasBrowseHost" in js)
    }

    /**
     * INV-EX-04: Saving a NAS share with folder registration reports credential storage and Game
     * folders registration outcomes distinctly so a running scan or refused folder addition never
     * masquerades as full success and allows folder retry without re-entering credentials.
     */
    @Test fun ex04_nasFolderAttachReportsDistinctPartialOutcomeAndSanitizesRetryPath() {
        assertEquals(
            TransferAccounts.FolderAttachState.ScanRunning,
            TransferAccounts.classifyFolderAttach(scanRunning = true, outcome = null),
        )
        assertEquals(
            TransferAccounts.FolderAttachState.Failed,
            TransferAccounts.classifyFolderAttach(scanRunning = false, outcome = null),
        )
        assertEquals(
            TransferAccounts.FolderAttachState.Failed,
            TransferAccounts.classifyFolderAttach(scanRunning = false, outcome = LibraryFolderSelectionResult.Cancelled),
        )
        assertEquals(
            TransferAccounts.FolderAttachState.Added,
            TransferAccounts.classifyFolderAttach(scanRunning = false, outcome = LibraryFolderSelectionResult.Ready(reconnected = false)),
        )
        assertEquals(
            TransferAccounts.FolderAttachState.AlreadyIncluded,
            TransferAccounts.classifyFolderAttach(scanRunning = false, outcome = LibraryFolderSelectionResult.AlreadyIncluded("Games")),
        )
        assertEquals("Games/PS1", TransferAccounts.cleanRelativeShareFolder("/Games\\PS1/"))
        assertNull("traversal segment must be refused", TransferAccounts.cleanRelativeShareFolder("Games/../Secret"))
        assertNull("dot segment must be refused", TransferAccounts.cleanRelativeShareFolder("./Games"))
    }

    /**
     * INV-EX-05: Missing-file recovery refuses ambiguous bare filenames across root and nested
     * missing entries rather than binding the bare filename to a root match by shortcut.
     */
    @Test fun ex05_missingDiscPickerRequiresUniqueBasenameForBareFiles() {
        val js = TransferFolderPage1200.SCRIPT
        val fn = js.substringAfter("function selectedMissingPaths(").substringBefore("el('missingFiles').onchange")
        assertTrue("distinguishes explicit relative path from bare filename", "var hasRelativePath = relative.indexOf('/') >= 0;" in fn)
        assertTrue("checks unique match count", "if (matches.length !== 1 || seen.has(matches[0])) return null;" in fn)
    }

    /**
     * INV-EX-06: BIOS scanning treats nested directory read failures, depth truncation, and
     * candidate file read failures as incomplete (`complete = false`) so an incomplete scan never
     * overwrites a previously saved complete BIOS inventory, while intentional policy skips remain complete.
     */
    @Test fun ex06_nestedBiosReadFailurePreservesPreviousSavedInventory() {
        val root = Files.createTempDirectory("ex06-bios").toFile()
        try {
            val bytes = ByteArray(4096) { (it * 5).toByte() }
            val expectedMd5 = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
            val identity = object : BiosIdentity {
                override val sizes = setOf(4096L)
                override fun platforms(size: Long, md5: String) =
                    if (size == 4096L && md5 == expectedMd5) setOf("playstation") else emptySet()
            }
            val nestedBiosDir = File(root, "Emulation/BIOS").apply { mkdirs() }
            File(nestedBiosDir, "scph5501.bin").writeBytes(bytes)
            // Intentional policy exclusion under Android/data must not mark a healthy scan incomplete.
            File(root, "Android/data/other.app/files").apply { mkdirs() }
            File(root, "Android/data/other.app/files/scph5501.bin").writeBytes(bytes)

            val healthy = BiosScan.scan(listOf(root), identity, 1L, { true })
            assertTrue("healthy scan with Android/data exclusion is complete", healthy.complete)
            assertEquals(1, healthy.found.size)

            var saveCalls = 0
            val partial = BiosScan.scanAndSave(
                roots = listOf(root),
                identity = identity,
                isActive = { true },
                progress = {},
                listChildren = { dir -> if (dir.canonicalFile == nestedBiosDir.canonicalFile) null else dir.listFiles() },
            ) {
                saveCalls++
                true
            }
            assertFalse("nested unreadable directory must mark scan incomplete", partial.result?.complete ?: true)
            assertFalse("incomplete scan must not save over prior inventory", partial.saved)
            assertEquals("save callback must not run on incomplete scan", 0, saveCalls)
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * INV-EX-07: Steam and RetroAchievements require positive response-envelope and field-type
     * validation before returning success; unrelated HTTP 200 JSON (such as `{"maintenance":true}`)
     * returns `Unavailable` and never authorizes saving credentials or wiping cached libraries.
     */
    @Test fun ex07_unrelatedHttp200JsonRefusedBySteamAndRetroAchievements() {
        // Steam malformed / unrelated HTTP 200 responses
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"maintenance":true}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"maintenance":true}}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"games":"not-an-array"}}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"games":[{"bad":1}]}}"""))
        assertEquals(RaResult.Unavailable, SteamClient.parseOwnedResponse("""{"response":{"game_count":5}}"""))
        // Genuine Steam private and public responses remain accepted
        assertEquals(RaResult.Ok(null), SteamClient.parseOwnedResponse("""{"response":{}}"""))
        assertEquals(RaResult.Ok(emptyList<Any>()), SteamClient.parseOwnedResponse("""{"response":{"game_count":0}}"""))
        val steamOk = SteamClient.parseOwnedResponse(
            """{"response":{"game_count":1,"games":[{"appid":440,"name":"TF2","playtime_forever":120}]}}""",
        ) as? RaResult.Ok
        assertNotNull("valid Steam games list must parse", steamOk)
        assertEquals(440, steamOk?.value?.single()?.appId)

        // RetroAchievements malformed / unrelated HTTP 200 responses
        assertEquals(RaResult.Unavailable, RetroAchievementsClient.parseSummaryResponse("""{"maintenance":true}"""))
        assertEquals(RaResult.Unavailable, RetroAchievementsClient.parseSummaryResponse("""{}"""))
        assertEquals(RaResult.Unavailable, RetroAchievementsClient.parseSummaryResponse("""{"TotalPoints":"bad"}"""))
        assertEquals(RaResult.Unavailable, RetroAchievementsClient.parseSummaryResponse("""{"RecentlyPlayed":"bad"}"""))
        assertEquals(RaResult.Unavailable, RetroAchievementsClient.parseProgressResponse("""{"maintenance":true}"""))
        // Valid RetroAchievements responses remain accepted
        val raOk = RetroAchievementsClient.parseSummaryResponse(
            """{"User":"player","TotalPoints":420,"RecentlyPlayed":[]}""",
        ) as? RaResult.Ok
        assertNotNull("valid RetroAchievements summary must parse", raOk)
        assertEquals(420, raOk?.value?.points)
        val raProgressOk = RetroAchievementsClient.parseProgressResponse(
            """{"Title":"Chrono Trigger","NumAwardedToUser":12,"NumAchievements":50}""",
        ) as? RaResult.Ok
        assertNotNull("valid RetroAchievements progress must parse", raProgressOk)
        assertEquals(12, raProgressOk?.value?.achieved)
    }

    /**
     * INV-EX-08: RetroAchievements title and hash lookup is invariant to server array ordering;
     * edition-preserving exact titles disambiguate `Orbit` vs `Orbit+`, and ambiguous coarse
     * collisions refuse fallback rather than picking whichever edition arrived first.
     */
    @Test fun ex08_retroAchievementsLookupIsOrderIndependentAcrossEditions() {
        val orderA = """[
            {"ID":101,"Title":"Orbit","Hashes":["aaaa"]},
            {"ID":202,"Title":"Orbit+","Hashes":["bbbb"]},
            {"ID":303,"Title":"Chrono Trigger","Hashes":["cccc"]}
        ]"""
        val orderB = """[
            {"ID":202,"Title":"Orbit+","Hashes":["bbbb"]},
            {"ID":101,"Title":"Orbit","Hashes":["aaaa"]},
            {"ID":303,"Title":"Chrono Trigger","Hashes":["cccc"]}
        ]"""
        val tableA = requireNotNull(RetroAchievementsClient.parseGameList(orderA))
        val tableB = requireNotNull(RetroAchievementsClient.parseGameList(orderB))

        assertEquals(101, tableA.match(null, "Orbit"))
        assertEquals(101, tableB.match(null, "Orbit"))
        assertEquals(202, tableA.match(null, "Orbit+"))
        assertEquals(202, tableB.match(null, "Orbit+"))
        assertNull("ambiguous coarse match must be refused in order A", tableA.match(null, "Orbit (USA)"))
        assertNull("ambiguous coarse match must be refused in order B", tableB.match(null, "Orbit (USA)"))
        assertEquals(303, tableA.match(null, "Chrono Trigger (USA)"))
        assertEquals(303, tableB.match(null, "Chrono Trigger (USA)"))
        assertEquals(202, tableA.match("BBBB", "Orbit (USA)"))
        assertEquals(202, tableB.match("BBBB", "Orbit (USA)"))
    }

    /**
     * INV-EX-09: Steam Refresh never silently queries saved account A while the Steam ID field has
     * been edited to a different valid Steam ID B without a new key.
     */
    @Test fun ex09_steamRefreshRefusesMismatchedEditedIdWithoutKey() {
        val savedA = "76561198000000001"
        val editedB = "76561198000000002"
        val validKey = "0123456789ABCDEF0123456789ABCDEF"

        assertEquals(
            SteamRefreshPlan.KeyRequiredForDifferentId(savedA),
            planSteamRefresh(signedIn = true, storedId = savedA, enteredId = editedB, enteredKey = ""),
        )
        assertEquals(
            SteamRefreshPlan.RefreshSaved(savedA),
            planSteamRefresh(signedIn = true, storedId = savedA, enteredId = savedA, enteredKey = ""),
        )
        assertEquals(
            SteamRefreshPlan.QueryTyped(editedB, validKey),
            planSteamRefresh(signedIn = true, storedId = savedA, enteredId = editedB, enteredKey = validKey),
        )
        assertEquals(
            SteamRefreshPlan.BadEntry,
            planSteamRefresh(signedIn = false, storedId = null, enteredId = editedB, enteredKey = ""),
        )
    }

    /**
     * INV-EX-10: Late Local Hub form replies check edit revisions before clearing inputs or
     * updating status, and switching accounts always resets password visibility back to masked.
     */
    @Test fun ex10_lateHubReplyChecksRevisionAndResetsPasswordReveal() {
        val js = TransferPage.SCRIPT
        assertTrue("stream reply checks streamRev", "if (rev !== streamRev) return;" in js)
        assertTrue("account reply checks accountRev", "if (rev !== accountRev) return;" in js)
        assertTrue(
            "clearAccount always re-masks secret",
            "hideAccountSecret();" in js.substringAfter("function clearAccount()").substringBefore("el('account').onchange"),
        )
    }

    /**
     * INV-EX-11: Assigning or removing a recording controller shortcut updates one shared live
     * observable binding immediately after persistence succeeds; failed writes never mutate live
     * state and slower startup reads never overwrite newer saved bindings.
     */
    @Test fun ex11_captureShortcutUpdatesLiveObserversAndGuardsStaleReads() {
        val backing = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)
        var failWrite = false
        val key = "test-shortcut-${UUID.randomUUID()}"
        val recordings = CaptureShortcut(
            storeKey = key,
            readBytes = { backing.get() },
            writeBytes = { bytes -> if (failWrite) false else { backing.set(bytes); true } },
        )
        val shell = CaptureShortcut(
            storeKey = key,
            readBytes = { backing.get() },
            writeBytes = { bytes -> if (failWrite) false else { backing.set(bytes); true } },
        )

        assertTrue(recordings.save(KeyEvent.KEYCODE_BUTTON_L2))
        assertEquals(KeyEvent.KEYCODE_BUTTON_L2, shell.flow.value)

        // Removing updates FoundationShell's observed flow immediately without navigation.
        assertTrue(recordings.save(null))
        assertNull(shell.flow.value)

        // Persistence failure leaves live binding untouched.
        assertTrue(recordings.save(KeyEvent.KEYCODE_BUTTON_R2))
        failWrite = true
        assertFalse(recordings.save(null))
        assertEquals(KeyEvent.KEYCODE_BUTTON_R2, shell.flow.value)
        failWrite = false

        // A slower initial disk read that began before a newer save must not clobber the newer binding.
        val readEntered = CountDownLatch(1)
        val allowReadReturn = CountDownLatch(1)
        val raceKey = "test-shortcut-race-${UUID.randomUUID()}"
        val slowReader = CaptureShortcut(
            storeKey = raceKey,
            readBytes = {
                readEntered.countDown()
                allowReadReturn.await(2, TimeUnit.SECONDS)
                KeyEvent.KEYCODE_BUTTON_L2.toString().toByteArray(Charsets.UTF_8)
            },
            writeBytes = { true },
        )
        val writer = CaptureShortcut(
            storeKey = raceKey,
            readBytes = { null },
            writeBytes = { true },
        )
        val thread = Thread { slowReader.sync() }.apply { start() }
        assertTrue(readEntered.await(2, TimeUnit.SECONDS))
        assertTrue(writer.save(KeyEvent.KEYCODE_BUTTON_R2))
        allowReadReturn.countDown()
        thread.join(2_000)
        assertEquals(KeyEvent.KEYCODE_BUTTON_R2, writer.flow.value)
    }

    /**
     * INV-EX-12: Remote Sunshine/Moonlight Quit re-verifies host pairing, pinned certificate, and
     * currently running app ID immediately before issuing host-wide `/cancel`; unpaired, idle,
     * unreachable, or switched-app states never send `/cancel`, and resume clears stale rows.
     */
    @Test fun ex12_moonlightQuitReverifiesPairedHostAndRunningAppBeforeCancel() {
        val hostId = UUID.randomUUID()
        val certA = byteArrayOf(1, 2, 3, 4)
        val certB = byteArrayOf(9, 8, 7, 6)
        val host = GameStreamHost(hostId, "192.0.2.10", "DeskPC", certA, apps = mapOf(101 to "Game A", 202 to "Game B"))
        var cancelCalls = 0

        // 1. Host switched to Game B (202) while row showed Game A (101) -> MUST NOT cancel B!
        val switched = LeftRunning.executeVerifiedQuit(
            expectedHost = host,
            expectedAppId = 101,
            findPairedHost = { host },
            queryRunningApp = { 202 },
            sendQuit = { cancelCalls++; true },
        )
        assertEquals(VerifiedQuitOutcome.DifferentAppRunning(host, 202), switched)
        assertEquals("switched app must never receive /cancel", 0, cancelCalls)

        // 2. Host forgotten/unpaired -> HostGone, zero /cancel!
        val gone = LeftRunning.executeVerifiedQuit(
            expectedHost = host,
            expectedAppId = 101,
            findPairedHost = { null },
            queryRunningApp = { 101 },
            sendQuit = { cancelCalls++; true },
        )
        assertEquals(VerifiedQuitOutcome.HostGone, gone)
        assertEquals(0, cancelCalls)

        // 3. Host re-paired with a different certificate -> HostGone, zero /cancel!
        val rePaired = LeftRunning.executeVerifiedQuit(
            expectedHost = host,
            expectedAppId = 101,
            findPairedHost = { GameStreamHost(hostId, "192.0.2.10", "DeskPC", certB) },
            queryRunningApp = { 101 },
            sendQuit = { cancelCalls++; true },
        )
        assertEquals(VerifiedQuitOutcome.HostGone, rePaired)
        assertEquals(0, cancelCalls)

        // 4. Host already idle -> AlreadyIdle, zero /cancel!
        val idle = LeftRunning.executeVerifiedQuit(
            expectedHost = host,
            expectedAppId = 101,
            findPairedHost = { host },
            queryRunningApp = { 0 },
            sendQuit = { cancelCalls++; true },
        )
        assertEquals(VerifiedQuitOutcome.AlreadyIdle, idle)
        assertEquals(0, cancelCalls)

        // 5. Verified paired host still running Game A (101) -> sends /cancel and confirms idle (0)!
        var polls = 0
        val closed = LeftRunning.executeVerifiedQuit(
            expectedHost = host,
            expectedAppId = 101,
            findPairedHost = { host },
            queryRunningApp = { if (polls++ == 0) 101 else 0 },
            sendQuit = { cancelCalls++; true },
        )
        assertEquals(VerifiedQuitOutcome.Closed, closed)
        assertEquals(1, cancelCalls)

        // 6. Resume refresh clears stale row when host is gone or unreachable.
        assertEquals(null to true, LeftRunning.resolveResumeRow(hostId, emptyList()) { 101 })
        assertEquals(null to false, LeftRunning.resolveResumeRow(hostId, listOf(host)) { null })
        assertEquals(null to true, LeftRunning.resolveResumeRow(hostId, listOf(host)) { 0 })
    }
}
