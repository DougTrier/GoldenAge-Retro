/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shared provider client against the internet, on each device's own TLS stack (IMP-17.02, baseline 492; INV-242).
 * badssl.com serves deliberately broken certificates and old protocols: each must fail in TLS itself, as
 * [Failure.Tls], before any HTTP is spoken. On the Odin the platform defaults accepted a wrong host and TLS 1.0/1.1
 * where the PC refused both (2026-09-28), so this class proves the client's own explicit settings on the device; the
 * PC's JVM proves nothing here. Skipped when there is no network: a check that could not run is not a pass.
 */
@RunWith(AndroidJUnit4::class)
class BoundedHttpsLiveTest {
    private val client = BoundedHttps()

    private fun target(url: String) = HttpsTarget.parse(url) ?: throw AssertionError("unparsable fixture URL $url")

    /** Whether a plain TCP connection reaches the host at all; when it cannot, the TLS check did not run. */
    private fun reachable(host: String, port: Int): Boolean = runCatching {
        InetAddress.getByName(host)
        Socket().use { it.connect(InetSocketAddress(host, port), 10_000) }
    }.isSuccess

    private fun get(url: String): HttpsResult {
        val target = target(url)
        assumeTrue("${target.host}:${target.port} cannot be reached: the check did not run", reachable(target.host, target.port))
        return client.get(HttpsRequest(target, BodyRole.Api, "GoldenageRetro/${BuildConfig.VERSION_NAME}"))
    }

    private fun refusedByTls(url: String) {
        val result = get(url)
        assertEquals("$url must fail in TLS itself: $result", Failure.Tls, (result as? HttpsResult.Failed)?.failure)
    }

    @Test fun aCertificateForAnotherHostIsRefused() = refusedByTls("https://wrong.host.badssl.com/")
    @Test fun aSelfSignedCertificateIsRefused() = refusedByTls("https://self-signed.badssl.com/")
    @Test fun anExpiredCertificateIsRefused() = refusedByTls("https://expired.badssl.com/")
    @Test fun anUntrustedRootIsRefused() = refusedByTls("https://untrusted-root.badssl.com/")
    @Test fun tls10IsRefused() = refusedByTls("https://tls-v1-0.badssl.com:1010/")
    @Test fun tls11IsRefused() = refusedByTls("https://tls-v1-1.badssl.com:1011/")

    /** A correctly configured host connects, verifies and answers over TLS 1.2 or later. */
    @Test fun aGoodHostAnswers() {
        val result = get("https://badssl.com/")
        assertTrue("badssl.com did not answer: $result", result is HttpsResult.Answered && result.status == 200)
    }

    /**
     * The real ScreenScraper API host, with no credentials at all: whatever it says about the missing login, an HTTP
     * answer proves the destination check, TLS and framing all passed on this device.
     */
    @Test fun theScreenScraperHostAnswersWithoutCredentials() {
        val result = get("https://api.screenscraper.fr/api2/ssinfraInfos.php?output=json")
        assertTrue("api.screenscraper.fr gave no HTTP answer: $result",
            result is HttpsResult.Answered || result is HttpsResult.Throttled || result is HttpsResult.Redirected)
    }
}
