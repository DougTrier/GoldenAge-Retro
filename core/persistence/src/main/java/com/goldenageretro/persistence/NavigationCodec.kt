/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID

internal class NavigationPayload internal constructor(bytes: ByteArray) {
    private val content = bytes.copyOf()
    val size: Int get() = content.size
    fun bytes(): ByteArray = content.copyOf()
}
internal sealed interface NavigationDecoded {
    data class State(val value: NavigationState) : NavigationDecoded
    data class UnsupportedVersion(val version: Int) : NavigationDecoded
    data object Invalid : NavigationDecoded
}

/** A data codec only. Availability and safe fallback resolution are required before rendering. */
internal object NavigationCodec {
    const val MAX_BYTES = 32 * 1024
    private const val MAGIC = 0x4741524E
    private const val VERSION = 1

    fun encode(state: NavigationState): NavigationPayload {
        val frozen = when (state) {
            is PaneNavigation -> state.copy(history = state.history.take(33).toList()).also { it.validateHistory() }
            is WorkspaceNavigation -> state
        }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC); out.writeInt(VERSION); out.tag(frozen.kind)
            when (frozen) {
                is WorkspaceNavigation -> out.tag(frozen.activePane)
                is PaneNavigation -> {
                    out.location(frozen.current); out.writeInt(frozen.history.size)
                    frozen.history.forEach { out.location(it) }
                }
            }
        }
        require(bytes.size() <= MAX_BYTES)
        return NavigationPayload(bytes.toByteArray())
    }

    fun decode(bytes: ByteArray): NavigationDecoded {
        if (bytes.size !in 8..MAX_BYTES) return NavigationDecoded.Invalid
        return try {
            DataInputStream(ByteArrayInputStream(bytes.copyOf())).use { input ->
                require(input.readInt() == MAGIC)
                val version = input.readInt()
                if (version > VERSION) return NavigationDecoded.UnsupportedVersion(version)
                require(version == VERSION)
                val kind = input.tag<CheckpointKind>()
                val state = if (kind == CheckpointKind.Workspace) WorkspaceNavigation(input.tag()) else {
                    val location = input.location()
                    val size = input.readInt(); require(size in 0..32)
                    PaneNavigation(location, buildList { repeat(size) { add(input.location()) } })
                }
                require(state.kind == kind && input.available() == 0)
                NavigationDecoded.State(state)
            }
        } catch (_: IllegalArgumentException) { NavigationDecoded.Invalid }
        catch (_: IOException) { NavigationDecoded.Invalid }
    }

    private fun DataOutputStream.text(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8); writeInt(bytes.size); write(bytes)
    }
    private fun DataInputStream.text(limit: Int): String {
        val size = readInt(); require(size in 0..limit && size <= available())
        val bytes = ByteArray(size); readFully(bytes)
        return String(bytes, Charsets.UTF_8).also { require(it.toByteArray(Charsets.UTF_8).contentEquals(bytes)) }
    }
    private fun DataOutputStream.tag(value: Enum<*>) = text(value.name)
    private inline fun <reified T : Enum<T>> DataInputStream.tag(): T = enumValueOf(text(64))
    private fun DataOutputStream.id(value: UUID) = text(value.toString())
    private fun DataInputStream.id(): UUID = text(36).let { value -> UUID.fromString(value).also { require(it.toString() == value) } }
    private fun DataOutputStream.optionalId(value: UUID?) { writeBoolean(value != null); value?.let { id(it) } }
    private fun DataInputStream.flag(): Boolean = when (readUnsignedByte()) { 0 -> false; 1 -> true; else -> throw IllegalArgumentException("Invalid flag") }
    private fun DataInputStream.optionalId(): UUID? = if (flag()) id() else null
    private fun DataOutputStream.anchor(value: ContentAnchor?) {
        writeBoolean(value != null); value?.let { text(it.token.value); writeInt(it.fraction) }
    }
    private fun DataInputStream.anchor(): ContentAnchor? = if (flag()) ContentAnchor(NavigationToken(text(96)), readInt()) else null

    private fun DataOutputStream.location(value: NavigationLocation) {
        tag(value.pane)
        when (value) {
            is ManualLocation -> {
                text(value.article.value); writeInt(value.contentRevision); text(value.query); anchor(value.anchor); tag(value.focus)
                writeBoolean(value.focusedLink != null); value.focusedLink?.let { text(it.value) }
            }
            is SettingsLocation -> {
                tag(value.section)
                when (val scope = value.scope) {
                    NavigationScope.Global -> writeByte(0)
                    is NavigationScope.Platform -> { writeByte(1); id(scope.id) }
                    is NavigationScope.Game -> { writeByte(2); id(scope.id) }
                    is NavigationScope.DeviceProfile -> { writeByte(3); id(scope.id) }
                }
                writeBoolean(value.field != null); value.field?.let { text(it.wire) }
                text(value.query); anchor(value.anchor); tag(value.focus)
            }
            is BrowseLocation -> {
                tag(value.tab); optionalId(value.platformId); text(value.query); tag(value.sort); tag(value.availability)
                writeBoolean(value.minimumRatingTenths != null); value.minimumRatingTenths?.let { writeInt(it) }
                optionalId(value.ratingSourceId); optionalId(value.selectedGameId)
                writeBoolean(value.anchor != null); value.anchor?.let { id(it.gameId); writeInt(it.fraction) }
                tag(value.focus); writeBoolean(value.alphabet != null); value.alphabet?.let { tag(it.bucket); tag(it.priorSort) }
            }
        }
    }

    private fun DataInputStream.location(): NavigationLocation = when (tag<NavigationPane>()) {
        NavigationPane.Manual -> ManualLocation(NavigationToken(text(96)), readInt(), text(1024), anchor(), tag(),
            if (flag()) NavigationToken(text(96)) else null)
        NavigationPane.Settings -> {
            val section = tag<SettingsSection>()
            val scope = when (readUnsignedByte()) {
                0 -> NavigationScope.Global
                1 -> NavigationScope.Platform(id())
                2 -> NavigationScope.Game(id())
                3 -> NavigationScope.DeviceProfile(id())
                else -> throw IllegalArgumentException("Invalid scope")
            }
            val field = if (flag()) text(96).let { wire -> SettingKey.entries.singleOrNull { it.wire == wire }
                ?: throw IllegalArgumentException("Unregistered field") } else null
            SettingsLocation(section, scope, field, text(1024), anchor(), tag())
        }
        NavigationPane.Browse -> {
            val tab = tag<BrowseTab>(); val platform = optionalId(); val query = text(1024)
            val sort = tag<BrowseSort>(); val availability = tag<LibraryAvailability>()
            val minimum = if (flag()) readInt() else null; val source = optionalId(); val selected = optionalId()
            val anchor = if (flag()) GameAnchor(id(), readInt()) else null
            val focus = tag<BrowseFocus>(); val alphabet = if (flag()) AlphabetPosition(tag(), tag()) else null
            BrowseLocation(tab, platform, query, sort, availability, minimum, source, selected, anchor, focus, alphabet)
        }
    }
}
