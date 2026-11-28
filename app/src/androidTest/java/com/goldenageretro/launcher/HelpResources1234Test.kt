/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Necessary hostile-input boundary checks; the Manual/viewer workflows are qualified by direct operation. */
@RunWith(AndroidJUnit4::class)
class HelpResources1234Test {
    private val assets get() = InstrumentationRegistry.getInstrumentation().targetContext.assets
    private val categoryBytes get() = assets.open("help-resources/categories.json").use { it.readBytes() }
    private val resourceBytes get() = assets.open("help-resources/catalog.json").use { it.readBytes() }

    @Test fun bundledSnapshotLoadsOfflineWithAllSevenCategories() {
        val catalog = HelpResourcesJson.parse(resourceBytes, categoryBytes)
        assertEquals(setOf("getting-started", "your-device", "emulator-guides", "dual-screen-gaming",
            "storage-game-libraries", "troubleshooting", "community-learning"),
            catalog.categories.map { it.id }.toSet())
        assertTrue(catalog.active.isNotEmpty())
        assertTrue(catalog.active.all { it.status == HelpResourceStatus.ACTIVE && it.lastVerified != null })
        assertTrue(catalog.active.all { HelpResourceUrls.admitted(it.url, catalog.approvedHosts) })
        val held = catalog.resources.filter { it.status != HelpResourceStatus.ACTIVE }
        assertTrue(held.all { catalog.resource(it.navigationId) == null })
    }

    @Test fun onlyApprovedHttpsDestinationsCanBeHandedOn() {
        val attacks = listOf("https://unapproved.example/guide", "http://retrogamecorps.com/guide",
            "https://retrogamecorps.com.evil.example/guide", "https://retrogamecorps.com${'@'}evil.example/guide",
            "https://name${'@'}retrogamecorps.com/guide", "https://retrogamecorps.com:4545/guide",
            "https://retrogamecorps.com/guide#action", "https://retrogamecorps.com/?next=obt%61inium%253Aadd",
            "intent://retrogamecorps.com/guide", "https://retrogamecorps.com/with space",
            "https://retrogamecorps.com/{guide}", "https://retrogamecorps.com/[guide]")
        val allowed = setOf("retrogamecorps.com")
        assertTrue(HelpResourceUrls.admitted("https://retrogamecorps.com/guide", allowed))
        attacks.forEach { assertFalse(it, HelpResourceUrls.admitted(it, allowed)) }
    }

    @Test fun duplicateObjectKeysAreRefusedBeforeTheyCanReplaceMetadata() {
        refused { HelpResourceJsonInput().read("{\"schema\":1,\"schema\":1}") }
    }

    @Test fun aSecondRootIsNotSilentlyIgnored() {
        refused { HelpResourceJsonInput().read("{\"schema\":1} {\"schema\":2}") }
    }

    @Test fun excessiveNestingIsRefusedBeforeThePlatformReaderRecurses() {
        val deeplyNested = "{\"rows\":" + "[".repeat(10) + "0" + "]".repeat(10) + "}"
        refused { HelpResourceJsonInput().read(deeplyNested) }
        assertNotNull(HelpResourceJsonInput().read("{\"rows\":[[0]]}"))
    }

    @Test fun aWideTreeCannotExceedTheLocalNodeBudget() {
        val row = "[" + List(128) { "0" }.joinToString(",") + "]"
        val tooManyNodes = "{\"rows\":[" + List(128) { row }.joinToString(",") + "]}"
        refused { HelpResourceJsonInput().read(tooManyNodes) }
    }

    @Test fun wrongTypesReferencesDatesAndOversizeInputAreRefused() {
        fun changed(action: (JSONObject) -> Unit) {
            val root = JSONObject(resourceBytes.toString(Charsets.UTF_8))
            action(root)
            refused { HelpResourcesJson.parse(root.toString().toByteArray(Charsets.UTF_8), categoryBytes) }
        }
        changed { it.put("schema", "1") }
        changed { it.getJSONArray("resources").getJSONObject(0).put("category", "missing-category") }
        changed { it.getJSONArray("resources").getJSONObject(0).put("last_verified", JSONObject.NULL) }
        changed { it.getJSONArray("resources").getJSONObject(0).put("last_verified", "2026-02-31") }
        changed {
            val rows = it.getJSONArray("resources")
            rows.getJSONObject(1).put("id", rows.getJSONObject(0).getString("id"))
        }
        refused { HelpResourcesJson.parse(ByteArray(HelpResourcesJson.MAX_BYTES + 1), categoryBytes) }
        refused { HelpResourcesJson.parse(byteArrayOf(0xc3.toByte(), 0x28), categoryBytes) }
    }

    @Test fun heldDeviceGuidanceHasAnExplicitGeneralFallback() {
        val catalog = HelpResourcesJson.parse(resourceBytes, categoryBytes)
        val (guides, general) = catalog.forDevice("odin-lite")
        assertTrue(general)
        assertTrue(guides.isNotEmpty())
        assertTrue(guides.all { "android" in it.deviceTags && it.status == HelpResourceStatus.ACTIVE })
        val answer = catalog.search("PPSSPP") as ManualSearchResult.Matches
        assertTrue(answer.topics.isNotEmpty())
        assertTrue(answer.topics.all { catalog.resource(it.id) != null })
    }

    @Test fun castRecognitionDoesNotAcceptLookalikesOrNestedVideoActions() {
        val video = "I4mqgcDYZFo"
        assertEquals(video, HelpResourceUrls.youtubeVideo("https://www.youtube.com/watch?v=$video"))
        assertEquals(video, HelpResourceUrls.youtubeVideo("https://youtu.be/$video"))
        listOf("https://www.youtube.com.evil.example/watch?v=$video", "http://www.youtube.com/watch?v=$video",
            "https://name${'@'}www.youtube.com/watch?v=$video", "https://www.youtube.com/watch?v=$video&list=other",
            "https://www.youtube.com/watch?v=%49$video", "https://www.youtube.com/redirect?v=$video")
            .forEach { assertNull(it, HelpResourceUrls.youtubeVideo(it)) }
    }

    @Test fun backClaimsStayBoundedAndNeverReleaseTheReplacementHolder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val window = object : View(instrumentation.targetContext) {
                override fun hasWindowFocus(): Boolean = true
            }
            var actions = 0
            fun holder() = OwnedPress(Any()).apply { host = window; action = { actions++ } }
            fun key(action: Int, device: Int) = KeyEvent(100L + device, 200L + device, action,
                KeyEvent.KEYCODE_BACK, 0, 0, device, 0, 0, InputDevice.SOURCE_DPAD)
            val input = HelpResourceBackInput()
            val old = holder()
            val replacement = holder()
            assertFalse(input.key(key(KeyEvent.ACTION_DOWN, 99), false, replacement))
            assertTrue(input.key(key(KeyEvent.ACTION_DOWN, 99), true, old))
            old.close()
            assertTrue(replacement.backKey(key(KeyEvent.ACTION_DOWN, 99)))
            assertTrue(input.key(key(KeyEvent.ACTION_UP, 99), false, replacement))
            assertEquals(0, actions)
            replacement.retire()
            val holders = List(17) { holder() }
            holders.forEachIndexed { device, press ->
                assertTrue(input.key(key(KeyEvent.ACTION_DOWN, device), true, press))
            }
            assertTrue(input.key(key(KeyEvent.ACTION_UP, 16), true, holders[16]))
            assertEquals(0, actions)
            (0 until 16).forEach { device ->
                assertTrue(input.key(key(KeyEvent.ACTION_UP, device), false, replacement))
            }
            assertEquals(16, actions)
            assertTrue(input.key(key(KeyEvent.ACTION_DOWN, 16), true, holders[16]))
            assertTrue(input.key(key(KeyEvent.ACTION_UP, 16), true, holders[16]))
            assertEquals(17, actions)
            assertTrue(input.key(key(KeyEvent.ACTION_DOWN, 0), true, holders[0]))
            input.retire()
            assertFalse(input.key(key(KeyEvent.ACTION_UP, 0), false, replacement))
            assertEquals(17, actions)
        }
    }

    private fun refused(action: () -> Unit) {
        try {
            action()
            fail("Expected an explicit bounded-input refusal")
        } catch (error: Exception) {
            assertTrue("Unexpected exception type: ${error.javaClass.name}",
                error is IllegalArgumentException || error is JSONException || error is IOException)
        }
    }
}
