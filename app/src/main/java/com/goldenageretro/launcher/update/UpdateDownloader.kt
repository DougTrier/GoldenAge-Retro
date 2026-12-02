/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Context
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import java.io.ByteArrayOutputStream
import java.io.File

/** One network answer: the value, or the named reason it is not there. */
internal sealed interface Fetched<out T> {
    data class Ok<T>(val value: T) : Fetched<T>
    data class Failed(val reason: UpdateFailure) : Fetched<Nothing>
}

/**
 * The network half of Check for updates (IMP-17.04, IMPLEMENTATION-BASELINE-495). Blocking; call it off the main
 * thread. Availability also supports owner-requested foreground notices; APK and digest requests require an explicit
 * choice (INV-138).
 *
 * Every request goes through the shared [BoundedHttps] client (INV-394): platform TLS 1.2+ with the host name verified
 * explicitly (INV-242), each resolved address checked to be public (INV-391), and one strict bounded reader (INV-392).
 * The client never follows a redirect; this class does, only for a download and at most [MAX_HOPS] times, each only from
 * github.com to GitHub's asset hosts ([ReleaseFeed.redirectTarget]). The release answer must come from api.github.com
 * itself. The APK is streamed into [UpdateStaging], never held in memory, and kept only when it is exactly the
 * published size; no failure is retried here.
 */
internal class UpdateDownloader(private val directory: File, private val https: BoundedHttps = BoundedHttps()) {
    /** The newest release [source] has published. */
    fun latest(source: ReleaseFeed.Source): Fetched<ReleaseFeed.Release> {
        val target = target(source.url) ?: return Fetched.Failed(UpdateFailure.NOT_THIS_SOURCE)
        val body = ByteArrayOutputStream()
        val result = https.download(request(target, BodyRole.Api), ReleaseFeed.MAX_BYTES.toLong()) { bytes, count ->
            body.write(bytes, 0, count)
        }
        return when (result) {
            is HttpsResult.Answered -> when {
                result.status == OK -> when (val read = ReleaseFeed.read(body.toByteArray(), source)) {
                    is ReleaseFeed.Read.Ok -> Fetched.Ok(read.release)
                    is ReleaseFeed.Read.Refused -> Fetched.Failed(UpdateFailure.of(read.reason))
                }
                result.status == NOT_FOUND -> Fetched.Failed(UpdateFailure.NO_RELEASE)
                // GitHub's primary and secondary limits answer 403 with these headers (its REST rate-limit docs).
                result.status == FORBIDDEN && (result.header("x-ratelimit-remaining") == "0" || result.header("retry-after") != null) ->
                    Fetched.Failed(UpdateFailure.RATE_LIMITED)
                else -> Fetched.Failed(UpdateFailure.SERVICE)
            }
            is HttpsResult.Throttled ->
                Fetched.Failed(if (result.status == TOO_MANY_REQUESTS) UpdateFailure.RATE_LIMITED else UpdateFailure.SERVICE)
            // GitHub asked for less earlier and its pause has not ended: nothing was sent (INV-434).
            is HttpsResult.Paused -> Fetched.Failed(UpdateFailure.RATE_LIMITED)
            // The API itself never moves: a redirect means the configured source is no longer the one this build trusts.
            is HttpsResult.Redirected -> Fetched.Failed(UpdateFailure.SOURCE_MOVED)
            is HttpsResult.Refused -> Fetched.Failed(UpdateFailure.OFFLINE)
            is HttpsResult.Failed -> Fetched.Failed(when (result.failure) {
                Failure.TooLarge, Failure.Protocol -> UpdateFailure.FEED_UNREADABLE
                else -> UpdateFailure.OFFLINE
            })
        }
    }

    /**
     * The SHA-256 the release publishes for its APK: GitHub's digest field, the `.sha256` asset, or both, which must
     * then agree.
     */
    fun digest(release: ReleaseFeed.Release): Fetched<String> {
        val asset = release.digestAsset ?: return release.apkDigest?.let { Fetched.Ok(it) } ?: Fetched.Failed(UpdateFailure.NO_DIGEST)
        val body = ByteArrayOutputStream()
        val fetched = fetch(asset.url, BodyRole.Api, ReleaseFeed.MAX_DIGEST_FILE.toLong(), started = { false }) { bytes, count ->
            body.write(bytes, 0, count)
        }
        if (fetched is Fetched.Failed) {
            // A digest file over its 1 KiB or cut short is unreadable release information, not a failed download.
            return Fetched.Failed(when (fetched.reason) {
                UpdateFailure.TOO_LARGE, UpdateFailure.INCOMPLETE, UpdateFailure.INTERRUPTED -> UpdateFailure.FEED_UNREADABLE
                else -> fetched.reason
            })
        }
        val stated = ReleaseFeed.digestFile(body.toByteArray(), release.apk.name) ?: return Fetched.Failed(UpdateFailure.FEED_UNREADABLE)
        if (release.apkDigest != null && release.apkDigest != stated) return Fetched.Failed(UpdateFailure.FEED_UNREADABLE)
        return Fetched.Ok(stated)
    }

    /** The release's APK, streamed into staging and hashed, or why not. [progress] hears the bytes received so far. */
    fun download(release: ReleaseFeed.Release, progress: (Long) -> Unit): Fetched<Staging.Staged> {
        // Judged before anything is written: an address this feature may not open leaves nothing behind.
        target(release.apk.url) ?: return Fetched.Failed(UpdateFailure.REDIRECT_REFUSED)
        val writer = when (val opened = UpdateStaging.open(release.apk.size, ReleaseFeed.MAX_APK_BYTES, directory, progress)) {
            is Opened.Failed -> return Fetched.Failed(UpdateFailure.of(opened.reason))
            is Opened.Writing -> opened.writer
        }
        writer.use {
            val fetched = fetch(release.apk.url, BodyRole.Package, release.apk.size, started = { writer.received > 0 }, writer::write)
            // The writer's own reason (storage, or more than published) comes first: it is why the bytes stopped.
            writer.failure?.let { return Fetched.Failed(UpdateFailure.of(it)) }
            if (fetched is Fetched.Failed) return fetched
            return when (val staged = writer.finish()) {
                is Staging.Staged -> Fetched.Ok(staged)
                is Staging.Failed -> Fetched.Failed(UpdateFailure.of(staged.reason))
            }
        }
    }

    /** Leftover files from an earlier session, removed before anything new is staged. */
    fun clear() {
        UpdateStaging.clear(directory)
    }

    /**
     * GETs [start] (an asset address on github.com) and follows at most [MAX_HOPS] redirects, each only to an asset
     * host, streaming the first 200 answer's body, at most [cap] bytes, to [sink]. [started] says whether any body byte
     * had arrived, which makes a broken connection an interruption rather than an unreachable server.
     */
    private fun fetch(start: String, role: BodyRole, cap: Long, started: () -> Boolean,
        sink: (ByteArray, Int) -> Unit): Fetched<Unit> {
        var url = start
        repeat(MAX_HOPS + 1) {
            val target = target(url) ?: return Fetched.Failed(UpdateFailure.REDIRECT_REFUSED)
            when (val result = https.download(request(target, role), cap, sink)) {
                is HttpsResult.Redirected -> url = ReleaseFeed.redirectTarget(result.location)
                    ?: return Fetched.Failed(UpdateFailure.REDIRECT_REFUSED)
                is HttpsResult.Answered ->
                    return if (result.status == OK) Fetched.Ok(Unit) else Fetched.Failed(UpdateFailure.DOWNLOAD_REFUSED)
                is HttpsResult.Throttled -> return Fetched.Failed(UpdateFailure.DOWNLOAD_REFUSED)
                is HttpsResult.Paused -> return Fetched.Failed(UpdateFailure.RATE_LIMITED)
                is HttpsResult.Refused -> return Fetched.Failed(UpdateFailure.OFFLINE)
                is HttpsResult.Failed -> return Fetched.Failed(when (result.failure) {
                    Failure.TooLarge -> UpdateFailure.TOO_LARGE
                    // A framing failure in the body: the bytes stopped before the declared end.
                    Failure.Protocol -> UpdateFailure.of(StagingFailure.INCOMPLETE)
                    Failure.Io, Failure.Timeout ->
                        if (started()) UpdateFailure.of(StagingFailure.INTERRUPTED) else UpdateFailure.OFFLINE
                    Failure.Unresolved, Failure.Connect, Failure.Tls -> UpdateFailure.OFFLINE
                })
            }
        }
        return Fetched.Failed(UpdateFailure.REDIRECT_REFUSED)
    }

    private fun request(target: HttpsTarget, role: BodyRole) = HttpsRequest(target, role, USER_AGENT)

    companion object {
        private const val MAX_HOPS = 3
        private const val HTTPS_PORT = 443
        private const val OK = 200
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private const val TOO_MANY_REQUESTS = 429
        private val USER_AGENT = "GoldenageRetro/${BuildConfig.VERSION_NAME}"

        /** Where downloads are staged: the app's own no-backup directory, never shared or backed-up storage. */
        fun directory(context: Context): File = File(context.noBackupFilesDir, "update")

        /**
         * [url] as a request target, or null when this feature may never open it: anything but HTTPS to GitHub's API,
         * download or asset hosts on the default port ([ReleaseFeed.reachable]), or an address the shared client's strict
         * parser refuses. The host is judged again as the client parsed it, so what is checked is what is connected to.
         */
        fun target(url: String): HttpsTarget? {
            if (!ReleaseFeed.reachable(url)) return null
            return HttpsTarget.parse(url)?.takeIf { it.port == HTTPS_PORT && ReleaseFeed.reachableHost(it.host) }
        }
    }
}
