/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.AssetManager
import com.goldenageretro.launcher.HelpResourceJsonFields.array
import com.goldenageretro.launcher.HelpResourceJsonFields.date
import com.goldenageretro.launcher.HelpResourceJsonFields.host
import com.goldenageretro.launcher.HelpResourceJsonFields.integer
import com.goldenageretro.launcher.HelpResourceJsonFields.keys
import com.goldenageretro.launcher.HelpResourceJsonFields.objectValue
import com.goldenageretro.launcher.HelpResourceJsonFields.strings
import com.goldenageretro.launcher.HelpResourceJsonFields.tags
import com.goldenageretro.launcher.HelpResourceJsonFields.text
import com.goldenageretro.launcher.HelpResourceJsonFields.token
import com.goldenageretro.launcher.HelpResourceJsonFields.unique
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal sealed interface HelpResourcesLoad {
    data class Ready(val catalog: HelpResourcesCatalog) : HelpResourcesLoad
    data object Unavailable : HelpResourcesLoad
}

/** Only bundled catalogue files are read, on demand. External destinations remain external viewing actions. */
internal object HelpResourcesJson {
    const val MAX_BYTES = 262_144
    const val MAX_RESOURCES = ManualSearch.MAX_TOPICS
    private const val MAX_CATEGORIES = 32
    private const val CATEGORY_BYTES = 16_384
    private const val MAX_DEVICES = 64
    private const val MAX_HOSTS = 64
    private const val HOST_LENGTH = 253
    private const val TOKEN_LENGTH = 80
    private const val TITLE_LENGTH = 256
    private const val DESCRIPTION_LENGTH = 512
    private const val ENUM_LENGTH = 16
    private const val KIND_LENGTH = 32
    private const val PROVIDER_LENGTH = 128
    private const val LONG_TEXT_LENGTH = 2048
    private const val CHANGING_REVIEW_DAYS = 90
    private const val STABLE_REVIEW_DAYS = 180
    private val ROOT_KEYS = setOf("schema", "revision", "approved_hosts", "resources")
    private val CATEGORY_KEYS = setOf("id", "title", "description", "order")
    private val RESOURCE_KEYS = setOf("id", "title", "description", "category", "related_categories", "resource_type",
        "provider", "url", "device_tags", "system_tags", "skill_level", "source_type", "last_verified", "last_checked",
        "review_interval_days", "status", "notes", "user_note")

    suspend fun load(assets: AssetManager): HelpResourcesLoad = withContext(Dispatchers.IO) {
        try {
            val resources = assets.open("help-resources/catalog.json").use { readBounded(it, MAX_BYTES) }
            val categories = assets.open("help-resources/categories.json").use { readBounded(it, CATEGORY_BYTES) }
            HelpResourcesLoad.Ready(parse(resources, categories))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            HelpResourcesLoad.Unavailable
        } catch (_: JSONException) {
            HelpResourcesLoad.Unavailable
        } catch (_: IllegalArgumentException) {
            HelpResourcesLoad.Unavailable
        }
    }

    fun parse(resources: ByteArray, categories: ByteArray): HelpResourcesCatalog {
        require(resources.size <= MAX_BYTES && categories.size <= CATEGORY_BYTES)
        val categoryRoot = objectFrom(categories)
        keys(categoryRoot, setOf("schema", "categories", "devices"))
        require(integer(categoryRoot, "schema") == 1)
        val categoryRows = array(categoryRoot, "categories", MAX_CATEGORIES).map {
            category(objectValue(it, "Invalid category"))
        }
        require(categoryRows.isNotEmpty() && unique(categoryRows.map { it.id }) &&
            unique(categoryRows.map { it.order }))
        val categoryIds = categoryRows.map { it.id }.toSet()
        val devices = array(categoryRoot, "devices", MAX_DEVICES).map {
            device(objectValue(it, "Invalid device label"))
        }
        require(unique(devices.map { it.id }))
        val root = objectFrom(resources)
        keys(root, ROOT_KEYS)
        require(integer(root, "schema") == 1)
        val revision = integer(root, "revision").also { require(it > 0) }
        val hosts = strings(root, "approved_hosts", MAX_HOSTS, HOST_LENGTH).toSet()
        require(hosts.isNotEmpty() && hosts.all(::host))
        val resourceRows = array(root, "resources", MAX_RESOURCES).map {
            resource(objectValue(it, "Invalid resource"), categoryIds, hosts)
        }
        require(resourceRows.isNotEmpty() && unique(resourceRows.map { it.id }) && unique(resourceRows.map { it.url }))
        val deviceIds = devices.map { it.id }.toSet() + "android"
        require(resourceRows.all { resource -> resource.deviceTags.all { it in deviceIds } })
        return HelpResourcesCatalog(revision, categoryRows, resourceRows, hosts, devices)
    }

    private fun device(row: JSONObject): HelpResourceDevice {
        keys(row, setOf("id", "title", "group"))
        return HelpResourceDevice(token(row, "id"), text(row, "title", TITLE_LENGTH),
            text(row, "group", ENUM_LENGTH).also { require(it in setOf("testbed", "phone-tv", "more")) })
    }

    private fun category(row: JSONObject): HelpResourceCategory {
        keys(row, CATEGORY_KEYS)
        return HelpResourceCategory(token(row, "id"), text(row, "title", TITLE_LENGTH),
            text(row, "description", DESCRIPTION_LENGTH),
            integer(row, "order").also { require(it in 1..MAX_CATEGORIES) })
    }

    private fun resource(row: JSONObject, categories: Set<String>, hosts: Set<String>): HelpResource {
        keys(row, RESOURCE_KEYS)
        val category = token(row, "category").also { require(it in categories) }
        val related = strings(row, "related_categories", MAX_CATEGORIES, TOKEN_LENGTH).also {
            require(it.all { id -> id in categories && id != category })
        }
        val url = text(row, "url", LONG_TEXT_LENGTH).also { require(HelpResourceUrls.admitted(it, hosts)) }
        val status = when (text(row, "status", ENUM_LENGTH)) {
            "active" -> HelpResourceStatus.ACTIVE
            "review" -> HelpResourceStatus.REVIEW
            "retired" -> HelpResourceStatus.RETIRED
            else -> throw IllegalArgumentException("Invalid status")
        }
        val verified = date(row, "last_verified")
        require(status != HelpResourceStatus.ACTIVE || verified != null)
        date(row, "last_checked")
        text(row, "notes", LONG_TEXT_LENGTH, blank = true)
        return HelpResource(token(row, "id"), text(row, "title", TITLE_LENGTH),
            text(row, "description", DESCRIPTION_LENGTH), category,
            Collections.unmodifiableSet(related.toSet()), kind(text(row, "resource_type", KIND_LENGTH)),
            text(row, "provider", PROVIDER_LENGTH),
            url, tags(row, "device_tags"), tags(row, "system_tags"), text(row, "skill_level", ENUM_LENGTH).also {
                require(it in setOf("beginner", "intermediate", "advanced"))
            }, source(text(row, "source_type", ENUM_LENGTH)), verified, integer(row, "review_interval_days").also {
                require(it in setOf(CHANGING_REVIEW_DAYS, STABLE_REVIEW_DAYS))
            }, status, text(row, "user_note", DESCRIPTION_LENGTH, blank = true))
    }

    private fun kind(value: String): HelpResourceKind = when (value) {
        "written_guide" -> HelpResourceKind.GUIDE
        "video" -> HelpResourceKind.VIDEO
        "official_documentation" -> HelpResourceKind.DOCUMENTATION
        "community" -> HelpResourceKind.COMMUNITY
        "pdf" -> HelpResourceKind.PDF
        else -> throw IllegalArgumentException("Invalid resource type")
    }

    private fun source(value: String): HelpSourceKind = when (value) {
        "official" -> HelpSourceKind.OFFICIAL
        "independent" -> HelpSourceKind.INDEPENDENT
        "community" -> HelpSourceKind.COMMUNITY
        else -> throw IllegalArgumentException("Invalid source type")
    }

    private fun objectFrom(bytes: ByteArray): JSONObject {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return HelpResourceJsonInput().read(decoder.decode(ByteBuffer.wrap(bytes)).toString())
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(limit + 1)
        var used = 0
        while (used < buffer.size) {
            val count = input.read(buffer, used, buffer.size - used)
            if (count < 0) break
            require(count > 0)
            used += count
        }
        require(used <= limit)
        return buffer.copyOf(used)
    }
}
