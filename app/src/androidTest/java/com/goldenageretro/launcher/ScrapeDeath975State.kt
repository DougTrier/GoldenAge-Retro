/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ScrapeRunRecord
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Fixed private handoff for one disposable process-cut test; not an app protocol or restored authority. */
internal object ScrapeDeath975State {
    private const val MAX_MARKER_BYTES = 16_384L
    const val MARKER = "scrape-death975.json"
    const val VERIFIED = "scrape-death975-verified.json"

    /** Existing operator-proof convention: ordinary suite discovery is NOT_RUN, never a host-controlled cut. */
    fun requireOperator() {
        org.junit.Assume.assumeTrue("operator-controlled isolated recovery975 proof only",
            InstrumentationRegistry.getArguments().getString("scrape975-mode") == "operator")
        val packageName = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        check(packageName == "com.goldenageretro.launcher.proof")
    }

    fun file(name: String): File {
        require(name in setOf(MARKER, VERIFIED, "scrape975-restored.png"))
        return File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.canonicalFile, name)
    }

    fun hashes(fixture: ScraperGenreImportFixture): Map<String, String> {
        val root = File(fixture.context.filesDir, "scraped")
        val files = root.walkTopDown().filter { it.isFile }.toList()
        check(files.size in 1..6)
        return files.associate { it.relativeTo(root).path.replace('\\', '/') to
            MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) } }
    }

    fun publish(fixture: ScraperGenreImportFixture, record: ScrapeRunRecord) {
        val identity = fixture.reopenIdentity()
        val marker = JSONObject().put("phase", "READY").put("pid", android.os.Process.myPid())
            .put("root", identity.rootName).put("generation", identity.generation.toString())
            .put("games", JSONArray(identity.games.map(UUID::toString)))
            .put("job", record.plan.identity.jobId.toString())
            .put("saved", record.counts.saved).put("requests", record.counts.requests)
            .put("pending", JSONArray(record.pending.map { it.gameId.toString() }))
            .put("hashes", JSONObject(hashes(fixture)))
        write(MARKER, marker)
    }

    fun read(): JSONObject {
        val file = file(MARKER)
        check(file.isFile && file.length() in 1..MAX_MARKER_BYTES && file.path == file.canonicalPath)
        return JSONObject(file.readText(Charsets.UTF_8)).also { check(it.getString("phase") == "READY") }
    }

    fun reopen(marker: JSONObject): ScraperGenreImportFixture {
        val games = marker.getJSONArray("games")
        check(games.length() == 3)
        val identity = ScraperGenreReopen(marker.getString("root"),
            List(games.length()) { UUID.fromString(games.getString(it)) },
            UUID.fromString(marker.getString("generation")))
        return ScraperGenreImportFixture(reopen = identity)
    }

    fun write(name: String, value: JSONObject) {
        val target = file(name)
        val temporary = File(target.parentFile, name + ".new-" + UUID.randomUUID())
        check(!target.exists() && temporary.createNewFile())
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size.toLong() in 1..MAX_MARKER_BYTES)
        try {
            FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
            check(!target.exists() && temporary.renameTo(target))
        } finally { if (temporary.exists()) check(temporary.delete()) }
    }
}
