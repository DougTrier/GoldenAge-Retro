/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Whether a library folder can be read now (IMPLEMENTATION-BASELINE-514, INV-428), asked of the real DocumentsProvider
 * fixture in this test APK through Android's resolver, in each way a provider answers: rows, still loading, no answer
 * (what Android's storage provider gives once a card is removed), a refusal, a failure, and no answer at all.
 */
@RunWith(AndroidJUnit4::class)
class FolderReachabilityTest {
    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val tree: Uri = DocumentsContract.buildTreeDocumentUri(FIXTURE_AUTHORITY, ROOT_DOCUMENT_ID)

    @Before fun normalProvider() = RealSafFixtureProvider.Events.reset()

    @After fun releaseProvider() {
        RealSafFixtureProvider.Events.releaseBlockedQuery()
        RealSafFixtureProvider.Events.reset()
    }

    private fun checked(mode: RealSafFixtureProvider.Events.Mode, document: String = ROOT_DOCUMENT_ID) = runBlocking {
        RealSafFixtureProvider.Events.mode = mode
        AndroidFolderReachability(resolver).check(tree, document)
    }

    /** INV-428: a folder whose children can be read, or whose provider says it is still loading them, is available. */
    @Test fun aFolderThatAnswersIsAvailable() {
        assertEquals(SafRootReachabilityResult.Available, checked(RealSafFixtureProvider.Events.Mode.Normal))
        assertEquals(SafRootReachabilityResult.Available, checked(RealSafFixtureProvider.Events.Mode.Loading))
    }

    /** INV-428: no answer, as Android's storage provider gives once a card is removed, is temporarily unavailable. */
    @Test fun noAnswerIsTemporarilyUnavailable() {
        assertEquals(SafRootReachabilityResult.TemporaryUnavailable, checked(RealSafFixtureProvider.Events.Mode.Null))
    }

    /** INV-428, INV-420: a refusal by permission while reading is a lost permission, not a passing outage. */
    @Test fun aPermissionRefusalIsPermissionLost() {
        assertEquals(SafRootReachabilityResult.PermissionLost, checked(RealSafFixtureProvider.Events.Mode.Security))
    }

    /**
     * INV-428: a provider that fails while listing a folder inside the tree (the fixture lists only its root) is
     * temporarily unavailable, never a crash. A folder outside the tree is Android's own refusal, a permission answer.
     */
    @Test fun aProviderFailureIsTemporarilyUnavailable() {
        assertEquals(SafRootReachabilityResult.TemporaryUnavailable,
            checked(RealSafFixtureProvider.Events.Mode.Normal, document = CHILD_DOCUMENT_ID))
    }

    /**
     * INV-428: a provider that does not answer is temporarily unavailable once the deadline passes, and the check returns
     * then, while the provider still holds its query (Android bounds no provider query).
     */
    @Test fun aProviderThatDoesNotAnswerIsTemporarilyUnavailableAtTheDeadline() = runBlocking {
        RealSafFixtureProvider.Events.beginBlockedQuery()
        RealSafFixtureProvider.Events.mode = RealSafFixtureProvider.Events.Mode.Blocked
        val started = SystemClock.elapsedRealtime()
        val result = AndroidFolderReachability(SafChildReader(resolver), deadlineMs = 500).check(tree, ROOT_DOCUMENT_ID)
        val took = SystemClock.elapsedRealtime() - started
        assertEquals(SafRootReachabilityResult.TemporaryUnavailable, result)
        assertTrue("the provider's query had started", RealSafFixtureProvider.Events.awaitQueryStart(5_000))
        assertTrue("the check returned at its deadline, not when the provider did ($took ms)", took < 3_000)
        assertEquals("the provider still holds its query", 0, RealSafFixtureProvider.Events.releasedQueryCount.get())
    }

    private companion object {
        const val FIXTURE_AUTHORITY = "com.goldenageretro.persistence.test.saf-fixture"
        const val ROOT_DOCUMENT_ID = "goldenage-fixture-root"
        const val CHILD_DOCUMENT_ID = "goldenage-fixture-child"
    }
}
