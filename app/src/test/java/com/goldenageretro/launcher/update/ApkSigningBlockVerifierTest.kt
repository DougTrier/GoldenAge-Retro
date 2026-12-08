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
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Deterministic JVM verification suite for [ApkSigningBlockVerifier]:
 * - APK Signature Scheme v2, v3, and v3.1 (including key rotation across SDK ranges)
 * - >1 MB multi-chunk Merkle content digests (SHA-256 and SHA-512)
 * - RSA PKCS#1, RSA-PSS, and ECDSA P-256 algorithms
 * - Tamper rejection: ZIP payload, Central Directory, EOCD, signedData, cert/pubkey mismatch
 * - Spec enforcement: algorithm-set equality, V2->V3 stripping protection, V3 SDK-range mismatch/overlap, trailing
 * bytes
 */
class ApkSigningBlockVerifierTest {
    @get:Rule val temp = TemporaryFolder()

    private data class SignerSpec(
        val kp: KeyPair,
        val certDer: ByteArray,
        val algId: Int = ApkSigningBlockVerifier.SIG_RSA_PKCS1_SHA256,
        val minSdk: Int = 28,
        val maxSdk: Int = Int.MAX_VALUE,
        val sdMinSdk: Int = minSdk,
        val sdMaxSdk: Int = maxSdk,
        val extraAttrs: List<Pair<Int, ByteArray>> = emptyList(),
        val extraDigestAlg: Int? = null,
        val overridePubKey: ByteArray? = null,
        val trailingSignerByte: Boolean = false,
        val trailingSignedData: ByteArray = ByteArray(0),
        val extraSignatures: List<Pair<Int, ByteArray>> = emptyList(),
    )

    @Test fun validV2SignedApkReturnsExactCertificateAndRejectsAllTampering() {
        val kp = rsaKeyPair()
        val certDer = buildSelfSignedRsaCert(kp)
        val expectedSha256 = sha256Hex(certDer)

        val unsignedZip = buildUnsignedZip(payloadBytes = 4096)
        val (signedBytes, cdOffset, eocdOffset) = signApk(
            zipBytes = unsignedZip,
            blocks = listOf(0x7109871a to buildV2Block(unsignedZip, listOf(SignerSpec(kp, certDer)))),
        )
        val apk = File(temp.root, "valid-v2.apk").apply { writeBytes(signedBytes) }

        val verified = ApkSigningBlockVerifier.verifiedCertificates(apk, sdkInt = 33)
        assertEquals("must return single verified signer", 1, verified.size)
        assertEquals(expectedSha256, sha256Hex(verified.single()))

        // 1. Flip 1 bit in ZIP payload -> rejected
        assertRejected("tampered-payload.apk", flipBit(signedBytes, 10))
        // 2. Flip 1 bit in Central Directory -> rejected
        assertRejected("tampered-cd.apk", flipBit(signedBytes, cdOffset + 12))
        // 3. Flip 1 bit in EOCD (disk number field) -> rejected
        assertRejected("tampered-eocd.apk", flipBit(signedBytes, eocdOffset + 5))
        // 4. Unsigned ZIP & garbage bytes -> rejected
        assertRejected("unsigned.apk", unsignedZip)
        assertRejected("garbage.apk", ByteArray(4096) { it.toByte() })
    }

    @Test fun multiChunkOver1MbApkVerifiesRsaPssSha512AndEcdsaP256() {
        // 1.35 MB uncompressed payload spans 2 chunks in section 1 (> 1 MB CHUNK_SIZE).
        val largeZip = buildUnsignedZip(payloadBytes = 1_350_000, storeUncompressed = true)

        val rsaKp = rsaKeyPair()
        val rsaCert = buildSelfSignedRsaCert(rsaKp)
        val (pssBytes, _, _) = signApk(
            zipBytes = largeZip,
            blocks = listOf(
                0x7109871a to buildV2Block(largeZip, listOf(SignerSpec(rsaKp, rsaCert,
                    ApkSigningBlockVerifier.SIG_RSA_PSS_SHA512))),
            ),
        )
        val pssApk = File(temp.root, "multichunk-pss512.apk").apply { writeBytes(pssBytes) }
        val pssVerified = ApkSigningBlockVerifier.verifiedCertificates(pssApk, sdkInt = 33)
        assertEquals(1, pssVerified.size)
        assertEquals(sha256Hex(rsaCert), sha256Hex(pssVerified.single()))
        // Flip 1 bit inside the SECOND 1 MB chunk -> rejected
        assertRejected("multichunk-tampered.apk", flipBit(pssBytes, 1_100_000))

        val ecKp = ecKeyPair()
        val ecCert = buildSelfSignedEcCert(ecKp)
        val (ecBytes, _, _) = signApk(
            zipBytes = largeZip,
            blocks = listOf(
                0x7109871a to buildV2Block(largeZip, listOf(SignerSpec(ecKp, ecCert,
                    ApkSigningBlockVerifier.SIG_ECDSA_SHA256))),
            ),
        )
        val ecApk = File(temp.root, "multichunk-ecdsa.apk").apply { writeBytes(ecBytes) }
        val ecVerified = ApkSigningBlockVerifier.verifiedCertificates(ecApk, sdkInt = 33)
        assertEquals(1, ecVerified.size)
        assertEquals(sha256Hex(ecCert), sha256Hex(ecVerified.single()))
    }

    @Test fun v3KeyRotationSelectsSingleSignerMatchingTargetSdk() {
        val zip = buildUnsignedZip(payloadBytes = 4096)
        val oldKp = rsaKeyPair()
        val oldCert = buildSelfSignedRsaCert(oldKp)
        val newKp = rsaKeyPair()
        val newCert = buildSelfSignedRsaCert(newKp)

        val v3Block = buildV3Block(
            zip,
            listOf(
                SignerSpec(oldKp, oldCert, minSdk = 28, maxSdk = 32),
                SignerSpec(newKp, newCert, minSdk = 33, maxSdk = Int.MAX_VALUE),
            ),
        )
        val (signedBytes, _, _) = signApk(zip, listOf(0xf05368c0.toInt() to v3Block))
        val apk = File(temp.root, "v3-rotated.apk").apply { writeBytes(signedBytes) }

        val onSdk31 = ApkSigningBlockVerifier.verifiedCertificates(apk, sdkInt = 31)
        assertEquals("SDK 31 must return exactly 1 signer (never SEVERAL_SIGNERS)", 1, onSdk31.size)
        assertEquals(sha256Hex(oldCert), sha256Hex(onSdk31.single()))

        val onSdk33 = ApkSigningBlockVerifier.verifiedCertificates(apk, sdkInt = 33)
        assertEquals("SDK 33 must return the rotated signer", 1, onSdk33.size)
        assertEquals(sha256Hex(newCert), sha256Hex(onSdk33.single()))

        // Below minSdk (27) has no matching V3 signer -> rejected.
        assertTrue(ApkSigningBlockVerifier.verifiedCertificates(apk, sdkInt = 27).isEmpty())
    }

    @Test fun v31TargetsSdk33AndFallsBackToV3OnOlderSdk() {
        val zip = buildUnsignedZip(payloadBytes = 4096)
        val v3Kp = rsaKeyPair()
        val v3Cert = buildSelfSignedRsaCert(v3Kp)
        val v31Kp = rsaKeyPair()
        val v31Cert = buildSelfSignedRsaCert(v31Kp)

        val v3Block = buildV3Block(zip, listOf(SignerSpec(v3Kp, v3Cert, minSdk = 28, maxSdk = Int.MAX_VALUE)))
        val v31Block = buildV3Block(zip, listOf(SignerSpec(v31Kp, v31Cert, minSdk = 33, maxSdk = Int.MAX_VALUE)))
        val (signedBytes, _, _) = signApk(zip, listOf(0xf05368c0.toInt() to v3Block, 0x1b93ad61 to v31Block))
        val apk = File(temp.root, "v31-plus-v3.apk").apply { writeBytes(signedBytes) }

        val onSdk34 = ApkSigningBlockVerifier.verifiedCertificates(apk, sdkInt = 34)
        assertEquals(1, onSdk34.size)
        assertEquals(sha256Hex(v31Cert), sha256Hex(onSdk34.single()))

        val onSdk31 = ApkSigningBlockVerifier.verifiedCertificates(apk, sdkInt = 31)
        assertEquals(1, onSdk31.size)
        assertEquals(sha256Hex(v3Cert), sha256Hex(onSdk31.single()))
    }

    @Test fun specViolationsAndStrippingAttacksAreRejected() {
        val zip = buildUnsignedZip(payloadBytes = 4096)
        val kp = rsaKeyPair()
        val cert = buildSelfSignedRsaCert(kp)
        val otherKp = rsaKeyPair()

        // 1. V3 outer vs signedData minSdk mismatch -> rejected
        val mismatchV3 = buildV3Block(zip, listOf(SignerSpec(kp, cert, minSdk = 28, maxSdk = 35, sdMinSdk = 29,
            sdMaxSdk = 35)))
        assertRejected("v3-sdk-mismatch.apk", signApk(zip, listOf(0xf05368c0.toInt() to mismatchV3)).first)

        // 2. V3 overlapping SDK ranges -> rejected
        val overlapV3 = buildV3Block(
            zip,
            listOf(
                SignerSpec(kp, cert, minSdk = 28, maxSdk = 33),
                SignerSpec(kp, cert, minSdk = 33, maxSdk = 36),
            ),
        )
        assertRejected("v3-overlap.apk", signApk(zip, listOf(0xf05368c0.toInt() to overlapV3)).first)

        // 3. signatures.keys != digests.keys -> rejected
        val algMismatch = buildV2Block(zip, listOf(SignerSpec(kp, cert,
            extraDigestAlg = ApkSigningBlockVerifier.SIG_RSA_PSS_SHA256)))
        assertRejected("alg-mismatch.apk", signApk(zip, listOf(0x7109871a to algMismatch)).first)

        // 4. V2 block carrying V3 stripping-protection attribute (0xbeeff00d -> 3) with V3 stripped -> rejected
        val stripAttr = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array()
        val strippedV2 = buildV2Block(zip, listOf(SignerSpec(kp, cert,
            extraAttrs = listOf(0xbeeff00d.toInt() to stripAttr))))
        assertRejected("v3-stripped.apk", signApk(zip, listOf(0x7109871a to strippedV2)).first)

        // 5. Cert public key != signer public key -> rejected
        val wrongPub = buildV2Block(zip, listOf(SignerSpec(kp, cert, overridePubKey = otherKp.public.encoded)))
        assertRejected("wrong-pubkey.apk", signApk(zip, listOf(0x7109871a to wrongPub)).first)

        // 6. Trailing byte inside signer block -> rejected
        val trailing = buildV2Block(zip, listOf(SignerSpec(kp, cert, trailingSignerByte = true)))
        assertRejected("trailing-byte.apk", signApk(zip, listOf(0x7109871a to trailing)).first)
    }

    @Test fun aospV2FourByteZeroCompatAcceptedAndNonZeroOrWrongLengthRejected() {
        val zip = buildUnsignedZip(payloadBytes = 4096)
        val kp = rsaKeyPair()
        val cert = buildSelfSignedRsaCert(kp)

        // AOSP apksigner appends 4 zero bytes after V2 additionalAttributes -> MUST verify cleanly.
        val zeroCompat = buildV2Block(zip, listOf(SignerSpec(kp, cert, trailingSignedData = ByteArray(4))))
        val okFile = File(temp.root, "v2-aosp-compat.apk").apply {
            writeBytes(signApk(zip, listOf(0x7109871a to zeroCompat)).first)
        }
        val verified = ApkSigningBlockVerifier.verifiedCertificates(okFile, sdkInt = 33)
        assertEquals(1, verified.size)
        assertEquals(sha256Hex(cert), sha256Hex(verified.single()))

        // Non-zero 4-byte trailing data in V2 signedData -> rejected.
        val nonZero = buildV2Block(zip, listOf(SignerSpec(kp, cert, trailingSignedData = byteArrayOf(1, 0, 0, 0))))
        assertRejected("v2-nonzero-compat.apk", signApk(zip, listOf(0x7109871a to nonZero)).first)

        // Arbitrary 2-byte trailing data in V2 signedData -> rejected.
        val twoBytes = buildV2Block(zip, listOf(SignerSpec(kp, cert, trailingSignedData = byteArrayOf(0, 0))))
        assertRejected("v2-two-byte-compat.apk", signApk(zip, listOf(0x7109871a to twoBytes)).first)
    }

    @Test fun v31FailClosedAndStrongestAlgorithmEnforced() {
        val zip = buildUnsignedZip(payloadBytes = 4096)
        val kp = rsaKeyPair()
        val cert = buildSelfSignedRsaCert(kp)
        val otherKp = rsaKeyPair()

        // 1. V3.1 targets SDK 33+ with tampered pubkey alongside a valid V3 block -> MUST fail closed on SDK 34.
        val validV3 = buildV3Block(zip, listOf(SignerSpec(kp, cert, minSdk = 28, maxSdk = Int.MAX_VALUE)))
        val badV31 = buildV3Block(
            zip,
            listOf(SignerSpec(kp, cert, minSdk = 33, maxSdk = Int.MAX_VALUE, overridePubKey = otherKp.public.encoded)),
        )
        val (failClosedBytes, _, _) = signApk(zip, listOf(0xf05368c0.toInt() to validV3, 0x1b93ad61 to badV31))
        val failClosedApk = File(temp.root, "v31-fail-closed.apk").apply { writeBytes(failClosedBytes) }
        assertTrue(
            "corrupted matching V3.1 block must fail closed, never fall back to V3",
            ApkSigningBlockVerifier.verifiedCertificates(failClosedApk, sdkInt = 34).isEmpty(),
        )

        // 2. Valid weaker RSA-PKCS#1 + tampered stronger RSA-PSS -> MUST pick strongest and reject!
        val badPssSig = ByteArray(256) { 0x55 }
        val downgradeBlock = buildV2Block(
            zip,
            listOf(
                SignerSpec(
                    kp = kp,
                    certDer = cert,
                    algId = ApkSigningBlockVerifier.SIG_RSA_PKCS1_SHA256,
                    extraDigestAlg = ApkSigningBlockVerifier.SIG_RSA_PSS_SHA256,
                    extraSignatures = listOf(ApkSigningBlockVerifier.SIG_RSA_PSS_SHA256 to badPssSig),
                ),
            ),
        )
        assertRejected("strongest-alg-tampered.apk", signApk(zip, listOf(0x7109871a to downgradeBlock)).first)
    }

    private fun assertRejected(name: String, bytes: ByteArray) {
        val file = File(temp.root, name).apply { writeBytes(bytes) }
        assertTrue("expected rejection for $name", ApkSigningBlockVerifier.verifiedCertificates(file,
            sdkInt = 33).isEmpty())
    }

    private fun flipBit(bytes: ByteArray, index: Int): ByteArray =
        bytes.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }

    private fun rsaKeyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun ecKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()

    private fun buildUnsignedZip(payloadBytes: Int, storeUncompressed: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("goldenage-test-manifest".repeat(64).toByteArray())
            zos.closeEntry()
            val payload = ByteArray(payloadBytes) { ((it * 31 + 7) and 0xff).toByte() }
            val entry = ZipEntry("classes.dex")
            if (storeUncompressed) {
                entry.method = ZipEntry.STORED
                entry.size = payload.size.toLong()
                entry.compressedSize = payload.size.toLong()
                val crc = java.util.zip.CRC32().apply { update(payload) }.value
                entry.crc = crc
            }
            zos.putNextEntry(entry)
            zos.write(payload)
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private fun buildV2Block(zipBytes: ByteArray, signers: List<SignerSpec>): ByteArray =
        leBytes {
            putPrefixed(leBytes {
                for (spec in signers) putPrefixed(encodeSigner(zipBytes, spec, isV3 = false))
            })
        }

    private fun buildV3Block(zipBytes: ByteArray, signers: List<SignerSpec>): ByteArray =
        leBytes {
            putPrefixed(leBytes {
                for (spec in signers) putPrefixed(encodeSigner(zipBytes, spec, isV3 = true))
            })
        }

    private fun encodeSigner(zipBytes: ByteArray, spec: SignerSpec, isV3: Boolean): ByteArray {
        val digestName = if (spec.algId == ApkSigningBlockVerifier.SIG_RSA_PSS_SHA512 ||
            spec.algId == ApkSigningBlockVerifier.SIG_RSA_PKCS1_SHA512 ||
            spec.algId == ApkSigningBlockVerifier.SIG_ECDSA_SHA512) "SHA-512" else "SHA-256"
        val contentDigest = computeChunkedDigest(zipBytes, digestName)
        val digestsBuf = leBytes {
            putPrefixed(leBytes { putInt(spec.algId); putPrefixed(contentDigest) })
            if (spec.extraDigestAlg != null) {
                putPrefixed(leBytes { putInt(spec.extraDigestAlg); putPrefixed(contentDigest) })
            }
        }
        val attrsBuf = leBytes {
            for ((attrId, attrVal) in spec.extraAttrs) {
                putPrefixed(leBytes { putInt(attrId); write(attrVal) })
            }
        }
        val signedData = leBytes {
            putPrefixed(digestsBuf)
            putPrefixed(leBytes { putPrefixed(spec.certDer) })
            if (isV3) {
                putInt(spec.sdMinSdk)
                putInt(spec.sdMaxSdk)
            }
            putPrefixed(attrsBuf)
            if (spec.trailingSignedData.isNotEmpty()) write(spec.trailingSignedData)
        }
        val sigBytes = signData(spec.kp, spec.algId, signedData)
        return leBytes {
            putPrefixed(signedData)
            if (isV3) {
                putInt(spec.minSdk)
                putInt(spec.maxSdk)
            }
            putPrefixed(leBytes {
                putPrefixed(leBytes { putInt(spec.algId); putPrefixed(sigBytes) })
                for ((extraId, extraSig) in spec.extraSignatures) {
                    putPrefixed(leBytes { putInt(extraId); putPrefixed(extraSig) })
                }
            })
            putPrefixed(spec.overridePubKey ?: spec.kp.public.encoded)
            if (spec.trailingSignerByte) write(0x7f)
        }
    }

    private fun signData(kp: KeyPair, algId: Int, data: ByteArray): ByteArray {
        val sig = when (algId) {
            ApkSigningBlockVerifier.SIG_RSA_PSS_SHA512 -> Signature.getInstance("RSASSA-PSS").apply {
                setParameter(PSSParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1))
            }
            ApkSigningBlockVerifier.SIG_RSA_PSS_SHA256 -> Signature.getInstance("RSASSA-PSS").apply {
                setParameter(PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1))
            }
            ApkSigningBlockVerifier.SIG_ECDSA_SHA256 -> Signature.getInstance("SHA256withECDSA")
            else -> Signature.getInstance("SHA256withRSA")
        }
        sig.initSign(kp.private)
        sig.update(data)
        return sig.sign()
    }

    private fun computeChunkedDigest(zipBytes: ByteArray, digestName: String): ByteArray {
        val eocdOffset = zipBytes.size - 22
        val eocdBuf = ByteBuffer.wrap(zipBytes, eocdOffset, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x06054b50, eocdBuf.getInt(0))
        val cdOffset = eocdBuf.getInt(16)
        val sec1 = zipBytes.copyOfRange(0, cdOffset)
        val sec2 = zipBytes.copyOfRange(cdOffset, eocdOffset)
        val eocdForDigest = zipBytes.copyOfRange(eocdOffset, zipBytes.size)
        ByteBuffer.wrap(eocdForDigest).order(ByteOrder.LITTLE_ENDIAN).putInt(16, sec1.size)

        val md = MessageDigest.getInstance(digestName)
        val chunkSize = 1024 * 1024
        val chunkDigests = ArrayList<ByteArray>()
        fun hashSection(data: ByteArray) {
            var off = 0
            while (off < data.size) {
                val len = minOf(chunkSize, data.size - off)
                val hdr = ByteArray(5).apply {
                    this[0] = 0xa5.toByte()
                    ByteBuffer.wrap(this, 1, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(len)
                }
                md.reset()
                md.update(hdr)
                md.update(data, off, len)
                chunkDigests += md.digest()
                off += len
            }
        }
        hashSection(sec1)
        hashSection(sec2)
        hashSection(eocdForDigest)
        val top = ByteArrayOutputStream().apply {
            write(0x5a)
            putInt(chunkDigests.size)
            for (d in chunkDigests) write(d)
        }.toByteArray()
        md.reset()
        return md.digest(top)
    }

    private fun signApk(zipBytes: ByteArray, blocks: List<Pair<Int, ByteArray>>): Triple<ByteArray, Int, Int> {
        val eocdOffset = zipBytes.size - 22
        val eocdBuf = ByteBuffer.wrap(zipBytes, eocdOffset, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        val cdOffset = eocdBuf.getInt(16)
        val sec1 = zipBytes.copyOfRange(0, cdOffset)
        val sec2 = zipBytes.copyOfRange(cdOffset, eocdOffset)

        val pairs = leBytes {
            for ((id, value) in blocks) {
                val len = 4L + value.size.toLong()
                write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(len).array())
                putInt(id)
                write(value)
            }
        }
        val sizeOfBlock = pairs.size.toLong() + 24L
        val sigBlock = ByteArrayOutputStream().apply {
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(sizeOfBlock).array())
            write(pairs)
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(sizeOfBlock).array())
            write("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
        }.toByteArray()

        val finalEocd = zipBytes.copyOfRange(eocdOffset, zipBytes.size)
        val newCdOffset = sec1.size + sigBlock.size
        ByteBuffer.wrap(finalEocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, newCdOffset)
        val full = sec1 + sigBlock + sec2 + finalEocd
        return Triple(full, newCdOffset, newCdOffset + sec2.size)
    }

    private fun leBytes(build: ByteArrayOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply(build).toByteArray()

    private fun ByteArrayOutputStream.putInt(v: Int) {
        write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
    }

    private fun ByteArrayOutputStream.putPrefixed(data: ByteArray) {
        putInt(data.size)
        write(data)
    }

    private fun buildSelfSignedRsaCert(kp: KeyPair): ByteArray {
        val algOid = derSeq(
            derBytes(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01,
                0x0b)),
            byteArrayOf(0x05, 0x00),
        )
        return buildSelfSignedCert(kp, algOid, "SHA256withRSA")
    }

    private fun buildSelfSignedEcCert(kp: KeyPair): ByteArray {
        // ecdsa-with-SHA256 OID: 1.2.840.10045.4.3.2
        val algOid = derSeq(derBytes(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x04, 0x03,
            0x02)))
        return buildSelfSignedCert(kp, algOid, "SHA256withECDSA")
    }

    private fun buildSelfSignedCert(kp: KeyPair, algOid: ByteArray, jcaSigName: String): ByteArray {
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
            derBytes(0x02, byteArrayOf(0x01)),
            algOid,
            name,
            validity,
            name,
            kp.public.encoded,
        )
        val sig = Signature.getInstance(jcaSigName).run {
            initSign(kp.private)
            update(tbs)
            sign()
        }
        return derSeq(tbs, algOid, derBytes(0x03, byteArrayOf(0x00) + sig))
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
