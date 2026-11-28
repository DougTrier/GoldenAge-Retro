/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Public command/readback boundaries, never a shared reader relaxation or personal database fixture. */
@RunWith(AndroidJUnit4::class)
class CollectionUnicode747Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun explicit747OperatorOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("collection747-mode"))
    }

    @Test fun supplementaryNamesAcrossTheUtf16BoundaryAndMaximumAreDurablyReadable() = runBlocking {
        for (count in listOf(128, 129, 256)) {
            val name = "\uD83C\uDFAE".repeat(count)
            assertEquals(count, name.codePointCount(0, name.length))
            assertEquals(count * 4, name.toByteArray(Charsets.UTF_8).size)
            create747Exact(name)
        }
    }

    @Test fun mixedBmpAndSupplementaryCharactersKeepTheFullCanonicalName() = runBlocking {
        val name = "\u754C".repeat(128) + "\uD83C\uDFAE".repeat(128)
        assertEquals(256, name.codePointCount(0, name.length))
        assertEquals(384, name.length)
        assertEquals(896, name.toByteArray(Charsets.UTF_8).size)
        create747Exact(name)
    }

    @Test fun invalidNamesRemainRefusedWithoutChangingAnyCollectionOrRevision() = runBlocking {
        create747Exact("Refusal witness747")
        val store = LibraryCollections.open(context)
        val before = store.list()
        check(before is CollectionListRead.Ready)
        assertEquals(null, before.next)
        val invalid = listOf("A".repeat(257), "\uD83C\uDFAE".repeat(257), "\uD83C", "\uDFAE",
            "", "   ", " padded", "padded ", "line\nbreak", "null\u0000inside", "control\u2028inside")
        for (name in invalid) {
            val admission = LibraryCollectionCreate.submit(context, name, 0, collectionId = UUID.randomUUID())
            assertTrue("invalid input must be refused, never repaired", admission is CollectionCreateAdmission.Refused)
            val after = store.list()
            check(after is CollectionListRead.Ready)
            assertEquals(before.stamp, after.stamp)
            assertEquals(before.items, after.items)
        }
    }

    private suspend fun create747Exact(name: String) {
        val id = UUID.randomUUID()
        val admission = LibraryCollectionCreate.submit(context, name, 0, collectionId = id)
        check(admission is CollectionCreateAdmission.Accepted)
        val outcome = withTimeout(20_000) { admission.handle.await() }
        assertTrue("create/readback must finish with a verified write: $outcome", outcome is CollectionCreateOutcome.Written)
        val receipt = admission.handle.receipt()
        assertNotNull("the exact command must have a durable receipt", receipt)
        assertEquals(admission.handle.request.operationId, receipt!!.operationId)
        assertTrue(receipt.revision > 0)
        val store = LibraryCollections.open(context)
        val one = store.get(id)
        check(one is CollectionOneRead.Ready)
        assertEquals(name, one.view.name)
        assertEquals(name, one.view.draftName)
        assertEquals(receipt.revision, one.view.nameRevision)
        assertEquals(receipt.revision, one.view.draftRevision)
        val all = store.list()
        check(all is CollectionListRead.Ready)
        assertTrue(all.items.any { it.collectionId == id && it.name == name && it.draftName == name })
    }
}
