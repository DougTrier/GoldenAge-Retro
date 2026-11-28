/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.ManualCatalogFacts
import java.net.URI
import java.time.LocalDate
import java.util.Collections
import java.util.Locale

internal const val HELP_RESULTS_PREFIX = "help.results.prefix"

internal data class HelpResourceCategory(val id: String, val title: String, val description: String, val order: Int)
internal data class HelpResourceDevice(val id: String, val title: String, val group: String) {
    val navigationId: String get() = "help.device.d-$id"
}

internal enum class HelpResourceKind { GUIDE, VIDEO, DOCUMENTATION, COMMUNITY, PDF }
internal enum class HelpSourceKind { OFFICIAL, INDEPENDENT, COMMUNITY }
internal enum class HelpResourceStatus { ACTIVE, REVIEW, RETIRED }

/** Contributor notes remain editorial metadata; only [userNote] belongs in the ordinary resource view. */
internal data class HelpResource(
    val id: String,
    val title: String,
    val description: String,
    val category: String,
    val relatedCategories: Set<String>,
    val kind: HelpResourceKind,
    val provider: String,
    val url: String,
    val deviceTags: List<String>,
    val systemTags: List<String>,
    val skillLevel: String,
    val source: HelpSourceKind,
    val lastVerified: LocalDate?,
    val reviewIntervalDays: Int,
    val status: HelpResourceStatus,
    val userNote: String,
) {
    val navigationId: String get() = "help.resource.$id"
    fun belongsTo(categoryId: String): Boolean = category == categoryId || categoryId in relatedCategories
}

/** A validated, immutable local snapshot. It does not read a device, network, account or external document. */
internal class HelpResourcesCatalog(
    val revision: Int,
    categories: List<HelpResourceCategory>,
    resources: List<HelpResource>,
    approvedHosts: Set<String>,
    devices: List<HelpResourceDevice> = emptyList(),
) {
    val categories: List<HelpResourceCategory> = Collections.unmodifiableList(categories.sortedBy { it.order })
    val resources: List<HelpResource> = Collections.unmodifiableList(ArrayList(resources))
    val approvedHosts: Set<String> = Collections.unmodifiableSet(HashSet(approvedHosts))
    val active: List<HelpResource> = Collections.unmodifiableList(
        resources.filter { it.status == HelpResourceStatus.ACTIVE })
    val devices: List<HelpResourceDevice> = Collections.unmodifiableList(ArrayList(devices))
    val facts = ManualCatalogFacts(revision, this.categories.map { "help.category.${it.id}" } +
        this.devices.map { it.navigationId } + active.map { it.navigationId } + HELP_RESULTS_PREFIX)
    private val byNavigationId = active.associateBy { it.navigationId }
    private val search = (ManualSearch.build(active.map { resource ->
        ManualTopic(resource.navigationId, resource.title, listOf(resource.description, resource.provider,
            resource.deviceTags.joinToString(" "), resource.systemTags.joinToString(" ")).joinToString(" "))
    }) as? ManualCatalog.Ready)?.index ?: throw IllegalArgumentException("Resource search unavailable")

    fun resource(navigationId: String?): HelpResource? = byNavigationId[navigationId]

    /** Search uses the existing bounded offline word matcher; URLs and editorial notes are never indexed. */
    fun search(query: String): ManualSearchResult = search.search(query)

    fun listed(category: String?, answer: ManualSearchResult): List<HelpResource> {
        val candidates = when (answer) {
            ManualSearchResult.NoQuery -> active
            is ManualSearchResult.Matches -> answer.topics.mapNotNull { byNavigationId[it.id] }
            else -> emptyList()
        }
        return candidates.filter { category == null || it.belongsTo(category) }
    }

    /** A held exact guide does not become active merely because someone chooses its device. */
    fun forDevice(tag: String): Pair<List<HelpResource>, Boolean> {
        val matching = active.filter { tag in it.deviceTags }
        return if (matching.isNotEmpty()) matching to false
        else active.filter { "android" in it.deviceTags && it.category == "getting-started" } to true
    }
}

/** Original public URLs only; no catalogue value can become an Intent, extra, grant or launch command. */
internal object HelpResourceUrls {
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private const val HTTPS_PORT = 443

    fun admitted(url: String, approvedHosts: Set<String>): Boolean {
        if (!com.goldenageretro.launcher.apps.ObtainiumBridge.validSource(url)) return false
        val parsed = URI(url)
        return !parsed.isOpaque && parsed.port in setOf(-1, HTTPS_PORT) &&
            parsed.host.lowercase(Locale.ROOT) in approvedHosts
    }

    /** Recognizes a plain original watch link, never a playlist, redirect or arbitrary nested URL. */
    fun youtubeVideo(url: String): String? = try {
        val parsed = URI(url)
        val host = parsed.host?.lowercase(Locale.ROOT)
        val id = when {
            host in setOf("youtube.com", "www.youtube.com") && parsed.rawPath == "/watch" &&
                parsed.rawQuery?.startsWith("v=") == true -> parsed.rawQuery.substring(2)
            host == "youtu.be" && parsed.rawQuery == null -> parsed.rawPath.removePrefix("/")
            else -> null
        }
        val original = parsed.scheme == "https" && parsed.userInfo == null && parsed.fragment == null
        id?.takeIf { original && VIDEO_ID.matches(it) }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: java.net.URISyntaxException) {
        null
    }
}
