/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.content.Context
import android.content.res.Resources
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Immutable presentation only. A damaged package cannot change a stored choice or expose a key. */
internal class GenreSqlLabels private constructor(values: Map<String, String>, val fromSql: Boolean,
    private val language: String? = null) {
    val values: Map<String, String> = Collections.unmodifiableMap(HashMap(values))

    fun label(resources: Resources, id: String): String {
        val locale = resources.configuration.locales[0] ?: Locale.ENGLISH
        // Developer expansion/RTL must exercise generated default resources, not hide hardcoded English.
        if (locale.toLanguageTag() in setOf("en-XA", "ar-XB") || supportedTag(locale) != language) {
            return resources.getString(GenreLabels.resource(id))
        }
        return values[id] ?: resources.getString(GenreLabels.resource(id))
    }

    companion object {
        val FALLBACK = GenreSqlLabels(emptyMap(), false)

        /** Unique derived file, bounded copy and read-only bundled engine; never opens the library store. */
        suspend fun load(context: Context, locale: Locale,
            input: () -> InputStream = { context.assets.open("genre-strings.sqlite") }): GenreSqlLabels =
            withContext(Dispatchers.IO) {
                var temporary: File? = null
                try {
                    coroutineContext.ensureActive()
                    temporary = ownedTemporary(context)
                    val activeContext = coroutineContext
                    input().use { source ->
                        temporary.outputStream().use { output ->
                            GenreLabelPackageIo.copy(source, output) { activeContext.ensureActive() }
                        }
                    }
                    coroutineContext.ensureActive()
                    read(context, temporary, locale)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    FALLBACK
                } finally {
                    // No shared publication/open-file replacement. Only our unique file can be removed.
                    discardOwnedTemporary(temporary)
                }
            }

        /** Explicit hash seam is for isolated fixtures; the production caller always uses build identity. */
        internal fun read(context: Context, file: File, locale: Locale,
            expectedHash: String = GenreStringIdentity.SHA256): GenreSqlLabels {
            check(Looper.myLooper() != Looper.getMainLooper()) { "SQL labels must load off main" }
            return try {
                GenreLabelPackageIo.validate(file, expectedHash)
                // Build-bound English hashes avoid changing resource configuration or downloading language splits.
                val english = GenreStringIdentity.ENGLISH_SHA256
                BundledSQLiteDriver().open(file.canonicalPath,
                    SQLITE_OPEN_READONLY or SQLITE_OPEN_NOFOLLOW).use { connection ->
                    val localized = GenreLabelSqlSchema.read(connection, english)
                    val tag = supportedTag(locale)
                    val selectedLanguage = if (tag in localized) tag else "en"
                    val selected = localized.getValue(selectedLanguage)
                    GenreSqlLabels(GenreLabels.rows.associate { row ->
                        row.id to selected.getValue(context.resources.getResourceEntryName(row.resource))
                    }, true, selectedLanguage)
                }
            } catch (_: Exception) { FALLBACK }
        }

        private fun ownedTemporary(context: Context): File {
            val root = File(context.cacheDir, "genre-string-package")
            check((root.isDirectory || root.mkdir()) && !Files.isSymbolicLink(root.toPath()))
            return File.createTempFile("package-", ".sqlite", root)
        }

        private fun discardOwnedTemporary(file: File?) {
            file?.let { if (!Files.isSymbolicLink(it.toPath())) it.delete() }
        }

        private fun supportedTag(locale: Locale): String = when (locale.language) {
            "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "zh-Hant" else "zh-Hans"
            else -> locale.language
        }

        internal fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}

/** Fixed package envelope. Both copy routes enforce the same actual-byte limit. */
private object GenreLabelPackageIo {
    private const val MAX_BYTES = 1024 * 1024
    private const val BUFFER_BYTES = 8192
    private const val HEADER_BYTES = 16

    fun copy(input: InputStream, output: OutputStream, checkActive: () -> Unit = {}) {
        val buffer = ByteArray(BUFFER_BYTES)
        var copied = 0
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            copied += count
            check(copied <= MAX_BYTES)
            output.write(buffer, 0, count)
        }
    }

    fun validate(file: File, expectedHash: String) {
        check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
        check(file.length() in HEADER_BYTES..MAX_BYTES.toLong())
        val bytes = file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            copy(input, output)
            output.toByteArray()
        }
        check(GenreSqlLabels.hash(bytes) == expectedHash)
        val signature = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        check(bytes.copyOfRange(0, HEADER_BYTES).contentEquals(signature))
    }
}

/** Exact format1 SQL shape and approval rules, independent of the selected display language. */
private object GenreLabelSqlSchema {
    private const val APPLICATION_ID = 1195463507L
    private const val FORMAT_VERSION = 1L
    private const val CATALOG_VERSION = 1L
    private const val MAX_ROWS = 225
    private const val MAX_SCHEMA_OBJECTS = 4
    private const val METADATA_FIELDS = 2
    private const val COLUMN_TYPE = 2
    private const val COLUMN_NOT_NULL = 3
    private const val COLUMN_PRIMARY_KEY = 5
    private const val MAX_TEXT_BYTES = 1024
    private const val ASCII_CONTROL_END = 32
    private const val ASCII_DELETE = 127
    private const val EXTENDED_CONTROL_END = 159

    private enum class Field(val column: String) {
        KEY("key"), LOCALE("locale"), TEXT("text"), SOURCE_HASH("source_sha"),
        TEXT_HASH("text_sha"), REVIEW("review_state")
    }
    private data class Column(val name: String, val type: String, val required: Boolean, val primaryKey: Long)
    private data class Label(val key: String, val locale: String, val text: String)

    fun read(connection: SQLiteConnection, english: Map<String, String>): Map<String, Map<String, String>> {
        validateSchema(connection)
        val localized = mutableMapOf<String, MutableMap<String, String>>()
        val fields = Field.entries.joinToString(",") { it.column }
        val types = Field.entries.joinToString(",") { "typeof(${it.column})" }
        connection.prepare("SELECT $fields,$types FROM strings LIMIT ${MAX_ROWS + 1}").use { statement ->
            var count = 0
            while (statement.step()) {
                check(++count <= MAX_ROWS)
                val row = approvedRow(statement, english)
                check(localized.getOrPut(row.locale) { mutableMapOf() }.put(row.key, row.text) == null)
            }
        }
        check(GenreStringIdentity.LANGUAGES.all { localized[it]?.keys == english.keys })
        return localized
    }

    private fun validateSchema(connection: SQLiteConnection) {
        check(singleNumber(connection, "PRAGMA application_id") == APPLICATION_ID)
        check(singleNumber(connection, "PRAGMA user_version") == FORMAT_VERSION)
        connection.prepare("PRAGMA integrity_check").use {
            check(it.step() && it.getText(0) == "ok" && !it.step())
        }
        val tables = mutableSetOf<String>()
        val objects = "SELECT type,name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' LIMIT $MAX_SCHEMA_OBJECTS"
        connection.prepare(objects).use {
            while (it.step()) { check(it.getText(0) == "table"); tables.add(it.getText(1)) }
        }
        check(tables == setOf("metadata", "strings"))
        validateMetadata(connection)
        val stringColumns = Field.entries.map { field ->
            val primaryKey = if (field == Field.KEY || field == Field.LOCALE) field.ordinal.toLong() + 1 else 0L
            Column(field.column, "TEXT", true, primaryKey)
        }
        check(columns(connection, "strings") == stringColumns)
        check(columns(connection, "metadata") == listOf(
            Column("format", "INTEGER", true, 0L), Column("catalog", "INTEGER", true, 0L)))
    }

    private fun validateMetadata(connection: SQLiteConnection) {
        connection.prepare("SELECT format,catalog,typeof(format),typeof(catalog) FROM metadata LIMIT 2").use {
            check(it.step() && it.getText(METADATA_FIELDS) == "integer" &&
                it.getText(METADATA_FIELDS + 1) == "integer" && it.getLong(0) == FORMAT_VERSION &&
                it.getLong(1) == CATALOG_VERSION && !it.step())
        }
    }

    private fun columns(connection: SQLiteConnection, table: String): List<Column> {
        val result = mutableListOf<Column>()
        connection.prepare("PRAGMA table_info($table)").use {
            while (it.step()) result.add(Column(it.getText(1), it.getText(COLUMN_TYPE),
                it.getLong(COLUMN_NOT_NULL) == 1L, it.getLong(COLUMN_PRIMARY_KEY)))
        }
        return result
    }

    private fun approvedRow(statement: SQLiteStatement, english: Map<String, String>): Label {
        check(Field.entries.all { statement.getText(Field.entries.size + it.ordinal) == "text" })
        val key = statement.getText(Field.KEY.ordinal)
        val locale = statement.getText(Field.LOCALE.ordinal)
        val text = statement.getText(Field.TEXT.ordinal)
        check(key in english && locale in GenreStringIdentity.LANGUAGES)
        check(statement.getText(Field.REVIEW.ordinal) == "approved" && validText(text))
        check(statement.getText(Field.SOURCE_HASH.ordinal) == english.getValue(key))
        val textHash = statement.getText(Field.TEXT_HASH.ordinal)
        check(textHash == GenreSqlLabels.hash(text.toByteArray(Charsets.UTF_8)))
        if (locale == "en") check(textHash == english.getValue(key))
        return Label(key, locale, text)
    }

    private fun singleNumber(connection: SQLiteConnection, query: String): Long =
        connection.prepare(query).use { check(it.step()); val value = it.getLong(0); check(!it.step()); value }

    private fun validText(text: String): Boolean = text.isNotBlank() &&
        text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES && text.none {
            it.code < ASCII_CONTROL_END || it.code in ASCII_DELETE..EXTENDED_CONTROL_END || it == '%' || it == '\\'
        }
}

/** Structured producer cancellation prevents an earlier locale/closed dialog from publishing into the new owner. */
@Composable
internal fun rememberGenreSqlLabels(): State<GenreSqlLabels> {
    val context = LocalContext.current
    // A separate Dialog can provide its own Configuration/Context. The visible resource owner
    // is authoritative, including an inherited live locale view on either screen.
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0] ?: Locale.ENGLISH
    return key(context, resources, locale.toLanguageTag()) {
        produceState(GenreSqlLabels.FALLBACK, context, resources, locale.toLanguageTag()) {
            value = GenreSqlLabels.load(context, locale)
        }
    }
}
