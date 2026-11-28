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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.KnownGoodGeneration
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Three explicit host-controlled phases around actual Main processes; never calls record, rollback or ActivityScenario. */
@RunWith(AndroidJUnit4::class)
class StartupCopy751Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(context.noBackupFilesDir,
        "database-" + Backups.sha256("goldenage-retro.db".toByteArray(Charsets.UTF_8)).take(32))
    private val backup get() = File(File(context.noBackupFilesDir, "known-good-copy-${root.name}"), "database.db")
    private val counter get() = File(context.noBackupFilesDir, "startup-failures")
    private val originalWitness get() = File(context.filesDir, "startup748-witness.json")
    private val witness get() = File(context.filesDir, "startup751-witness.json")

    @Before fun explicit751OwnerOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("startup751-mode"))
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("startup748-mode"))
    }

    @Test fun preparePositiveChoicesForActualVerifiedStartup() {
        assertFalse(witness.exists())
        assertFalse(backup.exists())
        StartupPhysical748Test().apply {
            explicit748OwnerOnly()
            prepareNormalStartupWithPositiveStoredChoices()
        }
    }

    @Test fun verifyActualStartupCopyThenPrepareClosedLiveFileCorruption() = runBlocking {
        assertFalse(witness.exists())
        val original = JSONObject(originalWitness.readText())
        val good = UUID.fromString(original.getString("good"))
        assertEquals(good, KnownGoodGeneration.active(context))
        assertEquals(good, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        assertEquals("0", counter.readText().trim())
        val backupHash = hashClosed(backup)
        val backupTime = backup.lastModified()
        assertTrue(backupTime > 0)
        val added = UUID.randomUUID()
        val facade = LibraryCollections.open(context)
        try {
            verifyOriginal(original, facade)
            val admission = LibraryCollectionCreate.submit(context, "After verified copy751", 0, collectionId = added)
            check(admission is CollectionCreateAdmission.Accepted)
            val outcome = withTimeout(20_000) { admission.handle.await() }
            assertTrue("$outcome", outcome is CollectionCreateOutcome.Written)
            assertTrue(facade.get(added) is CollectionOneRead.Ready)
        } finally { closeRealOwner(facade) }
        assertEquals("later edit keeps the same physical live generation", good, KnownGoodGeneration.active(context))
        assertEquals(backupHash, hashClosed(backup))
        assertEquals(backupTime, backup.lastModified())
        val source = File(File(root, "g-$good"), "database.db")
        assertEquals(root.canonicalFile, source.canonicalFile.parentFile?.parentFile)
        regularOwned(source)
        val damage = "751 deliberately truncated disposable closed database".toByteArray(Charsets.US_ASCII)
        FileOutputStream(source).use { output -> output.write(damage); output.fd.sync() }
        val json = JSONObject().put("good", good.toString()).put("laterCollection", added.toString())
            .put("backupHash", backupHash).put("backupTime", backupTime)
            .put("damageHash", Backups.sha256(damage)).put("original", original)
        FileOutputStream(witness).use { output -> output.write(json.toString().toByteArray()); output.fd.sync() }
        regularOwned(counter)
        FileOutputStream(counter).use { output -> output.write("4".toByteArray(Charsets.US_ASCII)); output.fd.sync() }
        assertEquals(json.getString("damageHash"), hashClosed(source))
    }

    @Test fun verifyActualColdCopyRecoveryRetainsChoicesBackupAndDamagedSource() = runBlocking {
        val json = JSONObject(witness.readText())
        val good = UUID.fromString(json.getString("good"))
        val active = requireNotNull(KnownGoodGeneration.active(context))
        assertNotEquals("actual Main selected a fresh physical generation", good, active)
        assertEquals(active, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        assertEquals("0", counter.readText().trim())
        val facade = LibraryCollections.open(context)
        try {
            verifyOriginal(json.getJSONObject("original"), facade)
            assertEquals(CollectionOneRead.NotFound, facade.get(UUID.fromString(json.getString("laterCollection"))))
        } finally { closeRealOwner(facade) }
        assertEquals(json.getString("damageHash"), hashClosed(File(File(root, "g-$good"), "database.db")))
        assertEquals(json.getString("backupHash"), hashClosed(backup))
        assertEquals(json.getLong("backupTime"), backup.lastModified())
    }

    private suspend fun verifyOriginal(original: JSONObject, facade: LibraryCollections) {
        val expected = original.getJSONObject("original")
        val read = facade.get(UUID.fromString(expected.getString("id")))
        check(read is CollectionOneRead.Ready)
        assertEquals(expected.toString(), viewJson(read.view).toString())
        assertEquals(original.getString("appearance"), hashClosed(File(context.filesDir, "appearance.json")))
        assertEquals(original.getString("panels"), hashClosed(File(context.filesDir, "panels-choice")))
    }

    private fun viewJson(view: LibraryCollectionView): JSONObject = JSONObject().put("id", view.collectionId.toString())
        .put("name", view.name).put("draftName", view.draftName).put("nameRevision", view.nameRevision)
        .put("draftRevision", view.draftRevision).put("revision", view.revision).put("position", view.position)
        .put("orderRevision", view.orderRevision).put("active", view.active).put("activeRevision", view.activeRevision)
        .put("createdAtMillis", view.createdAtMillis).put("memberCount", view.memberCount)

    /** Test-only lifecycle reflection, restricted to close on the isolated public facade's real internal owner. */
    private suspend fun closeRealOwner(facade: LibraryCollections) {
        val field = LibraryCollections::class.java.getDeclaredField("store").apply { isAccessible = true }
        val owner = requireNotNull(field.get(facade))
        assertEquals("com.goldenageretro.persistence.DurableStore", owner.javaClass.name)
        suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
            val method = owner.javaClass.methods.single { it.name == "close" && it.parameterCount == 1 }
            try { method.invoke(owner, continuation) }
            catch (wrapped: InvocationTargetException) { throw wrapped.targetException }
        }
    }

    private fun regularOwned(file: File) {
        val stat = Os.lstat(file.path)
        assertTrue(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
        assertTrue(OsConstants.S_ISDIR(Os.lstat(requireNotNull(file.parentFile).path).st_mode))
    }

    /** Only closed, bounded disposable database or preference fixtures, never the live SQLite file. */
    private fun hashClosed(file: File): String {
        regularOwned(file)
        assertTrue(file.length() in 1..64L * 1024 * 1024)
        return Backups.sha256(file.readBytes())
    }
}
