/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNestedRead1027Test {
    private lateinit var fixture: ImageNestedScene1027
    @Before fun ownRead1027() { fixture = ImageNestedScene1027() }
    @After fun releaseRead1027() { if (::fixture.isInitialized) fixture.close() }

    @Test fun boundedBatchesFrozenEightGroupPagesAndAllKindsKeepEverySourceByte1027() {
        val names = (1..137).map { fixture.group1027(it).name }
        val discarded = fixture.group1027(1, discarded = true).name
        val reader = ImageNestedRead1027(fixture.context)
        val first = reader.read(fixture.namespace.name, ImageArchiveRequest1022())
        assertTrue(reader.peakRetained <= 129)
        assertEquals(names.take(128), first.catalog.names)
        assertEquals(names.take(8), first.entries.map { it.name })
        assertEquals(16, first.pages)
        val added = fixture.group1027(0)
        val before = fixture.base.files1026()
        val nextPage = reader.read(fixture.namespace.name, ImageArchiveRequest1022(), 1, first)
        assertEquals(names.drop(8).take(8), nextPage.entries.map { it.name })
        assertFalse(added.name in nextPage.catalog.names)
        val last = reader.read(fixture.namespace.name,
            ImageArchiveRequest1022(after = checkNotNull(first.catalog.window).last))
        assertEquals(names.drop(128), last.catalog.names)
        assertEquals(listOf(discarded), last.catalog.discarded)
        val lastPage = reader.read(fixture.namespace.name, checkNotNull(last.catalog.window).request, 1, last)
        assertEquals(listOf(names.last(), discarded), lastPage.entries.map { it.name })
        assertEquals(1, lastPage.entries.last().slots.size)
        assertEquals(fixture.base.record, lastPage.entries.last().slots.single().record)
        assertEquals(before, fixture.base.files1026())
        assertEquals(0, fixture.leases1027())
    }

    @Test fun selectorsRejectTraversalExtraComponentsAndDiscardResurrection1027() {
        val receipt = fixture.group1027(1).name
        val discard = fixture.group1027(2, true).name
        for (value in listOf("../active.json", "/active.json", "$receipt//active.json", "$receipt/../active.json",
            "$receipt/selected/extra", "$receipt/record", "$discard/active.json", "wrong/active.json")) {
            assertNull(value, imageNamespaceLocation1027(value))
        }
        for (leaf in IMAGE_NAMESPACE_SLOTS1026) {
            assertTrue(checkNotNull(imageNamespaceLocation1027(leaf)).restorable)
            assertTrue(checkNotNull(imageNamespaceLocation1027("$receipt/$leaf")).restorable)
        }
        assertFalse(checkNotNull(imageNamespaceLocation1027("$discard/record")).restorable)
        val location = checkNotNull(imageNamespaceLocation1027("$receipt/active.json"))
        val before = fixture.base.files1026()
        val record = imageNamespaceHeld1026(fixture.namespace) { location.read(fixture.context.noBackupFilesDir, it) }
        assertEquals(fixture.base.record, record)
        assertEquals(before, fixture.base.files1026())
    }

    @Test fun linkedGroupsAndLinkedOrMalformedLeavesAreUnreadableWithoutFollowingTargets1027() {
        val group = fixture.group1027(1)
        val alias = File(fixture.namespace, "active.json.preserved-00000000-0000-0000-0000-000000000002")
        Os.symlink(group.path, alias.path)
        val file = File(group, "active.json")
        val target = File(group, "kept1027")
        assertTrue(file.renameTo(target))
        Os.symlink(target.path, file.path)
        val malformed = fixture.group1027(3)
        File(malformed, "active.json").writeText("BROKEN1027")
        val before = fixture.base.files1026()
        val read = ImageNestedRead1027(fixture.context).read(fixture.namespace.name, ImageArchiveRequest1022())
        assertTrue(read.entries.single { it.name == alias.name }.unreadable)
        for (name in listOf(group.name, malformed.name)) assertEquals(ImageNamespaceState1025.Unreadable1025,
            read.entries.single { it.name == name }.slots.first().state)
        assertEquals(before, fixture.base.files1026())
        assertEquals(0, fixture.leases1027())
    }

    @Test fun emptyDeletedAnchorsAndNamespaceBoundFrozenCatalogRemainHonest1027() {
        val first = fixture.group1027(1)
        val last = fixture.group1027(2)
        val reader = ImageNestedRead1027(fixture.context)
        val all = reader.read(fixture.namespace.name, ImageArchiveRequest1022())
        val key = checkNotNull(all.catalog.window).last
        val empty = reader.read(fixture.namespace.name, ImageArchiveRequest1022(after = key))
        assertTrue(empty.entries.isEmpty())
        assertTrue(checkNotNull(empty.catalog.window).empty)
        assertTrue(File(last, "active.json").delete())
        assertTrue(last.delete())
        val back = reader.read(fixture.namespace.name, ImageArchiveRequest1022(before = key, inclusive = true))
        assertEquals(listOf(first.name), back.entries.map { it.name })
        assertNull(imageGuard1014<ImageNestedHistory1027?>(null) {
            reader.read(fixture.namespace.name, ImageArchiveRequest1022(), frozen = all.copy(namespace = "wrong1027"))
        })
    }

    @Test fun heldReadCancellationAndBusyLaneReleaseEveryDirectoryLease1027() {
        fixture.group1027(1)
        val before = fixture.base.files1026()
        var held = false
        try {
            ImageNestedRead1027(fixture.context) {
                if (fixture.leases1027() > 0) { held = true; throw CancellationException("STOP1027") }
            }.read(fixture.namespace.name, ImageArchiveRequest1022())
            error("1027 stop ignored")
        } catch (_: CancellationException) { assertTrue(held) }
        assertEquals(0, fixture.leases1027())
        ImageHistoryLane1022.run {
            assertNull(imageGuard1014<ImageNestedHistory1027?>(null) {
                ImageNestedRead1027(fixture.context).read(fixture.namespace.name, ImageArchiveRequest1022())
            })
        }
        assertEquals(1, ImageNestedRead1027(fixture.context).read(fixture.namespace.name,
            ImageArchiveRequest1022()).entries.size)
        assertEquals(before, fixture.base.files1026())
    }
}
