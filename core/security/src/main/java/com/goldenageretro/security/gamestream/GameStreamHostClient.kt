/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayInputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.security.GeneralSecurityException
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.KeyManager

/** What a host's public `serverinfo` says about it; none of it is trusted as identity before pairing. */
data class GameStreamServerInfo(val hostName: String?, val uniqueId: String?, val majorVersion: Int, val paired: Boolean,
    /** The app the host is running for a stream, by its numeric ID; 0 when none (baseline 1149). */
    val runningApp: Int = 0)

/**
 * The app a host's `serverinfo` says is running for a stream, or 0 (baseline 1149, INV-838). Only a host that says it is
 * busy has one: GameStream hosts keep `currentgame` set to the last app played, so the ID counts only with a `state`
 * ending `_SERVER_BUSY` (Moonlight's NvHTTP.getCurrentGame); anything not a positive whole number is 0.
 */
fun gameStreamRunningApp(reply: GameStreamReply): Int =
    if (reply.field("state")?.endsWith("_SERVER_BUSY") == true) reply.field("currentgame")?.toIntOrNull()?.takeIf { it > 0 } ?: 0
    else 0

/** Whether a host's `cancel` reply says it quit: status 200 and `cancel` not "0" (Moonlight's NvHTTP.quitApp). */
fun gameStreamQuitAccepted(reply: GameStreamReply): Boolean = reply.status == 200 && reply.field("cancel").let { it != null && it != "0" }

/**
 * One GameStream host at one private address the person entered or confirmed (IMP-30.04, baseline 644). Every request
 * goes through [BoundedHttps] in the private-network scope with [GameStreamConnector]: no redirect is followed, nothing
 * is retried, and each body has its cap and deadline. [toString] names no address.
 */
class GameStreamHostClient(
    address: InetAddress,
    private val clientKeys: Array<KeyManager>?,
    private val pinned: ByteArray? = null,
    private val http: (GameStreamConnector) -> BoundedHttps = { BoundedHttps(connector = it) },
) : GameStreamPairingHost {
    private val host = if (address is Inet6Address) "[${address.hostAddress?.substringBefore('%')}]" else address.hostAddress

    /** The host's public description, over plain HTTP; null when it did not answer as a GameStream host. */
    fun serverInfo(): GameStreamServerInfo? = parseServerInfo(plain("serverinfo", ""))

    /**
     * The paired host's authenticated description over pinned mutual-TLS HTTPS (INV-EX-12); null when unpinned or when
     * the host did not answer as a paired GameStream host.
     */
    fun authenticatedServerInfo(): GameStreamServerInfo? = pinned?.let { parseServerInfo(secure(it, "serverinfo", "")) }

    private fun parseServerInfo(raw: ByteArray?): GameStreamServerInfo? {
        val reply = raw?.let(GameStreamXml::read)?.takeIf { it.status == OK } ?: return null
        val major = reply.field("appversion")?.substringBefore('.')?.toIntOrNull() ?: return null
        return GameStreamServerInfo(reply.field("hostname"), reply.field("uniqueid"), major,
            reply.field("PairStatus") == "1", gameStreamRunningApp(reply))
    }

    override fun pair(query: String): ByteArray? = plain("pair", "devicename=$DEVICE&updateState=1&$query",
        if (query.startsWith("phrase=getservercert")) BodyRole.Pairing else BodyRole.Api)

    override fun pairChallenge(pinned: ByteArray): ByteArray? =
        secure(pinned, "pair", "devicename=$DEVICE&updateState=1&phrase=pairchallenge")

    override fun unpair() { plain("unpair", "") }

    override fun certificate(pem: ByteArray): GameStreamHostCertificate? = try {
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(pem)) as X509Certificate
        X509HostCertificate(certificate)
    } catch (_: GeneralSecurityException) { null } catch (_: ClassCastException) { null }

    /** The app list over HTTPS to the pinned certificate; the bytes go to the reviewed parser (baseline 225). */
    fun appList(): ByteArray? = pinned?.let { secure(it, "applist", "") }

    /**
     * Asks the paired host to quit the app it is streaming, over HTTPS to the pinned certificate (baseline 1149): true
     * when it said it quit, false when it refused, null when it did not answer. Sunshine then ends the sessions, stops
     * the app (running its undo steps) and puts the display back.
     */
    fun quit(): Boolean? = pinned?.let { secure(it, "cancel", "") }?.let(GameStreamXml::read)?.let(::gameStreamQuitAccepted)

    private fun plain(path: String, query: String, role: BodyRole = BodyRole.Api): ByteArray? =
        get(GameStreamConnector(), GameStreamConnector.HTTP_PORT, path, query, role)

    private fun secure(pin: ByteArray, path: String, query: String): ByteArray? =
        get(GameStreamConnector(pin, clientKeys), GameStreamConnector.HTTPS_PORT, path, query)

    private fun get(connector: GameStreamConnector, port: Int, path: String, query: String,
        role: BodyRole = BodyRole.Api): ByteArray? {
        val tail = if (query.isEmpty()) "" else "&$query"
        val target = HttpsTarget.parse("https://$host:$port/$path?uniqueid=$UNIQUE_ID&uuid=${UUID.randomUUID()}$tail")
            ?: return null
        val result = http(connector).get(HttpsRequest(target, role, AGENT, ProviderNetworkScope.ExplicitPrivateLan))
        return (result as? HttpsResult.Answered)?.takeIf { it.status == OK }?.body
    }

    override fun toString(): String = "GameStreamHostClient"

    private class X509HostCertificate(private val certificate: X509Certificate) : GameStreamHostCertificate {
        override val encoded: ByteArray get() = certificate.encoded
        override val signature: ByteArray get() = certificate.signature

        override fun verifies(data: ByteArray, signature: ByteArray): Boolean = try {
            val algorithm = if (certificate.publicKey.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"
            Signature.getInstance(algorithm).run { initVerify(certificate.publicKey); update(data); verify(signature) }
        } catch (_: GeneralSecurityException) { false }
    }

    private companion object {
        const val OK = 200

        /** GameStream clients send a fixed id; the host tells clients apart by their certificates. */
        const val UNIQUE_ID = "0123456789ABCDEF"
        const val DEVICE = "goldenage"
        const val AGENT = "Goldenage-Retro"
    }
}
