/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies [ApkSigningBlockVerifier] against both a freshly generated APK Signature Scheme v2 fixture
 * (deterministic on every CI machine) and tampered/corrupt/unsigned variants.
 */
class ApkSigningBlockVerifierTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun validV2SignedApkReturnsExactCertificateAndTamperedCopyIsRejected() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val certDer = buildSelfSignedX509Cert(kp)
        val expectedSha256 = sha256Hex(certDer)

        val unsignedZip = buildUnsignedZip()
        val signedBytes = signWithApkSchemeV2(unsignedZip, kp, certDer)
        val apk = File(temp.root, "valid-v2.apk").apply { writeBytes(signedBytes) }

        val verified = ApkSigningBlockVerifier.verifiedCertificates(apk)
        assertEquals("must return single verified signer", 1, verified.size)
        assertEquals(expectedSha256, sha256Hex(verified.single()))

        // Flip 1 bit inside the ZIP payload: chunked Merkle digest MUST reject the tampered APK.
        val tamperedPayload = signedBytes.copyOf().also { it[10] = (it[10].toInt() xor 0x01).toByte() }
        val tamperedFile = File(temp.root, "tampered-payload.apk").apply { writeBytes(tamperedPayload) }
        assertTrue("tampered payload must return empty signers",
            ApkSigningBlockVerifier.verifiedCertificates(tamperedFile).isEmpty())

        // Unsigned ZIP and garbage bytes must return empty.
        val unsignedFile = File(temp.root, "unsigned.apk").apply { writeBytes(unsignedZip) }
        assertTrue(ApkSigningBlockVerifier.verifiedCertificates(unsignedFile).isEmpty())
        val garbage = File(temp.root, "garbage.apk").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        assertTrue(ApkSigningBlockVerifier.verifiedCertificates(garbage).isEmpty())
    }

    @Test fun realSignedBuild33ApkIfPresentMatchesProductionCertificate() {
        val release = File("F:\\GoldenAge Test Data\\Release\\GoldenAge-Retro-1.33.4.0-build33.apk")
        if (!release.isFile) return
        val certs = ApkSigningBlockVerifier.verifiedCertificates(release)
        assertEquals("production APK must verify cleanly via pure-Kotlin v2/v3 verifier", 1, certs.size)
        assertEquals(
            "c4905224c0b72a50115e230cec2761b593f6f0bc06c1358535fda2918d3a3570",
            sha256Hex(certs.single()),
        )
    }

    private fun buildUnsignedZip(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("goldenage-test-manifest-payload".repeat(128).toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(ByteArray(4096) { ((it * 31) and 0xff).toByte() })
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private fun signWithApkSchemeV2(zipBytes: ByteArray, kp: KeyPair, certDer: ByteArray): ByteArray {
        // Locate EOCD in unsigned ZIP (no comment -> last 22 bytes).
        val eocdOffset = zipBytes.size - 22
        val eocdBuf = ByteBuffer.wrap(zipBytes, eocdOffset, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x06054b50, eocdBuf.getInt(0))
        val cdOffset = eocdBuf.getInt(16)
        val sec1 = zipBytes.copyOfRange(0, cdOffset)
        val sec2 = zipBytes.copyOfRange(cdOffset, eocdOffset)
        val eocdForDigest = zipBytes.copyOfRange(eocdOffset, zipBytes.size)
        // For digest computation, EOCD CD offset equals signingBlockOffset == sec1.size.
        ByteBuffer.wrap(eocdForDigest).order(ByteOrder.LITTLE_ENDIAN).putInt(16, sec1.size)

        // Compute 1 MB chunked SHA-256 content digest.
        val md = MessageDigest.getInstance("SHA-256")
        fun chunkDigest(data: ByteArray): ByteArray {
            md.reset()
            val hdr = ByteArray(5).apply {
                this[0] = 0xa5.toByte()
                ByteBuffer.wrap(this, 1, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size)
            }
            md.update(hdr)
            md.update(data)
            return md.digest()
        }
        val d1 = chunkDigest(sec1)
        val d2 = chunkDigest(sec2)
        val d3 = chunkDigest(eocdForDigest)
        val top = ByteArray(5 + d1.size * 3).apply {
            this[0] = 0x5a
            ByteBuffer.wrap(this, 1, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(3)
            System.arraycopy(d1, 0, this, 5, d1.size)
            System.arraycopy(d2, 0, this, 5 + d1.size, d2.size)
            System.arraycopy(d3, 0, this, 5 + d1.size * 2, d3.size)
        }
        md.reset()
        val contentDigest = md.digest(top)

        // Build signedData: digests + certificates + empty additionalAttributes
        val algId = 0x0103 // RSA PKCS#1 v1.5 with SHA-256
        val digestEntry = leBytes { putInt(algId); putPrefixed(contentDigest) }
        val signedData = leBytes {
            putPrefixed(leBytes { putPrefixed(digestEntry) })
            putPrefixed(leBytes { putPrefixed(certDer) })
            putPrefixed(ByteArray(0))
        }
        val sigBytes = Signature.getInstance("SHA256withRSA").run {
            initSign(kp.private)
            update(signedData)
            sign()
        }
        val sigEntry = leBytes { putInt(algId); putPrefixed(sigBytes) }
        val signer = leBytes {
            putPrefixed(signedData)
            putPrefixed(leBytes { putPrefixed(sigEntry) })
            putPrefixed(kp.public.encoded)
        }
        val v2Value = leBytes { putPrefixed(leBytes { putPrefixed(signer) }) }

        // Wrap in APK Signing Block
        val pairLen = 4L + v2Value.size.toLong()
        val sizeOfBlock = 8L + pairLen + 24L
        val sigBlock = ByteArrayOutputStream().apply {
            val out = ByteBuffer.allocate(8 + 8 + 4 + v2Value.size + 8 + 16).order(ByteOrder.LITTLE_ENDIAN)
            out.putLong(sizeOfBlock)
            out.putLong(pairLen)
            out.putInt(0x7109871a)
            out.put(v2Value)
            out.putLong(sizeOfBlock)
            out.put("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
            write(out.array())
        }.toByteArray()

        // Patch final EOCD central directory offset to sec1.size + sigBlock.size
        val finalEocd = zipBytes.copyOfRange(eocdOffset, zipBytes.size)
        ByteBuffer.wrap(finalEocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, sec1.size + sigBlock.size)
        return sec1 + sigBlock + sec2 + finalEocd
    }

    private fun leBytes(build: ByteArrayOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply(build).toByteArray()

    private fun ByteArrayOutputStream.putInt(v: Int) {
        val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        write(b)
    }

    private fun ByteArrayOutputStream.putPrefixed(data: ByteArray) {
        putInt(data.size)
        write(data)
    }

    /** Minimal DER-encoded X.509 v1 self-signed certificate (valid for Java CertificateFactory). */
    private fun buildSelfSignedX509Cert(kp: KeyPair): ByteArray {
        val sha256WithRsaOid = derSeq(
            derBytes(
                0x06,
                byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b),
            ),
            byteArrayOf(0x05, 0x00),
        )
        val cnAttr = derSeq(
            derBytes(0x06, byteArrayOf(0x55, 0x04, 0x03)),
            derBytes(0x13, "GoldenAge Test".toByteArray(Charsets.US_ASCII)),
        )
        val name = derSeq(derBytes(0x31, cnAttr))
        val validity = derSeq(
            derBytes(0x17, "250101000000Z".toByteArray(Charsets.US_ASCII)),
            derBytes(0x17, "350101000000Z".toByteArray(Charsets.US_ASCII)),
        )
        val tbs = derSeq(
            derBytes(0x02, byteArrayOf(0x01)), // serial 1
            sha256WithRsaOid,
            name,
            validity,
            name,
            kp.public.encoded,
        )
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(kp.private)
            update(tbs)
            sign()
        }
        return derSeq(tbs, sha256WithRsaOid, derBytes(0x03, byteArrayOf(0x00) + sig))
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (item in items) body.write(item)
        return derBytes(0x30, body.toByteArray())
    }

    private fun derBytes(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> { out.write(0x81); out.write(len) }
            else -> { out.write(0x82); out.write((len shr 8) and 0xff); out.write(len and 0xff) }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
