/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.content.res.Configuration
import android.os.LocaleList
import android.os.Looper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real packaged SQL and corrupted disposable copies. No device-global locale or user database mutation. */
@RunWith(AndroidJUnit4::class)
class GenreSqlLabelsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun actualPackLoadsOffMainWithEveryReviewedEnglishLabel() = runBlocking {
        val loaded = GenreSqlLabels.load(context, Locale.ENGLISH) {
            assertTrue(Looper.myLooper() != Looper.getMainLooper())
            context.assets.open("genre-strings.sqlite")
        }
        assertTrue("Actual packaged SQL was used", loaded.fromSql)
        assertEquals(45, loaded.values.size)
        assertEquals("Racing and driving", loaded.values["racing"])
        assertEquals("Football / soccer", loaded.values["football"])
        assertEquals("Role-playing games", loaded.values["role-playing"])
        GenreLabels.rows.forEach { assertEquals(english().getString(it.resource), loaded.values[it.id]) }
    }

    @Test fun unknownLocaleUsesExactEnglish() = runBlocking {
        listOf("de", "fr-CA").forEach { tag ->
            val loaded = GenreSqlLabels.load(context, Locale.forLanguageTag(tag))
            assertTrue(loaded.fromSql)
            GenreLabels.rows.forEach {
                assertEquals(english().getString(it.resource), loaded.label(localized(tag), it.id))
            }
        }
    }

    /** Doug's decision 19 (2026-10-09): Claude-audited translations ship in the SQL package; English stays advertised. */
    @Test fun auditedTranslationsFollowTheDeviceLanguageForEveryGenre() = runBlocking {
        val expected = mapOf(
            "ja" to mapOf("racing" to "レース・ドライブ", "role-playing" to "ロールプレイングゲーム", "tactical-rpg" to "シミュレーションRPG"),
            "zh-Hans" to mapOf("racing" to "竞速", "role-playing" to "角色扮演", "tactical-rpg" to "战棋角色扮演"),
            "zh-TW" to mapOf("racing" to "競速", "role-playing" to "角色扮演", "tactical-rpg" to "戰棋角色扮演"),
            "es" to mapOf("racing" to "Carreras y conducción", "role-playing" to "Juegos de rol", "tactical-rpg" to "Rol táctico"))
        expected.forEach { (tag, labels) ->
            val loaded = GenreSqlLabels.load(context, Locale.forLanguageTag(tag))
            assertTrue(loaded.fromSql)
            labels.forEach { (id, text) -> assertEquals("$tag $id", text, loaded.label(localized(tag), id)) }
            GenreLabels.rows.forEach {
                val shown = loaded.label(localized(tag), it.id)
                assertTrue("$tag ${it.id} is blank or a raw key: $shown", shown.isNotBlank() && !shown.startsWith("genre_label_"))
            }
        }
    }

    @Test fun loadedMapCannotBeMutatedAndUnknownResetEmptyRemainDistinct() = runBlocking {
        val loaded = GenreSqlLabels.load(context, Locale.ENGLISH)
        var denied = false
        try { (loaded.values as MutableMap<String, String>).clear() }
        catch (_: UnsupportedOperationException) { denied = true }
        assertTrue(denied)
        denied = false
        try { (GenreStringIdentity.LANGUAGES as MutableSet<String>).add("draft") }
        catch (_: UnsupportedOperationException) { denied = true }
        assertTrue("Advertised language identity is immutable", denied)
        assertEquals("Genre unavailable", loaded.label(english(), "foreign-key"))
        assertEquals("Use metadata", GenreLabels.choice(english(), null, loaded))
        assertEquals("No genre", GenreLabels.choice(english(), emptyList(), loaded))
        assertEquals("Racing and driving, Puzzle", GenreLabels.choice(english(), listOf("racing", "puzzle"), loaded))
    }

    @Test fun missingPackFallsBackWithoutRawKeyOrBlankAndCleansTemporary() = runBlocking {
        val before = temporaries()
        val result = GenreSqlLabels.load(context, Locale.ENGLISH) { throw IOException("Private exception") }
        fallback(result)
        assertEquals(before, temporaries())
    }

    @Test fun truncatedAndDigestMismatchedCopiesFallBack() = runBlocking {
        fixture { file -> file.writeBytes(byteArrayOf(1, 2, 3)) }.useFile { file ->
            fallback(read(file))
        }
        fixture { file -> file.appendBytes(byteArrayOf(0)) }.useFile { file ->
            fallback(read(file))
        }
    }

    @Test fun validIntegrityWrongApplicationAndVersionAreRefused() = runBlocking {
        listOf("PRAGMA application_id=1", "PRAGMA user_version=2").forEach { query ->
            fixtureSql(query).useFile { file -> fallback(read(file, actualHash(file))) }
        }
    }

    @Test fun foreignSchemaAndMissingMetadataAreRefused() = runBlocking {
        listOf("CREATE TABLE foreign_data(id INTEGER)", "DELETE FROM metadata").forEach { query ->
            fixtureSql(query).useFile { file -> fallback(read(file, actualHash(file))) }
        }
    }

    @Test fun changedKeyConstraintsAndMetadataColumnShapeAreRefused() = runBlocking {
        listOf("ALTER TABLE metadata ADD COLUMN foreign_column TEXT",
            "ALTER TABLE strings RENAME TO old_strings; " +
                "CREATE TABLE strings AS SELECT * FROM old_strings; DROP TABLE old_strings")
            .forEach { script ->
                fixture { file ->
                    BundledSQLiteDriver().open(file.path).use { connection ->
                        script.split(';').filter(String::isNotBlank).forEach { sql ->
                            connection.prepare(sql).use { it.step() }
                        }
                    }
                }.useFile { file -> fallback(read(file, actualHash(file))) }
            }
    }

    @Test fun draftRowIsRefusedEvenWithCorrectFixtureDigest() = runBlocking {
        fixtureSql("UPDATE strings SET review_state='draft' WHERE key='genre_label_racing'").useFile { file ->
            fallback(read(file, actualHash(file)))
        }
    }

    @Test fun textOrApprovalHashTamperingIsRefusedWithCorrectFixtureDigest() = runBlocking {
        listOf("UPDATE strings SET text='Not the reviewed label' WHERE key='genre_label_racing'",
            "UPDATE strings SET source_sha='stale' WHERE key='genre_label_racing'").forEach { query ->
            fixtureSql(query).useFile { file -> fallback(read(file, actualHash(file))) }
        }
    }

    @Test fun blankAndMissingEnglishRowAreRefusedWithCorrectFixtureDigest() = runBlocking {
        listOf("UPDATE strings SET text='' WHERE key='genre_label_racing'",
            "DELETE FROM strings WHERE key='genre_label_racing'").forEach { query ->
            fixtureSql(query).useFile { file -> fallback(read(file, actualHash(file))) }
        }
    }

    @Test fun interruptedCopyPropagatesCancellationAndCleansOnlyItsTemporary() = runBlocking {
        val before = temporaries()
        var cancelled = false
        try {
            GenreSqlLabels.load(context, Locale.ENGLISH) {
                object : InputStream() { override fun read(): Int = throw CancellationException("Interrupted fixture") }
            }
        } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertEquals(before, temporaries())
    }

    @Test fun oversizedCopyFallsBackAndRetainsKnownGoodFile() = runBlocking {
        val before = temporaries()
        fixture { }.useFile { knownGood ->
            val original = knownGood.readBytes()
            fallback(GenreSqlLabels.load(context, Locale.ENGLISH) { ByteArray(1024 * 1024 + 1).inputStream() })
            assertTrue(original.contentEquals(knownGood.readBytes()))
        }
        assertEquals(before, temporaries())
    }

    @Test fun realBundledReadOnlyConnectionRefusesWriteAndPreservesBytes() = runBlocking {
        fixture { }.useFile { file ->
            val original = file.readBytes()
            var denied = false
            BundledSQLiteDriver().open(file.path, SQLITE_OPEN_READONLY).use { connection ->
                try { connection.prepare("DELETE FROM strings").use { it.step() } }
                catch (_: Exception) { denied = true }
            }
            assertTrue(denied)
            assertTrue(original.contentEquals(file.readBytes()))
        }
    }

    @Test fun generatedDefaultsExerciseExpandedAndRtlPseudolocaleResources() = runBlocking {
        val loaded = GenreSqlLabels.load(context, Locale.ENGLISH)
        listOf("en-XA", "ar-XB").forEach { tag ->
            val resources = localized(tag)
            val value = loaded.label(resources, "racing")
            assertEquals(resources.getString(R.string.genre_label_racing), value)
            assertFalse("Pseudolocale must differ from English: $tag", value == "Racing and driving")
            assertTrue(value.isNotBlank())
        }
    }

    private fun temporaries() = File(context.cacheDir, "genre-string-package").list()?.toSet().orEmpty()
    private fun actualHash(file: File) = GenreSqlLabels.hash(file.readBytes())
    private suspend fun read(file: File, hash: String = GenreStringIdentity.SHA256) = withContext(Dispatchers.IO) {
        GenreSqlLabels.read(context, file, Locale.ENGLISH, hash)
    }
    private fun fixture(mutate: (File) -> Unit): File =
        File.createTempFile("sql-label-test-", ".sqlite", context.cacheDir).also {
        context.assets.open("genre-strings.sqlite").use { source -> it.outputStream().use(source::copyTo) }
        mutate(it)
    }
    private fun fixtureSql(query: String): File = fixture { file ->
        BundledSQLiteDriver().open(file.path).use { connection -> connection.prepare(query).use { it.step() } }
    }
    private suspend fun File.useFile(block: suspend (File) -> Unit) { try { block(this) } finally { delete() } }
    private fun fallback(result: GenreSqlLabels) {
        assertFalse(result.fromSql)
        assertTrue(result.values.isEmpty())
        GenreLabels.rows.forEach { assertEquals(english().getString(it.resource), result.label(english(), it.id)) }
    }
    private fun english() = localized("en")
    private fun localized(tag: String) = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
    ).resources
}
