/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.ConvertedJavaGames
import com.goldenageretro.launcher.launch.EmulatorAvailability
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.JavaMeEntryPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Original-JAR grant and real public component checks; no native game activity is started by these tests. */
class JavaMeEntryPointFixtureTest {
    @Test fun theOriginalRequestGrantsOnlyTheSelectedJarAndNeverANativePrivateDirectory() {
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Games")
        val id = "primary:Games/One.jar"
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        for (route in EmulatorRoutes.ALL.filter { it.handoff == Handoff.ConvertedJavaDirectory }) {
            val original = JavaMeEntryPoint.resolve(route, linked = false) { true }
            val request = requireNotNull(EmulatorRoutes.intent(original, tree.toString(), id, document))
            assertEquals(route.packageName, request.component?.packageName)
            assertEquals("ru.playsoftware.j2meloader.MainActivity", request.component?.className)
            assertEquals(Intent.ACTION_VIEW, request.action)
            assertEquals("application/java-archive", request.type)
            assertEquals(document, request.data)
            assertEquals(1, request.clipData?.itemCount)
            assertEquals(document, request.clipData?.getItemAt(0)?.uri)
            assertTrue(request.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertTrue(request.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertEquals(0, request.flags and (Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            assertNull(request.extras)
            val other = "primary:Games/NotAJar.dat"
            assertNull(EmulatorRoutes.intent(original, tree.toString(), other,
                DocumentsContract.buildDocumentUriUsingTree(tree, other)))
        }
    }

    @Test fun theInstalledUnlinkedEditionsEachOfferOneUsablePublicOriginalJarEntry() {
        assumeTrue("explicit installed-edition metadata operator",
            InstrumentationRegistry.getArguments().getString("edition-mode") == "operator")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.goldenageretro.launcher.proof")
        val availability = EmulatorAvailability(context)
        for (pkg in ConvertedJavaGames.PACKAGES) {
            val installation = requireNotNull(ConvertedJavaGames.installation(context, pkg))
            assertNull("This operator fixture requires an unlinked proof library",
                ConvertedJavaGames.read(context, pkg, installation))
            val route = EmulatorRoutes.installedSystem(context, "j2me").single { it.packageName == pkg }
            assertEquals("ru.playsoftware.j2meloader.MainActivity", route.activity)
            assertTrue(route.handoff is Handoff.ViewData)
            assertTrue(availability.entryPoint(route))
        }
    }
}
