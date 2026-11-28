/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.JsonException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale

/** Why a picked file is not a driver package Goldenage will describe. Each rule refuses with its own reason. */
internal enum class DriverPackageRefusal {
    /** Larger than [DriverPackageInspector.MAX_ARCHIVE_BYTES]; not read at all. */
    TooLarge,
    /** No zip end record. */
    NotZip,
    /** ZIP64, several disks, encryption, a compression other than stored or deflate, or a second name field. */
    UnsupportedZip,
    /** The directory or a local header is inconsistent with itself, with the other, or with the end record. */
    MalformedDirectory,
    /** Bytes no entry accounts for, or entries that overlap: a prefix, gap, dangling entry, trailing data or zip bomb. */
    HiddenData,
    TooManyEntries,
    /** An absolute, climbing, backslash, control, device or otherwise unsafe entry name. */
    UnsafeEntryName,
    /** A symbolic link entry. */
    LinkEntry,
    /** Two entries one file system could treat as the same name. */
    DuplicateEntry,
    /** An entry, or the archive in total, would expand past its bound or by more than [DriverPackageZip.MAX_RATIO] times. */
    EntryTooLarge,
    /** An entry's data does not match its CRC-32 or declared size, or does not inflate. */
    CorruptEntry,
    /** No `meta.json` at the archive root. */
    NoMetadata,
    /** `meta.json` is not strict UTF-8 JSON holding one object. */
    MetadataUnreadable,
    /** `schemaVersion` is missing or is not 1. */
    UnsupportedSchema,
    /** `meta.json` has a field schema 1 does not define. */
    UnknownField,
    /** A schema 1 field is missing, of the wrong type, out of bounds or unsafe; the detail names the field. */
    BadField,
    /** `libraryName` is not an entry at the archive root. */
    LibraryMissing,
    /** A `.so` entry is shorter than its own ELF header or its program or section headers run past its end. */
    ElfTruncated,
    /** A `.so` entry is not a little-endian ELF64 AArch64 shared object as Android's linker requires. */
    NotArm64Elf,
    /** The file's bytes changed between the reads that hashed and inspected it. */
    ChangedWhileRead,
    /** The picked document is not a seekable file (a pipe or stream). */
    NotSeekable,
    /** The link is not a document the user picked through the system picker. */
    NotAPickedDocument,
    /** The file could not be read. */
    Unreadable,
}

/**
 * The fields a schema 1 `meta.json` declares, as the package itself states them (Dolphin's GpuDriverMetadataV1 requires all
 * nine keys; PPSSPP reads the same file). Self-declared: nothing here is verified, and no GPU compatibility is taken
 * from it (proposed INV-D); [vendor] is the driver's author, for example Mesa, not a GPU.
 */
internal data class DeclaredDriverMetadata(
    val name: String,
    val description: String,
    val author: String,
    val packageVersion: String,
    val vendor: String,
    val driverVersion: String,
    val minApi: Int,
    val libraryName: String,
)

internal sealed interface PackageInspection {
    /** Every rule passed. [libraries] are the archive's `.so` entries, each an ELF64 AArch64 shared object header. */
    data class Valid(val declared: DeclaredDriverMetadata, val libraries: List<String>, val entries: Int) : PackageInspection

    /** [detail] is the archive's own entry or field name, made safe to carry; never shown as an instruction. */
    data class Refused(val reason: DriverPackageRefusal, val detail: String? = null) : PackageInspection
}

/** `meta.json` schema 1, read strictly with the project's bounded JSON reader. */
internal object DriverMetadataFormat {
    const val SCHEMA_VERSION = 1L
    private const val MAX_TEXT = 128
    private const val MAX_DESCRIPTION = 2048
    private const val MAX_API = 1000L
    private val TEXT_FIELDS = listOf("name", "author", "packageVersion", "vendor", "driverVersion")
    private val FIELDS = setOf("schemaVersion", "description", "minApi", "libraryName") + TEXT_FIELDS

    sealed interface Read {
        data class Parsed(val declared: DeclaredDriverMetadata) : Read
        data class Refused(val reason: DriverPackageRefusal, val field: String? = null) : Read
    }

    fun parse(bytes: ByteArray): Read {
        val text = utf8(bytes) ?: return Read.Refused(DriverPackageRefusal.MetadataUnreadable)
        val root = try {
            Json.parse(text, maxDepth = 2) as? Map<*, *>
        } catch (_: JsonException) {
            null
        } ?: return Read.Refused(DriverPackageRefusal.MetadataUnreadable)
        if (root["schemaVersion"] != SCHEMA_VERSION) return Read.Refused(DriverPackageRefusal.UnsupportedSchema)
        root.keys.firstOrNull { it !in FIELDS }?.let {
            return Read.Refused(DriverPackageRefusal.UnknownField, DriverPackageZip.shown(it.toString()))
        }
        val values = HashMap<String, String>()
        for (field in TEXT_FIELDS) {
            values[field] = text(root[field], MAX_TEXT, lines = false) ?: return Read.Refused(DriverPackageRefusal.BadField, field)
        }
        if (values.getValue("name").isBlank()) return Read.Refused(DriverPackageRefusal.BadField, "name")
        val description = text(root["description"], MAX_DESCRIPTION, lines = true)
            ?: return Read.Refused(DriverPackageRefusal.BadField, "description")
        val minApi = (root["minApi"] as? Long)?.takeIf { it in 1..MAX_API }?.toInt()
            ?: return Read.Refused(DriverPackageRefusal.BadField, "minApi")
        // One plain file name at the root, a shared object: the file the emulator will load.
        val library = (root["libraryName"] as? String)?.takeIf {
            '/' !in it && DriverPackageZip.safeName(it, allowDirectory = false) && it.lowercase(Locale.ROOT).endsWith(".so")
        } ?: return Read.Refused(DriverPackageRefusal.BadField, "libraryName")
        return Read.Parsed(DeclaredDriverMetadata(values.getValue("name"), description, values.getValue("author"),
            values.getValue("packageVersion"), values.getValue("vendor"), values.getValue("driverVersion"), minApi, library))
    }

    /** A string within [max] characters with no controls (line breaks and tabs only when [lines]) or format characters. */
    private fun text(value: Any?, max: Int, lines: Boolean): String? {
        val text = value as? String ?: return null
        if (text.length > max) return null
        val unsafe = text.any {
            (it.isISOControl() && !(lines && (it == '\n' || it == '\t'))) || Character.getType(it) == Character.FORMAT.toInt()
        }
        return text.takeUnless { unsafe }
    }

    /** Strict UTF-8 with no byte-order mark: a reader that kept the mark would see a different first key. */
    private fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            .takeUnless { it.startsWith('\uFEFF') }
    } catch (_: CharacterCodingException) {
        null
    }
}

/**
 * The ELF header checks Android's linker makes before it loads a library (bionic ElfReader::VerifyElfHeader and
 * CheckFileRange): magic, 64-bit class, little-endian, current version, shared object, AArch64, the 64-bit header and
 * entry sizes, a section-name index, and program and section header tables inside the file. A check of bytes only;
 * nothing is loaded.
 */
internal object Arm64Elf {
    const val HEADER_BYTES = 64
    private const val CLASS_64 = 2
    private const val LITTLE_ENDIAN = 1
    private const val CURRENT = 1
    private const val SHARED_OBJECT = 3
    private const val AARCH64 = 183
    private const val PROGRAM_HEADER_BYTES = 56
    private const val SECTION_HEADER_BYTES = 64

    /** Null when [header], the first bytes of a library of [size] bytes, passes; else why it does not. */
    fun refusal(header: ByteArray, size: Long): DriverPackageRefusal? {
        if (size < HEADER_BYTES || header.size < HEADER_BYTES) return DriverPackageRefusal.ElfTruncated
        fun at(index: Int) = header[index].toInt() and 0xff
        fun half(index: Int) = at(index) or (at(index + 1) shl 8)
        fun word(index: Int) = half(index).toLong() or (half(index + 2).toLong() shl 16)
        fun long(index: Int) = word(index) or (word(index + 4) shl 32)
        val shape = at(0) == 0x7f && at(1) == 'E'.code && at(2) == 'L'.code && at(3) == 'F'.code &&
            at(4) == CLASS_64 && at(5) == LITTLE_ENDIAN && at(6) == CURRENT && half(16) == SHARED_OBJECT &&
            half(18) == AARCH64 && word(20) == CURRENT.toLong() && half(52) == HEADER_BYTES &&
            half(54) == PROGRAM_HEADER_BYTES && half(58) == SECTION_HEADER_BYTES && half(62) != 0
        if (!shape) return DriverPackageRefusal.NotArm64Elf
        val programOffset = long(32)
        val programCount = half(56)
        val sectionOffset = long(40)
        val sectionCount = half(60)
        if (programCount == 0 || programOffset < HEADER_BYTES || sectionCount == 0 || sectionOffset < HEADER_BYTES ||
            half(62) >= sectionCount) return DriverPackageRefusal.NotArm64Elf
        // Unsigned offsets past Long.MAX_VALUE read as negative and were refused above as below the header.
        val programEnd = programOffset + programCount.toLong() * PROGRAM_HEADER_BYTES
        val sectionEnd = sectionOffset + sectionCount.toLong() * SECTION_HEADER_BYTES
        if (programEnd > size || sectionEnd > size) return DriverPackageRefusal.ElfTruncated
        return null
    }
}

/**
 * Inspects a user-picked driver package (IMP-04.01; INV-61, INV-147; IMPLEMENTATION-BASELINE-557) without executing,
 * extracting, loading or installing anything: the zip directory and headers are read, every entry's bytes are checked
 * against its CRC-32 through a fixed buffer, and only `meta.json` and the first [Arm64Elf.HEADER_BYTES] bytes of each `.so`
 * are kept in memory. The user installs a package inside the emulator, through the emulator's own picker.
 */
internal object DriverPackageInspector {
    /** The largest package read; a proposed bound, raised only with a measurement of a real package. */
    const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
    const val METADATA = "meta.json"
    const val MAX_METADATA_BYTES = 64L * 1024

    fun inspect(bytes: PackageBytes, ensureActive: () -> Unit = {}): PackageInspection {
        if (bytes.size > MAX_ARCHIVE_BYTES) return PackageInspection.Refused(DriverPackageRefusal.TooLarge)
        val entries = when (val listing = DriverPackageZip.entries(bytes, ensureActive)) {
            is DriverPackageZip.Listing.Refused -> return PackageInspection.Refused(listing.reason, listing.detail)
            is DriverPackageZip.Listing.Entries -> listing.entries
        }
        val files = entries.filterNot { it.directory }
        // Exactly the root name the emulators read; a same-named entry in any other case was refused as a duplicate.
        val metadata = files.singleOrNull { it.name == METADATA } ?: return PackageInspection.Refused(DriverPackageRefusal.NoMetadata)
        if (metadata.size > MAX_METADATA_BYTES) return PackageInspection.Refused(DriverPackageRefusal.EntryTooLarge, METADATA)
        var metadataBytes = ByteArray(0)
        val headers = LinkedHashMap<ZipRecord, ByteArray>()
        for (entry in files) {
            ensureActive()
            val library = library(entry.name)
            val keep = when {
                entry === metadata -> metadata.size.toInt()
                library -> Arm64Elf.HEADER_BYTES
                else -> 0
            }
            val kept = when (val read = DriverPackageZip.contents(bytes, entry, keep, ensureActive)) {
                is DriverPackageZip.Contents.Refused -> return PackageInspection.Refused(read.reason, DriverPackageZip.shown(entry.name))
                is DriverPackageZip.Contents.Verified -> read.kept
            }
            if (entry === metadata) metadataBytes = kept else if (library) headers[entry] = kept
        }
        val declared = when (val read = DriverMetadataFormat.parse(metadataBytes)) {
            is DriverMetadataFormat.Read.Refused -> return PackageInspection.Refused(read.reason, read.field)
            is DriverMetadataFormat.Read.Parsed -> read.declared
        }
        if (files.none { it.name == declared.libraryName }) {
            return PackageInspection.Refused(DriverPackageRefusal.LibraryMissing, DriverPackageZip.shown(declared.libraryName))
        }
        // Every shared object, not only the named one: the emulator's loader may open any of them.
        for ((entry, header) in headers) {
            Arm64Elf.refusal(header, entry.size)?.let { return PackageInspection.Refused(it, DriverPackageZip.shown(entry.name)) }
        }
        return PackageInspection.Valid(declared, headers.keys.map { it.name }, entries.size)
    }

    private fun library(name: String) = name.substringAfterLast('/').lowercase(Locale.ROOT).endsWith(".so")
}

/**
 * The whole inspection of one picked file: its SHA-256 identity, the inspection, and the SHA-256 again, so the identity
 * recorded is the bytes inspected (a file rewritten between the reads is refused). Pure: the Android reader supplies the
 * bytes. Cancellation from [ensureActive] propagates and is never reported as a result.
 */
internal object DriverPackages {
    private const val BUFFER = 64 * 1024

    fun inspect(bytes: PackageBytes, source: PackageSource, inspectedAt: Long, ensureActive: () -> Unit = {}): DriverPackage {
        fun refused(reason: DriverPackageRefusal) =
            DriverPackage(null, bytes.size, source, PackageInspection.Refused(reason), inspectedAt)
        if (bytes.size > DriverPackageInspector.MAX_ARCHIVE_BYTES) return refused(DriverPackageRefusal.TooLarge)
        return try {
            val before = sha256(bytes, ensureActive) ?: return refused(DriverPackageRefusal.ChangedWhileRead)
            val inspection = DriverPackageInspector.inspect(bytes, ensureActive)
            if (sha256(bytes, ensureActive) != before) return refused(DriverPackageRefusal.ChangedWhileRead)
            DriverPackage(before, bytes.size, source, inspection, inspectedAt)
        } catch (_: IOException) {
            refused(DriverPackageRefusal.Unreadable)
        }
    }

    /** The SHA-256 of exactly [PackageBytes.size] bytes, or null when the file is shorter or longer than that now. */
    fun sha256(bytes: PackageBytes, ensureActive: () -> Unit): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        var position = 0L
        while (position < bytes.size) {
            ensureActive()
            val count = bytes.read(position, buffer, 0, minOf(BUFFER.toLong(), bytes.size - position).toInt())
            if (count <= 0) return null
            digest.update(buffer, 0, count)
            position += count
        }
        if (bytes.read(position, buffer, 0, 1) != -1) return null
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
