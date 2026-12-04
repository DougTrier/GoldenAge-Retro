/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JavaMeEntryPointTest {
    private val editions = AdditionalStandaloneEditions.routes.filter { it.handoff == Handoff.ConvertedJavaDirectory }

    @Test fun anUnlinkedEditionUsesItsPublicOriginalJarInterfaceWithoutReadingProtectedStorage() {
        assertEquals(2, editions.size)
        for (route in editions) {
            val resolved = JavaMeEntryPoint.resolve(route, linked = false) { true }
            assertEquals(route.id, resolved.id)
            assertEquals(route.packageName, resolved.packageName)
            assertEquals("ru.playsoftware.j2meloader.MainActivity", resolved.activity)
            val handoff = resolved.handoff as Handoff.ViewData
            assertEquals("application/java-archive", handoff.mimeType)
            assertEquals("jar", handoff.requiredExtension)
            assertTrue(handoff.clearTask)
            assertTrue(handoff.clipData)
            assertFalse(handoff.path)
            assertEquals(FormatAnswer.Supported, resolved.formats.answer("jar"))
        }
    }

    @Test fun anExplicitReadableLinkedLibraryKeepsItsExistingContentMatchedContract() {
        for (route in editions) assertSame(route, JavaMeEntryPoint.resolve(route, linked = true) { true })
    }

    @Test fun aMissingOrNonpublicMainActivityNeverBecomesAnAvailableFallback() {
        for (route in editions) {
            assertSame(route, JavaMeEntryPoint.resolve(route, linked = false) { it.activity == route.activity })
            assertSame(route, JavaMeEntryPoint.resolve(route, linked = false) { false })
        }
    }

    @Test fun aMissingConvertedEntryCanUseOnlyTheSamePackagesReviewedMainActivity() {
        for (route in editions) {
            val resolved = JavaMeEntryPoint.resolve(route, linked = true) {
                it.packageName == route.packageName && it.activity == "ru.playsoftware.j2meloader.MainActivity"
            }
            assertEquals("ru.playsoftware.j2meloader.MainActivity", resolved.activity)
            assertEquals(route.packageName, resolved.packageName)
        }
    }

    @Test fun otherPackagesAndInterfacesCannotAcquireThisAlternativeFromANameOrIdAlone() {
        val route = editions.first()
        for (other in listOf(route.copy(packageName = "org.example.renamed"),
            route.copy(id = "unreviewed.converted"), route.copy(handoff = Handoff.ViewData()))) {
            assertSame(other, JavaMeEntryPoint.resolve(other, linked = false) { error("Not a Java ME route") })
        }
    }
}
