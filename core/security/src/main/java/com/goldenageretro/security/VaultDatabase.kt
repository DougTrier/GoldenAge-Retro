/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.room.Database
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase

/** Private schema metadata contains opaque identity/counters only, never scope or plaintext. */
@Entity(tableName = "vault_meta", indices = [Index(value = ["vaultId"], unique = true)])
internal class VaultMetaRow(
    @PrimaryKey val id: Int,
    val schemaVersion: Int,
    val vaultId: ByteArray,
    val admissionEpoch: ByteArray,
    val revision: Long,
    val nextOrdinal: Long,
    val retiredThrough: Long,
    val recoveryState: Int,
)

@Entity(tableName = "admission_epochs", indices = [
    Index(value = ["ordinal"], unique = true), Index(value = ["keyId"], unique = true),
])
internal class VaultEpochRow(@PrimaryKey val epoch: ByteArray, val ordinal: Long, val keyId: ByteArray, val state: Int)

@Entity(tableName = "secret_bindings", foreignKeys = [
    ForeignKey(entity = VaultGenerationRow::class, parentColumns = ["generation"],
        childColumns = ["currentGeneration"], onDelete = ForeignKey.RESTRICT, deferred = true),
], indices = [Index(value = ["currentGeneration"])])
internal class VaultBindingRow(
    @PrimaryKey val binding: ByteArray, val purpose: Int, val bindingRevision: Long, val currentGeneration: ByteArray?,
    @ColumnInfo(defaultValue = "0") val secretRevision: Long,
)

@Entity(tableName = "secret_generations", foreignKeys = [
    ForeignKey(entity = VaultBindingRow::class, parentColumns = ["binding"],
        childColumns = ["binding"], onDelete = ForeignKey.RESTRICT, deferred = true),
    ForeignKey(entity = VaultOperationRow::class, parentColumns = ["epoch", "operation"],
        childColumns = ["originEpoch", "originOperation"], onDelete = ForeignKey.SET_NULL, deferred = true),
], indices = [
    Index(value = ["binding"]), Index(value = ["originEpoch", "originOperation"]),
    Index(value = ["keyId"], unique = true), Index(value = ["recordId"], unique = true),
])
internal class VaultGenerationRow(
    @PrimaryKey val generation: ByteArray,
    val binding: ByteArray,
    val secretRevision: Long,
    val keyId: ByteArray,
    val recordId: ByteArray,
    val envelopeVersion: Int,
    val state: Int,
    val originEpoch: ByteArray?,
    val originOperation: ByteArray?,
    val encodedBytes: Long,
    val lastError: Int?,
)

@Entity(tableName = "secret_operations", primaryKeys = ["epoch", "operation"], foreignKeys = [
    ForeignKey(entity = VaultEpochRow::class, parentColumns = ["epoch"],
        childColumns = ["epoch"], onDelete = ForeignKey.RESTRICT, deferred = true),
    ForeignKey(entity = VaultBindingRow::class, parentColumns = ["binding"],
        childColumns = ["binding"], onDelete = ForeignKey.RESTRICT, deferred = true),
    ForeignKey(entity = VaultGenerationRow::class, parentColumns = ["generation"],
        childColumns = ["generation"], onDelete = ForeignKey.RESTRICT, deferred = true),
], indices = [Index(value = ["ordinal"], unique = true), Index(value = ["binding"]), Index(value = ["generation"])])
internal class VaultOperationRow(
    val epoch: ByteArray,
    val operation: ByteArray,
    val ordinal: Long,
    val kind: Int,
    val binding: ByteArray,
    val expectedBindingRevision: Long,
    val expectedSecretRevision: Long,
    val requestMac: ByteArray,
    val generation: ByteArray?,
    val phase: Int,
    val ordinaryReferenceReceipt: ByteArray?,
    val terminalResult: Int?,
    val encodedBytes: Long,
)

/** One actual ordinary provider namespace; absent means ownership has not been established. */
@Entity(tableName = "provider_authority")
internal class VaultProviderAuthority(@PrimaryKey val id: Int, val namespace: String)

/** No destructive fallback, callbacks that clear data, or general-purpose DAO. */
@Database(
    entities = [VaultMetaRow::class, VaultEpochRow::class, VaultBindingRow::class,
        VaultGenerationRow::class, VaultOperationRow::class, VaultProviderAuthority::class],
    version = 3,
    exportSchema = true,
)
internal abstract class VaultDatabase : RoomDatabase()
