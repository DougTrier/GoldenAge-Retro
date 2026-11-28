/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The SMB client's maths against published test values only (INV-214, INV-823): RFC 1320's MD4 suite, MS-NLMP 4.2.4's
 * NTLMv2 example (as Chromium's net/ntlm/ntlm_test_data.h carries it), RFC 4493's AES-CMAC examples and the SMB 3.1.1
 * key derivations from Microsoft's Open Specifications appendices.
 */
class SmbCryptoVectorsTest {
    private fun hex(text: String): ByteArray = text.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun md4(text: String) = Md4.digest(text.toByteArray(Charsets.US_ASCII))

    @Test fun md4MatchesRfc1320Suite() {
        assertArrayEquals(hex("31d6cfe0d16ae931b73c59d7e0c089c0"), md4(""))
        assertArrayEquals(hex("bde52cb31de33e46245e05fbdbd6fb24"), md4("a"))
        assertArrayEquals(hex("a448017aaf21d8525fc10ae87aa6729d"), md4("abc"))
        assertArrayEquals(hex("d9130a8164549fe818874806e1c7014b"), md4("message digest"))
        assertArrayEquals(hex("d79e1c308aa5bbcdeea8ed63df412da9"), md4("abcdefghijklmnopqrstuvwxyz"))
        assertArrayEquals(hex("043f8582f241db351ce627e153e7f0e4"),
            md4("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"))
        assertArrayEquals(hex("e33b4ddc9c38f2199c3e7b164fcc0536"), md4("1234567890".repeat(8)))
    }

    @Test fun ntlmv2MatchesMsNlmpExample() {
        val key = Ntlm.ntowfv2("Password", "User", "Domain")
        assertArrayEquals("NTOWFv2, MS-NLMP 4.2.4.1.1", hex("0c868a403bfd7a93a3001ef22ef02e3f"), key)
        val targetInfo = hex("02000c0044006f006d00610069006e00 01000c005300650072007600650072 00 00000000")
        val temp = Ntlm.temp(0, hex("aaaaaaaaaaaaaaaa"), targetInfo)
        assertArrayEquals("temp, MS-NLMP 4.2.4.1.3", hex("0101000000000000 0000000000000000 aaaaaaaaaaaaaaaa 00000000" +
            "02000c0044006f006d00610069006e00 01000c005300650072007600650072 00 00000000 00000000"), temp)
        val proof = Ntlm.proof(key, hex("0123456789abcdef"), temp)
        assertArrayEquals("NTProofStr, MS-NLMP 4.2.4.2.2", hex("68cd0ab851e51c96aabc927bebef6a1c"), proof)
        assertArrayEquals("SessionBaseKey, MS-NLMP 4.2.4.1.2", hex("8de40ccadbc14a82f15cb0ad0de95ca3"),
            SmbCrypto.hmacMd5(key, proof))
    }

    @Test fun aesCmacMatchesRfc4493() {
        val key = hex("2b7e151628aed2a6abf7158809cf4f3c")
        val m = hex("6bc1bee22e409f96e93d7e117393172a ae2d8a571e03ac9c9eb76fac45af8e51 " +
            "30c81c46a35ce411e5fbc1191a0a52ef f69f2445df4f9b17ad2b417be66c3710")
        assertArrayEquals(hex("bb1d6929e95937287fa37d129b756746"), SmbCrypto.aesCmac(key, ByteArray(0)))
        assertArrayEquals(hex("070a16b46b4d4144f79bdd9dd04a287c"), SmbCrypto.aesCmac(key, m.copyOf(16)))
        assertArrayEquals(hex("dfa66747de9ae63030ca32611497c827"), SmbCrypto.aesCmac(key, m.copyOf(40)))
        assertArrayEquals(hex("51f0bebf7e3b9d92fc49741779363cfe"), SmbCrypto.aesCmac(key, m))
    }

    @Test fun smb311KeysMatchMicrosoftAppendices() {
        // Pre-authentication integrity blog, Appendix A.1.
        val hash = hex("0DD13628CC3ED218EF9DF9772D436D0887AB9814BFAE63A80AA845F36909DB7928622DDDAD522D97" +
            "51640A459762C5A9D6BB084CBB3CE6BDADEF5D5BCE3C6C01")
        assertArrayEquals(hex("73FE7A9A77BEF0BDE49C650D8CCB5F76"),
            SmbCrypto.kdf(hex("270E1BA896585EEB7AF3472D3B4C75A7"), "SMBSigningKey\u0000", hash))
        // Encryption blog, Appendix A.1 (AES-128-GCM).
        val session = hex("419FDDF34C1E001909D362AE7FB6AF79")
        val gcmHash = hex("B23F3CBFD69487D9832B79B1594A367CDD950909B774C3A4C412B4FCEA9EDDDBA7DB256BA2EA30E9" +
            "77F11F9B113247578E0E915C6D2A513B8F2FCA5707DC8770")
        assertArrayEquals(hex("8765949DFEAEE105CE9118B45BE988F0"), SmbCrypto.kdf(session, "SMBSigningKey\u0000", gcmHash))
        assertArrayEquals(hex("A2F5E80E5D59103034F32E52F698E5EC"), SmbCrypto.kdf(session, "SMBC2SCipherKey\u0000", gcmHash))
        assertArrayEquals(hex("748C50868C90F302962A5C35F5F9A8BF"), SmbCrypto.kdf(session, "SMBS2CCipherKey\u0000", gcmHash))
        assertArrayEquals(hex("099D610789FBE82055B313601C3E8CC4"), SmbCrypto.kdf(session, "SMBAppKey\u0000", gcmHash))
    }

    @Test fun gcmRoundTripsAndRefusesAChangedTag() {
        val key = ByteArray(16) { it.toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val aad = ByteArray(32) { 7 }
        val sealed = SmbCrypto.gcmSeal(key, nonce, aad, "Smb3 encryption testing".toByteArray())
        assertEquals("Smb3 encryption testing", String(SmbCrypto.gcmOpen(key, nonce, aad, sealed)))
        sealed[sealed.size - 1] = (sealed.last().toInt() xor 1).toByte()
        try { SmbCrypto.gcmOpen(key, nonce, aad, sealed); throw AssertionError("a changed tag was accepted") }
        catch (_: javax.crypto.AEADBadTagException) { }
    }
}
