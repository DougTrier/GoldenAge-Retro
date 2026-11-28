/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ComponentName
import android.os.Parcel
import android.os.UserHandle
import com.goldenageretro.launcher.apps.AppEntry
import com.goldenageretro.launcher.apps.AppsRead
import com.goldenageretro.launcher.apps.AppsStatus
import com.goldenageretro.launcher.apps.AppsView
import com.goldenageretro.launcher.apps.InstalledApps
import com.goldenageretro.launcher.apps.SpokenApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class AppsContract244Test {

    private fun createUserHandle(id: Int): UserHandle {
        val parcel = Parcel.obtain()
        parcel.writeInt(id)
        parcel.setDataPosition(0)
        val handle = UserHandle.readFromParcel(parcel)
        parcel.recycle()
        return handle
    }

    private val user1 = createUserHandle(1)
    private val user2 = createUserHandle(2)
    private val component1 = ComponentName("com.example.one", "com.example.one.MainActivity")
    private val component2 = ComponentName("com.example.two", "com.example.two.MainActivity")
    private val entry1 = AppEntry("First App", component1, user1)
    private val entry2 = AppEntry("Second App", component2, user1)

    @Test
    fun initialLoading() {
        val view = AppsView.LOADING
        assertNull(view.apps)
        assertEquals(AppsStatus.Loading, view.status)
    }

    @Test
    fun successfulEmptyVersusUnavailable() {
        val emptyView = AppsView.LOADING.after(AppsRead.Complete(emptyList()))
        assertEquals(emptyList<AppEntry>(), emptyView.apps)
        assertEquals(AppsStatus.Complete, emptyView.status)

        val unavailableView = AppsView.LOADING.after(AppsRead.Unavailable)
        assertNull(unavailableView.apps)
        assertEquals(AppsStatus.Unavailable, unavailableView.status)
    }

    @Test
    fun failedRefreshRetainsPriorExactTargets() {
        val apps = listOf(entry1, entry2)
        val initialView = AppsView.LOADING.after(AppsRead.Complete(apps))
        assertEquals(AppsStatus.Complete, initialView.status)

        val refreshFailedView = initialView.after(AppsRead.Unavailable)
        assertEquals(AppsStatus.RefreshFailed, refreshFailedView.status)
        assertSame(initialView.apps, refreshFailedView.apps) // retains exact targets
    }

    @Test
    fun partialOmissions() {
        val reads = listOf<() -> AppEntry>(
            { entry1 },
            { throw RuntimeException("Fail 1") },
            { throw RuntimeException("Fail 2") }
        )
        val collected = InstalledApps.collect(reads, "com.goldenageretro.launcher")

        val partialRead = AppsRead.Partial(collected.apps, unreadProfiles = 1, unreadApps = collected.unreadApps)
        val partialView = AppsView.LOADING.after(partialRead)

        assertEquals(AppsStatus.Partial, partialView.status)
        assertEquals(listOf(entry1), partialView.apps)
        assertEquals(2, partialRead.unreadApps)
    }

    @Test
    fun successfulRefreshReplacesFailureState() {
        val apps = listOf(entry1)
        val initialView = AppsView.LOADING.after(AppsRead.Complete(apps))
        val refreshFailedView = initialView.after(AppsRead.Unavailable)
        assertEquals(AppsStatus.RefreshFailed, refreshFailedView.status)

        val newApps = listOf(entry1, entry2)
        val recoveredView = refreshFailedView.after(AppsRead.Complete(newApps))
        assertEquals(AppsStatus.Complete, recoveredView.status)
        assertEquals(newApps, recoveredView.apps)
    }

    @Test
    fun exactComponentProfileDeduplicationAndEqualLabelDistinction() {
        val entry1Duplicate = AppEntry("First App", component1, user1)
        val entrySameLabelDiffUser = AppEntry("First App", component1, user2)
        val entrySameLabelDiffComponent = AppEntry("First App", component2, user1)

        val reads = listOf<() -> AppEntry>(
            { entry1 },
            { entry1Duplicate }, // Should be deduplicated
            { entrySameLabelDiffUser }, // Kept
            { entrySameLabelDiffComponent } // Kept
        )

        val collected = InstalledApps.collect(reads, "com.goldenageretro.launcher")
        assertEquals(0, collected.unreadApps)
        assertEquals(3, collected.apps.size)
        assertTrue(collected.apps.contains(entry1))
        assertTrue(collected.apps.contains(entrySameLabelDiffUser))
        assertTrue(collected.apps.contains(entrySameLabelDiffComponent))
    }

    @Test
    fun ordinaryPerEntryFailureCounted() {
        val reads = listOf<() -> AppEntry>(
            { entry1 },
            { throw RuntimeException("App mid-install") },
            { entry2 },
            { throw IllegalStateException("Another failure") }
        )

        val collected = InstalledApps.collect(reads, "com.goldenageretro.launcher")
        assertEquals(2, collected.unreadApps)
        assertEquals(listOf(entry1, entry2), collected.apps)
    }

    @Test(expected = CancellationException::class)
    fun cancellationErrorsPropagate() {
        val reads = listOf<() -> AppEntry>(
            { entry1 },
            { throw CancellationException("Cancelled") }
        )
        InstalledApps.collect(reads, "com.goldenageretro.launcher")
    }

    @Test(expected = OutOfMemoryError::class)
    fun fatalErrorsPropagate() {
        val reads = listOf<() -> AppEntry>(
            { entry1 },
            { throw OutOfMemoryError("OOM") }
        )
        InstalledApps.collect(reads, "com.goldenageretro.launcher")
    }

    @Test
    fun voiceAmbiguityAcrossActivitiesProfilesAndUniqueNoneResults() {
        val apps = listOf(
            AppEntry("Chrome", component1, user1),
            AppEntry("Chrome", component1, user2), // Same name, different profile
            AppEntry("Settings", component2, user1),
            AppEntry("Browser", component1, user1),
            AppEntry("Browser", component2, user1) // Same name, different component, same profile
        )

        val uniqueMatch = InstalledApps.match("open Settings", apps)
        assertTrue(uniqueMatch is SpokenApp.Unique)
        assertEquals(apps[2], (uniqueMatch as SpokenApp.Unique).entry)

        val profileAmbiguousMatch = InstalledApps.match("launch Chrome", apps)
        assertTrue(profileAmbiguousMatch is SpokenApp.Ambiguous)
        val profileAmbiguousEntries = (profileAmbiguousMatch as SpokenApp.Ambiguous).entries
        assertEquals(2, profileAmbiguousEntries.size)
        assertTrue(profileAmbiguousEntries.contains(apps[0]))
        assertTrue(profileAmbiguousEntries.contains(apps[1]))

        val activityAmbiguousMatch = InstalledApps.match("open Browser", apps)
        assertTrue(activityAmbiguousMatch is SpokenApp.Ambiguous)
        val activityAmbiguousEntries = (activityAmbiguousMatch as SpokenApp.Ambiguous).entries
        assertEquals(2, activityAmbiguousEntries.size)
        assertTrue(activityAmbiguousEntries.contains(apps[3]))
        assertTrue(activityAmbiguousEntries.contains(apps[4]))

        val noneMatch = InstalledApps.match("start Firefox", apps)
        assertTrue(noneMatch is SpokenApp.None)
    }
}
