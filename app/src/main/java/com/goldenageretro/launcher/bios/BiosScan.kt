/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.bios

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/** A scan on this page takes precedence over a slower read of the previous inventory. */
internal data class BiosInventory(val result: BiosScan.Result? = null, val saved: Boolean = true) {
    fun withStored(previous: BiosScan.Result?): BiosInventory =
        if (result == null) copy(result = previous) else this
}

/**
 * Looks through whole storage volumes for BIOS files, read only (baseline 1051, INV-632; Doug, 2026-10-28: "we can scan
 * anywhere on the internal or external storage. Not everyone is going to name it the same"). A file whose size is a
 * BIOS image size is read and recognised by its MD5, whatever it is called; a file only named like a BIOS is reported
 * as not recognised, never as a BIOS for a system. Other apps' private folders (Android/data, Android/obb) and links
 * are never entered, and nothing is written.
 */
internal object BiosScan {
    /** One file found: [platforms] it is recognised for by checksum, or empty when it is only named like a BIOS. */
    data class Found(val path: String, val name: String, val platforms: Set<String>)

    data class Result(val at: Long, val files: Int, val found: List<Found>, val complete: Boolean)

    /** A game file this size or larger with a game's own extension is a game, not read (cartridge sizes match BIOS sizes). */
    private const val GAME_SIZE = 64L * 1024
    private const val MAX_FILES = 2_000_000
    private const val MAX_DEPTH = 24
    private val GAME_EXTENSIONS = setOf("nes", "fds", "sfc", "smc", "gba", "gbc", "gb", "n64", "z64", "v64", "nds", "3ds", "cia",
        "iso", "cso", "chd", "cue", "gdi", "cdi", "pbp", "rvz", "wbfs", "gcm", "xci", "nsp", "md", "gen", "smd", "sms", "gg",
        "pce", "lnx", "a26", "a78", "ngp", "ngc", "ws", "wsc", "32x", "vb", "min", "sg", "col", "int", "xiso", "xex", "vpk")
    private val NAMED = setOf("dc_boot.bin", "dc_flash.bin", "bios7.bin", "bios9.bin", "disksys.rom", "lynxboot.img",
        "sega_101.bin", "mpr-17933.bin", "mcpx_1.0.bin", "ppge_atlas.zim", "5200.rom", "7800 bios (u).rom", "panafz10.bin")
    private val NAMED_EXTENSIONS = setOf("bin", "rom", "img", "pce", "zip", "7z", "zim", "erom", "rom1")

    /** Whether [name], or its folder [inBiosFolder], says BIOS; recognition still needs the checksum. */
    fun namedLikeBios(name: String, inBiosFolder: Boolean): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        val ext = lower.substringAfterLast('.', "")
        return lower.startsWith("[bios]") || lower in NAMED || lower.matches(Regex("syscard[1-3]\\.pce")) ||
            (ext in NAMED_EXTENSIONS && (lower.contains("bios") || lower.startsWith("scph") || inBiosFolder))
    }

    fun scanAndSave(
        roots: List<File>,
        identity: BiosIdentity,
        isActive: () -> Boolean,
        progress: (Int) -> Unit,
        listChildren: (File) -> Array<File>? = File::listFiles,
        save: (Result) -> Boolean,
    ): BiosInventory {
        if (roots.isEmpty() || identity.sizes.isEmpty()) throw IOException("BIOS scan unavailable")
        val result = scan(roots, identity, System.currentTimeMillis(), isActive, progress, listChildren)
        if (!isActive()) throw CancellationException("BIOS scan cancelled")
        return BiosInventory(result, saved = result.complete && save(result))
    }

    /**
     * Walks [roots] read-only (INV-632, INV-EX-06). Intentional policy exclusions (symbolic links and top-level
     * `Android/data` or `Android/obb`) do not compromise completeness, whereas any unreadable directory at any depth,
     * depth-cap truncation, or candidate checksum read error marks `complete = false` so a partial scan never replaces
     * the last complete saved inventory.
     */
    fun scan(roots: List<File>, identity: BiosIdentity, now: Long, isActive: () -> Boolean,
        progress: (Int) -> Unit = {}, listChildren: (File) -> Array<File>? = File::listFiles): Result {
        val found = ArrayList<Found>()
        var files = 0
        var complete = true
        volumes@ for (root in roots) {
            val base = try { root.canonicalFile } catch (_: IOException) { complete = false; continue }
            val stack = ArrayDeque<Pair<File, Int>>().apply { add(base to 0) }
            while (stack.isNotEmpty()) {
                if (!isActive() || files >= MAX_FILES) { complete = false; break@volumes }
                val (dir, depth) = stack.removeLast()
                val children = listChildren(dir)
                if (children == null) {
                    complete = false
                    continue
                }
                val inBiosFolder = dir.name.equals("bios", ignoreCase = true)
                for (child in children) {
                    if (!isActive() || files >= MAX_FILES) { complete = false; break@volumes }
                    if (Files.isSymbolicLink(child.toPath())) continue
                    if (child.isDirectory) {
                        if (privateFolder(base, child)) continue
                        if (depth < MAX_DEPTH) stack.add(child to depth + 1) else complete = false
                        continue
                    }
                    if (!child.isFile) continue
                    files++
                    if (files % 500 == 0) progress(files)
                    val checked = check(child, identity, inBiosFolder)
                    if (checked.readFailed) complete = false
                    checked.found?.let { found += it }
                }
            }
        }
        return Result(now, files, found.sortedBy { it.path.lowercase(Locale.ROOT) }, complete)
    }

    /** Android/data and Android/obb at a volume's top: other apps' private folders. */
    private fun privateFolder(base: File, dir: File): Boolean =
        dir.parentFile?.name == "Android" && dir.parentFile?.parentFile == base && dir.name in setOf("data", "obb")

    private data class CheckOutcome(val found: Found?, val readFailed: Boolean = false)

    private fun check(file: File, identity: BiosIdentity, inBiosFolder: Boolean): CheckOutcome {
        val size = file.length()
        val name = file.name
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val named = namedLikeBios(name, inBiosFolder)
        val read = size in identity.sizes && (size < GAME_SIZE || ext !in GAME_EXTENSIONS)
        val hash = if (read) md5(file) else null
        val readFailed = read && hash == null
        val platforms = if (hash != null) identity.platforms(size, hash) else emptySet()
        val found = when {
            platforms.isNotEmpty() -> Found(file.path, name, platforms)
            named -> Found(file.path, name, emptySet())
            else -> null
        }
        return CheckOutcome(found, readFailed)
    }

    private fun md5(file: File): String? = try {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    } catch (_: Exception) { null }
}

/** One system of the person's Library and the BIOS files found for it (INV-632): recognised by checksum, or none. */
internal data class BiosStatusRow(val platformId: String, val games: Long, val present: List<BiosScan.Found>)

internal object BiosStatus {
    /**
     * A row for each system in [library] (platform, games) that libretro lists a BIOS for, in the Library's order: the
     * files recognised for it, empty when none was found. Systems without one in the table get no row.
     */
    fun rows(library: List<Pair<String, Long>>, result: BiosScan.Result, known: Set<String>): List<BiosStatusRow> =
        library.filter { (platform, games) -> games > 0 && platform in known }.map { (platform, games) ->
            BiosStatusRow(platform, games, result.found.filter { platform in it.platforms })
        }

    /** Files named like a BIOS that no checksum recognised. */
    fun unrecognised(result: BiosScan.Result): List<BiosScan.Found> = result.found.filter { it.platforms.isEmpty() }
}
