/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryPlatformFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for [computeLibraryOffer] and [computeLibraryBrowserStatus] precedence rules. */
class LibraryBrowserStatusTest {

    private val allView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null)
    private val favView = PlatformLibraryView(LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null)
    private val hiddenView = PlatformLibraryView(LibraryBrowseScope.LOCAL_HIDDEN, null)

    @Test fun emptyLibraryWithZeroGamesAndZeroHiddenOffersAddFolders() {
        val status = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = emptySet(),
            exclusionsFailed = false, pageFailed = false, pageLoading = false, shownEmpty = true,
            readFailed = false, platformsTotal = 0L, platformsFailed = false, hiddenCount = 0L,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = allView,
            letter = null, browseViewCount = 0L,
        )
        assertEquals(Offer.ADD_FOLDERS, status.activeOffer)
        assertTrue(status.publishedEmptyLibrary)
        assertEquals(R.string.browser_empty_published, status.emptyLibraryCopy)
        assertFalse(status.gridFailed)
        assertFalse(status.gridLoading)
    }

    @Test fun allGamesHiddenOffersOpenHiddenInsteadOfAddFolders() {
        val status = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = emptySet(),
            exclusionsFailed = false, pageFailed = false, pageLoading = false, shownEmpty = true,
            readFailed = false, platformsTotal = 0L, platformsFailed = false, hiddenCount = 5L,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = allView,
            letter = null, browseViewCount = 0L,
        )
        assertEquals(Offer.OPEN_HIDDEN, status.activeOffer)
    }

    @Test fun emptyFavoritesOrHiddenViewDoesNotOfferAddFolders() {
        val favStatus = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = emptySet(),
            exclusionsFailed = false, pageFailed = false, pageLoading = false, shownEmpty = true,
            readFailed = false, platformsTotal = 0L, platformsFailed = false, hiddenCount = 0L,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = favView,
            letter = null, browseViewCount = 0L,
        )
        assertNull(favStatus.activeOffer)
        assertFalse(favStatus.publishedEmptyLibrary)

        val hidStatus = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = emptySet(),
            exclusionsFailed = false, pageFailed = false, pageLoading = false, shownEmpty = true,
            readFailed = false, platformsTotal = 0L, platformsFailed = false, hiddenCount = 0L,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = hiddenView,
            letter = null, browseViewCount = 0L,
        )
        assertEquals(Offer.ADD_FOLDERS, hidStatus.activeOffer)
    }

    @Test fun failedExclusionsOrPartialPageFailureOffersRetry() {
        val failedGrid = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = null,
            exclusionsFailed = true, pageFailed = false, pageLoading = false, shownEmpty = true,
            readFailed = true, platformsTotal = null, platformsFailed = false, hiddenCount = null,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = allView,
            letter = null, browseViewCount = null,
        )
        assertTrue(failedGrid.gridFailed)
        assertFalse(failedGrid.gridLoading)
        assertEquals(Offer.RETRY, failedGrid.activeOffer)

        val partialPage = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = emptySet(),
            exclusionsFailed = false, pageFailed = true, pageLoading = false, shownEmpty = false,
            readFailed = false, platformsTotal = 10L, platformsFailed = false, hiddenCount = 0L,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = allView,
            letter = null, browseViewCount = 10L,
        )
        assertFalse(partialPage.gridFailed)
        assertTrue(partialPage.partlyFailed)
        assertEquals(Offer.RETRY, partialPage.activeOffer)
    }

    @Test fun talkAskingAndLocalOnlySuppressBrowseOffers() {
        val asking = computeLibraryOffer(
            talkAsking = true, localOnly = false, query = null, gridFailed = true, shownEmpty = true,
            gridLoading = false, platformsTotal = 0L, platformsFailed = true, hiddenOnly = false,
            hiddenCount = 0L, hiddenFailed = false, favoritesOnly = false, partlyFailed = true,
            changesUnknown = true,
        )
        assertNull(asking)

        val local = computeLibraryOffer(
            talkAsking = false, localOnly = true, query = null, gridFailed = true, shownEmpty = true,
            gridLoading = false, platformsTotal = 0L, platformsFailed = true, hiddenOnly = false,
            hiddenCount = 0L, hiddenFailed = false, favoritesOnly = false, partlyFailed = true,
            changesUnknown = true,
        )
        assertNull(local)
    }

    @Test fun filteredPlatformWithZeroMatchesIsNotPublishedEmptyLibrary() {
        val snesView = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("snes"))
        val status = computeLibraryBrowserStatus(
            talkAsking = false, localOnly = false, query = null, exclusions = emptySet(),
            exclusionsFailed = false, pageFailed = false, pageLoading = false, shownEmpty = true,
            readFailed = false, platformsTotal = 12L, platformsFailed = false, hiddenCount = 0L,
            hiddenFailed = false, changesUnavailable = false, ordinary = true, choiceView = snesView,
            letter = null, browseViewCount = 0L,
        )
        assertFalse(status.publishedEmptyLibrary)
        assertEquals(R.string.browser_empty, status.emptyLibraryCopy)
        assertNull(status.activeOffer)
    }
}
