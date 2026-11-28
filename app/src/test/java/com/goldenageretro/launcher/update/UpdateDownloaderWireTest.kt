/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Channel
import com.goldenageretro.security.http.Connector
import com.goldenageretro.security.http.HostResolver
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * IMPLEMENTATION-BASELINE-495: the downloader on the shared bounded client (INV-394, INV-391, INV-392), over a
 * test-owned in-memory [Connector] standing in for GitHub. No network: each host serves scripted answers and keeps
 * what it was sent, so what is asked, of whom, how often and what is kept can be read back. Every answer maps to the
 * named reason it had before the migration, redirects go only from github.com to GitHub's asset hosts and at most
 * three times, and only an APK of exactly the published size is staged (INV-138).
 */
class UpdateDownloaderWireTest {
    @get:Rule val temporary = TemporaryFolder()

    private val apk = ByteArray(300_000) { (it * 7 % 256).toByte() }
    private val sha = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(apk))
    private val source = ReleaseFeed.Source("fixture-owner", "fixture-launcher")
    private val name = "goldenage-retro-0.2.0.apk"
    private val apkUrl = "https://github.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/$name"
    private val asset = "https://release-assets.githubusercontent.com/github-production-release-asset/1/0f1e?sp=r&sig=a%2Bb&jwt=e.y.z"
    private val api = ReleaseFeed.API_HOST
    private val github = ReleaseFeed.DOWNLOAD_HOST
    private val assets = "release-assets.githubusercontent.com"

    /** GitHub as the downloader sees it: each host serves its queued answers in turn and keeps every request. */
    private class GitHub : Connector {
        private val queued = mutableMapOf<String, ArrayDeque<() -> InputStream>>()
        val requests = mutableListOf<Pair<String, ByteArrayOutputStream>>()
        var refuse: IOException? = null

        fun serve(host: String, vararg answers: String) = answers.forEach { text ->
            serve(host) { ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)) }
        }

        fun serve(host: String, answer: () -> InputStream) {
            queued.getOrPut(host) { ArrayDeque() }.addLast(answer)
        }

        override fun open(address: InetAddress, target: HttpsTarget, connectTimeoutMs: Int, readTimeoutMs: Int): Channel {
            refuse?.let { throw it }
            val answer = queued[target.host]?.removeFirstOrNull() ?: throw ConnectException("no answer queued")
            val sent = ByteArrayOutputStream().also { requests += target.host to it }
            return object : Channel {
                override val input: InputStream = answer()
                override val output: OutputStream = sent
                override fun readTimeout(millis: Int) = Unit
                override fun close() = Unit
            }
        }

        fun hosts(): List<String> = requests.map { it.first }
        fun lines(index: Int): List<String> = requests[index].second.toString(Charsets.ISO_8859_1.name()).split("\r\n")
    }

    private val public = HostResolver { listOf(InetAddress.getByName("140.82.112.3")) }

    private fun directory() = File(temporary.root, "update")
    private fun leftovers() = directory().listFiles()?.map { it.name }.orEmpty()
    private fun downloader(github: GitHub, resolver: HostResolver = public) = UpdateDownloader(directory(), BoundedHttps(resolver, github))

    private fun ok(body: ByteArray, fields: String = "") =
        "HTTP/1.1 200 OK\r\n${fields}Content-Length: ${body.size}\r\n\r\n" + String(body, Charsets.ISO_8859_1)

    private fun status(code: Int, fields: String = "") = "HTTP/1.1 $code Status\r\n${fields}Content-Length: 2\r\n\r\nno"
    private fun redirect(location: String) = "HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\n\r\n"

    private fun feed(): ByteArray = ("""{"tag_name":"v0.2.0+7","draft":false,"prerelease":false,"assets":[{"name":"$name",""" +
        """"browser_download_url":"$apkUrl","size":${apk.size},"state":"uploaded","digest":"sha256:$sha"}]}""").toByteArray()

    private fun release(digestAsset: ReleaseFeed.Asset? = null, apkDigest: String? = sha, url: String = apkUrl) =
        ReleaseFeed.Release("v0.2.0+7", ReleaseFeed.Version(0, 2, 0, 7), ReleaseFeed.Asset(name, url, apk.size.toLong()),
            apkDigest, digestAsset)

    /** Body bytes that stop with a broken connection after [after] of them. */
    private fun dropping(head: String, body: ByteArray, after: Int): () -> InputStream = {
        val start = head.toByteArray(Charsets.ISO_8859_1) + body.copyOf(after)
        object : InputStream() {
            private var at = 0
            override fun read(): Int = if (at < start.size) start[at++].toInt() and 0xff else throw IOException("connection reset")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at >= start.size) throw IOException("connection reset")
                val count = minOf(len, start.size - at)
                start.copyInto(b, off, at, at + count)
                at += count
                return count
            }
        }
    }

    // The release answer.

    @Test fun theReleaseQueryIsOneBoundedGetToTheApiItself() {
        val wire = GitHub().apply { serve(api, ok(feed(), "Content-Type: application/json\r\n")) }
        assertEquals(Fetched.Ok(release()), downloader(wire).latest(source))
        assertEquals(listOf(api), wire.hosts())
        val lines = wire.lines(0)
        assertEquals("GET /repos/fixture-owner/fixture-launcher/releases/latest HTTP/1.1", lines[0])
        assertTrue(lines.contains("Host: api.github.com"))
        assertTrue(lines.contains("User-Agent: GoldenageRetro/${BuildConfig.VERSION_NAME}"))
        assertTrue("GitHub's API serves */* as its default media type", lines.contains("Accept: */*"))
        assertFalse("nothing to authenticate", lines.any { it.startsWith("Authorization", ignoreCase = true) })
    }

    @Test fun eachReleaseAnswerKeepsItsNamedReason() {
        val cases = listOf(
            status(404) to UpdateFailure.NO_RELEASE,
            status(403, "X-RateLimit-Remaining: 0\r\n") to UpdateFailure.RATE_LIMITED,
            status(403, "Retry-After: 60\r\n") to UpdateFailure.RATE_LIMITED,
            status(429) to UpdateFailure.RATE_LIMITED,
            status(403) to UpdateFailure.SERVICE,
            status(403, "X-RateLimit-Remaining: 12\r\n") to UpdateFailure.SERVICE,
            status(503) to UpdateFailure.SERVICE,
            status(500) to UpdateFailure.SERVICE,
            status(204) to UpdateFailure.SERVICE,
            redirect("https://api.github.com/repositories/1/releases/latest") to UpdateFailure.SOURCE_MOVED,
            "HTTP/1.1 200 OK\r\nContent-Length: ${ReleaseFeed.MAX_BYTES + 1}\r\n\r\n" to UpdateFailure.FEED_UNREADABLE,
            "HTTP/1.1 200 OK\nContent-Length: 2\n\n{}" to UpdateFailure.FEED_UNREADABLE,
            ok("not json".toByteArray()) to UpdateFailure.FEED_UNREADABLE,
            ok("""{"tag_name":"v0.2.0+7"}""".toByteArray()) to UpdateFailure.NO_RELEASE,
            ok(feed(), "Content-Encoding: gzip\r\n") to UpdateFailure.FEED_UNREADABLE,
        )
        for ((answer, reason) in cases) {
            val wire = GitHub().apply { serve(api, answer) }
            assertEquals(answer.lineSequence().first(), Fetched.Failed(reason), downloader(wire).latest(source))
            assertEquals("asked once, never retried or followed", listOf(api), wire.hosts())
        }
    }

    @Test fun aReleaseQueryThatCannotReachGitHubIsOffline() {
        for (failure in listOf(ConnectException("refused"), SSLHandshakeException("certificate for another host"))) {
            val wire = GitHub().apply { refuse = failure }
            assertEquals(Fetched.Failed(UpdateFailure.OFFLINE), downloader(wire).latest(source))
        }
        val nowhere = GitHub()
        assertEquals(Fetched.Failed(UpdateFailure.OFFLINE),
            downloader(nowhere, HostResolver { throw UnknownHostException("api.github.com") }).latest(source))
        // A DNS answer inside the network (a blocking resolver, or rebinding) is never connected to (INV-391).
        val inside = GitHub().apply { serve(api, ok(feed())) }
        assertEquals(Fetched.Failed(UpdateFailure.OFFLINE),
            downloader(inside, HostResolver { listOf(InetAddress.getByName("10.0.0.1")) }).latest(source))
        assertEquals(emptyList<String>(), inside.hosts())
    }

    // The APK.

    @Test fun aDownloadFollowsGitHubToItsAssetHostAndStagesExactly() {
        val wire = GitHub().apply {
            serve(github, redirect(asset))
            serve(assets, ok(apk))
        }
        val heard = mutableListOf<Long>()
        val staged = (downloader(wire).download(release()) { heard += it } as Fetched.Ok).value
        assertArrayEquals(apk, staged.file.readBytes())
        assertEquals(StagedApk(apk.size.toLong(), sha), staged.apk)
        assertEquals(apk.size.toLong(), heard.last())
        assertEquals("progress only grows", heard.sorted(), heard)
        assertEquals(listOf(github, assets), wire.hosts())
        assertEquals("GET /fixture-owner/fixture-launcher/releases/download/v0.2.0+7/$name HTTP/1.1", wire.lines(0)[0])
        assertEquals("GET /github-production-release-asset/1/0f1e?sp=r&sig=a%2Bb&jwt=e.y.z HTTP/1.1", wire.lines(1)[0])
        assertTrue(wire.lines(1).contains("Host: $assets"))
        assertEquals(listOf(UpdateStaging.CANDIDATE), leftovers())
    }

    @Test fun redirectsGoOnlyToGitHubsAssetHosts() {
        val refused = listOf("https://evil.example/a.apk", "http://$assets/a", "https://github.com/fixture-owner/other.apk",
            "/relative/a.apk", "https://$assets:8443/a", "https://user@$assets/a", "https://$assets.evil.example/a",
            "https://$assets/a#fragment", "https://$assets/" + "a".repeat(2_048))
        for (location in refused) {
            val wire = GitHub().apply {
                serve(github, redirect(location))
                serve("evil.example", ok(apk))
                serve(assets, ok(apk))
            }
            assertEquals(location, Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader(wire).download(release()) {})
            assertEquals(location, listOf(github), wire.hosts())
            assertEquals(location, emptyList<String>(), leftovers())
        }
        val silent = GitHub().apply { serve(github, "HTTP/1.1 302 Found\r\nContent-Length: 0\r\n\r\n") }
        assertEquals(Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader(silent).download(release()) {})
    }

    @Test fun atMostThreeRedirectsAreFollowed() {
        val endless = GitHub().apply {
            serve(github, redirect(asset))
            serve(assets, redirect(asset), redirect(asset), redirect(asset), ok(apk))
        }
        assertEquals(Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader(endless).download(release()) {})
        assertEquals(listOf(github, assets, assets, assets), endless.hosts())
        assertEquals(emptyList<String>(), leftovers())
        val three = GitHub().apply {
            serve(github, redirect(asset))
            serve(assets, redirect(asset), redirect(asset), ok(apk))
        }
        assertTrue(downloader(three).download(release()) {} is Fetched.Ok)
    }

    @Test fun onlyAnApkOfExactlyThePublishedSizeIsKept() {
        val head = "HTTP/1.1 200 OK\r\nContent-Length: ${apk.size}\r\n\r\n"
        val cases = listOf<Pair<() -> InputStream, UpdateFailure>>(
            text("HTTP/1.1 200 OK\r\nContent-Length: ${apk.size + 1}\r\n\r\n" + String(apk + 1, Charsets.ISO_8859_1)) to UpdateFailure.TOO_LARGE,
            text("HTTP/1.1 200 OK\r\n\r\n" + String(apk + ByteArray(50_000), Charsets.ISO_8859_1)) to UpdateFailure.TOO_LARGE,
            text("HTTP/1.1 200 OK\r\nContent-Length: ${apk.size - 1}\r\n\r\n" + String(apk.copyOf(apk.size - 1), Charsets.ISO_8859_1))
                to UpdateFailure.INCOMPLETE,
            text("HTTP/1.1 200 OK\r\n\r\n" + String(apk.copyOf(apk.size - 1), Charsets.ISO_8859_1)) to UpdateFailure.INCOMPLETE,
            text(head + String(apk.copyOf(70_000), Charsets.ISO_8859_1)) to UpdateFailure.INCOMPLETE,
            dropping(head, apk, 70_000) to UpdateFailure.INTERRUPTED,
            dropping("HTTP/1.1 200 OK\r\n", ByteArray(0), 0) to UpdateFailure.OFFLINE,
            text(status(404)) to UpdateFailure.DOWNLOAD_REFUSED,
            text(status(403)) to UpdateFailure.DOWNLOAD_REFUSED,
            text(status(429)) to UpdateFailure.DOWNLOAD_REFUSED,
            text(status(206)) to UpdateFailure.DOWNLOAD_REFUSED,
        )
        for ((answer, reason) in cases) {
            val wire = GitHub().apply {
                serve(github, redirect(asset))
                serve(assets, answer)
            }
            assertEquals(reason.name, Fetched.Failed(reason), downloader(wire).download(release()) {})
            assertEquals(reason.name, listOf(github, assets), wire.hosts())
            assertEquals(reason.name, emptyList<String>(), leftovers())
        }
        // The client's cap is the published size: a longer declared length is refused before one byte is staged.
        val declared = GitHub().apply {
            serve(github, redirect(asset))
            serve(assets, ok(apk + 1))
        }
        val heard = mutableListOf<Long>()
        assertEquals(Fetched.Failed(UpdateFailure.TOO_LARGE), downloader(declared).download(release()) { heard += it })
        assertEquals("nothing reached staging", emptyList<Long>(), heard)
    }

    @Test fun storageThatCannotBeWrittenIsRefusedBeforeAnyConnection() {
        directory().writeBytes(ByteArray(1))
        val wire = GitHub().apply { serve(github, redirect(asset)) }
        assertEquals(Fetched.Failed(UpdateFailure.STORAGE), downloader(wire).download(release()) {})
        assertEquals(emptyList<String>(), wire.hosts())
    }

    // The digest file.

    @Test fun theDigestFileFollowsTheSameRules() {
        val digestUrl = "$apkUrl.sha256"
        val digestAsset = ReleaseFeed.Asset("$name.sha256", digestUrl, 90)
        val line = "$sha  $name\n".toByteArray()
        val good = GitHub().apply {
            serve(github, redirect(asset))
            serve(assets, ok(line))
        }
        assertEquals(Fetched.Ok(sha), downloader(good).digest(release(digestAsset)))
        assertEquals(listOf(github, assets), good.hosts())
        val cases = listOf(
            redirect("https://evil.example/x.sha256") to UpdateFailure.REDIRECT_REFUSED,
            "HTTP/1.1 200 OK\r\nContent-Length: ${ReleaseFeed.MAX_DIGEST_FILE + 1}\r\n\r\n" to UpdateFailure.FEED_UNREADABLE,
            "HTTP/1.1 200 OK\r\nContent-Length: 90\r\n\r\n$sha" to UpdateFailure.FEED_UNREADABLE,
            ok("not a digest\n".toByteArray()) to UpdateFailure.FEED_UNREADABLE,
            status(404) to UpdateFailure.DOWNLOAD_REFUSED,
        )
        for ((answer, reason) in cases) {
            val wire = GitHub().apply { serve(github, answer) }
            assertEquals(answer.lineSequence().first(), Fetched.Failed(reason), downloader(wire).digest(release(digestAsset)))
        }
        val disagreeing = GitHub().apply { serve(github, ok("${"0".repeat(64)}  $name\n".toByteArray())) }
        assertEquals(Fetched.Failed(UpdateFailure.FEED_UNREADABLE), downloader(disagreeing).digest(release(digestAsset)))
        val fieldOnly = GitHub()
        assertEquals(Fetched.Ok(sha), downloader(fieldOnly).digest(release()))
        assertEquals("GitHub's own digest field needs no request", emptyList<String>(), fieldOnly.hosts())
    }

    // Addresses this feature may never open.

    @Test fun aReleasePointingElsewhereIsRefusedWithoutAConnection() {
        val foreign = release(ReleaseFeed.Asset("a.apk.sha256", "http://github.com/o/r/releases/download/v0.2.0+7/a.apk.sha256", 90),
            url = "https://evil.example/a.apk")
        val wire = GitHub().apply { serve("evil.example", ok(apk)) }
        assertEquals(Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader(wire).download(foreign) {})
        assertEquals(Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader(wire).digest(foreign))
        assertEquals(emptyList<String>(), wire.hosts())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun onlyHttpsToGitHubHostsIsEverATarget() {
        for (url in listOf("http://github.com/o/r/releases/download/v0.2.0+7/a.apk", "https://evil.example/a.apk",
            "https://github.com.evil.example/a.apk", "https://user@github.com/a.apk", "https://github.com:8443/a.apk",
            "https://GITHUB.com/a.apk", "https://github.com./a.apk", "https://github.com/a\\b.apk", "https://github.com/a b.apk",
            "not a url", "")) {
            assertNull(url, UpdateDownloader.target(url))
        }
        for (url in listOf(apkUrl, "https://github.com:443/o/r/releases/download/v1/a.apk", asset,
            "https://objects.githubusercontent.com/x?y=1", "https://api.github.com/repos/o/r/releases/latest")) {
            assertNotNull(url, UpdateDownloader.target(url))
        }
    }

    private fun text(answer: String): () -> InputStream = { ByteArrayInputStream(answer.toByteArray(Charsets.ISO_8859_1)) }
}
