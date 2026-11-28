/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID

/** Versioned bounded data, never serialized Android Intents, executable URLs or credentials. */
object GameProviderLocatorCodec {
    private const val VERSION = 1
    private const val MAX_BYTES = 4096
    private const val MAX_TEXT_BYTES = 2048
    private const val LOCAL = 1
    private const val ANDROID = 2
    private const val MOONLIGHT_ID = 3
    private const val MOONLIGHT_NAME = 4
    private const val STEAM_GAMENATIVE = 5
    private const val APP_SHORTCUT = 6
    private const val STEAM_LIBRARY = 7

    /** An unregistered locator has no encoding; adding an adapter requires an explicit versioned data shape. */
    fun encode(locator: GameProviderLocator): ByteArray? {
        val type = type(locator) ?: return null
        return try {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(VERSION)
                out.writeInt(type)
                write(out, locator)
            }
            bytes.toByteArray().takeIf { it.size <= MAX_BYTES }
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /** Unknown/hostile/truncated data refuses without allocating by an unchecked input length. */
    fun decode(bytes: ByteArray): GameProviderLocator? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        return try {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                require(input.readInt() == VERSION)
                val locator = read(input)
                require(input.available() == 0)
                locator
            }
        } catch (_: EOFException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun type(locator: GameProviderLocator): Int? = when (locator) {
        is LocalGameLocator -> LOCAL
        is AndroidGameLocator -> ANDROID
        is MoonlightGameLocator -> when (locator.app) {
            is MoonlightApplication.VerifiedId -> MOONLIGHT_ID
            is MoonlightApplication.ExactName -> MOONLIGHT_NAME
        }
        is GameNativeSteamLocator -> STEAM_GAMENATIVE
        is AppShortcutLocator -> APP_SHORTCUT
        is SteamLibraryLocator -> STEAM_LIBRARY
        else -> null
    }

    private fun write(out: DataOutputStream, locator: GameProviderLocator) {
        when (locator) {
            is LocalGameLocator -> out.uuid(locator.contentSetId)
            is AndroidGameLocator -> {
                out.text(locator.packageName)
                out.text(locator.activityName)
                out.writeLong(locator.userSerial)
            }
            is MoonlightGameLocator -> {
                out.uuid(locator.hostId)
                when (val app = locator.app) {
                    is MoonlightApplication.VerifiedId -> out.writeInt(app.id)
                    is MoonlightApplication.ExactName -> out.text(app.name)
                }
            }
            is GameNativeSteamLocator -> {
                out.writeInt(locator.appId)
                out.writeLong(locator.userSerial)
            }
            is AppShortcutLocator -> {
                out.text(locator.packageName)
                out.text(locator.shortcutId)
                out.writeLong(locator.userSerial)
            }
            is SteamLibraryLocator -> {
                out.writeInt(locator.appId)
                out.writeLong(locator.userSerial)
            }
        }
    }

    private fun read(input: DataInputStream): GameProviderLocator = when (input.readInt()) {
        LOCAL -> LocalGameLocator(input.uuid())
        ANDROID -> AndroidGameLocator(input.text(), input.text(), input.readLong())
        MOONLIGHT_ID -> MoonlightGameLocator(input.uuid(), MoonlightApplication.VerifiedId(input.readInt()))
        MOONLIGHT_NAME -> MoonlightGameLocator(input.uuid(), MoonlightApplication.ExactName(input.text()))
        STEAM_GAMENATIVE -> GameNativeSteamLocator(input.readInt(), input.readLong())
        APP_SHORTCUT -> AppShortcutLocator(input.text(), input.text(), input.readLong())
        STEAM_LIBRARY -> SteamLibraryLocator(input.readInt(), input.readLong())
        else -> throw IllegalArgumentException("Unknown provider locator type")
    }

    private fun DataOutputStream.uuid(value: UUID) {
        writeLong(value.mostSignificantBits)
        writeLong(value.leastSignificantBits)
    }

    private fun DataInputStream.uuid() = UUID(readLong(), readLong())

    private fun DataOutputStream.text(value: String) {
        val encoded = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        val bytes = ByteArray(encoded.remaining())
        encoded.get(bytes)
        require(bytes.size in 1..MAX_TEXT_BYTES)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.text(): String {
        val count = readInt()
        require(count in 1..MAX_TEXT_BYTES && count <= available())
        val bytes = ByteArray(count)
        readFully(bytes)
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
}
