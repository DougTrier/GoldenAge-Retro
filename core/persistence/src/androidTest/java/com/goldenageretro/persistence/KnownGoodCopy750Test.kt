/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline750: a UUID marker cannot protect its own still-active database from later physical corruption. */
@RunWith(AndroidJUnit4::class)
class KnownGoodCopy750Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "persistence-test-copy750-${UUID.randomUUID()}.db"
    private val markers = File(context.cacheDir, "known-good-copy750-${UUID.randomUUID()}")
    private var store: DurableStore? = null

    @After fun close() = runBlocking {
        KnownGoodCopy.probe = null
        store?.close()
        // Only the randomly named fixture marker directory; never a default store or external source.
        if (markers.exists()) check(markers.deleteRecursively())
    }

    @Test fun verifiedCopyRestoresAfterTheSameLiveGenerationIsTruncated() = runBlocking {
        store = DurableStore.open(context, name)
        var opened = requireNotNull(store)
        val initial = opened.snapshot()
        assertTrue(opened.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow,
                initial.fields.getValue(SettingKey.ManualFollow).revision, false)))) is EditResult.Durable)
        val verified = opened.snapshot()
        val physical = requireNotNull(KnownGoodGeneration.active(context, name))
        assertTrue("existing verified-start hook acknowledged", KnownGoodGeneration.record(context, markers, name))
        assertEquals(physical, KnownGoodGeneration.recorded(markers))

        assertTrue(opened.edit(EditCommand(verified.generation, verified.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.ReducedMotion,
                verified.fields.getValue(SettingKey.ReducedMotion).revision, true)))) is EditResult.Durable)
        assertEquals("later edit did not rotate the physical generation", physical,
            KnownGoodGeneration.active(context, name))
        opened.close()
        store = null

        val source = DatabaseGenerations.database(DatabaseGenerations.directory(context, name), physical)
        DatabaseGenerations.regular(source)
        val damage = "copy750-truncated-fixture".toByteArray(Charsets.US_ASCII)
        source.outputStream().use { it.write(damage) }
        assertArrayEquals(damage, source.readBytes())

        val restored = KnownGoodGeneration.rollBack(context, markers, name)
        assertTrue("independent verified copy must survive same-generation file corruption; actual=$restored",
            restored is KnownGoodGeneration.RollBack.CopyRestored)
        assertNotEquals(physical, KnownGoodGeneration.active(context, name))
        store = DurableStore.open(context, name)
        opened = requireNotNull(store)
        val recovered = opened.snapshot()
        assertEquals(verified.fields.getValue(SettingKey.ManualFollow).value,
            recovered.fields.getValue(SettingKey.ManualFollow).value)
        assertEquals("later unverified choice is not silently promoted",
            verified.fields.getValue(SettingKey.ReducedMotion).value,
            recovered.fields.getValue(SettingKey.ReducedMotion).value)
        assertArrayEquals("the damaged original is retained byte for byte", damage, source.readBytes())
    }

    @Test fun withinDayRefreshKeepsTheCopyAndHealthyCurrentEditsRemainLive() = runBlocking {
        prepareVerified()
        val copy = KnownGoodCopy.file(context, name, markers)
        val original = copy.readBytes()
        val timestamp = copy.lastModified()
        editMotion()
        assertTrue(KnownGoodGeneration.record(context, markers, name))
        assertEquals(timestamp, copy.lastModified())
        assertArrayEquals(original, copy.readBytes())
        requireNotNull(store).close()
        store = null
        assertEquals(KnownGoodGeneration.RollBack.NothingOlder, KnownGoodGeneration.rollBack(context, markers, name))
        store = DurableStore.open(context, name)
        assertEquals(FieldValue.BooleanValue(true), requireNotNull(store).snapshot()
            .fields.getValue(SettingKey.ReducedMotion).value)
    }

    @Test fun expiredRefreshCapturesTheLaterVerifiedChoice() = runBlocking {
        prepareVerified()
        editMotion()
        expireCopy()
        assertTrue(KnownGoodGeneration.record(context, markers, name))
        assertRecoveredMotion(true)
    }

    @Test fun failedPublicationRetainsTheEarlierIndependentCopy() = runBlocking {
        prepareVerified()
        editMotion()
        expireCopy()
        val copy = KnownGoodCopy.file(context, name, markers)
        val original = copy.readBytes()
        KnownGoodCopy.probe = { if (it == KnownGoodCopy.Step.BeforePublication) throw IOException("750 before rename") }
        assertEquals(false, KnownGoodGeneration.record(context, markers, name))
        KnownGoodCopy.probe = null
        assertArrayEquals(original, copy.readBytes())
        assertRecoveredMotion(false)
    }

    @Test fun lostPublicationAcknowledgmentLeavesTheNewIndependentCopyUsable() = runBlocking {
        prepareVerified()
        editMotion()
        expireCopy()
        KnownGoodCopy.probe = { if (it == KnownGoodCopy.Step.AfterPublication) throw IOException("750 lost acknowledgment") }
        assertEquals(false, KnownGoodGeneration.record(context, markers, name))
        KnownGoodCopy.probe = null
        assertRecoveredMotion(true)
    }

    @Test fun corruptedIndependentCopyCannotReplaceTheDamagedOriginal() = runBlocking {
        prepareVerified()
        KnownGoodCopy.file(context, name, markers).writeText("750 invalid independent copy")
        assertDamagedSourceIsRetainedWhenCopyIsRefused()
    }

    @Test fun unsupportedIndependentCopyCannotReplaceTheDamagedOriginal() = runBlocking {
        prepareVerified()
        val copy = KnownGoodCopy.file(context, name, markers)
        androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(copy.path).use { database ->
            database.prepare("PRAGMA user_version = ${DatabaseGenerations.VERSION + 1}").use { it.step() }
        }
        assertDamagedSourceIsRetainedWhenCopyIsRefused()
    }

    private suspend fun prepareVerified() {
        store = DurableStore.open(context, name)
        val opened = requireNotNull(store)
        val initial = opened.snapshot()
        assertTrue(opened.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow,
                initial.fields.getValue(SettingKey.ManualFollow).revision, false)))) is EditResult.Durable)
        editMotion(false)
        assertTrue(KnownGoodGeneration.record(context, markers, name))
    }

    private suspend fun editMotion(value: Boolean = true) {
        val opened = requireNotNull(store)
        val state = opened.snapshot()
        assertTrue(opened.edit(EditCommand(state.generation, state.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.ReducedMotion,
                state.fields.getValue(SettingKey.ReducedMotion).revision, value)))) is EditResult.Durable)
    }

    private fun expireCopy() {
        assertTrue(KnownGoodCopy.file(context, name, markers)
            .setLastModified(System.currentTimeMillis() - 2 * KnownGoodCopy.MIN_REFRESH_MILLIS))
    }

    private suspend fun damageLive(): Pair<File, ByteArray> {
        requireNotNull(store).close()
        store = null
        val physical = requireNotNull(KnownGoodGeneration.active(context, name))
        val source = DatabaseGenerations.database(DatabaseGenerations.directory(context, name), physical)
        DatabaseGenerations.regular(source)
        val damage = "750 damaged closed fixture".toByteArray(Charsets.US_ASCII)
        source.writeBytes(damage)
        return source to damage
    }

    private suspend fun assertRecoveredMotion(expected: Boolean) {
        val (source, damage) = damageLive()
        val result = KnownGoodGeneration.rollBack(context, markers, name)
        assertTrue("$result", result is KnownGoodGeneration.RollBack.CopyRestored)
        store = DurableStore.open(context, name)
        val recovered = requireNotNull(store).snapshot()
        assertEquals(FieldValue.BooleanValue(false), recovered.fields.getValue(SettingKey.ManualFollow).value)
        assertEquals(FieldValue.BooleanValue(expected), recovered.fields.getValue(SettingKey.ReducedMotion).value)
        assertArrayEquals(damage, source.readBytes())
        assertTrue("restore copies rather than consumes the backup", KnownGoodCopy.file(context, name, markers).isFile)
    }

    private suspend fun assertDamagedSourceIsRetainedWhenCopyIsRefused() {
        val active = KnownGoodGeneration.active(context, name)
        val (source, damage) = damageLive()
        val result = KnownGoodGeneration.rollBack(context, markers, name)
        assertTrue("$result", result is KnownGoodGeneration.RollBack.Failed || result == KnownGoodGeneration.RollBack.NotReadable)
        assertEquals(active, KnownGoodGeneration.active(context, name))
        assertArrayEquals(damage, source.readBytes())
    }
}
