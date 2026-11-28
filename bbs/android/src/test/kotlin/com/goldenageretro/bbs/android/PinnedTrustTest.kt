/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * INV-595 by behaviour: a friend's file route trusts exactly the pinned certificate, whatever its dates say (they come
 * from the other device's clock), and nothing else. The certificates are throwaway test fixtures whose private keys
 * were never kept: one valid for a single day a month before these tests were written, one valid for ten years.
 */
class PinnedTrustTest {
    private fun cert(pem: String): X509Certificate = CertificateFactory.getInstance("X.509")
        .generateCertificate(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII))) as X509Certificate

    private val expired = cert(
        "-----BEGIN CERTIFICATE-----\n" +
        "MIIBWjCCAQCgAwIBAgIJAOEKqb3HYLykMAoGCCqGSM49BAMCMCExHzAdBgNVBAMT\n" +
        "FmdvbGRlbmFnZS10ZXN0LWV4cGlyZWQwHhcNMjYxMDA4MDQzMjQ4WhcNMjYxMDA5\n" +
        "MDQzMjQ4WjAhMR8wHQYDVQQDExZnb2xkZW5hZ2UtdGVzdC1leHBpcmVkMFkwEwYH\n" +
        "KoZIzj0CAQYIKoZIzj0DAQcDQgAE0lCfLJLpUZgStLhMY7OnqPo1xhbldbz4MsPV\n" +
        "ScUQcQlisvg07BD+Ar55Tmr7dmrvbbw6+OwpggqU+BwjI9K7Y6MhMB8wHQYDVR0O\n" +
        "BBYEFBhiiAB4ns3Zr/0KISB7bMy2dCMoMAoGCCqGSM49BAMCA0gAMEUCIQDVaCH0\n" +
        "fNG338/DeLlzwihQdcC3aUtA70cnNkQ8iTQWdwIgZtFmCU4XUjIFnvSi7t1rEUqm\n" +
        "azj6cNS/LX3782Xi9vw=\n" +
        "-----END CERTIFICATE-----\n")

    private val other = cert(
        "-----BEGIN CERTIFICATE-----\n" +
        "MIIBVTCB/KADAgECAgkAtqVmcPP/etswCgYIKoZIzj0EAwIwHzEdMBsGA1UEAxMU\n" +
        "Z29sZGVuYWdlLXRlc3Qtb3RoZXIwHhcNMjYxMTA3MDUzMjQ5WhcNMzYxMTA0MDUz\n" +
        "MjQ5WjAfMR0wGwYDVQQDExRnb2xkZW5hZ2UtdGVzdC1vdGhlcjBZMBMGByqGSM49\n" +
        "AgEGCCqGSM49AwEHA0IABIhX4AguRBM5rWxYTXsw1i0CCNW2MiTH3yT1Tf6a+Vz5\n" +
        "Yezd1GYfEbsHwjvnbJYR2YPPkcfxuvj3QKItmu45E8+jITAfMB0GA1UdDgQWBBS3\n" +
        "uQTZfhqJKdTSTazEU3YrTBuDoDAKBggqhkjOPQQDAgNIADBFAiEArAaHIRzLUun7\n" +
        "FOe/4HLJKBJug5RXlbxyZjnJ+SOU6CACIH9cmY7tnRpR4zP4j1a7Ari+abMzBcY6\n" +
        "xkO1yP+EaGev\n" +
        "-----END CERTIFICATE-----\n")

    private fun pin(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded)

    @Test fun thePinnedCertificateIsTrustedEvenWhenItsDatesHavePassed() {
        assertThrows(CertificateException::class.java) { expired.checkValidity() }
        val trust = PublicBbsFileRoute.PinnedTrust(pin(expired))
        trust.checkServerTrusted(arrayOf(expired), "ECDHE_ECDSA")
        trust.checkClientTrusted(arrayOf(expired), "ECDHE_ECDSA")
    }

    @Test fun anyOtherCertificateIsRefusedHoweverValid() {
        other.checkValidity()
        val trust = PublicBbsFileRoute.PinnedTrust(pin(expired))
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(other), "ECDHE_ECDSA") }
        assertThrows(CertificateException::class.java) { trust.checkClientTrusted(arrayOf(other), "ECDHE_ECDSA") }
    }

    @Test fun anEmptyChainIsRefused() {
        val trust = PublicBbsFileRoute.PinnedTrust(pin(expired))
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(), "ECDHE_ECDSA") }
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(null, "ECDHE_ECDSA") }
    }
}
