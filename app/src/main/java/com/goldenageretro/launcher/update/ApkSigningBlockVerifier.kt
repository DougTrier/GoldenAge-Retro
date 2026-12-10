/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.os.Build
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * Pure-Kotlin cryptographic verifier for Android APK Signature Scheme v3.1 (`0x1b93ad61`), v3 (`0xf05368c0`), and v2
 * (`0x7109871a`). Used only as a last-resort fallback when Android's `PackageManager` returns empty signers on early
 * OEM Android 13 ROMs (such as Unisoc `TP1A` builds) for V2/V3-only signed APKs.
 *
 * Verifies BOTH the cryptographic signature over `signedData` (with strict algorithm-set equality, strongest-algorithm
 * selection, V3 SDK-range & rotation enforcement, V2->V3 stripping-protection checks, and zero trailing-byte leniency)
 * AND the 1 MB chunked SHA-256/SHA-512 Merkle content digest across the entire APK (ZIP contents, Central Directory,
 * and patched EOCD). Any tampered or malformed input returns an empty list.
 */
internal object ApkSigningBlockVerifier {
    private const val EOCD_SIG = 0x06054b50
    private const val EOCD_MIN_SIZE = 22
    private const val EOCD_MAX_COMMENT = 65535
    private const val SIG_BLOCK_MAGIC_LO = 0x20676953204b5041L // "APK Sig "
    private const val SIG_BLOCK_MAGIC_HI = 0x3234206b636f6c42L // "Block 42"
    private const val SCHEME_V2_ID = 0x7109871a
    private const val SCHEME_V3_ID = 0xf05368c0.toInt()
    private const val SCHEME_V31_ID = 0x1b93ad61
    private const val STRIPPING_PROTECTION_ATTR_ID = 0xbeeff00d.toInt()
    private const val ROTATION_MIN_SDK_VERSION_ATTR_ID = 0x559f8b02
    private const val V31_MIN_SDK = 33
    private const val SCHEME_V31_STRIPPING_VALUE = 31
    private const val MAX_SIG_BLOCK_BYTES = 8L * 1024L * 1024L
    private const val CHUNK_SIZE = 1024 * 1024
    private const val DEFAULT_JVM_SDK = 33

    // Signature algorithm IDs from Android APK Signature Scheme v2/v3 specification.
    internal const val SIG_RSA_PSS_SHA256 = 0x0101
    internal const val SIG_RSA_PSS_SHA512 = 0x0102
    internal const val SIG_RSA_PKCS1_SHA256 = 0x0103
    internal const val SIG_RSA_PKCS1_SHA512 = 0x0104
    internal const val SIG_ECDSA_SHA256 = 0x0201
    internal const val SIG_ECDSA_SHA512 = 0x0202
    internal const val SIG_DSA_SHA256 = 0x0301

    // Explicit strongest-first precedence per AOSP APK Signature Scheme v2/v3.
    private val ALG_PRECEDENCE = intArrayOf(
        SIG_RSA_PSS_SHA512,
        SIG_ECDSA_SHA512,
        SIG_RSA_PSS_SHA256,
        SIG_ECDSA_SHA256,
        SIG_RSA_PKCS1_SHA512,
        SIG_RSA_PKCS1_SHA256,
        SIG_DSA_SHA256,
    )

    private data class ZipSections(
        val signingBlockOffset: Long,
        val centralDirOffset: Long,
        val eocdOffset: Long,
        val eocdBytes: ByteArray,
    )

    private data class AlgSpec(val jcaName: String, val digestName: String, val pss: PSSParameterSpec? = null)

    private data class V3Candidate(val minSdk: Int, val maxSdk: Int, val signerBuf: ByteBuffer)

    /**
     * Returns the verified DER-encoded signer X.509 certificate(s) from [apk]'s v3.1, v3, or v2 signing block for
     * [sdkInt], or an empty list if the file is malformed, unsigned, or fails cryptographic verification.
     */
    fun verifiedCertificates(apk: File, sdkInt: Int = Build.VERSION.SDK_INT): List<ByteArray> = try {
        if (!apk.isFile || !apk.canRead()) return emptyList()
        val targetSdk = if (sdkInt > 0) sdkInt else DEFAULT_JVM_SDK
        RandomAccessFile(apk, "r").use { raf ->
            val fileLen = raf.length()
            val (sections, sigBlock) = locateSigningBlock(raf, fileLen) ?: return emptyList()
            val blocks = parseIdValuePairs(sigBlock) ?: return emptyList()
            val v31 = blocks[SCHEME_V31_ID]
            val v3 = blocks[SCHEME_V3_ID]
            val v2 = blocks[SCHEME_V2_ID]
            // V3.1 targets SDK >= 33 rotation; if present and a signer matches targetSdk, use it (and fail closed if
            // that matching signer fails verification). If no V3.1 signer covers targetSdk, fall through to V3.
            if (v31 != null) {
                val matched = verifyV3Scheme(
                    raf, sections, v31, targetSdk, allowUnmatchedFallback = v3 != null, isV31 = true,
                )
                if (matched != null) return matched
            }
            if (v3 != null) {
                return verifyV3Scheme(
                    raf, sections, v3, targetSdk, allowUnmatchedFallback = false, isV31 = false,
                ).orEmpty()
            }
            if (v2 != null) {
                return verifyV2Scheme(raf, sections, v2)
            }
            emptyList()
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun locateSigningBlock(raf: RandomAccessFile, fileLen: Long): Pair<ZipSections, ByteArray>? {
        if (fileLen < EOCD_MIN_SIZE) return null
        val maxSearch = minOf(fileLen, (EOCD_MIN_SIZE + EOCD_MAX_COMMENT).toLong()).toInt()
        val tail = ByteArray(maxSearch)
        val tailStart = fileLen - maxSearch
        raf.seek(tailStart)
        raf.readFully(tail)
        val buf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        var eocdPosInTail = -1
        for (i in maxSearch - EOCD_MIN_SIZE downTo 0) {
            if (buf.getInt(i) == EOCD_SIG) {
                val commentLen = buf.getShort(i + 20).toInt() and 0xffff
                if (i + EOCD_MIN_SIZE + commentLen == maxSearch) {
                    eocdPosInTail = i
                    break
                }
            }
        }
        if (eocdPosInTail < 0) return null
        val eocdOffset = tailStart + eocdPosInTail
        val cdSize = buf.getInt(eocdPosInTail + 12).toLong() and 0xffffffffL
        val cdOffset = buf.getInt(eocdPosInTail + 16).toLong() and 0xffffffffL
        if (cdOffset + cdSize != eocdOffset || cdOffset < 32L) return null
        val eocdBytes = tail.copyOfRange(eocdPosInTail, maxSearch)

        val footer = ByteArray(24)
        raf.seek(cdOffset - 24L)
        raf.readFully(footer)
        val fBuf = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN)
        val sizeBottom = fBuf.getLong(0)
        val magicLo = fBuf.getLong(8)
        val magicHi = fBuf.getLong(16)
        if (magicLo != SIG_BLOCK_MAGIC_LO || magicHi != SIG_BLOCK_MAGIC_HI) return null
        if (sizeBottom < 24L || sizeBottom > MAX_SIG_BLOCK_BYTES) return null
        val sigBlockOffset = cdOffset - sizeBottom - 8L
        if (sigBlockOffset < 0L) return null

        val topSizeBytes = ByteArray(8)
        raf.seek(sigBlockOffset)
        raf.readFully(topSizeBytes)
        val sizeTop = ByteBuffer.wrap(topSizeBytes).order(ByteOrder.LITTLE_ENDIAN).getLong(0)
        if (sizeTop != sizeBottom) return null

        val pairsLen = (sizeBottom - 24L).toInt()
        val pairs = ByteArray(pairsLen)
        raf.seek(sigBlockOffset + 8L)
        raf.readFully(pairs)
        return ZipSections(sigBlockOffset, cdOffset, eocdOffset, eocdBytes) to pairs
    }

    private fun parseIdValuePairs(pairs: ByteArray): Map<Int, ByteArray>? {
        val result = LinkedHashMap<Int, ByteArray>()
        val buf = ByteBuffer.wrap(pairs).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.hasRemaining()) {
            if (buf.remaining() < 12) return null
            val len = buf.getLong()
            if (len < 4L || len > buf.remaining().toLong()) return null
            val id = buf.getInt()
            if (result.containsKey(id)) return null
            val value = ByteArray((len - 4L).toInt())
            buf.get(value)
            result[id] = value
        }
        return result
    }

    private fun verifyV2Scheme(raf: RandomAccessFile, sections: ZipSections, block: ByteArray): List<ByteArray> {
        val outer = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val signersBuf = slicePrefixed(outer) ?: return emptyList()
        if (outer.hasRemaining() || !signersBuf.hasRemaining()) return emptyList()
        val certs = ArrayList<ByteArray>()
        val computedDigests = HashMap<String, ByteArray>()
        while (signersBuf.hasRemaining()) {
            val signerBuf = slicePrefixed(signersBuf) ?: return emptyList()
            val cert = verifySigner(
                raf = raf,
                sections = sections,
                signer = signerBuf,
                isV3 = false,
                expectedMinSdk = null,
                expectedMaxSdk = null,
                rejectV3Stripping = true,
                rejectV31StrippingForSdk = null,
                digestCache = computedDigests,
            ) ?: return emptyList()
            certs += cert
        }
        return certs
    }

    /**
     * Verifies a V3/V3.1 scheme block for [targetSdk]. Returns `null` ONLY when [allowUnmatchedFallback] is true and
     * no signer's SDK range covers [targetSdk]; returns `emptyList()` on any structural or cryptographic failure.
     */
    private fun verifyV3Scheme(
        raf: RandomAccessFile,
        sections: ZipSections,
        block: ByteArray,
        targetSdk: Int,
        allowUnmatchedFallback: Boolean,
        isV31: Boolean,
    ): List<ByteArray>? {
        val outer = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val signersBuf = slicePrefixed(outer) ?: return emptyList()
        if (outer.hasRemaining() || !signersBuf.hasRemaining()) return emptyList()
        val candidates = ArrayList<V3Candidate>()
        while (signersBuf.hasRemaining()) {
            val signerBuf = slicePrefixed(signersBuf) ?: return emptyList()
            val peek = signerBuf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            if (slicePrefixed(peek) == null || peek.remaining() < 8) return emptyList()
            val minSdk = peek.getInt()
            val maxSdk = peek.getInt()
            if (minSdk <= 0 || maxSdk < minSdk) return emptyList()
            candidates += V3Candidate(minSdk, maxSdk, signerBuf)
        }
        // Reject overlapping SDK ranges across rotated signers.
        val sorted = candidates.sortedBy { it.minSdk }
        for (i in 1 until sorted.size) {
            if (sorted[i].minSdk <= sorted[i - 1].maxSdk) return emptyList()
        }
        val selected = candidates.singleOrNull { targetSdk in it.minSdk..it.maxSdk }
            ?: return if (allowUnmatchedFallback) null else emptyList()
        val cert = verifySigner(
            raf = raf,
            sections = sections,
            signer = selected.signerBuf,
            isV3 = true,
            expectedMinSdk = selected.minSdk,
            expectedMaxSdk = selected.maxSdk,
            rejectV3Stripping = false,
            rejectV31StrippingForSdk = if (!isV31 && targetSdk >= V31_MIN_SDK) targetSdk else null,
            digestCache = HashMap(),
        ) ?: return emptyList()
        return listOf(cert)
    }

    private fun verifySigner(
        raf: RandomAccessFile,
        sections: ZipSections,
        signer: ByteBuffer,
        isV3: Boolean,
        expectedMinSdk: Int?,
        expectedMaxSdk: Int?,
        rejectV3Stripping: Boolean,
        rejectV31StrippingForSdk: Int?,
        digestCache: MutableMap<String, ByteArray>,
    ): ByteArray? {
        val signedDataBytes = readPrefixedBytes(signer) ?: return null
        if (isV3) {
            if (signer.remaining() < 8) return null
            val outerMin = signer.getInt()
            val outerMax = signer.getInt()
            if (outerMin != expectedMinSdk || outerMax != expectedMaxSdk) return null
        }
        val sigsBuf = slicePrefixed(signer) ?: return null
        val pubKeyBytes = readPrefixedBytes(signer) ?: return null
        if (signer.hasRemaining()) return null

        // Parse signatures (algId -> signature bytes); reject duplicates & trailing bytes.
        val signatures = LinkedHashMap<Int, ByteArray>()
        while (sigsBuf.hasRemaining()) {
            val entry = slicePrefixed(sigsBuf) ?: return null
            if (entry.remaining() < 4) return null
            val algId = entry.getInt()
            val sigBytes = readPrefixedBytes(entry) ?: return null
            if (entry.hasRemaining() || signatures.containsKey(algId)) return null
            signatures[algId] = sigBytes
        }
        if (signatures.isEmpty()) return null

        // Parse signedData: digests, certificates, [v3 minSdk/maxSdk], additionalAttributes.
        val sd = ByteBuffer.wrap(signedDataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val digestsBuf = slicePrefixed(sd) ?: return null
        val certsBuf = slicePrefixed(sd) ?: return null
        if (isV3) {
            if (sd.remaining() < 8) return null
            val sdMinSdk = sd.getInt()
            val sdMaxSdk = sd.getInt()
            if (sdMinSdk != expectedMinSdk || sdMaxSdk != expectedMaxSdk) return null
        }
        val attrsBuf = slicePrefixed(sd) ?: return null
        // AOSP apksigner appends a 4-byte zero future-compatibility field after V2 additionalAttributes
        // (and all bytes of signedData are cryptographically authenticated by the signature below).
        if (isV3) {
            if (sd.hasRemaining()) return null
        } else {
            when (sd.remaining()) {
                0 -> Unit
                4 -> if (sd.getInt() != 0) return null
                else -> return null
            }
        }

        val digests = LinkedHashMap<Int, ByteArray>()
        while (digestsBuf.hasRemaining()) {
            val entry = slicePrefixed(digestsBuf) ?: return null
            if (entry.remaining() < 4) return null
            val algId = entry.getInt()
            val digestBytes = readPrefixedBytes(entry) ?: return null
            if (entry.hasRemaining() || digests.containsKey(algId)) return null
            digests[algId] = digestBytes
        }
        // Spec requirement: signature algorithm set MUST match signedData digest algorithm set exactly.
        if (signatures.keys != digests.keys) return null

        // Parse additionalAttributes strictly and check V2->V3 and V3->V3.1 stripping protection.
        while (attrsBuf.hasRemaining()) {
            val attr = slicePrefixed(attrsBuf) ?: return null
            if (attr.remaining() < 4) return null
            val attrId = attr.getInt()
            if (rejectV3Stripping && attrId == STRIPPING_PROTECTION_ATTR_ID) {
                if (attr.remaining() < 4) return null
                val requiredScheme = attr.getInt()
                if (requiredScheme >= 3) return null
            }
            if (rejectV31StrippingForSdk != null && attrId == STRIPPING_PROTECTION_ATTR_ID) {
                if (attr.remaining() < 4) return null
                val requiredScheme = attr.getInt()
                if (requiredScheme >= SCHEME_V31_STRIPPING_VALUE) return null
            }
            if (rejectV31StrippingForSdk != null && attrId == ROTATION_MIN_SDK_VERSION_ATTR_ID) {
                if (attr.remaining() < 4) return null
                val rotationMinSdk = attr.getInt()
                if (rotationMinSdk in 1..rejectV31StrippingForSdk) return null
            }
        }

        val firstCertBytes = readPrefixedBytes(certsBuf) ?: return null
        while (certsBuf.hasRemaining()) {
            if (readPrefixedBytes(certsBuf) == null) return null
        }
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(firstCertBytes)) as? X509Certificate ?: return null
        if (!cert.publicKey.encoded.contentEquals(pubKeyBytes)) return null

        // Select the strongest supported algorithm present in signatures/digests.
        val chosenAlg = ALG_PRECEDENCE.firstOrNull { it in signatures } ?: return null
        val spec = algSpec(chosenAlg) ?: return null
        val sigBytes = signatures.getValue(chosenAlg)
        val expectedDigest = digests.getValue(chosenAlg)

        // Check A: cryptographic signature over signedData
        val pubKey: PublicKey = KeyFactory.getInstance(cert.publicKey.algorithm)
            .generatePublic(X509EncodedKeySpec(pubKeyBytes))
        val verifier = Signature.getInstance(spec.jcaName)
        spec.pss?.let { verifier.setParameter(it) }
        verifier.initVerify(pubKey)
        verifier.update(signedDataBytes)
        if (!verifier.verify(sigBytes)) return null

        // Check B: 1 MB chunked APK content digest over ZIP entries, CD, and patched EOCD
        val actualDigest = digestCache.getOrPut(spec.digestName) {
            computeChunkedDigest(raf, sections, spec.digestName)
        }
        if (!MessageDigest.isEqual(actualDigest, expectedDigest)) return null
        return firstCertBytes
    }

    private fun algSpec(id: Int): AlgSpec? = when (id) {
        SIG_RSA_PSS_SHA256 -> AlgSpec("RSASSA-PSS", "SHA-256",
            PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1))
        SIG_RSA_PSS_SHA512 -> AlgSpec("RSASSA-PSS", "SHA-512",
            PSSParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1))
        SIG_RSA_PKCS1_SHA256 -> AlgSpec("SHA256withRSA", "SHA-256")
        SIG_RSA_PKCS1_SHA512 -> AlgSpec("SHA512withRSA", "SHA-512")
        SIG_ECDSA_SHA256 -> AlgSpec("SHA256withECDSA", "SHA-256")
        SIG_ECDSA_SHA512 -> AlgSpec("SHA512withECDSA", "SHA-512")
        SIG_DSA_SHA256 -> AlgSpec("SHA256withDSA", "SHA-256")
        else -> null
    }

    private fun computeChunkedDigest(raf: RandomAccessFile, sections: ZipSections, digestName: String): ByteArray {
        val patchedEocd = sections.eocdBytes.copyOf()
        ByteBuffer.wrap(patchedEocd).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(16, sections.signingBlockOffset.toInt())

        val sec1Len = sections.signingBlockOffset
        val sec2Len = sections.eocdOffset - sections.centralDirOffset
        val sec3Len = patchedEocd.size.toLong()
        val totalChunks = chunkCount(sec1Len) + chunkCount(sec2Len) + chunkCount(sec3Len)
        val md = MessageDigest.getInstance(digestName)
        val digestSize = md.digestLength
        val topLevel = ByteArray(5 + totalChunks * digestSize)
        topLevel[0] = 0x5a
        putLeInt(topLevel, 1, totalChunks)

        val ioBuf = ByteArray(64 * 1024)
        val chunkHeader = ByteArray(5)
        chunkHeader[0] = 0xa5.toByte()
        var outOffset = 5

        fun hashFileRange(start: Long, length: Long) {
            var pos = start
            var remaining = length
            while (remaining > 0L) {
                val chunkLen = minOf(remaining, CHUNK_SIZE.toLong()).toInt()
                putLeInt(chunkHeader, 1, chunkLen)
                md.reset()
                md.update(chunkHeader)
                raf.seek(pos)
                var left = chunkLen
                while (left > 0) {
                    val read = raf.read(ioBuf, 0, minOf(left, ioBuf.size))
                    if (read <= 0) throw IllegalStateException("Unexpected EOF while hashing APK")
                    md.update(ioBuf, 0, read)
                    left -= read
                }
                md.digest(topLevel, outOffset, digestSize)
                outOffset += digestSize
                pos += chunkLen
                remaining -= chunkLen
            }
        }

        hashFileRange(0L, sec1Len)
        hashFileRange(sections.centralDirOffset, sec2Len)
        var off = 0
        while (off < patchedEocd.size) {
            val chunkLen = minOf(patchedEocd.size - off, CHUNK_SIZE)
            putLeInt(chunkHeader, 1, chunkLen)
            md.reset()
            md.update(chunkHeader)
            md.update(patchedEocd, off, chunkLen)
            md.digest(topLevel, outOffset, digestSize)
            outOffset += digestSize
            off += chunkLen
        }

        md.reset()
        return md.digest(topLevel)
    }

    private fun chunkCount(length: Long): Int = ((length + CHUNK_SIZE - 1L) / CHUNK_SIZE).toInt()

    private fun putLeInt(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xff).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xff).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xff).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xff).toByte()
    }

    private fun slicePrefixed(buf: ByteBuffer): ByteBuffer? {
        if (buf.remaining() < 4) return null
        val len = buf.getInt()
        if (len < 0 || len > buf.remaining()) return null
        val slice = buf.slice().order(ByteOrder.LITTLE_ENDIAN)
        slice.limit(len)
        buf.position(buf.position() + len)
        return slice
    }

    private fun readPrefixedBytes(buf: ByteBuffer): ByteArray? {
        if (buf.remaining() < 4) return null
        val len = buf.getInt()
        if (len < 0 || len > buf.remaining()) return null
        val bytes = ByteArray(len)
        buf.get(bytes)
        return bytes
    }
}
