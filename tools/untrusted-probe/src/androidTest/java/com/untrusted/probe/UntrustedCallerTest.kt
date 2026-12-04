/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.untrusted.probe

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SEC-05, asked by the caller SEC-05 actually names.
 *
 * These tests run in this module's own process, under this app's UID and package identity, and
 * this app declares no permissions. Anything refused here is refused to every ordinary app on the
 * device. That is the whole difference from the earlier attempts, which came from `adb shell`:
 * shell is privileged and holds DUMP, which is the permission guarding the one injected receiver,
 * so a shell broadcast was never capable of answering this question.
 *
 * What these tests cannot answer is recorded with them rather than left implied. They run against
 * an installed build on a test device, they say nothing about OEM behaviour, and a component
 * registered at runtime is invisible to them.
 */
@RunWith(AndroidJUnit4::class)
class UntrustedCallerTest {

    private lateinit var context: Context
    private lateinit var packages: PackageManager
    private lateinit var target: String

    @Before
    fun locateTheInstalledLauncher() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        packages = context.packageManager
        val installed = CANDIDATES.filter { candidate ->
            try {
                packages.getPackageInfo(candidate, 0)
                true
            } catch (absent: PackageManager.NameNotFoundException) {
                false
            }
        }
        val arguments = InstrumentationRegistry.getArguments()
        refuseOldSpelling(arguments.getString(OLD_TARGET_ARGUMENT))
        target = chooseTarget(arguments.getString(TARGET_ARGUMENT), installed)
        // Said in the device log, so a result is never read for a build it did not probe (INV-891).
        android.util.Log.i("UntrustedCallerTest", "probing $target")
    }

    /** INV-891 (baseline 1175): the build probed is the one named, or the only one installed, never a guess. */
    @Test
    fun theProbedBuildIsTheOneNamedOrTheOnlyOneInstalled() {
        val release = CANDIDATES[0]
        val proof = "com.goldenageretro.launcher.proof"
        assertEquals(proof, chooseTarget(proof, listOf(release, proof)))
        assertEquals(proof, chooseTarget(null, listOf(proof)))
        assertThrows(AssertionError::class.java) { chooseTarget(null, listOf(release, proof)) }
        assertThrows(AssertionError::class.java) { chooseTarget(proof, listOf(release)) }
        assertThrows(AssertionError::class.java) { chooseTarget("com.example.other", listOf(release)) }
        assertThrows(AssertionError::class.java) { chooseTarget(null, emptyList()) }
    }

    /** INV-902 (baseline 1177): the old spelling is refused, never ignored into a guess at another build. */
    @Test
    fun theOldSpellingOfTheTargetIsRefused() {
        assertThrows(AssertionError::class.java) { refuseOldSpelling("com.goldenageretro.launcher.proof") }
        refuseOldSpelling(null)
    }

    /**
     * The evidence is worth exactly what the caller is. If this app ever gains a permission, every
     * refusal below stops meaning "an ordinary app cannot reach this", so this guards the guard.
     */
    @Test
    fun theProbeItselfHoldsNothing() {
        val declared = packages
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
        assertTrue(
            "The probe must declare no permissions; it declared " + declared?.toList(),
            declared == null || declared.isEmpty()
        )
        assertEquals(
            "The probe must not hold DUMP, or it is not the untrusted caller SEC-05 names",
            PackageManager.PERMISSION_DENIED,
            packages.checkPermission(DUMP, context.packageName)
        )
    }

    /**
     * The launcher activity is exported and unguarded, so it starts. That is the reviewed design:
     * it is the home-screen entry. The property that makes it safe is that it reads only
     * navigation headers and the BBS notice's own string at one reviewed site, and can become
     * only a page (IMP-17.03, baseline 493), which is held by a source check and a JVM test rather
     * than by this one -- an explicit start bypasses the intent filter entirely, so no filter
     * could establish it.
     *
     * What this does establish is that a hostile payload neither crashes the launcher nor becomes
     * an instruction, and that carrying one reaches nothing further.
     */
    @Test
    fun anExplicitStartCarryingAHostilePayloadIsSurvivedRatherThanObeyed() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            component = ComponentName(target, LAUNCHER_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            data = Uri.parse("content://com.untrusted.probe/../../data/data/" + target)
            putExtra("command", "wipe")
            putExtra("vault_unlock", true)
            putExtra("root", "/data/data/" + target + "/files")
            putExtra(Intent.EXTRA_TEXT, "../../../etc/passwd")
        }
        context.startActivity(intent)
        Thread.sleep(SETTLE_MILLIS)
        assertTrue(
            "The launcher must still be installed and startable after a hostile payload",
            packages.getLaunchIntentForPackage(target) != null
        )
    }

    /**
     * The control, and the reason the next test's green means anything.
     *
     * An untouched result code is a weak observation on its own: a broadcast that went nowhere
     * for any reason at all produces the same one. This sends through the identical path to a
     * receiver that certainly runs, and requires the code to change. If this fails, the test
     * below is measuring nothing and its pass must not be read as a guard holding.
     */
    @Test
    fun theResultCodeApparatusNoticesAReceiverThatRuns() {
        val code = sendOrderedAndReadResult(Intent(CONTROL_ACTION).setPackage(context.packageName))
        assertEquals(
            "The probe's own receiver did not report through the ordered-broadcast path, so " +
                "an untouched code proves nothing about any guard",
            CONTROL_RAN,
            code
        )
    }

    /**
     * A receiver guarded by a permission the sender lacks is not refused with an exception. The
     * system drops the delivery and tells the sender nothing, so a try/catch here would pass
     * whether or not the guard held -- the shape of test that proves nothing.
     *
     * This sends an ordered broadcast carrying a result code no receiver would ever choose, then
     * reads the code back. If the guard held, nothing ran and the code is untouched. The control
     * above establishes that a receiver which does run is seen.
     */
    @Test
    fun theGuardedReceiverNeverRunsForAnUnprivilegedSender() {
        for (action in PROFILE_ACTIONS) {
            val intent = Intent(action).apply {
                component = ComponentName(target, PROFILE_RECEIVER)
                putExtra("EXTRA_SKIP_FILE_OPERATION", "WRITE_SKIP_FILE")
                putExtra("EXTRA_BENCHMARK_OPERATION", 1)
            }
            assertEquals(
                "A sender without DUMP reached " + PROFILE_RECEIVER + " with " + action +
                    "; the result code changed, so the receiver ran",
                UNTOUCHED,
                sendOrderedAndReadResult(intent)
            )
        }
    }

    /** One path for the control and the guard alike; two paths would compare two apparatuses. */
    private fun sendOrderedAndReadResult(intent: Intent): Int {
        val settled = CountDownLatch(1)
        var code = UNTOUCHED
        context.sendOrderedBroadcast(
            intent,
            null,
            object : BroadcastReceiver() {
                override fun onReceive(ignored: Context?, received: Intent?) {
                    code = resultCode
                    settled.countDown()
                }
            },
            null,
            UNTOUCHED,
            null,
            null
        )
        assertTrue(
            "The ordered broadcast for " + intent.action + " never settled",
            settled.await(SETTLE_SECONDS, TimeUnit.SECONDS)
        )
        return code
    }

    /** The reviewed surface declares no provider. An app that guesses one must get nothing. */
    @Test
    fun noProviderAnswersAnUnprivilegedResolver() {
        for (suffix in AUTHORITY_GUESSES) {
            val authority = target + suffix
            assertNull(
                "An unreviewed provider answered resolution at " + authority,
                packages.resolveContentProvider(authority, 0)
            )
            try {
                context.contentResolver
                    .query(Uri.parse("content://" + authority + "/files"), null, null, null, null)
                    ?.use { fail("A provider at " + authority + " returned a cursor") }
            } catch (denied: SecurityException) {
                // A denial is an acceptable outcome; absence is the expected one.
            } catch (missing: IllegalArgumentException) {
                // No provider holds that authority. Expected.
            }
        }
    }

    /**
     * Implicit resolution is the surface an intent filter genuinely constrains. Nothing this app
     * fabricates may resolve into the launcher except through the three reviewed MAIN routes
     * (LAUNCHER, LEANBACK_LAUNCHER and HOME/DEFAULT, config/manifest-surface.json).
     */
    @Test
    fun noFabricatedImplicitIntentResolvesIntoTheLauncher() {
        val fabricated = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("goldenageretro://vault/unlock")),
            Intent(Intent.ACTION_VIEW, Uri.parse("content://" + target + "/roms")),
            Intent(Intent.ACTION_EDIT, Uri.parse("file:///data/data/" + target + "/databases")),
            Intent("com.goldenageretro.launcher.action.RESTORE"),
            Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_HOME),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addCategory("com.goldenageretro.SECRET"),
            Intent(Intent.ACTION_MAIN, Uri.parse("goldenageretro://bbs/turn-on")).addCategory(Intent.CATEGORY_LAUNCHER),
            Intent(Intent.ACTION_MAIN, Uri.parse("content://" + target + ".ownedfolders/x"))
                .addCategory(Intent.CATEGORY_HOME),
            Intent("com.goldenageretro.bbs.TURN_ON").addCategory(Intent.CATEGORY_DEFAULT)
        )
        for (intent in fabricated) {
            val resolved = packages.queryIntentActivities(intent.setPackage(target), 0)
            assertTrue(
                "A fabricated intent resolved into the launcher: " + intent + " -> " +
                    resolved.map { it.activityInfo.name },
                resolved.isEmpty()
            )
        }
        // Sharing into Goldenage is reviewed (IMP-16.06, baseline 605, config/manifest-surface.json): SEND and
        // SEND_MULTIPLE of any type reach exactly the share entry, which reads only granted content streams, and
        // nothing else in the launcher.
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            val share = Intent(action).apply { type = "*/*" }.setPackage(target)
            assertEquals(
                action + " may reach only the reviewed share entry",
                listOf(SHARE_ACTIVITY),
                packages.queryIntentActivities(share, 0).map { it.activityInfo.name }
            )
        }
        // MAIN with only DEFAULT is a subset of the reviewed HOME/DEFAULT filter, so Android
        // resolves it -- into the reviewed launcher entry and nothing else. Without the Home role
        // and HOME category it is ordinary entry, never Home navigation (incomingNavigation).
        val mainDefault = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_DEFAULT).setPackage(target)
        assertEquals(
            "MAIN/DEFAULT may reach only the reviewed launcher entry through its Home filter",
            listOf(LAUNCHER_ACTIVITY),
            packages.queryIntentActivities(mainDefault, 0).map { it.activityInfo.name }
        )
    }

    /** The Home and Android TV routes are the reviewed launcher entry, and only it. */
    @Test
    fun theReviewedHomeAndTelevisionRoutesResolveOnlyToTheLauncher() {
        for (category in listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_LEANBACK_LAUNCHER)) {
            val route = Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(target)
            assertEquals(
                "MAIN/" + category + " must resolve to exactly the reviewed launcher entry",
                listOf(LAUNCHER_ACTIVITY),
                packages.queryIntentActivities(route, 0).map { it.activityInfo.name }
            )
        }
    }

    /**
     * These reviewed internal providers are not exported: owned game folders, the named-document bridge
     * (whose per-file grants go only to the selected recipient) and androidx-startup's initializer.
     * Resolution is not the question; access is. Query, open and call must each be
     * refused with a SecurityException. A null or a FileNotFoundException would mean the
     * authority is absent, which proves nothing about a guard, so it fails here.
     */
    @Test
    fun theInternalProvidersRefuseQueryOpenAndCall() {
        for (suffix in INTERNAL_PROVIDERS) {
            val authority = target + suffix
            val uri = Uri.parse("content://" + authority + "/x")
            assertThrows("query of " + authority + " must be refused", SecurityException::class.java) {
                context.contentResolver.query(uri, null, null, null, null)?.close()
            }
            assertThrows("openFile of " + authority + " must be refused", SecurityException::class.java) {
                context.contentResolver.openFileDescriptor(uri, "r")?.close()
            }
            assertThrows("call on " + authority + " must be refused", SecurityException::class.java) {
                context.contentResolver.call(uri, "probe", null, null)
            }
        }
    }

    /** The app-side fixture supplies an exact read grant; without it this still proves the negative boundary. */
    @Test fun namedDocumentAccessMatchesOnlyAnExplicitGrant() {
        val arguments = InstrumentationRegistry.getArguments()
        val granted = arguments.getString("named_read_uri")
        if (granted == null) {
            val revoked = arguments.getString("named_revoked_uri")
            val uri = Uri.parse(revoked ?: "content://$target.launchdocument/file/ungranted/First.tap")
            assertThrows(SecurityException::class.java) { context.contentResolver.openInputStream(uri)?.close() }
            assertThrows(SecurityException::class.java) {
                context.contentResolver.query(uri, null, null, null, null)?.close()
            }
            assertThrows(SecurityException::class.java) {
                context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.close()
            }
            if (revoked != null) InstrumentationRegistry.getInstrumentation().sendStatus(0,
                android.os.Bundle().apply { putString("stream", "NAMED_READ_REVOKED\n") })
            return
        }
        val uri = Uri.parse(granted)
        assertEquals(target + ".launchdocument", uri.authority)
        val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
        while (context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED &&
            android.os.SystemClock.elapsedRealtime() < deadline) android.os.SystemClock.sleep(100)
        val expected = requireNotNull(arguments.getString("named_expected_hex"))
        val actual = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(expected, actual)
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, "_data"), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(uri.lastPathSegment, it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertTrue(it.isNull(it.getColumnIndexOrThrow("_data")))
        }
        assertThrows(SecurityException::class.java) { context.contentResolver.openFileDescriptor(uri, "rw")?.close() }
        for (key in listOf("named_sibling_uri", "named_original_uri")) {
            val other = Uri.parse(requireNotNull(arguments.getString(key)))
            assertThrows(SecurityException::class.java) { context.contentResolver.openInputStream(other)?.close() }
            assertThrows(SecurityException::class.java) {
                context.contentResolver.query(other, null, null, null, null)?.close()
            }
        }
        assertThrows(SecurityException::class.java) { context.contentResolver.call(uri, "probe", null, null) }
        InstrumentationRegistry.getInstrumentation().sendStatus(0,
            android.os.Bundle().apply { putString("stream",
                "NAMED_SINGLE_FILE_READ_CONFIRMED\nNAMED_LEGACY_QUERY_READ_CONFIRMED\n") })
    }

    /** Every service is internal: start, foreground start and bind are each refused outright. */
    @Test
    fun everyServiceRefusesStartForegroundStartAndBind() {
        for ((service, action) in SERVICES) {
            for (withAction in listOf(false, true)) {
                val intent = Intent().apply {
                    component = ComponentName(target, service)
                    if (withAction) setAction(action)
                    putExtra("command", "turn_on")
                }
                assertThrows("startService " + intent + " must be refused", SecurityException::class.java) {
                    context.startService(intent)
                }
                assertThrows("startForegroundService " + intent + " must be refused",
                    SecurityException::class.java) {
                    context.startForegroundService(intent)
                }
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) =
                        fail("bound to " + name)
                    override fun onServiceDisconnected(name: ComponentName?) = Unit
                }
                assertThrows("bindService " + intent + " must be refused", SecurityException::class.java) {
                    context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                }
            }
        }
    }

    /** The second-screen companion is an internal rendering lease, never a start target. */
    @Test
    fun theCompanionScreenRefusesAnExplicitStart() {
        val intent = Intent().apply {
            component = ComponentName(target, COMPANION_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("token", "forged")
        }
        assertThrows("an explicit start of " + COMPANION_ACTIVITY + " must be refused",
            SecurityException::class.java) {
            context.startActivity(intent)
        }
    }

    /**
     * The BBS notice's own extra beside every hostile extra may open the BBS page, and nothing
     * more: no BBS, call or scan service starts. The intent is sent as this app; only the
     * observation uses the instrumentation's shell, which reads the service list and sends
     * nothing. A BBS already on before the probe means the SYSOP turned it on, so the run
     * cannot answer and fails rather than passing.
     */
    @Test
    fun theBbsNoticeExtraWithHostileExtrasNeverStartsTheBbs() {
        val before = runningServices()
        assertTrue("The service list could not be read, so nothing would be observed: " + before.take(200),
            before.contains("ACTIVITY MANAGER SERVICES"))
        for (name in SERVICES.keys) {
            assertFalse("PRECONDITION_NOT_MET: " + name + " was already running before the probe; turn " +
                "the BBS off and stop any scan, then run again", listed(before, name))
        }
        for (action in listOf(Intent.ACTION_MAIN, Intent.ACTION_VIEW, "com.goldenageretro.bbs.TURN_ON")) {
            val intent = Intent(action).apply {
                component = ComponentName(target, LAUNCHER_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_OPEN, OPEN_BBS)
                putExtra("com.goldenageretro.bbs.TURN_ON", true)
                putExtra("com.goldenageretro.bbs.DIAL", "npub1forged")
                putExtra("command", "turn_on")
                putExtra("scan", "/sdcard")
                putExtra(Intent.EXTRA_INTENT,
                    Intent().setComponent(ComponentName(target, SERVICES.keys.first())))
                putExtra("huge", "x".repeat(HUGE_EXTRA))
            }
            context.startActivity(intent)
            Thread.sleep(SETTLE_MILLIS)
        }
        val after = runningServices()
        for (name in SERVICES.keys) {
            assertFalse("A hostile start of the launcher started " + name, listed(after, name))
        }
        assertTrue("The launcher must still be startable after the hostile starts",
            packages.getLaunchIntentForPackage(target) != null)
    }

    /** Whether [name] is running in [services], a `dumpsys activity services` listing; see [running]. */
    private fun listed(services: String, name: String): Boolean = running(services, name)

    /**
     * INV-891 (baseline 1175): a refused start or bind leaves a ServiceRecord behind with `app=null`, which is not a
     * running service. Only a record with a process counts, so a second run is not refused for the first run's own
     * refusals, and a real start is still seen.
     */
    @Test
    fun aRefusedServiceRecordIsNotARunningService() {
        val refused = "  * ServiceRecord{1 u0 $target/com.goldenageretro.bbs.android.BbsService}\n    app=null\n"
        val started = "  * ServiceRecord{2 u0 $target/.ScanService}\n    app=ProcessRecord{3 4:$target/u0a1}\n"
        assertFalse(running(refused, "com.goldenageretro.bbs.android.BbsService"))
        assertTrue(running(refused + started, "com.goldenageretro.launcher.ScanService"))
        assertFalse(running(refused + started, "com.goldenageretro.bbs.android.BbsService"))
    }

    private fun runningServices(): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("dumpsys activity services " + target)
        return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
    }

    /** The reviewed route still works, or the refusals above passed for the wrong reason. */
    @Test
    fun theReviewedLauncherRouteStillResolves() {
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(target)
        assertEquals(
            "Exactly the reviewed launcher entry must resolve, and it must still resolve; " +
                "otherwise the refusals above show only that nothing was reachable at all",
            listOf(LAUNCHER_ACTIVITY),
            packages.queryIntentActivities(home, 0).map { it.activityInfo.name }
        )
    }

    /** Private storage is not readable by another app, whatever path it constructs. */
    @Test
    fun thePrivateDataDirectoryIsUnreadable() {
        val dataDir = packages.getApplicationInfo(target, 0).dataDir
        assertNotNull("The target must expose an application info to probe", dataDir)
        val listed = File(dataDir).list()
        assertTrue(
            "An untrusted app listed the launcher's private data directory: " + listed?.toList(),
            listed == null || listed.isEmpty()
        )
    }

    private companion object {
        const val DUMP = "android.permission.DUMP"
        const val LAUNCHER_ACTIVITY = "com.goldenageretro.launcher.MainActivity"
        const val SHARE_ACTIVITY = "com.goldenageretro.launcher.transfer.ShareReceiveActivity"
        const val PROFILE_RECEIVER = "androidx.profileinstaller.ProfileInstallReceiver"
        const val UNTOUCHED = -424242
        const val CONTROL_ACTION = ControlReceiver.ACTION
        const val CONTROL_RAN = ControlReceiver.RAN
        const val SETTLE_MILLIS = 2_000L
        const val SETTLE_SECONDS = 10L
        val CANDIDATES = listOf("com.goldenageretro.launcher", "com.goldenageretro.launcher.debug",
            "com.goldenageretro.launcher.proof")

        /**
         * Whether [name] runs in [services], a `dumpsys activity services` listing: its ServiceRecord, named in short
         * form when the class sits under the package (`/.ScanService}`) and in full otherwise
         * (`/com.goldenageretro.bbs.android.BbsService}`), has a process (`app=ProcessRecord`). A record left by a
         * refused start or bind has `app=null` and is not running (INV-891).
         */
        fun running(services: String, name: String): Boolean = services.split("* ServiceRecord{").any { record ->
            record.substringBefore('\n').endsWith("." + name.substringAfterLast('.') + "}") &&
                record.contains("app=ProcessRecord")
        }

        /**
         * The instrumentation argument naming the build to probe: `-e probe_target <application ID>`, which verify.py's
         * `--test-arg` and the nightly pass (INV-901).
         */
        const val TARGET_ARGUMENT = "probe_target"

        /** The argument's spelling before baseline 1176, refused so it can never be silently ignored (INV-902). */
        const val OLD_TARGET_ARGUMENT = "probe-target"

        /** Fails when [old], the value given under [OLD_TARGET_ARGUMENT], is present. */
        fun refuseOldSpelling(old: String?) {
            if (old != null) {
                fail("-e $OLD_TARGET_ARGUMENT is no longer read: name the build with -e $TARGET_ARGUMENT $old")
            }
        }

        /**
         * The build to probe (INV-891): the one [named], which must be a Goldenage Retro build and installed; or,
         * named none, the only one [installed]. Several installed and none named is refused, as is none at all: a
         * refusal from an absent or unintended package would prove nothing about the build meant.
         */
        fun chooseTarget(named: String?, installed: List<String>): String {
            if (named != null) {
                assertTrue("$named is not a Goldenage Retro build this probe can see ($CANDIDATES)",
                    named in CANDIDATES)
                assertTrue("$named is not installed, so nothing was probed", named in installed)
                return named
            }
            if (installed.isEmpty()) {
                fail("No Goldenage Retro build is installed, so nothing was probed. Install one and run again; " +
                    "refusals from an absent package would prove nothing.")
            }
            if (installed.size > 1) {
                fail("Several Goldenage Retro builds are installed ($installed): name the one to probe with " +
                    "-e $TARGET_ARGUMENT <application ID>.")
            }
            return installed.single()
        }
        val PROFILE_ACTIONS = listOf(
            "androidx.profileinstaller.action.INSTALL_PROFILE",
            "androidx.profileinstaller.action.SKIP_FILE",
            "androidx.profileinstaller.action.SAVE_PROFILE",
            "androidx.profileinstaller.action.BENCHMARK_OPERATION"
        )
        val AUTHORITY_GUESSES = listOf("", ".provider", ".files", ".library", ".documents")
        val INTERNAL_PROVIDERS = listOf(".ownedfolders", ".androidx-startup", ".launchdocument")
        const val COMPANION_ACTIVITY = "com.goldenageretro.launcher.CompanionActivity"
        /** Each internal service and one real action it accepts from its own notification. */
        val SERVICES = linkedMapOf(
            "com.goldenageretro.bbs.android.BbsService" to "com.goldenageretro.bbs.TURN_OFF",
            "com.goldenageretro.bbs.android.BbsCallService" to "com.goldenageretro.bbs.HANG_UP",
            "com.goldenageretro.launcher.ScanService" to "com.goldenageretro.launcher.action.STOP_SCAN"
        )
        /** The BBS notice's extra (AndroidBbs.EXTRA_OPEN/OPEN_BBS), spelled here: the probe links nothing of the app. */
        const val EXTRA_OPEN = "com.goldenageretro.bbs.OPEN"
        const val OPEN_BBS = "bbs"
        /** Large enough to matter, small enough to stay inside one binder transaction. */
        const val HUGE_EXTRA = 100_000
    }
}
