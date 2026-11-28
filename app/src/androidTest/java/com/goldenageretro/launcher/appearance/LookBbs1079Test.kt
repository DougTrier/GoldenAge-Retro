/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.share.FriendRoute
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * IMP-32.14 (baseline 1079), on a disposable emulator with the real Download folder and the real BBS state: a look
 * exported here is offered in a BBS file area once, by reference, at the exported file's size, and offering it again
 * says it is already there; what a friend downloads reads back only as an Import preview, with nothing applied
 * (INV-699). An export Android never confirmed gives nothing to offer.
 */
@RunWith(AndroidJUnit4::class)
class LookBbs1079Test {
    @get:Rule val ui = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val area = "Looks1079 " + SystemClock.elapsedRealtime()
    private val token = "GAR1079-" + UUID.randomUUID().toString().replace("-", "").take(16)
    private val root = File(app.cacheDir, "look1079-" + UUID.randomUUID())
    private val published = mutableListOf<Uri>()

    @After fun clean() {
        AndroidBbs.view(app).areas.filter { it.name == area }.forEach { AndroidBbs.removeArea(app, it.id) }
        published.forEach { runCatching { app.contentResolver.delete(it, null, null) } }
        root.deleteRecursively()
    }

    private fun exported(): Uri {
        var uri: Uri? = null
        assertTrue("exported", LookPackages.export(app, token, "", "", Look(mapOf("metric.cornerDp" to "12"), emptyMap())) {
            uri = it
        })
        return checkNotNull(uri) { "the published file is handed on" }.also { published += it }
    }

    private fun areaId(): String {
        AndroidBbs.createArea(app, area, false)
        return FriendRoute.areas(app).first { it.second == area }.first
    }

    @Test fun anExportedLookIsOfferedOnceByReferenceAndReadsBackOnlyAsAPreview() {
        val uri = exported()
        val id = areaId()
        assertEquals(R.string.look1079_offered, LookBbs1079.offer(app, id, uri))
        val shared = AndroidBbs.view(app).shared[id].orEmpty().single()
        assertEquals("$token.goldenage-look.json", shared.name)
        val size = checkNotNull(app.contentResolver.openInputStream(uri)).use { it.readBytes() }.size.toLong()
        assertEquals(size, shared.size)
        assertTrue("available to friends", shared.available)
        assertEquals(R.string.look1079_already, LookBbs1079.offer(app, id, uri))
        assertEquals(1, AndroidBbs.view(app).shared[id].orEmpty().size)
        val before = Appearance.shown.value
        val read = LookPackages.read(app, uri)
        assertTrue("$read", read is PackageRead.Ready)
        assertEquals("12", (read as PackageRead.Ready).look.overrides["metric.cornerDp"])
        assertEquals("reading it applies nothing", before, Appearance.shown.value)
    }

    /** Forced red for INV-699: a publication Android did not confirm must never hand a file on to be offered. */
    @Test fun anUnconfirmedExportGivesNothingToOffer() {
        root.mkdirs()
        val provider = PublicationFixture894(app, root, 0)
        var uri: Uri? = null
        assertFalse(LookPackages.export(provider.context, token, "", "", Look.EMPTY) { uri = it })
        assertNull("nothing to offer", uri)
        provider.refused()
    }

    @Test fun theOfferPanelOffersInTheChosenArea() {
        val uri = exported()
        val id = areaId()
        ui.setContent { LookBbsOffer1079(theme, uri) }
        val offerIn = app.getString(R.string.share1071_offer_in, area)
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(offerIn)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(app.getString(R.string.look1079_offer_title)).assertExists()
        ui.onNodeWithText(offerIn).performClick()
        val offered = app.getString(R.string.look1079_offered)
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(offered)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, AndroidBbs.view(app).shared[id].orEmpty().size)
    }
}
