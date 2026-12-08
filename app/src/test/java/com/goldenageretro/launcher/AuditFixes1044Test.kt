/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.shortcuts.GameShortcut
import com.goldenageretro.launcher.shortcuts.GameShortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regressions for the 10-24 audit fixes in this module (baseline 1044); each method names its finding and row. */
class AuditFixes1044Test {
    private val moonlight = GameShortcut("com.limelight", "host-1/Halo", 0, "Halo")

    /** A-04, INV-592. */
    @Test fun aShortcutItsAppRenamedIsStillRemoved() {
        val kept = listOf(moonlight, GameShortcut("app.gamenative", "42", 0, "Portal"))
        val renamed = moonlight.copy(label = "Halo: The Master Chief Collection")
        assertEquals(listOf("Portal"), GameShortcuts.without(kept, renamed).map { it.label })
    }

    @Test fun keepingAgainReplacesTheOldLabelOnce() {
        val renamed = moonlight.copy(label = "Halo MCC")
        val list = GameShortcuts.withKept(GameShortcuts.withKept(emptyList(), moonlight), renamed)
        assertEquals(listOf("Halo MCC"), list.map { it.label })
    }

    @Test fun anotherProfilesShortcutIsAnotherShortcut() {
        val work = moonlight.copy(userSerial = 10)
        assertEquals(listOf(work), GameShortcuts.without(listOf(moonlight, work), moonlight))
    }

    // Keep and remove as serialized read-modify-writes (INV-592) are proven by behaviour in
    // storage/StoredListFileTest.concurrentEditsAreSerializedSoNoneIsLost, which replaced a check of the source text.

    // A-08, INV-595: pinned peer trust is proven by behaviour in bbs/android PinnedTrustTest (an expired certificate
    // with the pin is trusted; any other is refused), which replaced a check of the source text.

    /** A-13, INV-599: staging is bounded by the heap, and an archive over the bound is Too large before it fills memory. */
    @Test fun aBackupLargerThanTheStagingBoundIsRefusedAsTooLarge() {
        val zip = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(zip).use { out ->
            for (name in listOf("pictures/a", "pictures/b")) {
                out.putNextEntry(java.util.zip.ZipEntry(name)); out.write(ByteArray(600)); out.closeEntry()
            }
        }
        val (staged, refusal) = com.goldenageretro.launcher.backup.Backups.stage(java.io.ByteArrayInputStream(zip.toByteArray()), limit = 1_000)
        assertEquals(null, staged)
        assertEquals(com.goldenageretro.launcher.backup.BackupRefusal.TooLarge, refusal)
        assertEquals(64L * 1024 * 1024, com.goldenageretro.launcher.backup.Backups.stagingLimit(maxHeap = 256L * 1024 * 1024))
        assertEquals(16L * 1024 * 1024, com.goldenageretro.launcher.backup.Backups.stagingLimit(maxHeap = 8L * 1024 * 1024))
        assertEquals(1024L * 1024 * 1024, com.goldenageretro.launcher.backup.Backups.stagingLimit(maxHeap = 64L * 1024 * 1024 * 1024))
    }

    /** A-12, INV-598: a restored collection joins the existing one of the same name; only a new name is created. */
    @Test fun restoringACollectionAgainAddsToTheExistingOne() {
        val rpgs = java.util.UUID.randomUUID()
        val existing = mapOf("RPGs" to rpgs)
        var made = 0
        val fresh = { made++; java.util.UUID.randomUUID() }
        assertEquals(rpgs to false, com.goldenageretro.launcher.backup.Backups.collectionTarget(existing, "RPGs", fresh))
        assertEquals(0, made)
        assertTrue(com.goldenageretro.launcher.backup.Backups.collectionTarget(existing, "Racing", fresh).second)
        assertEquals(1, made)
        // A restore run twice leaving each collection exactly once is proven on a device by
        // BackupRestoreStress1046Test.
    }

    /** A-11, INV-597: the pre-restore state is a new backup in Backups under a new name, and the screen says where. */
    @Test fun thePreRestoreBackupIsANewOrdinaryBackupTheScreenNames() {
        val at = java.util.GregorianCalendar(2026, 9, 25, 7, 5, 9).time
        assertEquals("Goldenage backup before restore 2026-10-25 07.05.09.zip", com.goldenageretro.launcher.backup.Backups.recoveryName(at))
        val source = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/backup/Backup.kt",
            until = "a device test of restore refusing without its published copy")
        assertTrue("restore refuses without the published copy", source.contains("if (!publishRecoveryCopy(app)) return null"))
        assertTrue("the copy goes to the ordinary Backups folder", source.contains("DIRECTORY_DOWNLOADS}/\$BACKUP_FOLDER"))
        val strings = SourceRule.structural("src/main/res/values/resources-backup1101.xml",
            rule = "the restore screen names where its backup goes")
        assertTrue("the screen names the folder", strings.contains("saved as a new backup in Download/Goldenage/Backups"))
        assertTrue("nothing claims a private recovery backup", !strings.contains("kept as a recovery backup inside Goldenage"))
    }

    /** A fake copies folder for A-14: documents are names; every operation is logged. */
    private class Folder(vararg names: String) : com.goldenageretro.launcher.storage.CopySwap.Docs<String> {
        val files = linkedSetOf(*names)
        val log = mutableListOf<String>()
        var refuseRename: String? = null
        override fun exists(doc: String): String? = doc.takeIf { it in files }
        override fun rename(doc: String, name: String): String? {
            log += "rename $doc>$name"
            if (doc !in files || name in files || (doc.endsWith(".part") && name == refuseRename)) return null
            files -= doc; files += name; return name
        }
        override fun delete(doc: String): Boolean { log += "delete $doc"; return files.remove(doc) }
    }

    /** A-14, INV-600: the earlier copy is removed only after the new set is placed and recorded. */
    @Test fun aRecopyRemovesTheEarlierCopyOnlyAfterTheNewOneIsRecorded() {
        val folder = Folder("Game.cue", "Game.bin", "Game.srm", "Game.cue.part", "Game.bin.part")
        var recorded: List<String>? = null
        val placed = com.goldenageretro.launcher.storage.CopySwap.swap(folder, listOf("Game.bin", "Game.cue"),
            listOf("Game.bin.part" to "Game.bin", "Game.cue.part" to "Game.cue")) { recorded = it; true }
        assertEquals(listOf("Game.bin", "Game.cue"), placed)
        assertEquals(placed, recorded)
        assertEquals(setOf("Game.cue", "Game.bin", "Game.srm"), folder.files)
        assertTrue("old deleted only after the record", folder.log.indexOf("delete Game.bin.previous") > folder.log.indexOf("rename Game.cue.part>Game.cue"))
    }

    /** A-14, INV-600: a failed placement or record leaves the earlier copy whole under its own names. */
    @Test fun aFailedRecopyLeavesTheEarlierCopyWhole() {
        val failing = Folder("Game.cue", "Game.bin", "Game.srm", "Game.cue.part", "Game.bin.part").apply { refuseRename = "Game.cue" }
        assertEquals(null, com.goldenageretro.launcher.storage.CopySwap.swap(failing, listOf("Game.bin", "Game.cue"),
            listOf("Game.bin.part" to "Game.bin", "Game.cue.part" to "Game.cue")) { true })
        assertEquals(setOf("Game.srm", "Game.cue.part", "Game.bin", "Game.cue"), failing.files)
        val unrecorded = Folder("Game.sfc", "Game.srm", "Game.sfc.part")
        assertEquals(null, com.goldenageretro.launcher.storage.CopySwap.swap(unrecorded, listOf("Game.sfc"),
            listOf("Game.sfc.part" to "Game.sfc")) { false })
        assertEquals(setOf("Game.srm", "Game.sfc"), unrecorded.files)
        val gone = Folder("Game.sfc.part")
        assertEquals(listOf("Game.sfc"), com.goldenageretro.launcher.storage.CopySwap.swap(gone, listOf("Game.sfc"),
            listOf("Game.sfc.part" to "Game.sfc")) { true })
    }

    // A-15, INV-601: a copy synced and closed before its read-back is proven by behaviour in storage/VerifiedCopyTest,
    // which replaced a check of the source text.

    /** A-17, INV-602: both dataSync services stop at Android's time limit and survive a refused start. */
    @Test fun dataSyncServicesStopAtTheTimeLimitAndSurviveARefusedStart() {
        for (path in listOf("src/main/java/com/goldenageretro/launcher/ScanService.kt",
                "src/main/java/com/goldenageretro/launcher/transfer/TransferService.kt")) {
            val source = File(path).readText()
            assertTrue("$path handles the time limit", source.contains("override fun onTimeout(startId: Int, fgsType: Int)"))
            assertTrue("$path guards startForeground", Regex("try \\{ startForeground\\(").containsMatchIn(source))
            assertTrue("$path guards startForegroundService", Regex("try \\{ context\\.startForegroundService\\(").containsMatchIn(source))
        }
        val strings = SourceRule.structural("src/main/res/values/resources-transfer1601.xml",
            rule = "the time-limit notice says what happened")
        assertTrue("the person is told", strings.contains("name=\"transfer_time_limit\""))
    }

    /** A-18, INV-603: receiving's idle limit is monotonic, and no wall-clock cache keeps a hidden game in search. */
    @Test fun idleLimitsAndSearchFreshnessDoNotUseTheWallClock() {
        val service = SourceRule.structural("src/main/java/com/goldenageretro/launcher/transfer/TransferService.kt",
            rule = "no wall clock in an idle limit")
        assertTrue("idle limit is monotonic", !Regex("lastActivity[^\\n]*currentTimeMillis|currentTimeMillis\\(\\) - lastActivity").containsMatchIn(service))
        assertTrue(service.contains("android.os.SystemClock.elapsedRealtime() - lastActivity > IDLE_MS"))
        val search = SourceRule.structural("src/main/java/com/goldenageretro/launcher/apps/DeviceGameSearch.kt",
            rule = "no wall clock in search freshness")
        assertTrue("no cross-visit cache", !search.contains("private var cached") && !search.contains("currentTimeMillis"))
    }

    /** A-19, INV-604: a recording's encoder is torn down on the capture thread, never under a running callback. */
    @Test fun recordingTeardownRunsOnTheCaptureThread() {
        val source = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/capture/CaptureService.kt",
            until = "a device test that observes teardown on the capture thread")
        val finish = source.substring(source.indexOf("    private fun finish(reason: CaptureEnd) {"), source.indexOf("    private fun teardown(reason: CaptureEnd) {"))
        assertTrue("posted to the capture looper", finish.contains("Handler(capture).post { teardown(reason) }"))
        assertTrue("no codec work before the hand-off", !finish.contains(".release()") && !finish.contains(".stop()"))
    }

    /** Issue 1041, INV-607: one transient hidden layout pass while the keyboard appears never ends typing. */
    @Test fun aTransientKeyboardHideDoesNotEndTyping() {
        val hides = ImeHideFilter(250)
        assertTrue(!hides.observe(typing = true, up = true, now = 0))
        assertTrue("a hide is scheduled for confirmation", hides.observe(typing = true, up = false, now = 10))
        assertTrue(!hides.observe(typing = true, up = true, now = 40))
        assertTrue("the keyboard came back: typing goes on", !hides.dismissNow(typing = true, up = true, now = 260))
        assertTrue(hides.observe(typing = true, up = false, now = 500))
        assertTrue("not yet settled", !hides.dismissNow(typing = true, up = false, now = 600))
        assertTrue("a lasting hide ends typing", hides.dismissNow(typing = true, up = false, now = 750))
        assertTrue("once", !hides.dismissNow(typing = true, up = false, now = 900))
        val fresh = ImeHideFilter(250)
        assertTrue("never up yet: nothing to end", !fresh.observe(typing = true, up = false, now = 0))
        assertTrue(!fresh.dismissNow(typing = true, up = false, now = 1_000))
    }

    /**
     * A-23, INV-609: All platforms counts what choosing it lists, the unified index with other apps' games (Odin, Oct 25:
     * the row said 4,773 while the list said "of 4,775", two Android games), and before the list's own count arrives the
     * caption uses that total too. A refused read shows no number.
     */
    @Test fun allPlatformsCountsEveryGameItLists() {
        val browser = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/LibraryBrowser.kt",
            until = "phase 4: the Library's state holder (Q07)")
        val panel = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/LibraryBrowserPlatformPanel.kt",
            until = "phase 4: the Library's state holder (Q07)")
        // Spacing aside (the row moved into the list in baseline 1151), the All row's count is still the unified total.
        assertTrue("the All row's count is the unified total", panel.replace(Regex("\\s+"), " ")
            .contains("?: stringResource(R.string.browser_all_platforms), unifiedAll.takeIf { ordinary }"))
        assertTrue("never the local retro total", !panel.contains("platforms?.first.takeIf { ordinary }"))
        assertTrue("the caption's fallback for All is the unified total",
            browser.contains("s.view == null && ordinary -> meta.unifiedAll"))
        val rows = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/UnifiedProviderRows.kt",
            until = "phase 4: the Library's state holder (Q07)")
        assertTrue("refused reads give no number",
            rows.contains("(read as? UnifiedLibraryGroupsView.Ready)?.summary?.totals?.games"))
    }

    /**
     * A-24, INV-610 (as amended 2026-11-05, Doug: "Favorites should be locked everything else scrolls"): only Favorites
     * is pinned in the platform panel; Hidden and All platforms lead the scrolling list, then the other places. Pinned,
     * they filled the Thor's panel (Oct 25): no platform row was drawn and the count beneath was cut in half.
     */
    @Test fun otherPlacesScrollWithThePlatformsInsteadOfBeingPinned() {
        val source = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/LibraryBrowserPlatformPanel.kt",
            until = "phase 4: the Library's state holder (Q07)")
        val panel = source.substringAfter("internal fun LibraryPlatformPanel(")
            .substringBefore("if (!sheet)")
        val list = panel.substringAfter("LazyColumn(")
        val pinned = panel.substringBefore("LazyColumn(")
        for (place in listOf("LibraryPanels(theme)", "R.string.reel_title", "R.string.android_games_title",
            "R.string.collections_title", "R.string.discover_title", "R.string.shortcuts_title")) {
            assertTrue("$place is not pinned", !pinned.contains(place))
            assertTrue("$place opens from the list", list.substringBefore("items(").contains(place))
        }
        assertTrue("they follow the views", list.contains("item(key = ROW_PLACES)"))
        assertTrue("Favorites stays pinned", pinned.contains("R.string.browser_favorites_row"))
        for (moved in listOf("R.string.browser_hidden_row", "R.string.browser_all_platforms")) {
            assertTrue("$moved is not pinned", !pinned.contains(moved))
            assertTrue("$moved leads the list (INV-479)", list.substringBefore("item(key = ROW_PLACES)").contains(moved))
        }
        assertTrue("no platform count over the sidebar", !pinned.contains("it.second.size"))
    }

    /**
     * INV-613 (Doug, Oct 25: settings and apps on the bottom screen, the top kept for games): every app and Android
     * settings start names the companion screen through one helper; the resting screen there is an activity they stack
     * above (a Presentation hid them and passed their touches through); when they close, the Library takes input back.
     */
    @Test fun appsAndAndroidSettingsOpenOnTheCompanionScreen() {
        fun source(path: String) = SourceRule.structural("src/main/java/com/goldenageretro/launcher/$path",
            rule = "every app and Android settings launch goes through CompanionLaunches")
        val sites = mapOf(
            "apps/InstalledApps.kt" to "CompanionLaunches.appOptions(app, entry.component)",
            "apps/AppManagement.kt" to "CompanionLaunches.appOptions(app, entry.component)",
            "apps/AppLibraryActions.kt" to "CompanionLaunches.start(context, intent)",
            "apps/ObtainiumBridge.kt" to "CompanionLaunches.start(app, explicitIntent)",
            "GlobalSettingsVoice.kt" to "CompanionLaunches.start(context, request)",
            "MainActivity.kt" to "CompanionLaunches.start(this, Intent(Settings.ACTION_HOME_SETTINGS))",
            "transfer/TransferScreen.kt" to "CompanionLaunches.start(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))",
            "VoiceResultsUi.kt" to
                "CompanionLaunches.start(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS",
            "recovery/RecoveryEscapes.kt" to "CompanionLaunches.start(context, settingsIntent)",
        )
        for ((path, call) in sites) assertTrue("$path names the companion", source(path).contains(call))
        assertTrue("Home settings from the Apps page", source("apps/AppManagement.kt").contains("CompanionLaunches.start(app, dispatchIntent)"))
        for (path in listOf("apps/AppLibraryActions.kt", "GlobalSettingsVoice.kt", "transfer/TransferScreen.kt",
            "VoicePanel.kt", "VoiceResultsUi.kt", "recovery/RecoveryEscapes.kt")) {
            assertTrue("$path starts nothing past the helper", !source(path).contains("context.startActivity("))
        }
        assertTrue("an app tile never starts without the screen's options",
            !source("apps/InstalledApps.kt").contains("startMainActivity(entry.component, entry.user, null, null); true"))
        assertTrue("the shell publishes its resolved companion",
            source("FoundationShell.kt").contains("CompanionLaunches.publish(companion.display?.displayId)"))
        val screens = source("CompanionScreens.kt")
        assertTrue("the resting screen is never a Presentation", !screens.contains("Presentation(") && !screens.contains("CompanionWindow("))
        assertTrue("the resting screen is the activity on every screen",
            screens.substringAfter("internal fun CompanionRestingScreen(").contains("companionActivity(display, branding, interactive = false"))
        val activity = source("CompanionActivity.kt").substringAfter("override fun onTopResumedActivityChanged(")
        assertTrue("input goes back to the Library when an app above closes", activity.substringBefore("override fun onStop").contains("returnToSource(resting)"))
        val launches = source("CompanionLaunches.kt")
        assertTrue("Android must allow the start there", launches.contains("isActivityStartAllowedOnDisplay(context, id, intent)"))
        assertTrue("a refusal there is sent once more with no screen", launches.contains("} catch (_: SecurityException) {\n            context.startActivity(intent)"))
    }
    @Test fun rememberedComputerTrustUsesOneLockAcrossInstances() {
        val source = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/transfer/TransferServer.kt",
            until = "a device test that controls concurrent remembered-trust read and write")
        val memory = source.substringAfter("internal class RememberedComputers")
            .substringBefore("internal fun connection(")
        assertTrue("remembered trust needs a shared file monitor", memory.contains("private val fileLock = Any()"))
        val operations = memory.substringBefore("    private fun read(")
        assertEquals("all remembered-trust operations share that monitor", 4,
            Regex("synchronized\\(fileLock\\)").findAll(operations).count())
        assertTrue("instance locks alone do not serialize distinct file owners", !operations.contains("@Synchronized"))
    }
    @Test fun recordingSetupRunsOnTheCaptureThreadForItsOwnStartingAdmission() {
        val source = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/capture/CaptureService.kt",
            until = "an owned runtime test revokes a projection during controlled service setup")
        val begin = source.substringAfter("    private fun begin(").substringBefore("    private fun prepare(")
        assertTrue("recording setup must post to the existing capture looper", begin.contains("handler.post {"))
        val queued = begin.substringAfter("handler.post {")
        assertTrue("a stop that won before queued setup prevents resource allocation",
            queued.indexOf("if (stopping.get()) return@post") in 0 until queued.indexOf("prepare("))
        assertTrue("setup exceptions are contained on the capture thread",
            queued.contains("try {") && queued.contains("catch (_: Exception)") && queued.contains("finish("))
        assertTrue("the setup carries its exact service admission", queued.contains("handler, starting)"))
        assertTrue("the internal Intent resolves its own nonce",
            begin.contains("Capture.starting(intent.getStringExtra(EXTRA_ATTEMPT))"))
        assertTrue("obsolete unowned starts stop only their own Android start ID",
            begin.contains("if (admission == null) stopSelfResult(startId)"))
        val prepare = source.substringAfter("    private fun prepare(").substringBefore("    private fun startAudio(")
        assertTrue("Recording uses the exact Starting CAS", prepare.contains("Capture.recording(starting,"))
        assertTrue("no unconditional Recording publication", !prepare.contains("Capture.set(CaptureState.Recording("))
    }
}
