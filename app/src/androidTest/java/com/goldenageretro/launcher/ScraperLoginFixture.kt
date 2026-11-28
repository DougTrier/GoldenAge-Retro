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
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.LegacyScraperLogin
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.CredentialResult
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import org.junit.Assert.*

/** Exact synthetic namespace; never opens/closes the user's real app stores or enumerates keys. */
internal class ScraperLoginFixture {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    val root = File(real.noBackupFilesDir, "scraper-vault-test-${UUID.randomUUID()}").apply { check(mkdir()) }
    val alias = "goldenage.scraper.test.${UUID.randomUUID()}"
    val context = object : ContextWrapper(real) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = root
        override fun getDatabasePath(name: String): File {
            if (name == "goldenage-retro.db") return File(root, name)
            val candidate = File(name).canonicalFile
            require(File(name).isAbsolute && candidate.toPath().startsWith(root.canonicalFile.toPath()))
            require(candidate.name in setOf("database.db", "journal.db"))
            return candidate
        }
    }
    val login = ScraperLogin(context, alias)
    val file = File(root, LegacyScraperLogin.FILE)
    private var observed: ScraperLogin.Observed? = null
    suspend fun observe(): ScraperLogin.Observed = ok(login.observe()).also { observed = it }
    fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    /** Test-only injection into this app's own existing vault seam, never Android/HTTP mocks. */
    fun cutAt(boundary: String?) {
        val probe = Class.forName("com.goldenageretro.security.VaultJournalProbe")
        val instance = probe.getField("INSTANCE").get(null)
        val setter = probe.methods.single { it.name.startsWith("setCallback") }
        val callback: ((Any?, Any?) -> Unit)? = boundary?.let { target ->
            { step, _ -> if (step.toString() == target) throw java.io.IOException("synthetic migration cut") }
        }
        setter.invoke(instance, callback)
    }
    fun legacy(plain: ByteArray): ByteArray {
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return (cipher.iv + cipher.doFinal(plain)).also { file.writeBytes(it) }
    }
    suspend fun finish() {
        cutAt(null)
        check(root.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        val ownedKeys = mutableSetOf(alias)
        val layout = File(root, "credential-vault/v2")
        layout.listFiles().orEmpty().filter { it.isDirectory && runCatching { UUID.fromString(it.name) }.isSuccess }.forEach { vault ->
            val journal = File(vault, "journal.db")
            if (journal.isFile) SQLiteDatabase.openDatabase(journal.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                for ((table, prefix) in listOf("secret_generations" to "goldenageretro.vault.v1.aes.",
                    "admission_epochs" to "goldenageretro.vault.v1.mac.")) {
                    db.rawQuery("SELECT keyId FROM $table", null).use { rows ->
                        while (rows.moveToNext()) {
                            val bytes = rows.getBlob(0); check(bytes.size == 16)
                            val buffer = ByteBuffer.wrap(bytes)
                            ownedKeys += prefix + UUID(buffer.long, buffer.long)
                        }
                    }
                }
            }
        }
        closeVault()
        ProviderStore.open(context, "goldenage-retro.db").close()
        val store = keys()
        ownedKeys.forEach { store.deleteEntry(it); assertFalse(store.containsAlias(it)) }
        check(root.deleteRecursively())
    }
    /**
     * Closes the vault owner of the last observation, as an app restart would, so a test can damage
     * the synthetic store on disk the way a crash or storage fault would leave it.
     */
    suspend fun closeVault() {
        observed?.let { state ->
            val field = state.owner.javaClass.getDeclaredField("owner").apply { isAccessible = true }
            val owner = field.get(state.owner)
            val method = owner.javaClass.methods.single { it.name == "close" && it.parameterCount == 1 }
            suspend fun close(): Any? = suspendCoroutineUninterceptedOrReturn { continuation -> method.invoke(owner, continuation) }
            fun busy(value: Any?): Boolean {
                val actual: Any = value ?: return false
                if (actual.javaClass.simpleName != "Failure") return false
                val reason: Any? = actual.javaClass.getMethod("getReason").invoke(actual)
                return reason?.toString() == "Busy"
            }
            var result = close()
            val deadline = android.os.SystemClock.elapsedRealtime() + 50_000L
            while (busy(result) && android.os.SystemClock.elapsedRealtime() < deadline) {
                kotlinx.coroutines.delay(250)
                result = close()
            }
            assertEquals("Success", result?.javaClass?.simpleName)
        }
        observed = null
    }

    companion object {
        fun <T> ok(result: CredentialResult<T>): T {
            assertTrue("Expected success, got $result", result is CredentialResult.Success)
            return (result as CredentialResult.Success).value
        }
    }
}
