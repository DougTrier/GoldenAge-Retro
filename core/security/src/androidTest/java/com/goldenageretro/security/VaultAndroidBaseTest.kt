/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * Launcher278 regression: Android's ContextImpl creates Context.noBackupFilesDir as 0771, while the
 * earlier synthetic fixtures supplied a mkdir-created 0700 base and hid the real protected-login failure.
 * Only disposable synthetic bases below the app's no_backup directory are created or chmodded here;
 * the actual Context.noBackupFilesDir, real credentials and owner directories are never touched.
 */
class VaultAndroidBaseTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val owned = mutableListOf<File>()

    @After fun cleanup() {
        for (root in owned) {
            check(root.parentFile!!.canonicalFile == real.noBackupFilesDir.canonicalFile)
            if (statOrNull(root) == null) continue
            // No FOLLOW_LINKS: a synthetic base link is removed, never traversed.
            Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file); return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                    if (error != null) throw error
                    Files.delete(dir); return FileVisitResult.CONTINUE
                }
            })
        }
    }

    @Test fun androidManagedBaseSupportsFirstObservationPutUseReopenAndForget() = runBlocking<Unit> {
        credentialRoundTrip(ANDROID_MANAGED)
    }

    @Test fun existingPrivateBaseFixtureRemainsSupported() = runBlocking<Unit> {
        credentialRoundTrip(PRIVATE)
    }

    @Test fun arbitraryPathOpenStaysStrictWhileOnlyTheNamedBaseEntryAcceptsAndroidMode() {
        val base = base(ANDROID_MANAGED)
        assertEquals(VaultFileFailure.CorruptOrUnsafe, refusal { VaultReadDirectory.open(base).close() })
        VaultReadDirectory.openAndroidBase(contextFor(base)).use { handle ->
            handle.revalidateIdentity()
            handle.revalidate()
            assertEquals(VaultDirectoryIdentity(Os.lstat(base.path).st_dev, Os.lstat(base.path).st_ino), handle.identity)
        }
        assertEquals(ANDROID_MANAGED, Os.lstat(base.path).st_mode and PERMISSIONS)
    }

    @Test fun vaultOwnedChildWithAndroidModeIsStillRefusedAndNotRepaired() = runBlocking<Unit> {
        val base = base(ANDROID_MANAGED)
        val context = contextFor(base)
        val parent = File(base, "credential-vault")
        Os.mkdir(parent.path, PRIVATE)
        Os.chmod(parent.path, ANDROID_MANAGED) // Synthetic hostile child mode only.
        VaultReadDirectory.openAndroidBase(context).use { handle ->
            assertEquals(VaultFileFailure.CorruptOrUnsafe, refusal { handle.child("credential-vault").close() })
        }
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultStartupInspection.inspect(context))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultLayoutInspection.inspect(context))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.hasGenerationLayout(context))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.open(context, allowCreate = false))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.createGenesisContainer(context))
        assertEquals(ANDROID_MANAGED, Os.lstat(parent.path).st_mode and PERMISSIONS)
        assertEquals(emptyList<String>(), parent.list()!!.toList())
    }

    @Test fun readOnlyObservationNeitherChmodsNorCreatesChildren() = runBlocking<Unit> {
        val base = base(ANDROID_MANAGED)
        val context = contextFor(base)
        val before = Os.lstat(base.path)
        val startup = fileSuccess(VaultStartupInspection.inspect(context))
        assertEquals(VaultDirectoryIdentity(before.st_dev, before.st_ino), startup.base)
        assertNull(startup.parent)
        val layout = fileSuccess(VaultLayoutInspection.inspect(context))
        assertEquals(startup.base, layout.base)
        assertNull(layout.parent)
        assertFalse(fileSuccess(VaultFiles.hasGenerationLayout(context)))
        // Existing-only acquisition reports absence; it never creates a namespace to make itself succeed.
        fileFailure(VaultFileFailure.Missing, VaultFiles.open(context, allowCreate = false))
        assertEquals(emptyList<String>(), base.list()!!.toList())
        assertSameStat(before, Os.lstat(base.path))
    }

    @Test fun symlinkBaseIsRefusedWithoutWritingThroughIt() = runBlocking<Unit> {
        val target = base(PRIVATE)
        val link = File(real.noBackupFilesDir, "vault-android-base-link-${UUID.randomUUID()}")
        Os.symlink(target.path, link.path)
        owned += link
        val context = contextFor(link)
        assertEquals(VaultFileFailure.CorruptOrUnsafe, refusal { VaultReadDirectory.openAndroidBase(context).close() })
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultStartupInspection.inspect(context))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.hasGenerationLayout(context))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.createGenesisContainer(context))
        fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.open(context))
        assertEquals(emptyList<String>(), target.list()!!.toList())
        assertTrue(OsConstants.S_ISLNK(Os.lstat(link.path).st_mode))
    }

    @Test fun unsafeBaseModesAreRefusedWithoutRepairOrCreation() = runBlocking<Unit> {
        // World/other-writable, group-only, other-traversable-only, special-bit and read-only bases.
        for (mode in listOf(511, 509, 507, 504, 489, 457, 320, 1529, 1017)) { // 0777 0775 0773 0770 0751 0711 0500 02771 01771
            val base = base(mode)
            assertEquals("precondition: synthetic mode $mode", mode, Os.lstat(base.path).st_mode and MODE_BITS)
            val context = contextFor(base)
            assertEquals(VaultFileFailure.CorruptOrUnsafe, refusal { VaultReadDirectory.openAndroidBase(context).close() })
            fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultStartupInspection.inspect(context))
            fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.hasGenerationLayout(context))
            fileFailure(VaultFileFailure.CorruptOrUnsafe, VaultFiles.createGenesisContainer(context))
            assertEquals(mode, Os.lstat(base.path).st_mode and MODE_BITS)
            assertEquals(emptyList<String>(), base.list()!!.toList())
        }
    }

    @Test fun androidBasePolicyRequiresOwnerAndOwnGroupForAndroidMode() {
        val live = Os.lstat(base(ANDROID_MANAGED).path)
        assertEquals("precondition: Android app group", Process.myUid(), live.st_gid)
        val android = VaultDirectoryRole.AndroidManagedBase
        assertTrue(VaultDirectoryPolicy.accepts(android, live))
        assertFalse(VaultDirectoryPolicy.accepts(VaultDirectoryRole.VaultOwned, live))
        assertFalse(VaultDirectoryPolicy.accepts(android, copy(live, uid = live.st_uid + 1)))
        assertFalse(VaultDirectoryPolicy.accepts(android, copy(live, gid = live.st_gid + 1)))
        assertFalse(VaultDirectoryPolicy.accepts(android, copy(live, inode = 0L)))
        assertFalse(VaultDirectoryPolicy.accepts(android, copy(live, mode = OsConstants.S_IFREG or ANDROID_MANAGED)))
        assertFalse(VaultDirectoryPolicy.accepts(android, copy(live, mode = OsConstants.S_IFLNK or ANDROID_MANAGED)))
        // Ordinary owner-only 0700 carries no group access, so its group is not part of the decision.
        assertTrue(VaultDirectoryPolicy.accepts(android,
            copy(live, mode = OsConstants.S_IFDIR or PRIVATE, gid = live.st_gid + 1)))
        assertFalse(VaultDirectoryPolicy.accepts(android,
            copy(live, mode = OsConstants.S_IFDIR or PRIVATE, uid = live.st_uid + 1)))
    }

    @Test fun replacedBaseIsRefusedByPinnedHandlesAndCachedVaultFiles() {
        val base = base(ANDROID_MANAGED)
        val context = contextFor(base)
        val files = fileSuccess(VaultFiles.open(context))
        val moved = File(real.noBackupFilesDir, "vault-android-base-moved-${UUID.randomUUID()}")
        VaultReadDirectory.openAndroidBase(context).use { handle ->
            Os.rename(base.path, moved.path)
            owned += moved
            Os.mkdir(base.path, PRIVATE)
            Os.chmod(base.path, ANDROID_MANAGED) // Equally acceptable mode; only identity differs.
            assertEquals(VaultFileFailure.Conflict, refusal { handle.revalidateIdentity() })
            assertEquals(VaultFileFailure.Conflict, refusal { handle.revalidate() })
        }
        fileFailure(VaultFileFailure.CorruptOrUnsafe, files.read(UUID.randomUUID()))
        assertTrue(File(moved, "credential-vault/v1/records").isDirectory)
        assertEquals(emptyList<String>(), base.list()!!.toList())
    }

    @Test fun changedBaseModeIsRefusedEvenBetweenTwoIndividuallyAllowedModes() {
        for ((from, to) in listOf(ANDROID_MANAGED to PRIVATE, PRIVATE to ANDROID_MANAGED)) {
            val base = base(from)
            val context = contextFor(base)
            val files = fileSuccess(VaultFiles.open(context))
            VaultReadDirectory.openAndroidBase(context).use { handle ->
                Os.chmod(base.path, to) // Synthetic base mutation only.
                assertEquals(VaultFileFailure.Conflict, refusal { handle.revalidateIdentity() })
            }
            fileFailure(VaultFileFailure.CorruptOrUnsafe, files.read(UUID.randomUUID()))
            assertEquals(to, Os.lstat(base.path).st_mode and PERMISSIONS)
        }
    }

    private suspend fun credentialRoundTrip(mode: Int) {
        val f = VaultJournalFixture()
        var passed = false
        // The shared fixture validates its own 0700 creation; only this disposable base is then changed.
        if (mode != PRIVATE) Os.chmod(f.sandbox.path, mode)
        val before = Os.lstat(f.sandbox.path)
        assertEquals("precondition: synthetic base mode", mode, before.st_mode and MODE_BITS)
        if (mode == ANDROID_MANAGED) assertEquals("precondition: Android app group", Process.myUid(), before.st_gid)
        val context = object : ContextWrapper(f.context) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(f.sandbox, name)
                val candidate = File(name).canonicalFile
                require(File(name).isAbsolute && candidate.toPath().startsWith(f.sandbox.canonicalFile.toPath()))
                require(candidate.name in setOf("database.db", "journal.db"))
                return candidate
            }
        }
        try {
            success(f.open())
            val adapter = ok(ProviderCredentials.open(context))
            val config = checkNotNull(ProviderConnection.create(UUID.randomUUID(), "Synthetic", true,
                "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
            val scope = checkNotNull(config.credentialScope())
            val absent = ok(adapter.observe(config.providerId))
            assertFalse(absent.hasCredential)
            assertEquals(CredentialResult.Absent, adapter.use(absent, scope) { fail("Absent use") })
            put(adapter, config, "synthetic-base-canary")
            assertEquals("synthetic-base-canary", read(adapter, config))
            f.closeOwner()
            val reopened = ok(ProviderCredentials.open(context))
            success(f.open()) // Bind fixture cleanup to the cached reopened owner.
            assertEquals("synthetic-base-canary", read(reopened, config))
            ok(reopened.forget(ok(reopened.observe(config.providerId))))
            val forgotten = ok(reopened.observe(config.providerId))
            assertFalse(forgotten.hasCredential)
            assertEquals(CredentialResult.Absent, reopened.use(forgotten, scope) { fail("Forgotten use") })
            val after = Os.lstat(f.sandbox.path)
            assertEquals(before.st_dev, after.st_dev); assertEquals(before.st_ino, after.st_ino)
            assertEquals(before.st_mode, after.st_mode)
            assertEquals(before.st_uid, after.st_uid); assertEquals(before.st_gid, after.st_gid)
            passed = true
        } finally {
            ProviderStore.open(context, "goldenage-retro.db").close()
            if (passed) f.close() else f.owner?.let { success(it.close()) }
        }
    }

    /** A disposable synthetic base; never the actual Context.noBackupFilesDir. */
    private fun base(mode: Int): File {
        val base = File(real.noBackupFilesDir, "vault-android-base-test-${UUID.randomUUID()}")
        Os.mkdir(base.path, PRIVATE)
        owned += base
        if (mode != PRIVATE) Os.chmod(base.path, mode)
        return base
    }

    private fun contextFor(base: File): Context = object : ContextWrapper(real) {
        override fun getNoBackupFilesDir(): File = base
    }

    private fun refusal(action: () -> Unit): VaultFileFailure {
        val error = assertThrows(VaultObservationFailure::class.java) { action() }
        return error.reason
    }

    private fun assertSameStat(expected: StructStat, actual: StructStat) {
        assertEquals(expected.st_dev, actual.st_dev); assertEquals(expected.st_ino, actual.st_ino)
        assertEquals(expected.st_mode, actual.st_mode)
        assertEquals(expected.st_uid, actual.st_uid); assertEquals(expected.st_gid, actual.st_gid)
        assertEquals(expected.st_nlink, actual.st_nlink)
        assertEquals(expected.st_mtim.tv_sec, actual.st_mtim.tv_sec)
        assertEquals(expected.st_mtim.tv_nsec, actual.st_mtim.tv_nsec)
        assertEquals(expected.st_ctim.tv_sec, actual.st_ctim.tv_sec)
        assertEquals(expected.st_ctim.tv_nsec, actual.st_ctim.tv_nsec)
    }

    private fun copy(
        stat: StructStat, mode: Int = stat.st_mode, uid: Int = stat.st_uid, gid: Int = stat.st_gid,
        inode: Long = stat.st_ino,
    ) = StructStat(stat.st_dev, inode, mode, stat.st_nlink, uid, gid, stat.st_rdev, stat.st_size,
        stat.st_atime, stat.st_mtime, stat.st_ctime, stat.st_blksize, stat.st_blocks)

    private fun statOrNull(file: File): StructStat? = try { Os.lstat(file.path) } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) null else throw error
    }

    private fun <T> ok(result: CredentialResult<T>): T {
        assertTrue("Expected success, got $result", result is CredentialResult.Success)
        return (result as CredentialResult.Success).value
    }

    private suspend fun put(adapter: ProviderCredentials, config: ProviderConnection, text: String) {
        val bytes = text.toByteArray()
        try { ok(adapter.put(config, ok(adapter.observe(config.providerId)), bytes)) } finally { bytes.fill(0) }
    }

    private suspend fun read(adapter: ProviderCredentials, config: ProviderConnection): String =
        ok(adapter.use(ok(adapter.observe(config.providerId)), checkNotNull(config.credentialScope())) {
            it.toString(Charsets.UTF_8)
        })

    private fun fileFailure(expected: VaultFileFailure, result: VaultFileResult<*>) {
        assertTrue("Expected fixed failure but received $result", result is VaultFileResult.Failure)
        assertEquals(expected, (result as VaultFileResult.Failure).reason)
    }

    private fun <T> fileSuccess(result: VaultFileResult<T>): T {
        assertTrue("Expected success but received $result", result is VaultFileResult.Success)
        return (result as VaultFileResult.Success<T>).value
    }

    companion object {
        private const val PRIVATE = 448 // 0700
        private const val ANDROID_MANAGED = 505 // 0771
        private const val PERMISSIONS = 511 // 0777
        private const val MODE_BITS = 4095 // 07777
    }
}
