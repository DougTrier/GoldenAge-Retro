/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.KnownGoodGeneration
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryCollections
import java.io.File
import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import java.util.UUID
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

/** Host-controlled real process phases; no ActivityScenario/static startup reset, daily app or system mutation. */
@RunWith(AndroidJUnit4::class)
class StartupPhysical748Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val witness748 get() = File(context.filesDir, "startup748-witness.json")
    private val counter748 get() = File(context.noBackupFilesDir, "startup-failures")
    private val root748 get() = File(context.noBackupFilesDir,
        "database-" + Backups.sha256("goldenage-retro.db".toByteArray(Charsets.UTF_8)).take(32))

    @Before fun explicit748OwnerOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("startup748-mode"))
    }

    @Test fun prepareNormalStartupWithPositiveStoredChoices() = runBlocking {
        assertFalse(witness748.exists())
        val store = store748Owner()
        try {
            val id = create748Collection("Original recovery witness748")
            val view = view748(id)
            Appearance.load(context)
            assertTrue(Appearance.commit(Look(mapOf("color.background" to "#112244"), emptyMap())))
            assertTrue(PanelChoice(context).save(setOf(LibraryPanel.RecentlyAdded)))
            val good = requireNotNull(KnownGoodGeneration.active(context))
            val json = JSONObject().put("good", good.toString()).put("original", view748Json(view))
                .put("appearance", hash748(File(context.filesDir, "appearance.json")))
                .put("panels", hash748(File(context.filesDir, "panels-choice")))
            witness748.writeText(json.toString())
        } finally { call748Store(store, "close") }
        counter748.writeText("0")
    }

    @Test fun prepareNoThemeAfterAVerifiedNormalStartup() = runBlocking {
        val json = read748Witness()
        assertEquals(UUID.fromString(json.getString("good")), KnownGoodGeneration.recorded(context.noBackupFilesDir))
        assertEquals(0, StartupGuard(context.noBackupFilesDir).read())
        unchanged748Files(json)
        counter748.writeText("2")
    }

    @Test fun prepareNoProjectionAfterVerifiedThemeShedding() {
        val json = read748Witness()
        assertEquals(0, StartupGuard(context.noBackupFilesDir).read())
        unchanged748Files(json)
        counter748.writeText("3")
    }

    @Test fun prepareNewerGenerationForRealStartupRollback() = runBlocking {
        val json = read748Witness()
        assertFalse(json.has("newer"))
        val good = UUID.fromString(json.getString("good"))
        assertEquals(good, KnownGoodGeneration.active(context))
        assertEquals(good, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        val store = store748Owner()
        try {
            val selected = candidates748(store).single { physical748(it) == good }
            call748Store(store, "recover", selected, UUID.randomUUID())
            val newer = requireNotNull(KnownGoodGeneration.active(context))
            assertNotEquals(good, newer)
            val added = create748Collection("Newer generation only748")
            json.put("newer", newer.toString()).put("newerCollection", added.toString())
        } finally { call748Store(store, "close") }
        for (key in listOf("good", "newer")) json.put(key + "Hash", hash748(database748(json.getString(key))))
        witness748.writeText(json.toString())
        assertEquals(good, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        counter748.writeText("4")
    }

    @Test fun verifyRealRollbackRetainsBothSourcesAndOriginalChoices() = runBlocking {
        val json = read748Witness()
        val active = requireNotNull(KnownGoodGeneration.active(context))
        assertNotEquals(UUID.fromString(json.getString("good")), active)
        assertNotEquals(UUID.fromString(json.getString("newer")), active)
        assertEquals(active, KnownGoodGeneration.recorded(context.noBackupFilesDir))
        assertEquals(0, StartupGuard(context.noBackupFilesDir).read())
        val store = store748Owner()
        try {
            val original = json.getJSONObject("original")
            val actual = view748Json(view748(UUID.fromString(original.getString("id"))))
            assertEquals(original.toString(), actual.toString())
            assertEquals(CollectionOneRead.NotFound,
                LibraryCollections.open(context).get(UUID.fromString(json.getString("newerCollection"))))
            val candidates = candidates748(store).map { physical748(it).toString() }
            call748Store(store, "cancelRecoveryInspection")
            assertTrue(json.getString("good") in candidates)
            assertTrue(json.getString("newer") in candidates)
            for (key in listOf("good", "newer")) assertEquals(json.getString(key + "Hash"), hash748(database748(json.getString(key))))
            unchanged748Files(json)
            json.put("restored", active.toString())
            witness748.writeText(json.toString())
        } finally { call748Store(store, "close") }
    }

    @Test fun prepareUnreadableCounterForMinimalStartup() {
        val json = read748Witness()
        assertEquals(UUID.fromString(json.getString("restored")), KnownGoodGeneration.active(context))
        unchanged748Files(json)
        counter748.writeText("unreadable748")
    }

    @Test fun verifyMinimalStartupAndEscapesPreserveStoredChoices() = runBlocking {
        val json = read748Witness()
        assertEquals("unreadable748", counter748.readText())
        assertEquals(UUID.fromString(json.getString("restored")), KnownGoodGeneration.active(context))
        val store = store748Owner()
        try {
            val original = json.getJSONObject("original")
            val actual = view748Json(view748(UUID.fromString(original.getString("id"))))
            assertEquals(original.toString(), actual.toString())
            unchanged748Files(json)
            for (key in listOf("good", "newer")) assertEquals(json.getString(key + "Hash"), hash748(database748(json.getString(key))))
        } finally { call748Store(store, "close") }
    }

    /** Test-only access to the isolated public facade's owner; never changes production visibility or substitutes a store. */
    private suspend fun store748Owner(): Any {
        val facade = LibraryCollections.open(context)
        val field = LibraryCollections::class.java.getDeclaredField("store").apply { isAccessible = true }
        return requireNotNull(field.get(facade)).also {
            assertEquals("com.goldenageretro.persistence.DurableStore", it.javaClass.name)
        }
    }

    /** Invoke only the real owner's lifecycle/recovery protocol, with the caller's actual suspend continuation. */
    private suspend fun call748Store(store: Any, name: String, vararg arguments: Any): Any? {
        require(name in setOf("close", "inspectRecovery", "recover", "cancelRecoveryInspection"))
        return suspendCoroutineUninterceptedOrReturn { continuation ->
            val method = store.javaClass.methods.single { it.name == name && it.parameterCount == arguments.size + 1 }
            try { method.invoke(store, *arguments, continuation) }
            catch (wrapped: InvocationTargetException) { throw wrapped.targetException }
        }
    }

    private suspend fun candidates748(store: Any): List<Any> {
        val inventory = requireNotNull(call748Store(store, "inspectRecovery"))
        val candidates = inventory.javaClass.getMethod("getCandidates").invoke(inventory)
        check(candidates is Iterable<*>)
        return candidates.filterNotNull()
    }

    private fun physical748(candidate: Any): UUID {
        val id = candidate.javaClass.getMethod("getPhysicalGeneration").invoke(candidate)
        check(id is UUID)
        return id
    }

    private suspend fun create748Collection(name: String): UUID {
        val id = UUID.randomUUID()
        val admission = LibraryCollectionCreate.submit(context, name, 0, collectionId = id)
        check(admission is CollectionCreateAdmission.Accepted)
        val result = withTimeout(20_000) { admission.handle.await() }
        assertTrue(result is CollectionCreateOutcome.Written)
        assertEquals(name, view748(id).name)
        return id
    }

    private suspend fun view748(id: UUID): LibraryCollectionView {
        val read = LibraryCollections.open(context).get(id)
        check(read is CollectionOneRead.Ready)
        return read.view
    }

    private fun view748Json(view: LibraryCollectionView): JSONObject = JSONObject().put("id", view.collectionId.toString())
        .put("name", view.name).put("draftName", view.draftName).put("nameRevision", view.nameRevision)
        .put("draftRevision", view.draftRevision).put("revision", view.revision).put("position", view.position)
        .put("orderRevision", view.orderRevision).put("active", view.active).put("activeRevision", view.activeRevision)
        .put("createdAtMillis", view.createdAtMillis).put("memberCount", view.memberCount)

    private fun read748Witness() = JSONObject(witness748.readText())
    private fun database748(id: String) = File(File(root748, "g-$id"), "database.db")
    private fun hash748(file: File) = Backups.sha256(file.readBytes())
    private fun unchanged748Files(json: JSONObject) {
        assertEquals(json.getString("appearance"), hash748(File(context.filesDir, "appearance.json")))
        assertEquals(json.getString("panels"), hash748(File(context.filesDir, "panels-choice")))
    }
}
