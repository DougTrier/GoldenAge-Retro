/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.net.URI
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Declarative endpoint validation (baseline 492; INV-48, INV-49, INV-112): a definition is data checked against fixed
 * fields, placeholders, roles and ceilings, and no value can move the URL it builds off the connection's origin. The
 * hostile corpus is the URL-confusion and injection shapes of the published failures, not a guess at new ones.
 */
class ProviderEndpointTest {
    private val connection = ProviderConnection.create(UUID.randomUUID(), "Fixture provider", true, "https://api.example.com",
        ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer)!!

    private fun valid(): MutableMap<String, Any?> = linkedMapOf(
        "version" to 1, "origin" to "https://api.example.com", "mediaOrigins" to listOf("https://cdn.example.com"),
        "lookup" to linkedMapOf("path" to "/v1/games/{platform}/{title}.json",
            "query" to linkedMapOf("crc" to "{crc32}", "page" to "{page}", "format" to "json")),
        "maxPages" to 3, "timeoutSeconds" to 20, "maxResponseBytes" to 1_048_576, "maxMediaBytes" to 8_388_608,
        "imageRoles" to listOf("box", "screenshot"),
    )

    private fun check(data: Any?) = ProviderEndpointDefinition.validate(connection, data)

    private fun definition(data: Any? = valid()) = (check(data) as EndpointValidation.Valid).definition

    private fun refused(data: Any?, refusal: EndpointRefusal, field: String? = null) {
        val result = check(data)
        assertEquals("$data", EndpointValidation.Invalid(refusal, field), result)
    }

    private fun with(key: String, value: Any?) = valid().apply { put(key, value) }

    private fun withLookup(path: Any?, query: Any? = null) = with("lookup", linkedMapOf<String, Any?>("path" to path).apply {
        if (query != null) put("query", query)
    })

    @Test fun aValidDefinitionBuildsItsUrl() {
        val definition = definition()
        val url = definition.lookupUrl(mapOf(EndpointPlaceholder.Platform to "snes", EndpointPlaceholder.Title to "Super Metroid",
            EndpointPlaceholder.Crc32 to "d63ed5f8", EndpointPlaceholder.Page to "2"))
        assertEquals("https://api.example.com/v1/games/snes/Super%20Metroid.json?crc=d63ed5f8&page=2&format=json", url)
        assertEquals(setOf(EndpointPlaceholder.Platform, EndpointPlaceholder.Title, EndpointPlaceholder.Crc32, EndpointPlaceholder.Page),
            definition.placeholders)
        assertEquals(setOf(EndpointImageRole.Box, EndpointImageRole.Screenshot), definition.imageRoles)
        assertEquals("ProviderEndpointDefinition", definition.toString())
    }

    @Test fun hostileValuesNeverLeaveTheOrigin() {
        val hostile = listOf("@evil.example", "../../admin", "..", ".", "a/../../b", "%2F..%2Fevil", "x?admin=1", "x#frag",
            "x\r\nHost: evil.example", "x\nSet-Cookie: a=b", "https://evil.example/", "//evil.example", "\\\\evil.example\\x",
            "evil.example:443", "[::1]", "x&crc=forged", "a=b", "x y", "\u0000", "é✓🎮", "x%00y")
        val definition = definition()
        for (value in hostile) {
            for (slot in listOf(EndpointPlaceholder.Platform, EndpointPlaceholder.Title, EndpointPlaceholder.Crc32)) {
                val values = mapOf(EndpointPlaceholder.Platform to "snes", EndpointPlaceholder.Title to "t",
                    EndpointPlaceholder.Crc32 to "c", EndpointPlaceholder.Page to "1") + (slot to value)
                val url = definition.lookupUrl(values) ?: continue
                val uri = URI(url)
                assertEquals(url, "https", uri.scheme)
                assertEquals(url, "api.example.com", uri.host)
                assertEquals(url, -1, uri.port)
                assertNull(url, uri.rawFragment)
                assertNull(url, uri.rawUserInfo)
                assertEquals(url, 4, uri.rawPath.count { it == '/' })
                assertEquals(url, listOf("crc", "page", "format"), uri.rawQuery.split('&').map { it.substringBefore('=') })
                assertTrue(url, url.all { it.code in 0x21..0x7e })
                assertFalse(url, uri.rawPath.split('/').any { it == ".." || it == "." })
            }
        }
    }

    @Test fun missingEmptyOverlongOrOutOfRangeValuesBuildNothing() {
        val definition = definition()
        val base = mapOf(EndpointPlaceholder.Platform to "snes", EndpointPlaceholder.Title to "t",
            EndpointPlaceholder.Crc32 to "c", EndpointPlaceholder.Page to "1")
        assertTrue(definition.lookupUrl(base) != null)
        assertNull(definition.lookupUrl(base - EndpointPlaceholder.Title))
        assertNull(definition.lookupUrl(base + (EndpointPlaceholder.Title to "")))
        assertNull(definition.lookupUrl(base + (EndpointPlaceholder.Title to "x".repeat(ProviderEndpointDefinition.MAX_VALUE_CHARS + 1))))
        assertNull(definition.lookupUrl(base + (EndpointPlaceholder.Title to "\ud800")))
        for (page in listOf("0", "4", "-1", "1e3", "x", "99999999999")) assertNull(page, definition.lookupUrl(base + (EndpointPlaceholder.Page to page)))
    }

    @Test fun mediaComesOnlyFromDeclaredOrigins() {
        val definition = definition()
        assertTrue(definition.allowsMedia("https://api.example.com/img/1.png"))
        assertTrue(definition.allowsMedia("https://CDN.example.com:443/img/1.png"))
        for (url in listOf("http://cdn.example.com/x", "https://cdn.example.com:8443/x", "https://evil.example/x",
            "https://cdn.example.com.evil.example/x", "https://cdn.example.com@evil.example/x", "https://evil.example\\@cdn.example.com/",
            "https://evil.example#@cdn.example.com", "https://x.cdn.example.com/x", "cdn.example.com/x", "")) {
            assertFalse(url, definition.allowsMedia(url))
        }
    }

    @Test fun theOriginMustBeTheConnectionsOwn() {
        refused(with("origin", "https://evil.example"), EndpointRefusal.OriginMismatch, "origin")
        refused(with("origin", "https://api.example.com:8443"), EndpointRefusal.OriginMismatch, "origin")
        refused(with("origin", "http://api.example.com"), EndpointRefusal.BadOrigin, "origin")
        refused(with("origin", "https://user@api.example.com"), EndpointRefusal.BadOrigin, "origin")
        assertTrue(check(with("origin", "https://API.example.com:443/")) is EndpointValidation.Valid)
    }

    @Test fun mediaOriginsAreBoundedHttpsOrigins() {
        assertTrue(check(valid().apply { remove("mediaOrigins") }) is EndpointValidation.Valid)
        refused(with("mediaOrigins", listOf("http://cdn.example.com")), EndpointRefusal.BadOrigin, "mediaOrigins")
        refused(with("mediaOrigins", listOf("https://cdn.example.com/path")), EndpointRefusal.BadOrigin, "mediaOrigins")
        refused(with("mediaOrigins", listOf("https://cdn.example.com", "https://CDN.example.com")), EndpointRefusal.BadOrigin, "mediaOrigins")
        refused(with("mediaOrigins", listOf(7)), EndpointRefusal.BadOrigin, "mediaOrigins")
        refused(with("mediaOrigins", "https://cdn.example.com"), EndpointRefusal.WrongType, "mediaOrigins")
        val nine = (1..ProviderEndpointDefinition.MAX_MEDIA_ORIGINS + 1).map { "https://cdn$it.example.com" }
        refused(with("mediaOrigins", nine), EndpointRefusal.OutOfRange, "mediaOrigins")
    }

    @Test fun pathTemplatesAreUnreservedLiteralsAndKnownPlaceholders() {
        for (path in listOf("/v1/../admin", "/v1/./x", "/..", "//evil.example/x", "/v1//x", "/v1/%2F", "/v1/@evil",
            "/v1/a:b", "/v1/x?y=1", "/v1/x#y", "/v1/a b", "/v1/a\r\nb", "/v1/\\x", "/v1/é", "v1/x", "", "/v1/{title",
            "/v1/title}", "/v1/{{title}}", "/" + "a".repeat(ProviderEndpointDefinition.MAX_TEMPLATE_CHARS))) {
            refused(withLookup(path), EndpointRefusal.BadTemplate, "lookup.path")
        }
        refused(withLookup("/v1/{secret}"), EndpointRefusal.UnknownPlaceholder, "lookup.path")
        refused(withLookup("/v1/{password}"), EndpointRefusal.UnknownPlaceholder, "lookup.path")
        refused(withLookup("/v1/{}"), EndpointRefusal.UnknownPlaceholder, "lookup.path")
        refused(withLookup(7), EndpointRefusal.WrongType, "lookup.path")
        refused(with("lookup", linkedMapOf("query" to linkedMapOf("a" to "b"))), EndpointRefusal.MissingField, "lookup.path")
        assertTrue(check(withLookup("/")) is EndpointValidation.Valid)
        assertTrue(check(withLookup("/v1/games/")) is EndpointValidation.Valid)
        assertTrue(check(withLookup("/v1/...")) is EndpointValidation.Valid)
    }

    @Test fun queryTemplatesCannotCarryCredentialsOrInjection() {
        for (name in listOf("key", "apikey", "API_KEY", "token", "password", "devpassword", "sspassword", "secret", "auth")) {
            refused(withLookup("/x", linkedMapOf(name to "{title}")), EndpointRefusal.CredentialInQuery, "lookup.query")
        }
        for (template in listOf("a&b=c", "a=b", "%41", "a b", "a\r\nb", "{title", "@evil", "x#y")) {
            refused(withLookup("/x", linkedMapOf("q" to template)), EndpointRefusal.BadTemplate, "lookup.query")
        }
        for (name in listOf("a b", "a&b", "a=b", "", "x".repeat(65), "é")) {
            refused(withLookup("/x", linkedMapOf(name to "v")), EndpointRefusal.BadTemplate, "lookup.query")
        }
        refused(withLookup("/x", linkedMapOf("q" to "{token}")), EndpointRefusal.UnknownPlaceholder, "lookup.query")
        refused(withLookup("/x", linkedMapOf("q" to 5)), EndpointRefusal.WrongType, "lookup.query")
        refused(withLookup("/x", listOf("q")), EndpointRefusal.WrongType, "lookup.query")
        val many = linkedMapOf<String, Any?>().apply { (0..ProviderEndpointDefinition.MAX_QUERY).forEach { put("q$it", "v") } }
        refused(withLookup("/x", many), EndpointRefusal.OutOfRange, "lookup.query")
        assertTrue(check(withLookup("/x", linkedMapOf("empty" to ""))) is EndpointValidation.Valid)
    }

    @Test fun ceilingsAreHard() {
        val ceilings = mapOf("maxPages" to ProviderEndpointDefinition.MAX_PAGES, "timeoutSeconds" to ProviderEndpointDefinition.MAX_TIMEOUT_SECONDS,
            "maxResponseBytes" to ProviderEndpointDefinition.MAX_RESPONSE_BYTES, "maxMediaBytes" to ProviderEndpointDefinition.MAX_MEDIA_BYTES)
        for ((field, ceiling) in ceilings) {
            assertTrue(field, check(with(field, ceiling)) is EndpointValidation.Valid)
            assertTrue(field, check(with(field, ceiling.toLong())) is EndpointValidation.Valid)
            for (value in listOf<Any>(ceiling + 1, 0, -1, Long.MAX_VALUE)) refused(with(field, value), EndpointRefusal.OutOfRange, field)
            for (value in listOf<Any>("10", 1.5, true)) refused(with(field, value), EndpointRefusal.WrongType, field)
            refused(valid().apply { remove(field) }, EndpointRefusal.MissingField, field)
        }
        assertEquals(10, ProviderEndpointDefinition.MAX_PAGES)
        assertEquals(30, ProviderEndpointDefinition.MAX_TIMEOUT_SECONDS)
        assertEquals(4 * 1024 * 1024, ProviderEndpointDefinition.MAX_RESPONSE_BYTES)
        assertEquals(40 * 1024 * 1024, ProviderEndpointDefinition.MAX_MEDIA_BYTES)
    }

    @Test fun imageRolesComeFromTheFixedList() {
        assertTrue(check(with("imageRoles", emptyList<String>())) is EndpointValidation.Valid)
        assertTrue(check(with("imageRoles", EndpointImageRole.entries.map { it.wire })) is EndpointValidation.Valid)
        for (roles in listOf(listOf("video"), listOf("manual"), listOf("Box"), listOf("box", "box"), listOf(1), listOf<Any?>(null))) {
            refused(with("imageRoles", roles), EndpointRefusal.BadRole, "imageRoles")
        }
        refused(with("imageRoles", "box"), EndpointRefusal.WrongType, "imageRoles")
        refused(valid().apply { remove("imageRoles") }, EndpointRefusal.MissingField, "imageRoles")
    }

    @Test fun unknownFieldsAndVersionsAreRefused() {
        refused(with("script", "alert(1)"), EndpointRefusal.UnknownField)
        refused(with("headers", mapOf("Authorization" to "x")), EndpointRefusal.UnknownField)
        refused(with("lookup", linkedMapOf("path" to "/x", "method" to "POST")), EndpointRefusal.UnknownField)
        for (version in listOf<Any>(0, 2, -1, 99)) refused(with("version", version), EndpointRefusal.UnsupportedVersion, "version")
        refused(with("version", "1"), EndpointRefusal.WrongType, "version")
        refused(valid().apply { remove("version") }, EndpointRefusal.MissingField, "version")
        refused(null, EndpointRefusal.NotAnObject)
        refused(listOf(valid()), EndpointRefusal.NotAnObject)
        refused("{\"version\":1}", EndpointRefusal.NotAnObject)
        refused(mapOf(1 to "x"), EndpointRefusal.WrongType)
        val unknownText = check(with("password-field-X9", "hunter2"))
        assertEquals("the refused name is not echoed", EndpointValidation.Invalid(EndpointRefusal.UnknownField, null), unknownText)
    }
}
