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
import android.content.Intent
import android.net.Uri
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.CorePresence
import com.goldenageretro.launcher.launch.EmulatorRoute
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-05.
/** INV-377/378: synthetic public capability changes exercise the real resolver and pre-dispatch fences. */
@RunWith(AndroidJUnit4::class)
class GameLauncherCapabilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = CapabilityJournal280(context)
    private val target = LaunchTarget(UUID.randomUUID().toString(), "playstation")
    private val absent = LaunchPreference(null, null, null, 0)
    private val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, target.gameId, target.platformId,
        UUID.randomUUID(), 1, absent, absent)
    private val route = EmulatorRoute("test.pcsx", "com.retroarch.ra32",
        "com.retroarch.browser.retroactivity.RetroActivityFuture", setOf("playstation"), Handoff.RetroArchCore("pcsx_rearmed"))
    private val ready = LaunchSource.Ready("content://com.android.externalstorage.documents/tree/primary%3ARoms",
        "primary:Roms/Game.chd", "Game", "playstation")
    private fun proof(candidate: EmulatorRoute, hash: String = "a".repeat(64)) = CorePresence.Verified(
        "/data/user/0/${candidate.packageName}/cores/${(candidate.handoff as Handoff.RetroArchCore).core}_libretro_android.so", hash)

    @After fun dispose() = runBlocking { journal.delete() }

    private fun launcher(core: suspend (EmulatorRoute) -> CorePresence, start: (Intent) -> Unit = {},
        candidates: List<EmulatorRoute> = listOf(route), entry: (EmulatorRoute) -> Boolean = { true },
        read: suspend (String, String) -> LaunchChoiceSnapshot = { _, _ -> snapshot },
        access: suspend (String) -> RetroArchCoreAccessRequest? = { null }) =
        GameLauncher(context, journal.launches, installedVersion = { "1.22.2_GIT" }, start = start,
            routes = { candidates }, sourceOf = { ready }, later = { _, _ -> },
            installationIdentity = { "fixture-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = entry,
            corePresence = core, readPreferences = read, prepareCoreAccess = access)

    @Test fun unknownCoresShareOneAccessRequestWithoutOfferingOrLaunchingThem() = runBlocking {
        val other = route.copy(id = "test.swan", handoff = Handoff.RetroArchCore("swanstation"))
        var prepared = 0; var sends = 0
        val request = RetroArchCoreAccessRequest(route.packageName, "RetroArch", "test.provider", "/data/user/0/${route.packageName}",
            "f".repeat(64), Uri.parse("content://test.provider/document/cores"))
        val resolver = launcher({ CorePresence.Unknown }, { sends++ }, candidates = listOf(route, other), access = {
            prepared++; request
        })
        val choices = (resolver.readOptions(target) as OptionsOutcome.Ready).choices
        assertEquals(1, prepared)
        assertTrue(choices.options.isEmpty())
        assertTrue(choices.coreInventoryUnknown)
        assertTrue(choices.coreAccessRequests.single() === request)
        assertEquals(0, sends)
        assertNull(journal.launches.latest())
    }

    @Test fun missingOrUnusableCoresCannotRequestAccessAsIfUnknown() = runBlocking {
        var prepared = 0
        val prepare: suspend (String) -> RetroArchCoreAccessRequest? = { prepared++; null }
        val missing = (launcher({ CorePresence.Missing }, access = prepare).readOptions(target) as OptionsOutcome.Ready).choices
        assertTrue(missing.missingCores); assertTrue(missing.coreAccessRequests.isEmpty())
        val disabled = (launcher({ CorePresence.Unknown }, entry = { false }, access = prepare)
            .readOptions(target) as OptionsOutcome.Ready).choices
        assertTrue(disabled.options.isEmpty()); assertTrue(disabled.coreAccessRequests.isEmpty())
        assertEquals(0, prepared)
    }

    @Test fun unknownAlternativeAccessNeverRemovesVerifiedCoreOptions() = runBlocking {
        val other = route.copy(id = "test.swan", handoff = Handoff.RetroArchCore("swanstation"))
        val request = RetroArchCoreAccessRequest(route.packageName, "RetroArch", "test.provider", "/data/user/0/${route.packageName}",
            "f".repeat(64), Uri.parse("content://test.provider/document/cores"))
        val choices = (launcher({ if (it.id == route.id) proof(it) else CorePresence.Unknown }, candidates = listOf(route, other),
            access = { request }).readOptions(target) as OptionsOutcome.Ready).choices
        assertEquals(listOf(route.id), choices.options.map { it.routeId })
        assertTrue(choices.coreAccessRequests.single() === request)
        assertNull(journal.launches.latest())
    }

    @Test fun anInstalledPackageWithUnknownOrMissingCoreNeverOffersOrSendsIt() = runBlocking {
        for ((presence, reason) in listOf(CorePresence.Unknown to LaunchOutcome.Reason.CoreUnknown,
                CorePresence.Missing to LaunchOutcome.Reason.CoreMissing)) {
            var sends = 0
            val resolver = launcher({ presence }, { sends++ })
            val options = resolver.readOptions(target) as OptionsOutcome.Ready
            assertTrue(options.options.isEmpty())
            assertEquals(presence == CorePresence.Unknown, options.choices.coreInventoryUnknown)
            assertEquals(presence == CorePresence.Missing, options.choices.missingCores)
            val refused = resolver.launch(target, RETURN_LIBRARY, null) as LaunchOutcome.Refused
            assertEquals(reason, refused.reason)
            // INV-842: a missing core is named ("build · core"), so the person knows what to install; unknown names none.
            if (presence == CorePresence.Missing) {
                assertEquals(options.choices.missingCoresIn.joinToString(", "), refused.emulator)
                assertTrue("the core is named: ${refused.emulator}",
                    (route.handoff as Handoff.RetroArchCore).core in refused.emulator.orEmpty())
            } else assertNull(refused.emulator)
            assertEquals(0, sends)
            assertNull("no preparation for unavailable cores", journal.launches.latest())
        }
    }

    /** INV-621: unverified cores whose access can be asked for open Play with (Verify cores), never a dead-end refusal. */
    @Test fun unverifiedCoresWithAnAccessRequestOpenTheChooserAndSendNothing() = runBlocking {
        val request = RetroArchCoreAccessRequest(route.packageName, "RetroArch", "test.provider", "/data/user/0/${route.packageName}",
            "f".repeat(64), Uri.parse("content://test.provider/document/cores"))
        var sends = 0
        val outcome = launcher({ CorePresence.Unknown }, { sends++ }, access = { request }).launch(target, RETURN_LIBRARY, null)
        val choices = (outcome as LaunchOutcome.NeedsChoice).choices
        assertTrue(choices.options.isEmpty())
        assertTrue(choices.coreAccessRequests.single() === request)
        assertEquals("the build is named", listOf(choices.unknownCoresIn.single()), choices.unknownCoresIn)
        assertEquals(0, sends)
        assertNull("nothing prepared", journal.launches.latest())
    }

    /** INV-630: a BIOS the core requires, missing from the chosen system folder, refuses by name before anything is sent. */
    @Test fun aMissingRequiredBiosIsNamedAndNothingIsSent() = runBlocking {
        val swan = route.copy(id = "test.swan", handoff = Handoff.RetroArchCore("swanstation"))
        for ((folder, expectSent) in listOf(emptySet<String>() to false, setOf("SCPH5501.BIN") to true, null to true)) {
            var sends = 0
            val outcome = GameLauncher(context, journal.launches, installedVersion = { "1.22.2_GIT" }, start = { sends++ },
                routes = { listOf(swan) }, sourceOf = { ready }, later = { _, _ -> },
                installationIdentity = { "fixture-installation" }, holdsAccess = { true },
                documentExists = { _, _ -> true }, entryPointAvailable = { true }, corePresence = { proof(it) },
                readPreferences = { _, _ -> snapshot }, biosFiles = { folder }).launch(target, RETURN_LIBRARY, null)
            if (expectSent) {
                assertTrue("folder $folder: sent", outcome is LaunchOutcome.Sent)
                assertEquals(1, sends)
            } else {
                val refused = outcome as LaunchOutcome.Refused
                assertEquals(LaunchOutcome.Reason.BiosMissing, refused.reason)
                assertEquals("swanstation", refused.emulator)
                assertTrue("the files are named", refused.format!!.contains("scph5501.bin"))
                assertEquals(0, sends)
                // The refusing case runs first, so no earlier launch can have prepared a record.
                assertNull("nothing prepared", journal.launches.latest())
            }
        }
    }

    @Test fun missingEntryPointAndMalformedCoreProofNeverBecomeAvailable() = runBlocking {
        assertTrue((launcher({ proof(it) }, entry = { false }).readOptions(target) as OptionsOutcome.Ready).options.isEmpty())
        for (bad in listOf(CorePresence.Verified("/storage/emulated/0/Download/pcsx_rearmed_libretro_android.so", "a".repeat(64)),
                CorePresence.Verified("/data/user/0/com.other/cores/pcsx_rearmed_libretro_android.so", "a".repeat(64)),
                proof(route, "bad-hash"))) {
            val options = launcher({ bad }).readOptions(target) as OptionsOutcome.Ready
            assertTrue(options.options.isEmpty()); assertTrue(options.choices.coreInventoryUnknown)
        }
    }

    @Test fun twoCompatibleCoresRemainSeparateAndRememberedIdentitySurvivesReordering() = runBlocking {
        val other = route.copy(id = "test.swan", handoff = Handoff.RetroArchCore("swanstation"))
        val resolver = launcher({ proof(it) }, candidates = listOf(route, other))
        val original = (resolver.readOptions(target) as OptionsOutcome.Ready).choices
        assertEquals(listOf(route.id, other.id), original.options.map { it.routeId })
        assertFalse("presence is not recommendation evidence", original.options.any { it.recommended })
        val remembered = snapshot.copy(game = LaunchPreference(route.id, original.options.first().fingerprint, false, 1))
        val reordered = (launcher({ proof(it) }, candidates = listOf(other, route), read = { _, _ -> remembered })
            .readOptions(target) as OptionsOutcome.Ready).choices
        assertEquals(RouteChoiceReason.Current, reordered.reason)
        assertEquals(listOf(route.id), reordered.options.filter { it.current }.map { it.routeId })
    }

    @Test fun changedCoreBytesRefuseThePreviouslyRenderedChoiceBeforeWriting() = runBlocking {
        var hash = "a".repeat(64)
        val resolver = launcher({ proof(it, hash) })
        val before = (resolver.readOptions(target) as OptionsOutcome.Ready).choices
        val command = requireNotNull(before.command(before.options.single(), LaunchChoiceScope.Game, false))
        hash = "b".repeat(64)
        assertEquals(LaunchChoiceResult.InvalidCommand, resolver.choose(command))
        assertNull(journal.launches.latest())
    }

    @Test fun removalDuringPreparationClosesTheRecordAndNeverDispatches() = runBlocking {
        var reads = 0; var sends = 0
        val resolver = launcher({ candidate -> reads++; if (reads >= 3) CorePresence.Missing else proof(candidate) }, { sends++ })
        val outcome = resolver.launch(target, RETURN_LIBRARY, null)
        assertTrue("$outcome (core reads: $reads)", outcome is LaunchOutcome.NeedsChoice)
        assertEquals(0, sends)
        assertEquals(com.goldenageretro.persistence.LaunchState.Refused, journal.launches.latest()?.state)
    }

    @Test fun verifiedLocatorIsTheOneActuallySentAndNoCoreReadRunsOnMain() = runBlocking {
        val sent = mutableListOf<Intent>()
        val resolver = launcher({ candidate ->
            assertTrue(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
            proof(candidate)
        }, { sent += it })
        assertTrue(resolver.launch(target, RETURN_LIBRARY, null) is LaunchOutcome.Sent)
        assertEquals(proof(route).path, sent.single().getStringExtra("LIBRETRO"))
    }
}

/** A journal of a test's own; [name] is fixed only where a phased test reopens it in a new process (baseline 529). */
internal class CapabilityJournal280(private val context: Context,
    private val name: String = "launcher-test-capability280-${UUID.randomUUID()}.db") {
    private val storeClass = Class.forName("com.goldenageretro.persistence.DurableStore")
    private val generations = Class.forName("com.goldenageretro.persistence.DatabaseGenerations").getField("INSTANCE").get(null)!!
    private var store: Any = open()
    var launches: GameLaunches = launchesOn(store)
        private set

    private fun open(): Any {
        val companion = storeClass.getField("Companion").get(null)!!
        return companion.javaClass.getMethod("open", Context::class.java, String::class.java).invoke(companion, context, name)!!
    }
    private fun launchesOn(owner: Any): GameLaunches =
        GameLaunches::class.java.getDeclaredConstructor(storeClass).apply { isAccessible = true }.newInstance(owner)
    private fun file(method: String): File =
        generations.javaClass.getMethod(method, Context::class.java, String::class.java).invoke(generations, context, name) as File

    /** Closes the store through its own suspend close. */
    private suspend fun close() = suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        storeClass.getMethod("close", Continuation::class.java).invoke(store, continuation)
    }

    /** A new owner of the same journal, as a new process would open it. */
    suspend fun reopen() { close(); store = open(); launches = launchesOn(store) }

    /** [statement] on the closed journal's own file, then reopened. */
    suspend fun sql(statement: String) {
        close()
        try { database().use { it.execSQL(statement) } } finally { store = open(); launches = launchesOn(store) }
    }

    /** Every launch row, every column, in sequence order. */
    suspend fun rows(): List<List<Any?>> {
        close()
        try {
            return database().use { db ->
                db.rawQuery("SELECT * FROM launch_record ORDER BY sequence", null).use { c ->
                    buildList { while (c.moveToNext()) add((0 until c.columnCount).map { if (c.isNull(it)) null else c.getString(it) }) }
                }
            }
        } finally { store = open(); launches = launchesOn(store) }
    }

    private fun database(): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file("activeFile").path, null, SQLiteDatabase.OPEN_READWRITE)

    /** Removes only this fixture's own database, generations and assets. */
    suspend fun delete() {
        close()
        context.deleteDatabase(name)
        val databaseRoot = file("directory")
        val assetRoot = File(context.noBackupFilesDir, "assets-${databaseRoot.name.removePrefix("database-")}")
        for (root in listOf(databaseRoot, assetRoot)) {
            check(requireNotNull(root.parentFile).canonicalFile == context.noBackupFilesDir.canonicalFile)
            if (root.exists()) Files.walk(root.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }
}
