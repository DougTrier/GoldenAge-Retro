/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMPLEMENTATION-BASELINE-495: GitHub's documented latest-release shape, then each hostile variant. The owner and
 * repository are placeholders; the release repository is not chosen yet.
 */
class ReleaseFeedTest {
    private val source = ReleaseFeed.Source("fixture-owner", "fixture-launcher")
    private val digest = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
    private val download = "https://github.com/fixture-owner/fixture-launcher/releases/download"

    private fun asset(name: String = "goldenage-retro-0.2.0.apk", url: String = "$download/v0.2.0+7/$name",
        size: String = "4096", state: String = "uploaded", digestField: String? = "\"sha256:$digest\"", extra: String = ""): String =
        """{"url":"https://api.github.com/repos/fixture-owner/fixture-launcher/releases/assets/1","id":1,"node_id":"RA_1",""" +
            """"name":"$name","label":"","uploader":{"login":"fixture-owner","id":2,"type":"User","site_admin":false},""" +
            """"content_type":"application/vnd.android.package-archive","state":"$state","size":$size,""" +
            (if (digestField != null) """"digest":$digestField,""" else "") +
            """"download_count":0,"created_at":"2026-10-09T00:00:00Z","updated_at":"2026-10-09T00:00:00Z",""" +
            """"browser_download_url":"$url"$extra}"""

    private fun release(tag: String = "v0.2.0+7", assets: List<String> = listOf(asset()), draft: String = "false",
        prerelease: String = "false", extra: String = ""): ByteArray =
        ("""{"url":"https://api.github.com/repos/fixture-owner/fixture-launcher/releases/1","id":1,"tag_name":"$tag",""" +
            """"target_commitish":"main","name":"Goldenage Retro","draft":$draft,"prerelease":$prerelease,""" +
            """"created_at":"2026-10-09T00:00:00Z","published_at":"2026-10-09T00:00:00Z",""" +
            """"author":{"login":"fixture-owner","id":2},"assets":[${assets.joinToString(",")}],""" +
            """"body":"Fixes and improvements.","reactions":{"total_count":0,"+1":0}$extra}""").toByteArray()

    private fun read(bytes: ByteArray) = ReleaseFeed.read(bytes, source)
    private fun refusal(bytes: ByteArray) = (read(bytes) as? ReleaseFeed.Read.Refused)?.reason

    @Test fun aGenuineLatestReleaseIsRead() {
        val release = (read(release()) as ReleaseFeed.Read.Ok).release
        assertEquals("v0.2.0+7", release.tag)
        assertEquals(ReleaseFeed.Version(0, 2, 0, 7), release.version)
        assertEquals("0.2.0", release.version.name)
        assertEquals(ReleaseFeed.Asset("goldenage-retro-0.2.0.apk", "$download/v0.2.0+7/goldenage-retro-0.2.0.apk", 4096), release.apk)
        assertEquals(digest, release.apkDigest)
        assertNull(release.digestAsset)
    }

    @Test fun theSourceIsExactlyAGitHubLatestReleaseAddress() {
        assertEquals(source, ReleaseFeed.source("https://api.github.com/repos/fixture-owner/fixture-launcher/releases/latest"))
        assertEquals("https://api.github.com/repos/fixture-owner/fixture-launcher/releases/latest", source.url)
        for (wrong in listOf("", "http://api.github.com/repos/o/r/releases/latest", "https://github.com/repos/o/r/releases/latest",
            "https://api.github.com/repos/o/r/releases/latest/", "https://api.github.com/repos/o/r/releases/tags/v1",
            "https://api.github.com/repos/o/r/releases/latest?per_page=1", "https://api.github.com/repos/o/../releases/latest",
            "https://api.github.com/repos/o_x/r/releases/latest", "https://api.github.com/repos/-o/r/releases/latest",
            "https://user@api.github.com/repos/o/r/releases/latest", "https://api.github.com:8443/repos/o/r/releases/latest")) {
            assertNull(wrong, ReleaseFeed.source(wrong))
        }
    }

    @Test fun theTagCarriesTheVersionCode() {
        assertEquals(ReleaseFeed.Version(1, 10, 3, 2_100_000_000), ReleaseFeed.version("v1.10.3+2100000000"))
        assertEquals(ReleaseFeed.Version(0, 0, 0, 1), ReleaseFeed.version("v0.0.0+1"))
        for (wrong in listOf("0.2.0+7", "v0.2.0", "v0.2+7", "v0.2.0+0", "v0.2.0+07", "v01.2.0+7", "v0.2.0+2100000001",
            "v0.2.0+7-beta", "v0.2.0-rc1+7", "V0.2.0+7", "v0.2.0+7 ", "v10000.0.0+7", "v0.2.0+99999999999")) {
            assertNull(wrong, ReleaseFeed.version(wrong))
        }
        assertEquals(ReleaseFeed.Refusal.BAD_TAG, refusal(release(tag = "v0.2.0")))
    }

    /** Baseline 1235: the four-number release name 1.33.0.0; the code after + still decides what is newer. */
    @Test fun aFourNumberReleaseNameIsRead() {
        val four = ReleaseFeed.version("v1.33.0.0+8")
        assertEquals(ReleaseFeed.Version(1, 33, 0, 8, revision = 0), four)
        assertEquals("1.33.0.0", four?.name)
        assertEquals("0.2.0", ReleaseFeed.version("v0.2.0+7")?.name)
        for (wrong in listOf("v1.33.0.0.0+8", "v1.33.0.00+8", "v1.33.0.0", "v1.33.0.+8", "v1.33.0.10000+8")) {
            assertNull(wrong, ReleaseFeed.version(wrong))
        }
        val apk = "GoldenAge-Retro-1.33.0.0.apk"
        val published = release(tag = "v1.33.0.0+8", assets = listOf(asset(name = apk, url = "$download/v1.33.0.0%2B8/$apk")))
        assertEquals("1.33.0.0", (read(published) as ReleaseFeed.Read.Ok).release.version.name)
    }

    @Test fun anOversizedAnswerIsRefusedBeforeItIsParsed() {
        val padded = release(extra = ",\"padding\":\"${" ".repeat(ReleaseFeed.MAX_BYTES)}\"")
        assertTrue(padded.size > ReleaseFeed.MAX_BYTES)
        assertEquals(ReleaseFeed.Refusal.TOO_LARGE, refusal(padded))
        val exact = release(extra = ",\"padding\":\"\"")
        val fill = ReleaseFeed.MAX_BYTES - exact.size
        assertTrue(read(release(extra = ",\"padding\":\"${" ".repeat(fill)}\"")) is ReleaseFeed.Read.Ok)
    }

    @Test fun duplicateKeysAreRefused() {
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(release(extra = ",\"tag_name\":\"v9.9.9+999\"")))
        // A second download address inside the asset: a lenient reader would keep the last one.
        val twice = asset(extra = ",\"browser_download_url\":\"https://github.com/someone-else/app/releases/download/v0.2.0+7/x.apk\"")
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(release(assets = listOf(twice))))
    }

    @Test fun malformedDeepOrNonUtf8AnswersAreRefused() {
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal("[]".toByteArray()))
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(release().copyOf(release().size - 1)))
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(release(extra = ",\"deep\":[[[[[[[1]]]]]]]")))
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(release(extra = ",\"fraction\":1.5")))
        val invalidUtf8 = release().also { it[it.size - 3] = 0xC3.toByte() }
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(invalidUtf8))
        assertEquals(ReleaseFeed.Refusal.MALFORMED, refusal(release(assets = listOf(asset(size = "\"4096\"")))))
    }

    @Test fun anInsecureDownloadAddressIsRefused() {
        val http = asset(url = "http://github.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk")
        assertEquals(ReleaseFeed.Refusal.INSECURE_URL, refusal(release(assets = listOf(http))))
    }

    @Test fun aForeignHostIsRefused() {
        for (url in listOf("https://evil.example/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk",
            "https://github.com.evil.example/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk",
            "https://github.com@evil.example/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk",
            "https://github.com:8443/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk",
            "https://objects.githubusercontent.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk")) {
            assertEquals(url, ReleaseFeed.Refusal.FOREIGN_HOST, refusal(release(assets = listOf(asset(url = url)))))
        }
    }

    @Test fun anotherRepositoryTagOrFileIsRefused() {
        for (url in listOf("https://github.com/someone-else/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk",
            "https://github.com/fixture-owner/fixture-launcher/releases/download/v0.1.0+6/goldenage-retro-0.2.0.apk",
            "https://github.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/other.apk",
            "https://github.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/../v0.1.0+6/goldenage-retro-0.2.0.apk",
            "https://github.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk?x=1")) {
            assertEquals(url, ReleaseFeed.Refusal.FOREIGN_SOURCE, refusal(release(assets = listOf(asset(url = url)))))
        }
        // GitHub may percent-encode the tag's plus sign; owner and repository compare without regard to case.
        val encoded = asset(url = "https://github.com/Fixture-Owner/fixture-launcher/releases/download/v0.2.0%2B7/goldenage-retro-0.2.0.apk")
        assertTrue(read(release(assets = listOf(encoded))) is ReleaseFeed.Read.Ok)
    }

    @Test fun aMissingDigestIsRefusedAndADigestAssetIsAccepted() {
        assertEquals(ReleaseFeed.Refusal.NO_DIGEST, refusal(release(assets = listOf(asset(digestField = null)))))
        assertEquals(ReleaseFeed.Refusal.NO_DIGEST, refusal(release(assets = listOf(asset(digestField = "null")))))
        val withFile = listOf(asset(digestField = null), asset(name = "goldenage-retro-0.2.0.apk.sha256", size = "90", digestField = null))
        val release = (read(release(assets = withFile)) as ReleaseFeed.Read.Ok).release
        assertNull(release.apkDigest)
        assertEquals("goldenage-retro-0.2.0.apk.sha256", release.digestAsset?.name)
        // A digest file larger than one line, or from elsewhere, is refused like the APK.
        val huge = listOf(asset(digestField = null), asset(name = "goldenage-retro-0.2.0.apk.sha256", size = "4096", digestField = null))
        assertEquals(ReleaseFeed.Refusal.BAD_SIZE, refusal(release(assets = huge)))
    }

    @Test fun aMalformedOrOtherAlgorithmDigestIsRefused() {
        for (field in listOf("\"sha512:$digest\"", "\"sha256:${digest.uppercase()}\"", "\"sha256:${digest.drop(1)}\"", "\"$digest\"", "7")) {
            val reason = refusal(release(assets = listOf(asset(digestField = field))))
            assertTrue("$field $reason", reason == ReleaseFeed.Refusal.BAD_DIGEST || reason == ReleaseFeed.Refusal.MALFORMED)
        }
    }

    @Test fun draftsPreReleasesAndUnfinishedUploadsAreRefused() {
        assertEquals(ReleaseFeed.Refusal.NOT_PUBLISHED, refusal(release(draft = "true")))
        assertEquals(ReleaseFeed.Refusal.NOT_PUBLISHED, refusal(release(prerelease = "true")))
        assertEquals(ReleaseFeed.Refusal.NOT_PUBLISHED, refusal(release(draft = "null")))
        assertEquals(ReleaseFeed.Refusal.NOT_PUBLISHED, refusal(release(assets = listOf(asset(state = "starter")))))
    }

    @Test fun exactlyOneApkMustBePublished() {
        assertEquals(ReleaseFeed.Refusal.NO_APK, refusal(release(assets = emptyList())))
        assertEquals(ReleaseFeed.Refusal.NO_APK, refusal(release(assets = listOf(asset(name = "notes.txt")))))
        val two = listOf(asset(), asset(name = "goldenage-retro-0.2.0-arm64.APK"))
        assertEquals(ReleaseFeed.Refusal.SEVERAL_APKS, refusal(release(assets = two)))
        assertEquals(ReleaseFeed.Refusal.BAD_ASSET, refusal(release(assets = listOf(asset(name = ".hidden.apk")))))
    }

    @Test fun sizesOutsideTheBoundAreRefused() {
        for (size in listOf("0", "-1", (ReleaseFeed.MAX_APK_BYTES + 1).toString())) {
            assertEquals(size, ReleaseFeed.Refusal.BAD_SIZE, refusal(release(assets = listOf(asset(size = size)))))
        }
        assertTrue(read(release(assets = listOf(asset(size = ReleaseFeed.MAX_APK_BYTES.toString())))) is ReleaseFeed.Read.Ok)
    }

    @Test fun redirectsGoOnlyToGitHubAssetHosts() {
        assertNotNull(ReleaseFeed.redirectTarget("https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sp=r&sig=x"))
        assertNotNull(ReleaseFeed.redirectTarget("https://objects.githubusercontent.com/github-production-release-asset-2e65be/1/2"))
        for (wrong in listOf(null, "", "/relative/path", "http://release-assets.githubusercontent.com/a",
            "https://github.com/fixture-owner/fixture-launcher/releases/download/v0.2.0+7/x.apk", "https://api.github.com/a",
            "https://evil.example/a", "https://release-assets.githubusercontent.com.evil.example/a",
            "https://user@release-assets.githubusercontent.com/a", "https://release-assets.githubusercontent.com:8443/a",
            "https://release-assets.githubusercontent.com/a#fragment", "ftp://objects.githubusercontent.com/a")) {
            assertNull(wrong, ReleaseFeed.redirectTarget(wrong))
        }
    }

    @Test fun onlyGitHubsOwnHostsAreEverOpened() {
        for (url in listOf(source.url, "$download/v0.2.0+7/x.apk", "https://release-assets.githubusercontent.com/a")) {
            assertTrue(url, ReleaseFeed.reachable(url))
        }
        for (url in listOf("http://api.github.com/a", "https://evil.example/a", "https://github.com:444/a", "https://u@github.com/a")) {
            assertFalse(url, ReleaseFeed.reachable(url))
        }
    }

    @Test fun aDigestFileIsOneSha256sumLineForThisApk() {
        val name = "goldenage-retro-0.2.0.apk"
        assertEquals(digest, ReleaseFeed.digestFile("$digest\n".toByteArray(), name))
        assertEquals(digest, ReleaseFeed.digestFile("$digest  $name\n".toByteArray(), name))
        assertEquals(digest, ReleaseFeed.digestFile("$digest *$name".toByteArray(), name))
        assertEquals(digest, ReleaseFeed.digestFile(digest.uppercase().toByteArray(), name))
        for (wrong in listOf("$digest  other.apk", "$digest\n$digest\n", digest.drop(1), "${digest}0", "z${digest.drop(1)}", "")) {
            assertNull(wrong, ReleaseFeed.digestFile(wrong.toByteArray(), name))
        }
        assertNull(ReleaseFeed.digestFile(ByteArray(ReleaseFeed.MAX_DIGEST_FILE + 1) { 'a'.code.toByte() }, name))
    }
}
