/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ThemeColor
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class TransferWebThemeTest {
    private val resolver = ThemeResolver.bundled()

    @Test fun resolvedColorsFontsAndElementChoicesDriveTheStylesheet() {
        val theme = resolver.resolve(mapOf("font.body" to "serif:600", "image.backdrop" to "none",
            "el.primaryButton.fill" to "#224488", "el.primaryButton.content" to "#FFFFFF")).theme
        val css = TransferWebTheme.styles(theme)
        assertTrue(css.contains("--background:" + ThemeColor.hex(theme.color(ColorRole.BACKGROUND))))
        assertTrue(css.contains("--body-family:serif;")); assertTrue(css.contains("--body-weight:600;"))
        assertTrue(css.contains("--primary-fill:#224488;")); assertTrue(css.contains("--primary-text:#FFFFFF;"))
        assertTrue(css.contains("--backdrop:none;"))
        val large = TransferWebTheme.styles(resolver.resolve(mapOf("metric.bodySp" to "32",
            "metric.titleSp" to "64", "metric.captionSp" to "24", "metric.headSp" to "48")).theme)
        assertTrue(large.contains("--body-size:32.0px;"))
        assertTrue(large.contains("--title-size:64.0px;"))
        println("WEB_THEME_LARGE_STYLE:" + large)
    }
    @Test fun hostileCssFontAndUrlOverridesNeverReachTheBrowser() {
        val invalid = mapOf("color.background" to "red; background:url(https://untrusted.invalid/)",
            "font.body" to "x;}body{display:none", "image.backdrop" to "../../private/key")
        val result = resolver.resolve(invalid)
        assertEquals(invalid.keys, result.rejectedKeys)
        val css = TransferWebTheme.styles(result.theme)
        assertFalse(css.contains("untrusted")); assertFalse(css.contains("private"))
        assertFalse(css.contains("display:none"))
        assertEquals(TransferWebTheme.styles(resolver.resolve(emptyMap()).theme), css)
        // The browser fixture consumes this public default-role projection from the captured JUnit output.
        println("WEB_THEME_DEFAULT_STYLE:" + css)
        assertFalse(Regex("#[0-9a-fA-F]{3,8}\\b").containsMatchIn(TransferPage.CSS))
    }
    @Test fun onlyExactPackagedPublicAssetsCanBeRequested() {
        assertTrue(TransferWebTheme.bundledAsset("/assets/arcade.webp"))
        assertTrue(TransferWebTheme.bundledAsset("/assets/selawik-regular.ttf"))
        for (path in listOf("/assets/../key", "/assets/%2e%2e/key", "/assets/arcade.webp?file=key",
            "/data/user/0/key", "https://untrusted.invalid/font.ttf")) {
            assertFalse(path, TransferWebTheme.bundledAsset(path))
        }
    }
    @Test fun fontsDoNotRelaxScriptStyleOrNetworkPolicy() {
        val out = ByteArrayOutputStream(); Response.text(200, "fixture").write(out)
        val header = out.toString("ISO-8859-1")
        for (directive in listOf("script-src 'self'", "connect-src 'self'", "style-src 'self'",
            "font-src 'self'", "img-src 'self'", "form-action 'none'", "frame-ancestors 'none'")) {
            assertTrue(directive, header.contains(directive))
        }
        assertFalse(header.contains("unsafe-inline")); assertFalse(header.contains("unsafe-eval"))
    }
    @Test fun operationalControlsAndAccessiblePickersRemainInPackagedMarkup() {
        val html = TransferPage.HTML
        for (id in listOf("code", "name", "remember", "pairButton", "files", "folder", "summary", "bar", "retry",
            "list", "loadLibrary", "filter", "games", "service", "server", "streamKey", "showKey", "sendKey",
            "account", "accountHost", "accountDomain", "accountUser", "accountSecret", "sendAccount", "findShares")) {
            assertEquals(id, 1, Regex("id=\"" + id + "\"").findAll(html).count())
        }
        assertTrue(html.contains("<button id=\"chooseFiles\""))
        assertTrue(html.contains("<button id=\"chooseFolder\""))
        assertTrue(html.contains("role=\"tablist\"")); assertTrue(html.contains("role=\"tabpanel\""))
        assertTrue(TransferPage.SCRIPT.contains("el('files').click()"))
        assertTrue(TransferPage.SCRIPT.contains("el('folder').click()"))
        assertTrue(TransferPage.SCRIPT.contains("next].focus()"))
    }
}
