/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.LookCredits897
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.appearance.ThemePictureRestores
import com.goldenageretro.launcher.appearance.ThemeViewPixels
import com.goldenageretro.launcher.appearance.ThemeViewRegistry
import com.goldenageretro.launcher.appearance.ThemeViewRequest
import com.goldenageretro.launcher.appearance.ThemeViewSource
import com.goldenageretro.launcher.appearance.ThemeViewTag
import com.goldenageretro.launcher.appearance.ThemeWorkspaceCommand
import com.goldenageretro.launcher.appearance.ThemeContextHost
import com.goldenageretro.launcher.appearance.ThemeContextRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit proof-only owner: every journal lives in this test's new cache folder. */
@RunWith(AndroidJUnit4::class)
class ThemeWorkspaceEditorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "theme-workspace-test-" + UUID.randomUUID())
    private val file = File(root, "owner/appearance.json")

    @Before fun ownedOwner() {
        check(context.packageName in setOf(
            "com.goldenageretro.launcher.proof", "com.goldenageretro.launcher.themeproof"))
        file.parentFile!!.mkdirs()
        file.writeText(JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
        Appearance.load(file)
    }

    @After fun restoreOwner() { Appearance.load(context); root.deleteRecursively() }

    private fun wire(response: Response): String = ByteArrayOutputStream().also(response::write).toString("UTF-8")
    private fun status(wire: String) = wire.substringAfter(' ').take(3).toInt()
    private fun body(wire: String) = JSONObject(wire.substringAfter("\r\n\r\n"))
    private fun request(session: ThemeColorSession, method: String, data: JSONObject? = null): String =
        wire(session.route("synthetic-workspace-peer", Request(method, "/theme/workspace", "", emptyMap(),
            data?.toString()?.toByteArray() ?: byteArrayOf()), "synthetic-device"))
    private fun session() = ThemeColorSession(context).also { it.claim("synthetic-workspace-peer") }

    private fun contextRequest(session: ThemeColorSession, command: JSONObject? = null): String =
        wire(session.route("synthetic-workspace-peer", Request(if (command == null) "GET" else "POST",
            "/theme/navigation", "", emptyMap(), command?.toString()?.toByteArray() ?: byteArrayOf()),
            "synthetic-device"))

    @Test fun aStaleRootLeaseCannotRevokeANewerRegistrationOfTheSameNativeHost() {
        val registry = ThemeContextRegistry()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val host = ThemeContextHost(scope, { true }) { }
        val first = registry.register(host)
        val firstRoot = checkNotNull(registry.registrations.value)
        val second = registry.register(host)
        val secondRoot = checkNotNull(registry.registrations.value)
        try {
            assertTrue(firstRoot !== secondRoot)
            first.close()
            assertTrue(registry.owns(host))
            assertTrue(registry.owns(secondRoot))
            assertTrue(!registry.registered(firstRoot))
        } finally { second.close(); scope.cancel() }
        assertEquals(null, registry.current())
        assertEquals(null, registry.registrations.value)
    }

    @Test fun typedContextNavigationPreservesThemeAndRejectsStaleOrGeneralActions() {
        val before = file.readBytes()
        val registry = ThemeContextRegistry()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val host = ThemeContextHost(scope, { true }) {
            assertEquals(android.os.Looper.getMainLooper(), android.os.Looper.myLooper()); calls.incrementAndGet()
        }
        val lease = registry.register(host)
        val session = ThemeColorSession(context, contexts = registry).also { it.claim("synthetic-workspace-peer") }
        try {
            val first = body(contextRequest(session))
            val command = JSONObject(first.toString()).put("context", "library")
            assertEquals(200, status(contextRequest(session, command)))
            val selected = body(contextRequest(session))
            assertEquals("library", selected.getString("context"))
            assertEquals(1L, selected.getLong("turn"))
            assertEquals(409, status(contextRequest(session, command.put("context", "controls"))))
            for (action in listOf("play", "apps", "settings", "../appearance", "KEYCODE_ENTER")) {
                assertEquals(422, status(contextRequest(session,
                    JSONObject(selected.toString()).put("context", action))))
            }
            assertEquals(422, status(contextRequest(session, JSONObject(selected.toString()).put("key", "play"))))
            assertEquals(422, status(contextRequest(session, JSONObject(selected.toString()).put("turn", 1.5))))
            assertEquals(422, status(contextRequest(session, JSONObject(selected.toString()).put("turn", "1"))))
            assertEquals(409, status(contextRequest(session,
                JSONObject(selected.toString()).put("source", "0".repeat(32)).put("context", "controls"))))
            assertEquals(200, status(contextRequest(session, selected)))
            assertEquals(1, calls.get())
            assertArrayEquals(before, file.readBytes())
        } finally { session.close(); lease.close(); scope.cancel() }
    }

    @Test fun queuedContextSelectionCannotActAfterPeerRootOrVisibilityRetirement() {
        val before = file.readBytes()
        for (retirement in listOf("peer", "stop", "root", "hidden")) {
            val queued = java.util.concurrent.LinkedBlockingQueue<Runnable>()
            val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    queued.add(block)
                }
            }
            val scope = CoroutineScope(dispatcher + SupervisorJob())
            val live = java.util.concurrent.atomic.AtomicBoolean(true)
            val calls = java.util.concurrent.atomic.AtomicInteger()
            val registry = ThemeContextRegistry()
            val host = ThemeContextHost(scope, live::get) { calls.incrementAndGet() }
            val lease = registry.register(host)
            val session = ThemeColorSession(context, contexts = registry).also { it.claim("synthetic-workspace-peer") }
            val worker = Executors.newSingleThreadExecutor()
            try {
                val command = body(contextRequest(session)).put("context", "library")
                val pending = worker.submit<String> { contextRequest(session, command) }
                val dispatch = checkNotNull(queued.poll(2, TimeUnit.SECONDS))
                when (retirement) {
                    "peer" -> session.claim("replacement-peer")
                    "stop" -> session.close()
                    "root" -> lease.close()
                    "hidden" -> live.set(false)
                    else -> error("Unknown retirement fixture")
                }
                dispatch.run()
                val reply = status(pending.get(3, TimeUnit.SECONDS))
                assertEquals(retirement, if (retirement in setOf("peer", "stop")) 403 else 409, reply)
                assertEquals("Retired $retirement request navigated the native root", 0, calls.get())
                assertArrayEquals(before, file.readBytes())
            } finally { session.close(); lease.close(); scope.cancel(); worker.shutdownNow() }
        }
    }

    @Test fun aTimedOutContextRequestCannotRunWhenTheUiQueueLaterContinues() {
        val queued = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queued.add(block) }
        }
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val registry = ThemeContextRegistry()
        val lease = registry.register(ThemeContextHost(scope, { true }) { calls.incrementAndGet() })
        val session = ThemeColorSession(context, contexts = registry).also { it.claim("synthetic-workspace-peer") }
        try {
            val before = file.readBytes()
            val command = body(contextRequest(session)).put("context", "library")
            assertEquals(409, status(contextRequest(session, command)))
            checkNotNull(queued.poll(1, TimeUnit.SECONDS)).run()
            assertEquals(0, calls.get())
            assertEquals("controls", body(contextRequest(session)).getString("context"))
            assertArrayEquals(before, file.readBytes())
        } finally { session.close(); lease.close(); scope.cancel() }
    }

    @Test fun peerReplacementCannotOvertakeAnAdmittedSynchronousNativeSelection() {
        val before = file.readBytes()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val replacing = java.util.concurrent.CountDownLatch(1)
        val replaced = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val registry = ThemeContextRegistry()
        val lease = registry.register(ThemeContextHost(scope, { true }) {
            entered.countDown()
            check(release.await(2, TimeUnit.SECONDS))
            calls.incrementAndGet()
        })
        val session = ThemeColorSession(context, contexts = registry).also { it.claim("synthetic-workspace-peer") }
        val workers = Executors.newFixedThreadPool(2)
        try {
            val command = body(contextRequest(session)).put("context", "library")
            val selection = workers.submit<String> { contextRequest(session, command) }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val replacement = workers.submit {
                replacing.countDown(); session.claim("replacement-peer"); replaced.countDown()
            }
            assertTrue(replacing.await(1, TimeUnit.SECONDS))
            assertFalse("Peer replacement overtook an admitted native selection",
                replaced.await(100, TimeUnit.MILLISECONDS))
            release.countDown()
            replacement.get(2, TimeUnit.SECONDS)
            assertTrue(status(selection.get(2, TimeUnit.SECONDS)) in setOf(200, 403))
            assertEquals(1, calls.get())
            assertArrayEquals(before, file.readBytes())
        } finally { release.countDown(); session.close(); lease.close(); scope.cancel(); workers.shutdownNow() }
    }

    private fun pictureRequest(session: ThemeColorSession, path: String, json: JSONObject,
        method: String = "POST"): String = wire(session.route("synthetic-workspace-peer",
        Request(method, path, "", emptyMap(), json.toString().toByteArray()), "synthetic-device"))

    private fun uploadPlan(n: Int, bytes: ByteArray, key: String = "backdrop.MAIN"): ThemePicturePlan =
        ThemePicturePlan(n.toString(16).padStart(32, '0'),
            checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision,
            key, bytes.size.toLong(), AppearancePictures.sha256(bytes))

    private fun uploadChunk(session: ThemeColorSession, plan: ThemePicturePlan, bytes: ByteArray,
        at: Long = 0): String = wire(session.route("synthetic-workspace-peer",
        Request("PUT", "/theme/picture/chunk", "", mapOf("content-type" to "application/octet-stream",
            "x-goldenage-upload" to plan.id, "x-goldenage-offset" to at.toString(),
            "x-goldenage-sha256" to AppearancePictures.sha256(bytes)), bytes), "synthetic-device"))

    private fun fixturePng(color: Int, width: Int = 20, transparent: Boolean = false): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(width, width / 2, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(if (transparent) android.graphics.Color.TRANSPARENT else color)
            if (transparent) android.graphics.Canvas(bitmap).drawRect(width * .2f, width * .1f,
                width * .8f, width * .4f, android.graphics.Paint().apply { this.color = color })
            return ByteArrayOutputStream().also {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray()
        } finally { bitmap.recycle() }
    }

    @Test fun chunkStagingIsBoundedIdempotentAndCannotAliasAnotherSpool() {
        val data = ByteArray(ThemePictureStaging.MAX_CHUNK + 13) { (it % 251).toByte() }
        val plan = uploadPlan(700, data)
        val directory = File(root, "owned-spool")
        val spool = ThemePictureStaging(directory)
        val other = ThemePictureStaging(directory)
        try {
            assertEquals(null, ThemePicturePlan.read(plan.json().put("size", AppearancePictures.MAX_FILE + 1)))
            assertEquals("ready", spool.begin(plan).status)
            assertEquals("notStaged", other.begin(plan).status)
            other.close()
            val first = data.copyOfRange(0, ThemePictureStaging.MAX_CHUNK)
            val sha = AppearancePictures.sha256(first)
            assertEquals("conflict", spool.append(plan.id, 1, sha, first).status)
            assertEquals("refused", spool.append(plan.id, 0, "0".repeat(64), first).status)
            assertEquals(first.size.toLong(), spool.append(plan.id, 0, sha, first).offset)
            assertEquals(first.size.toLong(), spool.append(plan.id, 0, sha, first).offset)
            assertEquals("conflict", spool.begin(plan.copy(id = "f".repeat(32))).status)
            val tail = data.copyOfRange(first.size, data.size)
            assertEquals("ready", spool.append(plan.id, first.size.toLong(), AppearancePictures.sha256(tail), tail).status)
            assertArrayEquals(data, spool.bytes(plan.id))
            assertFalse(spool.cancel("0".repeat(32)))
            assertArrayEquals(data, spool.bytes(plan.id))
            assertTrue(spool.cancel(plan.id))
            val target = File(root, "untouched-owned-neighbor").apply { writeText("preserve") }
            android.system.Os.symlink(target.path, File(directory, "picture.part").path)
            assertEquals("notStaged", spool.begin(plan).status)
            assertEquals("preserve", target.readText())
            assertTrue(java.nio.file.Files.isSymbolicLink(File(directory, "picture.part").toPath()))
        } finally { spool.close(); other.close() }
    }

    @Test fun uploadedPictureSavesOnceKeepsItsSourceAndOffersRestoreAndExplicitDefault() {
        AppearancePictures.testRoot = File(root, "owned-pictures")
        val session = session()
        try {
            val looksBefore = body(request(session, "GET")).getJSONObject("looks").toString()
            val first = fixturePng(android.graphics.Color.RED)
            val original = checkNotNull(AppearancePictures.store(context, first).first)
            assertTrue(Appearance.commit(Look(mapOf("future.optional" to "kept"), mapOf(ScreenScope.MAIN to original),
                LookCredits897("Synthetic author", "Synthetic source credit"))))
            val bytes = fixturePng(android.graphics.Color.CYAN, transparent = true)
            val source = File(root, "owned-source.png").apply { writeBytes(bytes) }
            val plan = uploadPlan(701, bytes)
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", plan.json())))
            assertEquals(200, status(uploadChunk(session, plan, source.readBytes())))
            assertEquals(original, Appearance.shown.value.backdrops[ScreenScope.MAIN])
            val identity = JSONObject().put("id", plan.id)
            val saved = pictureRequest(session, "/theme/picture/finish", identity)
            assertEquals(200, status(saved))
            assertEquals(looksBefore, body(saved).getJSONObject("looks").toString())
            val revision = body(saved).getLong("revision")
            val replay = body(pictureRequest(session, "/theme/picture/finish", identity))
            assertTrue(replay.getBoolean("replayed"))
            assertEquals(looksBefore, replay.getJSONObject("looks").toString())
            assertEquals(revision, JSONObject(file.readText()).getLong("revision"))
            assertArrayEquals(bytes, source.readBytes())
            assertTrue(source.delete())
            assertArrayEquals(bytes, AppearancePictures.original(context, checkNotNull(Appearance.shown.value.backdrops[ScreenScope.MAIN])))
            assertTrue(Appearance.set("font.body", "selawik:600"))
            val restore = command(702, revision + 1, "backdrop.MAIN", plan.id, "restore")
            assertEquals(200, status(request(session, "POST", restore)))
            assertEquals(original, Appearance.shown.value.backdrops[ScreenScope.MAIN])
            assertEquals("selawik:600", Appearance.shown.value.overrides["font.body"])
            assertEquals("kept", Appearance.shown.value.overrides["future.optional"])
            assertArrayEquals(first, AppearancePictures.original(context, original))
            val default = command(703, revision + 2, "backdrop.MAIN", null, "pictureDefault")
            assertEquals(200, status(request(session, "POST", default)))
            assertFalse(Appearance.shown.value.backdrops.containsKey(ScreenScope.MAIN))
            assertEquals("selawik:600", Appearance.shown.value.overrides["font.body"])
        } finally { session.close(); AppearancePictures.testRoot = null }
        browserPictureBridgeIfRequested(context, root)
    }

    @Test fun cancelledRetiredStaleAndFailedUploadsCannotOverwriteTheSavedTarget() {
        AppearancePictures.testRoot = File(root, "owned-pictures")
        val session = session()
        try {
            val bytes = fixturePng(android.graphics.Color.GREEN)
            val plan = uploadPlan(704, bytes)
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", plan.json())))
            assertEquals(200, status(uploadChunk(session, plan, bytes)))
            assertTrue(Appearance.set("metric.cornerDp", "12"))
            assertEquals(409, status(pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", plan.id))))
            assertTrue(Appearance.shown.value.backdrops.isEmpty())
            assertEquals(200, status(pictureRequest(session, "/theme/picture/cancel", JSONObject().put("id", plan.id))))
            val next = uploadPlan(705, bytes)
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", next.json())))
            assertEquals(200, status(uploadChunk(session, next, bytes)))
            val before = file.readBytes()
            val folder = checkNotNull(file.parentFile); val held = File(root, "held-upload-owner")
            assertTrue(folder.renameTo(held)); folder.writeText("owned publication refusal")
            try {
                assertEquals(503, status(pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", next.id))))
                assertTrue(Appearance.shown.value.backdrops.isEmpty())
            } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
            assertArrayEquals(before, file.readBytes())
            assertEquals(200, status(pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", next.id))))
            val saved = Appearance.shown.value
            val pending = uploadPlan(706, fixturePng(android.graphics.Color.BLUE))
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", pending.json())))
            session.claim("replacement-synthetic-peer")
            assertEquals(403, status(pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", pending.id))))
            session.close()
            assertEquals(saved, Appearance.shown.value)
        } finally { session.close(); AppearancePictures.testRoot = null }
    }

    @Test fun truncatedAndOversizedPictureHeadersNeverPublishASelection() {
        AppearancePictures.testRoot = File(root, "owned-pictures")
        val session = session()
        try {
            val png = fixturePng(android.graphics.Color.YELLOW)
            val cases = listOf(incompletePng(png) to "NotAPicture", resizedPngHeader(png, 9000, 10) to "TooManyPixels",
                resizedPngHeader(png, 8000, 6000) to "TooManyPixels", "<svg width='20' height='10'/>".toByteArray() to "NotAPicture")
            val before = file.readBytes()
            for ((index, input) in cases.withIndex()) {
                val (bytes, reason) = input
                val plan = uploadPlan(710 + index, bytes)
                assertEquals(200, status(pictureRequest(session, "/theme/picture/start", plan.json())))
                assertEquals(200, status(uploadChunk(session, plan, bytes)))
                val reply = pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", plan.id))
                assertEquals(reason, 422, status(reply)); assertEquals(reason, body(reply).getString("outcome"))
                assertArrayEquals(before, file.readBytes())
                assertTrue(Appearance.shown.value.backdrops.isEmpty())
                assertEquals(200, status(pictureRequest(session, "/theme/picture/cancel", JSONObject().put("id", plan.id))))
            }
        } finally { session.close(); AppearancePictures.testRoot = null }
    }

    private fun incompletePng(png: ByteArray): ByteArray {
        var at = 8
        while (at + 12 <= png.size) {
            val length = java.nio.ByteBuffer.wrap(png, at, 4).int
            if (String(png, at + 4, 4, Charsets.US_ASCII) == "IDAT") return png.copyOf(at + 8 + maxOf(1, length / 2))
            at += length + 12
        }
        error("Generated PNG has no image data")
    }

    private fun resizedPngHeader(png: ByteArray, width: Int, height: Int): ByteArray = png.copyOf().also {
        assertEquals(13, java.nio.ByteBuffer.wrap(it, 8, 4).int)
        java.nio.ByteBuffer.wrap(it, 16, 8).putInt(width).putInt(height)
        val checksum = java.util.zip.CRC32().apply { update(it, 12, 17) }.value
        java.nio.ByteBuffer.wrap(it, 29, 4).putInt(checksum.toInt())
    }

    @Test fun overlayUploadKeepsAlphaAndResolvesTheSameReceiptAfterReconnect() {
        AppearancePictures.testRoot = File(root, "owned-pictures")
        var session = session()
        try {
            val key = com.goldenageretro.launcher.appearance.ThemePictureTargets.keys.first { it.startsWith("overlay.") }
            val bytes = fixturePng(android.graphics.Color.CYAN, 2000, transparent = true)
            val plan = uploadPlan(720, bytes, key)
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", plan.json())))
            assertEquals(200, status(uploadChunk(session, plan, bytes)))
            val saved = pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", plan.id))
            assertEquals(200, status(saved))
            val revision = body(saved).getLong("revision")
            val hash = checkNotNull(Appearance.shown.value.overrides[key])
            val original = checkNotNull(AppearancePictures.original(context, hash))
            val bitmap = checkNotNull(android.graphics.BitmapFactory.decodeByteArray(original, 0, original.size))
            try {
                assertEquals(1600, bitmap.width); assertEquals(800, bitmap.height)
                assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(0, 0)))
                assertEquals(255, android.graphics.Color.alpha(bitmap.getPixel(800, 400)))
            } finally { bitmap.recycle() }
            session.close(); session = session()
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", plan.json())))
            assertEquals(200, status(uploadChunk(session, plan, bytes)))
            val replay = pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", plan.id))
            assertEquals(200, status(replay)); assertTrue(body(replay).getBoolean("replayed"))
            assertEquals(revision, body(replay).getLong("revision"))
            assertEquals(hash, Appearance.shown.value.overrides[key])
            val opaque = fixturePng(android.graphics.Color.RED)
            val rejected = uploadPlan(721, opaque, key)
            assertEquals(200, status(pictureRequest(session, "/theme/picture/start", rejected.json())))
            assertEquals(200, status(uploadChunk(session, rejected, opaque)))
            val result = pictureRequest(session, "/theme/picture/finish", JSONObject().put("id", rejected.id))
            assertEquals(422, status(result)); assertEquals("NoSeeThrough", body(result).getString("outcome"))
            assertEquals(hash, Appearance.shown.value.overrides[key])
        } finally { session.close(); AppearancePictures.testRoot = null }
    }

    @Test fun shortAndFailedSpoolIoIsBoundedAndNeverChangesAppearance() {
        var failWrite = false; var writes = 0
        val io = object : ThemePictureStageIo {
            override fun write(fd: java.io.FileDescriptor, bytes: ByteArray, start: Int, count: Int, offset: Long): Int {
                writes++
                if (failWrite && writes > 1) throw java.io.IOException("owned staged write failure")
                return android.system.Os.pwrite(fd, bytes, start, minOf(count, 7), offset)
            }
            override fun read(fd: java.io.FileDescriptor, bytes: ByteArray, start: Int, count: Int, offset: Long): Int =
                android.system.Os.pread(fd, bytes, start, minOf(count, 5), offset)
        }
        val directory = File(root, "owned-short-io")
        val spool = ThemePictureStaging(directory, io)
        val bytes = ByteArray(73) { it.toByte() }; val plan = uploadPlan(722, bytes)
        val before = file.readBytes()
        try {
            assertEquals("ready", spool.begin(plan).status)
            assertEquals("ready", spool.append(plan.id, 0, plan.sha256, bytes).status)
            assertTrue(writes > 1); assertArrayEquals(bytes, spool.bytes(plan.id))
            assertTrue(spool.cancel(plan.id)); writes = 0; failWrite = true
            assertEquals("ready", spool.begin(plan).status)
            assertEquals("notStaged", spool.append(plan.id, 0, plan.sha256, bytes).status)
            assertFalse(File(directory, "picture.part").exists()); assertArrayEquals(before, file.readBytes())
        } finally { spool.close() }
    }

    @Test fun pictureThumbnailsRequireTheCurrentTargetRevisionAndPeer() {
        AppearancePictures.testRoot = File(root, "owned-pictures")
        val session = session()
        try {
            val bytes = fixturePng(android.graphics.Color.CYAN, 200, transparent = true)
            val hash = checkNotNull(AppearancePictures.store(context, bytes).first)
            assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, hash))
            val revision = checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision
            fun preview(key: String, rev: Long, peer: String = "synthetic-workspace-peer"): Response =
                session.route(peer, Request("GET", "/theme/picture/thumbnail", "key=$key&revision=$rev",
                    emptyMap(), byteArrayOf()), "synthetic-device")
            val output = ByteArrayOutputStream().also(preview("backdrop.MAIN", revision)::write).toByteArray()
            val end = output.indices.first { at -> at + 3 < output.size &&
                output[at] == 13.toByte() && output[at + 1] == 10.toByte() &&
                output[at + 2] == 13.toByte() && output[at + 3] == 10.toByte() } + 4
            val header = String(output, 0, end, Charsets.ISO_8859_1)
            assertTrue(header.startsWith("HTTP/1.1 200")); assertTrue(header.contains("Content-Type: image/png"))
            assertTrue(header.contains("Cache-Control: no-store"))
            val png = output.copyOfRange(end, output.size)
            val bitmap = checkNotNull(android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size))
            try { assertTrue(bitmap.width <= 256 && bitmap.height <= 256) } finally { bitmap.recycle() }
            assertEquals(403, status(wire(preview("backdrop.MAIN", revision, "wrong-synthetic-peer"))))
            assertEquals(409, status(wire(preview(hash, revision))))
            assertEquals(404, status(wire(session.route("synthetic-workspace-peer",
                Request("GET", "/assets/$hash", "", emptyMap(), byteArrayOf()), "synthetic-device"))))
            assertTrue(Appearance.set("font.body", "selawik:600"))
            assertEquals(409, status(wire(preview("backdrop.MAIN", revision))))
            session.close()
            assertEquals(403, status(wire(preview("backdrop.MAIN", revision + 1))))
            assertArrayEquals(bytes, AppearancePictures.original(context, hash))
        } finally { session.close(); AppearancePictures.testRoot = null }
    }

    /** The client pins this test receiver's exact certificate; it never installs a CA or disables platform trust. */
    private fun pinnedSocket(server: TransferServer, smallReceiveBuffer: Boolean = false): javax.net.ssl.SSLSocket {
        val pinned = server.fingerprint.filter { it.isLetterOrDigit() }.lowercase()
        val trust = object : javax.net.ssl.X509TrustManager {
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {
                throw java.security.cert.CertificateException("Client certificates are not used")
            }
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {
                if (chain.size != 1 || AppearancePictures.sha256(chain[0].encoded) != pinned)
                    throw java.security.cert.CertificateException("Unexpected test receiver certificate")
            }
        }
        val client = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return (client.socketFactory.createSocket() as javax.net.ssl.SSLSocket).apply {
            if (smallReceiveBuffer) receiveBufferSize = 4096
            soTimeout = 10_000
            connect(java.net.InetSocketAddress("127.0.0.1", server.port), 5_000)
            startHandshake(); soTimeout = 3_000
        }
    }

    private fun tlsRequest(server: TransferServer, method: String, path: String, data: ByteArray = byteArrayOf(),
        headers: Map<String, String> = emptyMap(), declared: Int = data.size): String =
        pinnedSocket(server).use { socket ->
            val head = linkedMapOf("Host" to "127.0.0.1:${server.port}", "Origin" to server.origin,
                "Connection" to "close", "Content-Length" to declared.toString()).apply { putAll(headers) }
            val request = "$method $path HTTP/1.1\r\n" +
                head.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "\r\n"
            socket.outputStream.write(request.toByteArray(Charsets.US_ASCII)); socket.outputStream.write(data)
            socket.outputStream.flush()
            try { socket.inputStream.readBytes().toString(Charsets.UTF_8) }
            catch (timedOut: java.net.SocketTimeoutException) {
                throw AssertionError("Receiver waited for a refused request body", timedOut)
            }
        }

    @Test fun realTlsAdmissionKeepsTheEditorOriginAndNeverRemembersLiveAuthorization() {
        fun receiver() = TransferServer(context, java.net.InetAddress.getByName("127.0.0.1"),
            TransferStore(context, File(root, "tls-journal.jsonl")), ThemeColorSession(context)) { }
        val before = file.readBytes()
        val first = receiver()
        try {
            first.start()
            assertEquals(themeEditorPort(context.packageName), first.port)
            val identity = first.fingerprint
            val origin = first.origin
            val paired = tlsRequest(first, "POST", "/pair", JSONObject().put("code", first.code)
                .put("remember", true).put("name", "owned test browser").toString().toByteArray())
            assertEquals(200, status(paired))
            val cookie = paired.lineSequence().first { it.startsWith("Set-Cookie:", true) }
                .substringAfter(':').trim().substringBefore(';')
            val authorized = mapOf("Cookie" to cookie, "X-Goldenage-CSRF" to body(paired).getString("csrf"))
            val bytes = ByteArray(4096) { (it % 251).toByte() }
            val plan = uploadPlan(501, bytes)
            val started = tlsRequest(first, "POST", "/theme/picture/start", plan.json().toString().toByteArray(), authorized)
            assertEquals(200, status(started))
            val chunk = authorized + mapOf("Content-Type" to "application/octet-stream",
                "X-Goldenage-Upload" to plan.id, "X-Goldenage-Offset" to "0",
                "X-Goldenage-SHA256" to AppearancePictures.sha256(bytes))
            assertEquals(200, status(tlsRequest(first, "PUT", "/theme/picture/chunk", bytes, chunk)))
            // Send only the head. A missing pre-body bound would wait for bytes and fail the client timeout.
            assertEquals("", tlsRequest(first, "POST", "/theme/workspace", headers = authorized, declared = 513))
            assertEquals("", tlsRequest(first, "POST", "/theme/unknown", headers = authorized, declared = 513))
            assertEquals("", tlsRequest(first, "PUT", "/theme/picture/chunk",
                headers = chunk + ("X-Goldenage-CSRF" to "wrong"), declared = 4096))
            assertEquals("", tlsRequest(first, "PUT", "/theme/picture/chunk",
                headers = chunk + ("Origin" to "https://wrong.invalid"), declared = 4096))
            assertEquals("", tlsRequest(first, "PUT", "/theme/picture/chunk", headers = chunk,
                declared = ThemePictureStaging.MAX_CHUNK + 1))
            assertEquals(200, status(tlsRequest(first, "POST", "/theme/picture/cancel",
                JSONObject().put("id", plan.id).toString().toByteArray(), authorized)))
            val busy = receiver()
            try {
                try { busy.start(); throw AssertionError("Busy editor port was silently replaced") }
                catch (_: java.net.BindException) { }
            } finally { busy.stop() }
            assertEquals(200, status(tlsRequest(first, "GET", "/theme/workspace", headers = authorized)))
            first.stop()
            val second = receiver()
            try {
                second.start()
                assertEquals(origin, second.origin); assertEquals(identity, second.fingerprint)
                val state = tlsRequest(second, "GET", "/state", headers = authorized)
                assertEquals(200, status(state)); assertFalse(body(state).getBoolean("paired"))
                assertEquals(401, status(tlsRequest(second, "GET", "/theme/workspace", headers = authorized)))
                assertArrayEquals(before, file.readBytes())
            } finally { second.stop() }
        } finally { first.stop() }
    }

    private fun noisyFramePng(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(960, 960, android.graphics.Bitmap.Config.ARGB_8888)
        return try {
            val random = java.util.Random(771)
            val pixels = IntArray(960 * 960) { random.nextInt() or 0xff000000.toInt() }
            bitmap.setPixels(pixels, 0, 960, 0, 0, 960, 960)
            ByteArrayOutputStream().also {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }.toByteArray().also { assertTrue(it.size > 1024 * 1024) }
        } finally { bitmap.recycle() }
    }

    @Test fun stalledImageWritesReleaseTheirOwnedTlsSlotsWithoutChangingTheTheme() {
        val registry = ThemeViewRegistry()
        val tag = ThemeViewTag(Appearance.shown.value, 960, 960, 0)
        val png = noisyFramePng()
        val reads = java.util.concurrent.atomic.AtomicInteger(0)
        val source = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Synthetic frame", { tag }, {
            reads.incrementAndGet(); completedView(it, png)
        })
        val lease = registry.register(source)
        val server = TransferServer(context, java.net.InetAddress.getByName("127.0.0.1"),
            TransferStore(context, File(root, "stalled-frame-journal.jsonl")), ThemeColorSession(context, registry)) { }
        val clients = ArrayList<javax.net.ssl.SSLSocket>()
        val before = file.readBytes()
        try {
            server.start()
            val paired = tlsRequest(server, "POST", "/pair", JSONObject().put("code", server.code)
                .put("name", "Owned stalled-frame test").toString().toByteArray())
            assertEquals(200, status(paired))
            val cookie = paired.lineSequence().first { it.startsWith("Set-Cookie:", true) }
                .substringAfter(':').trim().substringBefore(';')
            val csrf = body(paired).getString("csrf")
            val authorized = mapOf("Cookie" to cookie, "X-Goldenage-CSRF" to csrf)
            repeat(4) {
                android.os.SystemClock.sleep(550)
                val socket = pinnedSocket(server, smallReceiveBuffer = true)
                clients += socket
                val query = "/theme/view/frame?screen=main&source=${source.id}&revision=0&epoch=0"
                val head = "GET $query HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n" +
                    "Cookie: $cookie\r\nX-Goldenage-CSRF: $csrf\r\nConnection: close\r\n\r\n"
                socket.outputStream.write(head.toByteArray(Charsets.US_ASCII)); socket.outputStream.flush()
            }
            val admitted = android.os.SystemClock.elapsedRealtime() + 2_000
            while (reads.get() < 4 && android.os.SystemClock.elapsedRealtime() < admitted)
                android.os.SystemClock.sleep(20)
            assertEquals("Every socket must reach real frame output", 4, reads.get())
            android.os.SystemClock.sleep(6_000)
            val responsive = try {
                status(tlsRequest(server, "GET", "/theme/workspace", headers = authorized)) == 200
            } catch (_: java.io.IOException) { false }
            assertTrue("Stalled image connections did not release the receiver slots", responsive)
            for (client in clients) {
                val received = ByteArrayOutputStream()
                try {
                    val buffer = ByteArray(8192)
                    var count = client.inputStream.read(buffer)
                    while (count >= 0) { received.write(buffer, 0, count); count = client.inputStream.read(buffer) }
                } catch (_: java.io.IOException) { /* A bounded closed connection may report reset instead of EOF. */ }
                assertTrue("The test did not stall a large output", received.size() in 1 until png.size)
            }
            assertArrayEquals(before, file.readBytes())
        } finally {
            clients.forEach { runCatching { it.close() } }; server.stop(); lease.close()
        }
    }

    private fun completedView(tag: ThemeViewTag, bytes: ByteArray = fixturePng(android.graphics.Color.BLUE)) =
        ThemeViewRequest(CompletableFuture.completedFuture(ThemeViewPixels(tag, bytes)),
            CompletableFuture.completedFuture(Unit)) { }

    private fun viewRequest(session: ThemeColorSession, source: ThemeViewSource,
        token: String = "synthetic-workspace-peer"): String {
        val revision = checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision
        return wire(session.route(token, Request("GET", "/theme/view/frame",
            "screen=main&source=${source.id}&revision=$revision&epoch=${source.current()?.epoch ?: 0}",
            emptyMap(), byteArrayOf()), "synthetic-device"))
    }

    @Test fun nativeViewLeasesNeverAliasDisplaysOrReviveRetiredSources() {
        val registry = ThemeViewRegistry()
        val tag = ThemeViewTag(Appearance.shown.value, 20, 10, 0)
        val first = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, ::completedView)
        val lease = registry.register(first)
        val next = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, ::completedView)
        val replacement = registry.register(next)
        lease.close()
        assertEquals(next, registry.find(ScreenScope.MAIN, next.id))
        assertEquals(null, registry.find(ScreenScope.MAIN, first.id))
        val other = ThemeViewSource(ScreenScope.COMPANION, 0, "branding", "Branding", { tag }, ::completedView)
        val companion = registry.register(other)
        try {
            assertEquals(1, registry.snapshot().size)
            assertEquals(null, registry.find(ScreenScope.MAIN, next.id))
            assertEquals(other, registry.find(ScreenScope.COMPANION, other.id))
            assertFalse(ThemeViewTag(tag.look, 0, 10, 0).bounded())
            assertFalse(ThemeViewTag(tag.look, 4097, 10, 0).bounded())
            assertFalse(ThemeViewTag(tag.look, 4096, 4096, 0).bounded())
            assertEquals(960, ThemeViewTag(tag.look, 1920, 1080, 0).outputWidth())
            assertEquals(540, ThemeViewTag(tag.look, 1920, 1080, 0).outputHeight())
        } finally { replacement.close(); companion.close() }
    }

    @Test fun anUndrawnLookCannotBeDescribedOrReturnedAsCurrentPixels() {
        val registry = ThemeViewRegistry()
        val tag = ThemeViewTag(Appearance.shown.value, 20, 10, 0)
        val source = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, ::completedView)
        val lease = registry.register(source)
        val session = ThemeColorSession(context, registry).also { it.claim("synthetic-workspace-peer") }
        try {
            assertTrue(Appearance.set("font.body", "selawik:600"))
            val catalog = wire(session.route("synthetic-workspace-peer",
                Request("GET", "/theme/views", "", emptyMap(), byteArrayOf()), "synthetic-device"))
            assertEquals(0, body(catalog).getJSONArray("views").length())
            assertEquals(409, status(viewRequest(session, source)))
            assertEquals(403, status(viewRequest(session, source, "wrong-peer")))
        } finally { session.close(); lease.close() }
    }

    private fun delayedView(change: (ThemeColorSession, ThemeViewRegistry, ThemeViewTag) -> Unit): Int {
        android.os.SystemClock.sleep(550)
        val registry = ThemeViewRegistry()
        val tag = ThemeViewTag(Appearance.shown.value, 20, 10, 0)
        val pixels = CompletableFuture<ThemeViewPixels?>()
        val finished = CompletableFuture<Unit>()
        val started = CompletableFuture<Unit>()
        val source = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, {
            started.complete(Unit)
            ThemeViewRequest(pixels, finished) { pixels.complete(null); finished.complete(Unit) }
        })
        val lease = registry.register(source)
        val session = ThemeColorSession(context, registry).also { it.claim("synthetic-workspace-peer") }
        val worker = Executors.newSingleThreadExecutor()
        return try {
            val reply = worker.submit<String> { viewRequest(session, source) }
            started.get(2, TimeUnit.SECONDS)
            change(session, registry, tag)
            pixels.complete(ThemeViewPixels(tag, fixturePng(android.graphics.Color.BLUE))); finished.complete(Unit)
            status(reply.get(2, TimeUnit.SECONDS))
        } finally {
            pixels.complete(null); finished.complete(Unit); session.close(); lease.close(); worker.shutdownNow()
        }
    }

    @Test fun stoppedOrReplacedPeersCannotPublishAlreadyAdmittedViewPixels() {
        assertEquals(403, delayedView { session, _, _ ->
            val before = android.os.SystemClock.elapsedRealtime()
            session.claim("replacement-peer")
            assertTrue("Pair replacement waited behind a frame",
                android.os.SystemClock.elapsedRealtime() - before < 200)
        })
        assertEquals(403, delayedView { session, _, _ -> session.close() })
    }

    @Test fun replacedSourcesAndNewNativeEditsFenceDelayedViewPixels() {
        assertEquals(409, delayedView { _, registry, tag ->
            registry.register(ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, ::completedView))
        })
        assertEquals(409, delayedView { _, _, _ -> assertTrue(Appearance.set("metric.cornerDp", "12")) })
    }

    @Test fun timedOutViewWaitCannotReleaseAnUnfinishedNativeWorkSlot() {
        android.os.SystemClock.sleep(550)
        val registry = ThemeViewRegistry()
        val tag = ThemeViewTag(Appearance.shown.value, 20, 10, 0)
        val pixels = CompletableFuture<ThemeViewPixels?>()
        val finished = CompletableFuture<Unit>()
        var cancelled = false
        val source = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, {
            ThemeViewRequest(pixels, finished) { cancelled = true }
        })
        val lease = registry.register(source)
        val session = ThemeColorSession(context, registry).also { it.claim("synthetic-workspace-peer") }
        try {
            assertEquals(409, status(viewRequest(session, source)))
            assertTrue(cancelled)
            assertEquals(429, status(viewRequest(session, source)))
            finished.complete(Unit)
            val valid = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Controls", { tag }, ::completedView)
            val replacement = registry.register(valid)
            try { assertEquals(200, status(viewRequest(session, valid))) } finally { replacement.close() }
        } finally { pixels.complete(null); finished.complete(Unit); session.close(); lease.close() }
    }

    private fun picture(n: Int, hash: String, key: String = "backdrop.MAIN") = Appearance.editWorkspace(
        Appearance.colorGeneration(), ThemeWorkspaceCommand(n.toString(16).padStart(32, '0'),
            checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision, "picture", key, hash))

    private fun restorePicture(n: Int, token: String, key: String = "backdrop.MAIN") = Appearance.editWorkspace(
        Appearance.colorGeneration(), ThemeWorkspaceCommand(n.toString(16).padStart(32, '0'),
            checkNotNull(Appearance.workspaceState(Appearance.colorGeneration())).revision, "restore", key, token))

    private fun pictureOffer(key: String = "backdrop.MAIN"): String? =
        Appearance.workspaceState(Appearance.colorGeneration())?.let { it.pictures.offer(it.look, key) }

    /** Synthetic hashes test owner metadata only; no decoder/import/actual-image qualification is claimed. */
    @Test fun pictureRestoreKeepsOtherEditsAndThePreviousComponentsCredits() {
        val source = LookCredits897("Synthetic author", "Synthetic source credit")
        assertTrue(Appearance.commit(Look(emptyMap(), mapOf(ScreenScope.MAIN to "a".repeat(64)), source)))
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        val token = checkNotNull(pictureOffer())
        assertTrue(Appearance.set("font.body", "selawik:600"))
        assertEquals(token, pictureOffer())
        assertEquals("saved", restorePicture(2, token).status)
        assertEquals("a".repeat(64), Appearance.shown.value.backdrops[ScreenScope.MAIN])
        assertEquals("selawik:600", Appearance.shown.value.overrides["font.body"])
        assertEquals(source, Appearance.shown.value.sourceCredits)
        assertEquals(null, pictureOffer())
        Appearance.load(file)
        assertEquals("a".repeat(64), Appearance.shown.value.backdrops[ScreenScope.MAIN])
    }

    @Test fun replacementRestoresItsImmediatePredecessorAfterReloadAndHistoryPruning() {
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "a".repeat(64)))
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        assertEquals("saved", picture(2, "c".repeat(64)).status)
        val token = checkNotNull(pictureOffer())
        repeat(35) { assertTrue(Appearance.set("metric.cornerDp", it.toString())) }
        Appearance.load(file)
        assertEquals(token, pictureOffer())
        assertEquals("saved", restorePicture(3, token).status)
        assertEquals("b".repeat(64), Appearance.shown.value.backdrops[ScreenScope.MAIN])
        assertEquals("34", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun aNoOpDropKeepsItsExistingRestoreAndUndoDepth() {
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "a".repeat(64)))
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        val token = checkNotNull(pictureOffer())
        val before = checkNotNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertEquals("saved", picture(2, "b".repeat(64)).status)
        val after = checkNotNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertEquals(before.revision, after.revision)
        assertEquals(before.undoDepth, after.undoDepth)
        assertEquals(token, pictureOffer())
    }

    @Test fun nativeTargetChangesAndAbaCannotResurrectARestoreOffer() {
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "a".repeat(64)))
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        val token = checkNotNull(pictureOffer())
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "c".repeat(64)))
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "b".repeat(64)))
        assertEquals(null, pictureOffer())
        assertEquals("refused", restorePicture(2, token).status)
        assertEquals("b".repeat(64), Appearance.shown.value.backdrops[ScreenScope.MAIN])
    }

    @Test fun inheritedRestorationKeepsItsScopeAndRefusesAChangedFallback() {
        assertTrue(Appearance.setBackdrop(ScreenScope.BOTH, "a".repeat(64)))
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        var token = checkNotNull(pictureOffer())
        assertEquals("saved", restorePicture(2, token).status)
        assertFalse(Appearance.shown.value.backdrops.containsKey(ScreenScope.MAIN))
        assertEquals("a".repeat(64), Appearance.shown.value.backdrops[ScreenScope.BOTH])
        assertEquals("saved", picture(3, "b".repeat(64)).status)
        token = checkNotNull(pictureOffer())
        assertTrue(Appearance.setBackdrop(ScreenScope.BOTH, "c".repeat(64)))
        assertEquals(null, pictureOffer())
        assertEquals("refused", restorePicture(4, token).status)
        assertTrue(Appearance.commit(Look.EMPTY))
        assertEquals("saved", picture(5, "b".repeat(64)).status)
        token = checkNotNull(pictureOffer())
        assertTrue(Appearance.set("image.backdrop", "none"))
        assertEquals(null, pictureOffer())
        assertEquals("refused", restorePicture(6, token).status)
    }

    @Test fun failedPictureAndRestorePublicationRollBackMetadataReceiptAndLookTogether() {
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "a".repeat(64)))
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        val token = checkNotNull(pictureOffer())
        val before = file.readBytes()
        val folder = checkNotNull(file.parentFile)
        val held = File(root, "held-picture-owner")
        assertTrue(folder.renameTo(held)); folder.writeText("owned publication refusal")
        try {
            assertEquals("notSaved", picture(2, "c".repeat(64)).status)
            assertEquals(token, pictureOffer())
            assertEquals("notSaved", restorePicture(3, token).status)
            assertEquals(token, pictureOffer())
            assertFalse(Appearance.setBackdrop(ScreenScope.MAIN, "c".repeat(64)))
            assertEquals(token, pictureOffer())
            assertEquals("b".repeat(64), Appearance.shown.value.backdrops[ScreenScope.MAIN])
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(before, file.readBytes())
        assertEquals("saved", restorePicture(3, token).status)
    }

    @Test fun malformedPictureMetadataStaysQuarantinedThroughNativeWritesAndRepair() {
        file.writeText(JSONObject(file.readText()).put("workspacePictures", "owned-invalid-record").toString())
        Appearance.load(file)
        assertTrue(Appearance.workspaceProblem())
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        assertEquals("owned-invalid-record", JSONObject(file.readText()).getString("workspacePictures"))
        Appearance.load(file)
        assertTrue(Appearance.workspaceProblem())
        assertTrue(Appearance.recoverWorkspace())
        assertFalse(Appearance.workspaceProblem())
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun scalarPeerCannotChooseAnArbitraryStoredPictureHash() {
        val before = file.readBytes()
        val response = request(session(), "POST", command(1, 0, "backdrop.MAIN", "a".repeat(64), "picture"))
        assertEquals(400, status(response))
        assertArrayEquals(before, file.readBytes())
        assertEquals(null, ThemeWorkspaceCommand.read(command(2, 0, "backdrop.OTHER", "a".repeat(64), "picture")))
        assertEquals(null, ThemeWorkspaceCommand.read(command(2, 0, "backdrop.MAIN", "../picture", "picture")))
    }

    @Test fun restoreMetadataRejectsMixedShapesAndDuplicateTargetsAsAWhole() {
        val original = Look(emptyMap(), mapOf(ScreenScope.MAIN to "a".repeat(64)))
        val next = original.copy(backdrops = mapOf(ScreenScope.MAIN to "b".repeat(64)))
        val records = checkNotNull(ThemePictureRestores.EMPTY.dropped(original, next, "backdrop.MAIN", "1".repeat(32)))
        val good = records.json()
        assertTrue(ThemePictureRestores.read(good) != null)
        val repeated = JSONObject(good.toString())
        repeated.getJSONArray("entries").put(repeated.getJSONArray("entries").getJSONObject(0))
        assertEquals(null, ThemePictureRestores.read(repeated))
        val mixed = JSONObject(good.toString())
        mixed.getJSONArray("entries").getJSONObject(0).getJSONObject("previous")
            .getJSONObject("overrides").put("font.body", "selawik:600")
        assertEquals(null, ThemePictureRestores.read(mixed))
        assertEquals(null, ThemePictureRestores.read(JSONObject(good.toString()).put("extra", true)))
    }

    @Test fun pictureRestorationUsesCurrentRevisionAndReplaysWithoutAnotherUndoStep() {
        val generation = Appearance.colorGeneration()
        assertEquals("saved", picture(1, "b".repeat(64)).status)
        val token = checkNotNull(pictureOffer())
        val stale = ThemeWorkspaceCommand("2".repeat(32), 0, "restore", "backdrop.MAIN", token)
        assertEquals("conflict", Appearance.editWorkspace(generation, stale).status)
        val fresh = stale.copy(expected = 1)
        assertEquals("saved", Appearance.editWorkspace(generation, fresh).status)
        Appearance.load(file)
        val replay = Appearance.editWorkspace(Appearance.colorGeneration(), fresh)
        assertEquals("saved", replay.status)
        assertTrue(replay.replayed)
        assertEquals(2L, checkNotNull(replay.state).revision)
        assertFalse(Appearance.shown.value.backdrops.containsKey(ScreenScope.MAIN))
    }

    @Test fun registeredOverlayRestoresOnlyItsOwnPicture() {
        val key = com.goldenageretro.launcher.appearance.ThemePictureTargets.keys.first { it.startsWith("overlay.") }
        assertTrue(Appearance.set(key, "a".repeat(64)))
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, "c".repeat(64)))
        assertEquals("saved", picture(1, "b".repeat(64), key).status)
        val token = checkNotNull(pictureOffer(key))
        assertEquals("saved", restorePicture(2, token, key).status)
        assertEquals("a".repeat(64), Appearance.shown.value.overrides[key])
        assertEquals("c".repeat(64), Appearance.shown.value.backdrops[ScreenScope.MAIN])
    }

    @Test fun catalogReadDoesNotWriteAndIncludesTheNativeControls() {
        val before = file.readBytes()
        val reply = request(session(), "GET")
        assertEquals(200, status(reply))
        val state = body(reply)
        assertEquals(0L, state.getLong("revision"))
        val fields = state.getJSONArray("fields")
        val keys = (0 until fields.length()).map { fields.getJSONObject(it).getString("key") }.toSet()
        val required = listOf("el.primaryButton.fill", "metric.bodySp", "font.body",
            "image.backdrop", "label.play", "view.default")
        for (key in required) {
            assertTrue(key, key in keys)
        }
        assertArrayEquals(before, file.readBytes())
    }
    private fun command(n: Int, revision: Long, key: String, value: Any?, action: String = "set") =
        JSONObject().put("id", n.toString(16).padStart(32, '0')).put("revision", revision).put("action", action)
            .put("key", key).put("value", value ?: JSONObject.NULL)
    private fun undo(n: Int, revision: Long) = JSONObject().put("id", n.toString(16).padStart(32, '0'))
        .put("revision", revision).put("action", "undo")
    private fun field(state: JSONObject, key: String): JSONObject {
        val fields = state.getJSONArray("fields")
        return (0 until fields.length()).map { fields.getJSONObject(it) }.first { it.getString("key") == key }
    }

    @Test fun supportedScalarEditsReplayReloadAndUndoUseOneHistory() {
        var session = session()
        val changes = listOf("metric.cornerDp" to "12", "font.body" to "selawik:600", "label.play" to "Start",
            "view.default" to "grid", "el.primaryButton.fill" to "#224488")
        for ((index, change) in changes.withIndex()) {
            val reply = request(session, "POST", command(index + 1, index.toLong(), change.first, change.second))
            assertEquals(200, status(reply))
            assertEquals(index + 1L, body(reply).getLong("revision"))
        }
        val last = command(5, 4, "el.primaryButton.fill", "#224488")
        assertTrue(body(request(session, "POST", last)).getBoolean("replayed"))
        assertEquals(5L, body(request(session, "GET")).getLong("revision"))
        Appearance.load(file)
        assertEquals(409, status(request(session, "GET")))
        session = session()
        assertTrue(body(request(session, "POST", last)).getBoolean("replayed"))
        assertEquals(200, status(request(session, "POST", undo(6, 5))))
        assertFalse(Appearance.shown.value.overrides.containsKey("el.primaryButton.fill"))
        assertEquals("grid", Appearance.shown.value.overrides["view.default"])
        assertEquals("selawik:600", Appearance.shown.value.overrides["font.body"])
        assertEquals(409, status(request(session, "POST", command(6, 6, "metric.cornerDp", "13"))))
        assertEquals(200, status(request(session, "POST", command(7, 6, "font.body", null))))
        assertFalse(Appearance.shown.value.overrides.containsKey("font.body"))
    }

    @Test fun invalidCommandsAndUnreadableValuesLeaveTheJournalUntouched() {
        val session = session()
        val before = file.readBytes()
        val invalid = listOf(command(1, 0, "account.password", "secret-fixture"), command(2, 0, "metric.cornerDp", 12),
            command(3, 0, "color.text", "#FFFFFF").put("extra", true), command(4, 0, "all.fill", null, "match"),
            command(5, 0, "metric.cornerDp", "12").put("revision", 0.5),
            command(6, 0, "metric.cornerDp", "12").put("id", "bad"))
        invalid.forEach { assertEquals(it.toString(), 400, status(request(session, "POST", it))) }
        for (value in listOf("NaN", "Infinity", "100000")) {
            assertEquals(422, status(request(session, "POST", command(7, 0, "metric.cornerDp", value))))
        }
        assertEquals(422, status(request(session, "POST", command(8, 0, "color.text", "#071327"))))
        assertEquals(413, status(request(session, "POST", command(9, 0, "label.play", "x".repeat(600)))))
        assertArrayEquals(before, file.readBytes())
        assertEquals(0L, body(request(session, "GET")).getLong("revision"))
    }

    @Test fun staleWorkAndNativeOwnedUndoAreRefused() {
        val session = session()
        assertEquals(200, status(request(session, "POST", command(1, 0, "metric.cornerDp", "12"))))
        assertTrue(Appearance.set("label.play", "Native"))
        assertEquals(409, status(request(session, "POST", command(2, 1, "font.body", "selawik:600"))))
        assertEquals(409, status(request(session, "POST", undo(3, 2))))
        assertEquals(200, status(request(session, "POST", command(4, 2, "font.body", "selawik:600"))))
        assertEquals(200, status(request(session, "POST", undo(5, 3))))
        assertEquals("Native", Appearance.shown.value.overrides["label.play"])
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun matchAllIsOneAtomicEditAndUndoRestoresIndividualChoices() {
        assertTrue(Appearance.set("el.primaryButton.fill", "#224488"))
        assertTrue(Appearance.set("el.button.fill", "#553311"))
        assertTrue(Appearance.set("font.body", "selawik:600"))
        val before = Appearance.shown.value
        val session = session()
        assertEquals(200, status(request(session, "POST", command(1, 3, "all.fill", "#335577", "match"))))
        assertEquals("#335577", Appearance.shown.value.overrides["all.fill"])
        assertFalse(Appearance.shown.value.overrides.keys.any { it.startsWith("el.") && it.endsWith(".fill") })
        assertEquals("selawik:600", Appearance.shown.value.overrides["font.body"])
        assertEquals(1, body(request(session, "GET")).getInt("undoDepth"))
        assertEquals(200, status(request(session, "POST", undo(2, 4))))
        assertEquals(before, Appearance.shown.value)
    }

    @Test fun desiredInheritanceAndNativeEffectiveValuesStayDistinct() {
        val session = session()
        assertEquals(200, status(request(session, "POST", command(1, 0, "all.fill", "none", "match"))))
        var item = field(body(request(session, "GET")), "el.primaryButton.fill")
        assertTrue(item.getBoolean("inherited"))
        assertEquals("all", item.getString("source"))
        assertEquals("none", item.getString("requested"))
        assertEquals("none", item.getString("effective"))
        assertTrue(item.getString("pickerColor").matches(Regex("#[0-9A-F]{6}")))
        assertEquals(200, status(request(session, "POST", command(2, 1, "metric.cornerDp", "12"))))
        assertFalse(field(body(request(session, "GET")), "metric.cornerDp").getBoolean("adjusted"))
        assertEquals(200, status(request(session, "POST", command(3, 2, "all.height", "96", "match"))))
        item = field(body(request(session, "GET")), "el.searchField.height")
        assertEquals("96", item.getString("requested"))
        assertEquals(80f, item.getString("effective").toFloat(), 0f)
        assertTrue(item.getBoolean("adjusted"))
    }

    @Test fun failedPublicationRestoresReceiptStateAndHistory() {
        val session = session()
        val first = command(1, 0, "metric.cornerDp", "12")
        assertEquals(200, status(request(session, "POST", first)))
        val held = File(root, "held-owner")
        val folder = file.parentFile!!
        assertTrue(folder.renameTo(held))
        folder.writeText("owned write-failure fixture")
        try {
            assertEquals(503, status(request(session, "POST", command(2, 1, "font.body", "selawik:600"))))
            val state = body(request(session, "GET"))
            assertEquals(1L, state.getLong("revision"))
            assertEquals(1, state.getInt("undoDepth"))
            assertFalse(Appearance.shown.value.overrides.containsKey("font.body"))
            assertTrue(body(request(session, "POST", first)).getBoolean("replayed"))
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        Appearance.load(file)
        assertTrue(body(request(session(), "POST", first)).getBoolean("replayed"))
    }

    @Test fun corruptWorkspaceMetadataBlocksOnlyWorkspaceAndIsPreservedByNativeWrites() {
        val json = JSONObject(file.readText()).put("workspaceReceipt", "invalid-owned-fixture")
        file.writeText(json.toString())
        Appearance.load(file)
        assertEquals(409, status(request(session(), "GET")))
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        assertEquals("invalid-owned-fixture", JSONObject(file.readText()).getString("workspaceReceipt"))
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun boundedHistoryStopsAtNativeOwnershipAndPeerRetirementStillFencesWrites() {
        val session = session()
        for (n in 1..31) {
            val value = if (n % 2 == 0) "12" else "13"
            assertEquals(200, status(request(session, "POST", command(n, n - 1L, "metric.cornerDp", value))))
        }
        assertEquals(30, body(request(session, "GET")).getInt("undoDepth"))
        assertTrue(Appearance.set("label.play", "Native"))
        assertEquals(0, body(request(session, "GET")).getInt("undoDepth"))
        session.claim("replacement-peer")
        assertEquals(403, status(request(session, "POST", command(32, 32, "metric.cornerDp", "14"))))
        session.close()
        assertEquals(403, status(request(session, "GET")))
    }

    @Test fun legacyColorUndoCannotConsumeWorkspaceOnlyEdits() {
        val session = session()
        assertEquals(200, status(request(session, "POST", command(1, 0, "font.body", "selawik:600"))))
        assertFalse(body(wire(session.state())).getBoolean("canUndo"))
        assertEquals(409, status(wire(session.change(undo(2, 1)))))
        assertEquals("selawik:600", Appearance.shown.value.overrides["font.body"])
        assertEquals(1L, body(request(session, "GET")).getLong("revision"))
    }

    private fun nativeWriteMustNotLegitimize(field: String, invalid: Any) {
        val json = JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject()))
            .put(field, invalid)
        file.writeText(json.toString())
        Appearance.load(file)
        assertEquals(409, status(request(session(), "GET")))
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        Appearance.load(file)
        assertEquals(409, status(request(session(), "GET")))
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun misalignedTagsCannotBecomeUndoAuthorityAfterNativeWrite() {
        nativeWriteMustNotLegitimize("workspaceHistory", JSONArray().put(true))
    }

    @Test fun futureReceiptCannotBecomeAnAcknowledgementAfterNativeWrite() {
        val invalid = JSONObject().put("revision", 1)
            .put("command", command(99, 0, "font.body", "selawik:600"))
        nativeWriteMustNotLegitimize("workspaceReceipt", invalid)
    }

    @Test fun nativeRepairIsAtomicKeepsTheLookAndRetiresExistingSessions() {
        file.writeText(JSONObject(file.readText()).put("workspaceHistory", JSONArray().put(true)).toString())
        Appearance.load(file)
        assertTrue(Appearance.workspaceProblem())
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        val before = file.readBytes()
        val look = Appearance.shown.value
        val old = session()
        val held = File(root, "held-repair-owner")
        val folder = file.parentFile!!
        assertTrue(folder.renameTo(held))
        folder.writeText("owned repair failure")
        try {
            assertFalse(Appearance.recoverWorkspace())
            assertTrue(Appearance.workspaceProblem())
            assertEquals(look, Appearance.shown.value)
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(before, file.readBytes())
        assertTrue(Appearance.recoverWorkspace())
        assertFalse(Appearance.workspaceProblem())
        assertEquals(look, Appearance.shown.value)
        val saved = JSONObject(file.readText())
        val original = JSONObject(String(before, Charsets.UTF_8))
        for (key in listOf("look", "history", "named", "revision", "colorHistory")) {
            assertEquals(key, original.get(key).toString(), saved.get(key).toString())
        }
        assertFalse(saved.has("workspaceFault"))
        assertFalse(saved.has("workspaceHistory"))
        assertEquals(409, status(request(old, "GET")))
        assertEquals(200, status(request(session(), "GET")))
        assertTrue(Appearance.undo())
        assertFalse(Appearance.shown.value.overrides.containsKey("metric.cornerDp"))
    }

    @Test fun noOpReceiptIsDurableWithoutAddingAnUndoStep() {
        var session = session()
        assertEquals(200, status(request(session, "POST", command(1, 0, "metric.cornerDp", "12"))))
        val unchanged = command(2, 1, "metric.cornerDp", "12")
        assertEquals(200, status(request(session, "POST", unchanged)))
        var state = body(request(session, "GET"))
        assertEquals(1L, state.getLong("revision"))
        assertEquals(1, state.getInt("undoDepth"))
        Appearance.load(file)
        session = session()
        assertTrue(body(request(session, "POST", unchanged)).getBoolean("replayed"))
        assertEquals(409, status(request(session, "POST", command(1, 0, "metric.cornerDp", "12"))))
        assertEquals(200, status(request(session, "POST", undo(3, 1))))
        Appearance.load(file)
        state = body(request(session(), "GET"))
        assertEquals(2L, state.getLong("revision"))
        assertEquals(0, state.getInt("undoDepth"))
        assertFalse(Appearance.shown.value.overrides.containsKey("metric.cornerDp"))
    }

}

/** Optional host integration of this existing proof case; no extra discovery case or production route. */
private fun browserPictureBridgeIfRequested(context: android.content.Context, root: File) {
    val arguments = InstrumentationRegistry.getArguments()
    val nonce = arguments.getString("browserPictureNonce") ?: return
    val expected = arguments.getString("browserPictureSha256")
    check(nonce.matches(Regex("[0-9a-f]{32}")) && expected?.matches(Regex("[0-9a-f]{64}")) == true)
    check(context.packageName == "com.goldenageretro.launcher.themeproof")
    AppearancePictures.testRoot = File(root, "browser-owned-pictures")
    val server = TransferServer(context, java.net.InetAddress.getByName("127.0.0.1"),
        TransferStore(context, File(root, "browser-journal.jsonl")), ThemeColorSession(context)) { }
    try {
        server.start()
        val state = JSONObject().put("origin", server.origin).put("fingerprint", server.fingerprint)
            .put("code", server.code).put("nonce", nonce)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("goldenageBrowserPicture", state.toString())
        })
        val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
        while (Appearance.shown.value.overrides["label.play"] != nonce &&
            android.os.SystemClock.elapsedRealtime() < deadline) android.os.SystemClock.sleep(50)
        assertEquals("Browser assertions did not complete", nonce, Appearance.shown.value.overrides["label.play"])
        assertEquals(expected, Appearance.shown.value.backdrops[ScreenScope.MAIN])
        assertEquals("mono:600", Appearance.shown.value.overrides["font.body"])
        assertEquals("kept", Appearance.shown.value.overrides["future.optional"])
        val original = checkNotNull(AppearancePictures.original(context, checkNotNull(expected)))
        assertEquals(expected, AppearancePictures.sha256(original))
    } finally { server.stop(); AppearancePictures.testRoot = null }
}
