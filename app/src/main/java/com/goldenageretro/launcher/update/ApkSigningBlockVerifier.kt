/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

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
 * Pure-Kotlin fallback reader & cryptographic verifier for Android APK Signature Scheme v2 (`0x7109871a`) and v3
 * (`0xf05368c0`). Used only when Android's `PackageManager.getPackageArchiveInfo` returns empty signers on OEM
 * Android 13 ROMs (such as Unisoc `TP1A` builds) for V2/V3-only signed APKs.
 *
 * Never trusts an unverified certificate block: verifies BOTH the cryptographic signature over `signedData` AND the
 * 1 MB chunked SHA-256/SHA-512 content digest across the entire APK (ZIP contents, Central Directory, and EOCD).
 * Any tampered byte returns an empty list.
 */
internal object ApkSigningBlockVerifier {
    private const val EOCD_SIG = 0x06054b50
    private const val EOCD_MIN_SIZE = 22
    private const val EOCD_MAX_COMMENT = 65535
    private const val SIG_BLOCK_MAGIC_LO = 0x20676953204b5041L // "APK Sig "
    private const val SIG_BLOCK_MAGIC_HI = 0x3234206b636f6c42L // "Block 42"
    private const val SCHEME_V2_ID = 0x7109871a
    private const val SCHEME_V3_ID = 0xf05368c0.toInt()
    private const val MAX_SIG_BLOCK_BYTES = 8L * 1024L * 1024L
    private const val CHUNK_SIZE = 1024 * 1024

    // Signature algorithm IDs from Android APK Signature Scheme v2/v3 specification.
    private const val SIG_RSA_PSS_SHA256 = 0x0101
    private const val SIG_RSA_PSS_SHA512 = 0x0102
    private const val SIG_RSA_PKCS1_SHA256 = 0x0103
    private const val SIG_RSA_PKCS1_SHA512 = 0x0104
    private const val SIG_ECDSA_SHA256 = 0x0201
    private const val SIG_ECDSA_SHA512 = 0x0202
    private const val SIG_DSA_SHA256 = 0x0301

    private data class ZipSections(
        val signingBlockOffset: Long,
        val centralDirOffset: Long,
        val eocdOffset: Long,
        val eocdBytes: ByteArray,
    )

    private data class AlgSpec(val jcaName: String, val digestName: String, val pss: PSSParameterSpec? = null)

    /**
     * Returns the verified DER-encoded signer X.509 certificate(s) from [apk]'s v3 or v2 signing block, or an empty
     * list if the file is malformed, unsigned, uses an unsupported scheme, or fails cryptographic verification.
     */
    fun verifiedCertificates(apk: File): List<ByteArray> = try {
        if (!apk.isFile || !apk.canRead()) return emptyList()
        RandomAccessFile(apk, "r").use { raf ->
            val fileLen = raf.length()
            val (sections, sigBlock) = locateSigningBlock(raf, fileLen) ?: return emptyList()
            val blocks = parseIdValuePairs(sigBlock)
            val v3 = blocks[SCHEME_V3_ID]
            val v2 = blocks[SCHEME_V2_ID]
            when {
                v3 != null -> verifyScheme(raf, sections, v3, isV3 = true)
                v2 != null -> verifyScheme(raf, sections, v2, isV3 = false)
                else -> emptyList()
            }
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

    private fun parseIdValuePairs(pairs: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArray>()
        val buf = ByteBuffer.wrap(pairs).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= 12) {
            val len = buf.getLong()
            if (len < 4L || len > buf.remaining().toLong()) return emptyMap()
            val id = buf.getInt()
            val value = ByteArray((len - 4L).toInt())
            buf.get(value)
            result[id] = value
        }
        return result
    }

    private fun verifyScheme(raf: RandomAccessFile, sections: ZipSections, block: ByteArray,
        isV3: Boolean): List<ByteArray> {
        val outer = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val signersBuf = slicePrefixed(outer) ?: return emptyList()
        if (!signersBuf.hasRemaining()) return emptyList()
        val certs = ArrayList<ByteArray>()
        val computedDigests = HashMap<String, ByteArray>()
        while (signersBuf.hasRemaining()) {
            val signerBuf = slicePrefixed(signersBuf) ?: return emptyList()
            val cert = verifySigner(raf, sections, signerBuf, isV3, computedDigests) ?: return emptyList()
            certs += cert
        }
        return certs
    }

    private fun verifySigner(
        raf: RandomAccessFile,
        sections: ZipSections,
        signer: ByteBuffer,
        isV3: Boolean,
        digestCache: MutableMap<String, ByteArray>,
    ): ByteArray? {
        val signedDataBytes = readPrefixedBytes(signer) ?: return null
        if (isV3) {
            if (signer.remaining() < 8) return null
            signer.getInt() // minSdk
            signer.getInt() // maxSdk
        }
        val sigsBuf = slicePrefixed(signer) ?: return null
        val pubKeyBytes = readPrefixedBytes(signer) ?: return null

        // Parse signatures (algId -> signature bytes)
        val signatures = LinkedHashMap<Int, ByteArray>()
        while (sigsBuf.hasRemaining()) {
            val entry = slicePrefixed(sigsBuf) ?: return null
            if (entry.remaining() < 4) return null
            val algId = entry.getInt()
            val sigBytes = readPrefixedBytes(entry) ?: return null
            signatures[algId] = sigBytes
        }

        // Parse signedData: digests + certificates
        val sd = ByteBuffer.wrap(signedDataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val digestsBuf = slicePrefixed(sd) ?: return null
        val certsBuf = slicePrefixed(sd) ?: return null
        val digests = LinkedHashMap<Int, ByteArray>()
        while (digestsBuf.hasRemaining()) {
            val entry = slicePrefixed(digestsBuf) ?: return null
            if (entry.remaining() < 4) return null
            val algId = entry.getInt()
            val digestBytes = readPrefixedBytes(entry) ?: return null
            digests[algId] = digestBytes
        }
        val firstCertBytes = readPrefixedBytes(certsBuf) ?: return null
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(firstCertBytes)) as? X509Certificate ?: return null
        if (!cert.publicKey.encoded.contentEquals(pubKeyBytes)) return null

        // Pick a supported signature algorithm present in both signatures and digests.
        val chosenAlg = signatures.keys.firstOrNull { it in digests && algSpec(it) != null } ?: return null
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
        SIG_RSA_PSS_SHA256 -> AlgSpec("SHA256withRSA/PSS", "SHA-256",
            PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1))
        SIG_RSA_PSS_SHA512 -> AlgSpec("SHA512withRSA/PSS", "SHA-512",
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
