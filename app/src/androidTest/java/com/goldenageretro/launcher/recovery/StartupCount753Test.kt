/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.KnownGoodGeneration
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryCollections
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Host-owned real counter progression; only initial zero is prepared, never a positive failure count. */
@RunWith(AndroidJUnit4::class)
class StartupCount753Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(context.noBackupFilesDir,
        "database-" + Backups.sha256("goldenage-retro.db".toByteArray(Charsets.UTF_8)).take(32))
    private val copy get() = File(File(context.noBackupFilesDir, "known-good-copy-${root.name}"), "database.db")
    private val counter get() = File(context.noBackupFilesDir, StartupGuard.FILE)
    private val witness get() = File(context.filesDir, "startup753-witness.json")

    @Before fun explicit753OwnerOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("startup753-mode"))
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("startup748-mode"))
    }

    @Test fun preparePositiveProfileAndProbeAtomicLayout() {
        assertFalse(witness.exists())
        StartupPhysical748Test().apply { explicit748OwnerOnly(); prepareNormalStartupWithPositiveStoredChoices() }
        val probe = File(context.cacheDir, "counter753-layout-${UUID.randomUUID()}")
        probe.writeText("old")
        val atomic = AtomicFile(probe)
        val stream = atomic.startWrite()
        try { assertTrue("actual .new layout required", File(probe.path + ".new").isFile) }
        finally { atomic.failWrite(stream) }
        assertTrue(probe.delete())
        assertFalse(File(probe.path + ".new").exists())
        assertFalse(File(probe.path + ".bak").exists())
        assertEquals("0", counter.readText().trim())
        save(JSONObject().put("pendingName", StartupGuard.FILE + ".new")
            .put("original", JSONObject(File(context.filesDir, "startup748-witness.json").readText())))
    }

    @Test fun captureVerifiedSetupAndPrepareNewerGeneration() = runBlocking {
        val data = read()
        val original = data.getJSONObject("original")
        val good = UUID.fromString(original.getString("good"))
        assertEquals(0, StartupGuard(context.noBackupFilesDir).read())
        assertEquals(good, KnownGoodGeneration.active(context))
        assertEquals(good, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        data.put("copyHash", hash(copy)).put("copyTime", copy.lastModified())
        val facade = LibraryCollections.open(context)
        val owner = owner(facade)
        try {
            verifyOriginal(data, facade)
            val inventory = requireNotNull(call(owner, "inspectRecovery"))
            val candidates = inventory.javaClass.getMethod("getCandidates").invoke(inventory) as Iterable<*>
            val selected = candidates.filterNotNull().single {
                it.javaClass.getMethod("getPhysicalGeneration").invoke(it) == good
            }
            call(owner, "recover", selected, UUID.randomUUID())
            val newer = requireNotNull(KnownGoodGeneration.active(context))
            assertNotEquals(good, newer)
            val later = UUID.randomUUID()
            val admission = LibraryCollectionCreate.submit(context, "Newer before counted failures753", 0, collectionId = later)
            check(admission is CollectionCreateAdmission.Accepted)
            assertTrue(withTimeout(20_000) { admission.handle.await() } is CollectionCreateOutcome.Written)
            assertTrue(facade.get(later) is CollectionOneRead.Ready)
            data.put("newer", newer.toString()).put("later", later.toString())
        } finally { call(owner, "close") }
        assertEquals(data.getString("copyHash"), hash(copy))
        assertEquals(data.getLong("copyTime"), copy.lastModified())
        save(data)
    }

    @Test fun verifyFourActualFailuresThenDamageClosedSources() = runBlocking {
        val data = read()
        assertEquals(4, StartupGuard(context.noBackupFilesDir).read())
        assertFalse(File(context.noBackupFilesDir, data.getString("pendingName")).exists())
        assertEquals(UUID.fromString(data.getString("newer")), KnownGoodGeneration.active(context))
        val facade = LibraryCollections.open(context)
        try {
            verifyOriginal(data, facade)
            assertTrue(facade.get(UUID.fromString(data.getString("later"))) is CollectionOneRead.Ready)
        } finally { call(owner(facade), "close") }
        for (key in listOf("good", "newer")) {
            val id = if (key == "good") data.getJSONObject("original").getString("good") else data.getString(key)
            val source = File(File(root, "g-${UUID.fromString(id)}"), "database.db")
            regular(source)
            assertEquals(root.canonicalFile, source.canonicalFile.parentFile?.parentFile)
            val damaged = "753 deliberately damaged closed $key fixture".toByteArray(Charsets.US_ASCII)
            FileOutputStream(source).use { it.write(damaged); it.fd.sync() }
            data.put(key + "Damage", Backups.sha256(damaged))
        }
        assertEquals(data.getString("copyHash"), hash(copy))
        assertEquals(data.getLong("copyTime"), copy.lastModified())
        save(data)
    }

    @Test fun verifyNaturalMinimalAfterFiveInterruptedStartsRetainsRecoveryState() = runBlocking {
        val data = read()
        val good = UUID.fromString(data.getJSONObject("original").getString("good"))
        val newer = UUID.fromString(data.getString("newer"))
        val active = requireNotNull(KnownGoodGeneration.active(context))
        assertEquals(6, StartupGuard(context.noBackupFilesDir).read())
        assertFalse(File(context.noBackupFilesDir, data.getString("pendingName")).exists())
        assertNotEquals(good, active)
        assertNotEquals(newer, active)
        // All five starts were interrupted before success acknowledgment; the old marker must not advance.
        assertEquals(good, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        val facade = LibraryCollections.open(context)
        try {
            verifyOriginal(data, facade)
            assertEquals(CollectionOneRead.NotFound, facade.get(UUID.fromString(data.getString("later"))))
        } finally { call(owner(facade), "close") }
        assertEquals(data.getString("goodDamage"), hash(File(File(root, "g-$good"), "database.db")))
        assertEquals(data.getString("newerDamage"), hash(File(File(root, "g-$newer"), "database.db")))
        assertEquals(data.getString("copyHash"), hash(copy))
        assertEquals(data.getLong("copyTime"), copy.lastModified())
    }

    private suspend fun verifyOriginal(data: JSONObject, facade: LibraryCollections) {
        val original = data.getJSONObject("original")
        val expected = original.getJSONObject("original")
        val actual = facade.get(UUID.fromString(expected.getString("id")))
        check(actual is CollectionOneRead.Ready)
        assertEquals(expected.toString(), viewJson(actual.view).toString())
        assertEquals(original.getString("appearance"), hash(File(context.filesDir, "appearance.json")))
        assertEquals(original.getString("panels"), hash(File(context.filesDir, "panels-choice")))
    }
    private fun viewJson(view: LibraryCollectionView): JSONObject = JSONObject().put("id", view.collectionId.toString())
        .put("name", view.name).put("draftName", view.draftName).put("nameRevision", view.nameRevision)
        .put("draftRevision", view.draftRevision).put("revision", view.revision).put("position", view.position)
        .put("orderRevision", view.orderRevision).put("active", view.active).put("activeRevision", view.activeRevision)
        .put("createdAtMillis", view.createdAtMillis).put("memberCount", view.memberCount)
    private fun owner(facade: LibraryCollections): Any = requireNotNull(
        LibraryCollections::class.java.getDeclaredField("store").apply { isAccessible = true }.get(facade)
    ).also { assertEquals("com.goldenageretro.persistence.DurableStore", it.javaClass.name) }
    private suspend fun call(owner: Any, name: String, vararg args: Any): Any? {
        require(name in setOf("close", "inspectRecovery", "recover"))
        return suspendCoroutineUninterceptedOrReturn { continuation ->
            val method = owner.javaClass.methods.single { it.name == name && it.parameterCount == args.size + 1 }
            try { method.invoke(owner, *args, continuation) }
            catch (wrapped: InvocationTargetException) { throw wrapped.targetException }
        }
    }
    private fun read() = JSONObject(witness.readText())
    private fun save(data: JSONObject) {
        FileOutputStream(witness).use { it.write(data.toString().toByteArray()); it.fd.sync() }
    }
    private fun regular(file: File) {
        val stat = Os.lstat(file.path)
        assertTrue(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
    }
    private fun hash(file: File): String {
        regular(file)
        assertTrue(file.length() in 1..64L * 1024 * 1024)
        return Backups.sha256(file.readBytes())
    }
}
