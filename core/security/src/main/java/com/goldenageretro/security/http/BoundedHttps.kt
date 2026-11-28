/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import com.goldenageretro.persistence.ProviderNetworkScope
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

private const val KIB = 1024
private const val MIB = 1024 * KIB

/** What a response is for, which sets its body caps and the request's total deadline (baselines 121, 492 and 495). */
enum class BodyRole(val successCap: Int, val errorCap: Int, val deadlineMillis: Long,
    val readTimeoutMillis: Int = BoundedHttps.READ_TIMEOUT_MS) {
    /** An API answer: 4 MiB, far above any game or account answer; a refusal's text is a line, held to 16 KiB. */
    Api(4 * MIB, 16 * KIB, 60_000),

    /** A media file: 40 MiB, enough for a several-megabyte manual, with time for a slow link to carry it. */
    Media(40 * MIB, 16 * KIB, 600_000),

    /**
     * An app package, only ever streamed ([BoundedHttps.download]), never held in memory: 256 MiB, the update feature's
     * largest APK. Its 64 minutes are [Media]'s slowest accepted rate (40 MiB in 10 minutes, about 0.56 Mbit/s) applied
     * to the largest package, so a link Media accepts can finish one; the 20-second read timeout still ends a stalled one.
     */
    Package(256 * MIB, 16 * KIB, 3_840_000),

    /**
     * A GameStream host's first pairing step (baseline 646): the host holds its answer until the person types the PIN
     * on the PC, so one read may wait up to three minutes. A short answer, 64 KiB, and only for that step.
     */
    Pairing(64 * KIB, 16 * KIB, 180_000, 180_000),
}

/**
 * One GET. [scope] is where the provider may be (INV-112); [credential] is attached only when its origin is exactly
 * the [target]'s (INV-49). [toString] names nothing: the target's query can hold credentials.
 */
class HttpsRequest(
    val target: HttpsTarget,
    val role: BodyRole,
    val userAgent: String,
    val scope: ProviderNetworkScope = ProviderNetworkScope.PublicInternet,
    val credential: ScopedCredential? = null,
    /** A body sent with POST (baseline 1087); null sends a GET, exactly as before. The caller clears its bytes. */
    val body: HttpsBody? = null,
    /** One more header that is not a secret, such as IGDB's Client-ID; checked before anything is sent. */
    val header: Pair<String, String>? = null,
) {
    override fun toString(): String = "HttpsRequest"
}

/** A request body and its media type; never rendered, since a form body can carry a secret (baseline 1087). */
class HttpsBody(val contentType: String, val bytes: ByteArray) {
    override fun toString(): String = "HttpsBody"
}

/** Why a request was not sent. */
enum class Refusal {
    /** A resolved address is outside the request's network scope. */
    Destination,

    /** The user agent was not one printable line. */
    UserAgent,

    /** A body, its media type or the extra header was not safe to send (baseline 1087). */
    Body,
}

/** How a sent or attempted request failed. */
enum class Failure { Unresolved, Connect, Tls, Timeout, Protocol, TooLarge, Io }

/** The single outcome of one request; no rendering of it repeats the target, an address or a credential. */
sealed interface HttpsResult {
    /**
     * A final status that is neither a redirect nor a request to slow down, with its whole body within the cap. A
     * success [BoundedHttps.download] streamed has an empty [body]: its bytes went to the sink.
     */
    class Answered internal constructor(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray) :
        HttpsResult {
        /** The first value of the field [name] (lower case), if any. */
        fun header(name: String): String? = headers.firstOrNull { it.first == name }?.second
        override fun toString(): String = "Answered($status, ${body.size} bytes)"
    }

    /**
     * Nothing was sent: this host asked for less earlier and may be asked again at [untilMillis], wall-clock time
     * (baseline 519; INV-28, INV-434).
     */
    data class Paused(val untilMillis: Long) : HttpsResult

    /** 429, 430 or 503: the server asks for less. [retryAfter] is its bounded advice; nothing here retries (INV-28). */
    class Throttled internal constructor(val status: Int, val retryAfter: RetryAfter?, val body: ByteArray) : HttpsResult {
        override fun toString(): String = "Throttled($status, $retryAfter)"
    }

    /**
     * A 3xx, never followed here, so no credential can travel with it (INV-49). [location] is the server's Location
     * value within [HttpWire.location]'s bounds, or null when it is absent, repeated, too long or not visible ASCII; a
     * caller that follows it judges the address itself and sends a new request. It can echo the request's query, so
     * [toString] leaves it out.
     */
    class Redirected internal constructor(val status: Int, val location: String?) : HttpsResult {
        override fun toString(): String = "Redirected($status)"
    }

    /** Nothing was sent: the request broke a rule. [kind] is the refused address's kind for [Refusal.Destination]. */
    data class Refused(val reason: Refusal, val kind: AddressKind? = null) : HttpsResult

    /** Attempted, then failed. [cause] is an exception class name only: messages can carry addresses or URLs. */
    data class Failed(val failure: Failure, val cause: String) : HttpsResult
}

/** An open encrypted byte stream to one server, owned and closed by the request that opened it. */
interface Channel : Closeable {
    /** The server's bytes. */
    val input: InputStream

    /** Bytes to the server. */
    val output: OutputStream

    /** Sets how long one read may wait. */
    fun readTimeout(millis: Int)
}

/** Opens a [Channel] to an address [ProviderDestination] already allowed. Production uses [TlsConnector]. */
fun interface Connector {
    /** A channel to [address] for [target], or an [IOException]. */
    fun open(address: InetAddress, target: HttpsTarget, connectTimeoutMs: Int, readTimeoutMs: Int): Channel
}

/**
 * The shared bounded HTTPS client for provider traffic (IMP-17.02, IMPLEMENTATION-BASELINE-492). One GET per call:
 *
 * - **Destination:** the host is resolved once and every address checked for the request's scope; the socket then goes
 *   to a checked address, never to a second lookup (INV-112).
 * - **Transport:** [TlsConnector]: platform TLS 1.2 or 1.3 only, host name verified explicitly (INV-242, INV-225).
 * - **No redirects, no retries:** a 3xx comes back as [HttpsResult.Redirected] with its bounded Location for the
 *   caller to judge; 429/430/503 as [HttpsResult.Throttled] with bounded Retry-After advice; a failure is never repeated
 *   here (INV-28). Trying the next checked address after a refused connection sends nothing twice: no request byte has
 *   left by then. With [ProviderPauses], a throttled host is not asked again until its pause ends, across restarts:
 *   such a request comes back as [HttpsResult.Paused] with nothing sent (baseline 519, INV-434).
 * - **Bounds:** connect and read timeouts, a total deadline per [BodyRole], the [HttpWire] head limits and body caps;
 *   [download] streams a success's body through the same reader without holding it (baseline 495).
 * - **Credentials:** only a [ScopedCredential] whose origin is exactly the target's is attached; the request bytes are
 *   overwritten once written, and no result rendering, exception or [toString] carries the target or the secret (INV-49,
 *   INV-113).
 *
 * Blocking; call it off the main thread.
 */
class BoundedHttps(
    private val resolver: HostResolver = HostResolver.Platform,
    private val connector: Connector = TlsConnector,
    private val clock: () -> Long = System::nanoTime,
    private val pauses: ProviderPauses? = null,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    /** Sends [request] once and returns its one outcome, its body held in memory. A [BodyRole.Package] is only streamed. */
    fun get(request: HttpsRequest): HttpsResult {
        require(request.role != BodyRole.Package) { "A package is streamed with download, never held in memory" }
        return send(request, null)
    }

    /**
     * Sends [request] once; a 2xx body goes to [sink] in pieces as it arrives, never held whole, and comes back as an
     * [HttpsResult.Answered] with its headers and an empty body. [maxBytes] (at most the role's success cap) is the
     * largest body accepted: a longer one is refused as [Failure.TooLarge], a declared length before any byte is read.
     * [sink] never receives more than [maxBytes] bytes, and receives nothing for any other status. Whatever it received
     * before a failure is not a body, and an [IOException] it throws ends the request as [Failure.Io]; its owner knows why.
     */
    fun download(request: HttpsRequest, maxBytes: Long, sink: (ByteArray, Int) -> Unit): HttpsResult {
        require(maxBytes in 1L..request.role.successCap.toLong()) { "A download's cap is positive and within its role's" }
        return send(request, Stream(maxBytes, sink))
    }

    /** Where a streamed success goes, and its cap. */
    private class Stream(val cap: Long, val sink: (ByteArray, Int) -> Unit)

    private fun send(request: HttpsRequest, stream: Stream?): HttpsResult {
        if (!HttpWire.validAgent(request.userAgent)) return HttpsResult.Refused(Refusal.UserAgent)
        if (!HttpWire.validExtras(request.header, request.body)) return HttpsResult.Refused(Refusal.Body)
        // A host that asked for less is not asked again, not even resolved, until its pause ends (INV-434).
        val host = request.target.bareHost
        pauses?.pausedUntil(host)?.let { return HttpsResult.Paused(it) }
        val deadline = Deadline(clock, clock() + request.role.deadlineMillis * NANOS_PER_MILLI)
        val addresses = when (val destination = ProviderDestination.authorize(request.target.bareHost, request.scope, resolver)) {
            is DestinationResult.Allowed -> destination.addresses
            is DestinationResult.Refused -> return HttpsResult.Refused(Refusal.Destination, destination.kind)
            DestinationResult.Unresolved -> return HttpsResult.Failed(Failure.Unresolved, UnknownHostException::class.java.simpleName)
        }
        return try {
            val channel = open(request.target, addresses, deadline, request.role.readTimeoutMillis)
            try {
                exchange(request, channel, deadline, stream).also {
                    if (it is HttpsResult.Throttled) pauses?.record(host, it.retryAfter)
                }
            } finally {
                // The answer is already whole: a failing close must not turn it into a failure.
                try { channel.close() } catch (_: IOException) { }
            }
        } catch (failure: IOException) {
            HttpsResult.Failed(kind(failure), failure.javaClass.simpleName)
        }
    }

    private fun open(target: HttpsTarget, addresses: List<InetAddress>, deadline: Deadline, readTimeoutMs: Int): Channel {
        var last: IOException? = null
        for (address in addresses.take(MAX_ATTEMPTS)) {
            val left = deadline.remainingMillis()
            try {
                return connector.open(address, target, minOf(CONNECT_TIMEOUT_MS, left), minOf(readTimeoutMs, left))
            } catch (failure: IOException) {
                // A refused certificate or protocol is final; only an unreachable address is worth trying the next for.
                if (failure is SSLException || failure is DeadlineException) throw failure
                last = failure
            }
        }
        throw last ?: ConnectException("no address")
    }

    private fun exchange(request: HttpsRequest, channel: Channel, deadline: Deadline, stream: Stream?): HttpsResult {
        val credential = request.credential?.headerFor(request.target)
        val bytes = HttpWire.request(request.target, request.userAgent, credential, request.header, request.body)
        try {
            channel.output.write(bytes)
            channel.output.flush()
        } finally {
            bytes.fill(0)
            credential?.fill(0)
        }
        val input = WireInput(channel.input, deadline, request.role.readTimeoutMillis, channel::readTimeout)
        val head = HttpWire.readHead(input)
        val role = request.role
        return when {
            head.status in REDIRECTS -> HttpsResult.Redirected(head.status, HttpWire.location(head))
            head.status in THROTTLES -> HttpsResult.Throttled(head.status,
                head.values("retry-after").singleOrNull()?.let { RetryAfter.parse(it, wallClock()) },
                HttpWire.readBody(input, head, role.errorCap))
            head.status in SUCCESS && stream != null -> {
                HttpWire.streamBody(input, head, stream.cap, stream.sink)
                HttpsResult.Answered(head.status, head.headers, ByteArray(0))
            }
            else -> HttpsResult.Answered(head.status, head.headers,
                HttpWire.readBody(input, head, if (head.status in SUCCESS) role.successCap else role.errorCap))
        }
    }

    private fun kind(failure: IOException): Failure = when (failure) {
        is BodyTooLargeException -> Failure.TooLarge
        is HttpProtocolException -> Failure.Protocol
        is DeadlineException, is InterruptedIOException -> Failure.Timeout
        is SSLException -> Failure.Tls
        is ConnectException, is NoRouteToHostException -> Failure.Connect
        is UnknownHostException -> Failure.Unresolved
        else -> Failure.Io
    }

    /** The fixed bounds every request shares. */
    companion object {
        /** How long one connection attempt may take. */
        const val CONNECT_TIMEOUT_MS = 20_000

        /** How long one read may wait for a byte, for every role but [BodyRole.Pairing]. */
        const val READ_TIMEOUT_MS = 20_000

        /** At most this many checked addresses are tried for one request. */
        const val MAX_ATTEMPTS = 4
        private const val NANOS_PER_MILLI = 1_000_000L
        private val SUCCESS = 200..299
        private val REDIRECTS = 300..399
        private val THROTTLES = setOf(429, 430, 503)
    }
}
