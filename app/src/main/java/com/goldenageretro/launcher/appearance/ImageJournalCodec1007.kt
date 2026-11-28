/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.util.Base64
import com.goldenageretro.peer.relay.Json
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Exact private schema; neither a look import nor permission to resume a public write. */
internal object ImageJournalCodec1007 {
    fun encode(record: ImageJournalRecord1007): ByteArray {
        val plan = record.plan
        val fields = linkedMapOf("imageExportJournalVersion" to 1L, "id" to plan.id, "snapshot" to plan.snapshot,
            "element" to plan.element, "sourceHash" to plan.sourceHash, "mode" to plan.mode.name,
            "image" to artifact1007(plan.image), "credits" to artifact1007(plan.credits),
            "creditBase64" to plan.creditBase64, "phase" to record.phase.name,
            "imageUri" to record.imageUri, "creditsUri" to record.creditsUri)
        val bytes = Json.write(fields).toByteArray(Charsets.UTF_8)
        require(decode(bytes) == record)
        return bytes
    }

    fun decode(bytes: ByteArray): ImageJournalRecord1007 {
        require(bytes.size in 1..IMAGE_JOURNAL_BYTES1007)
        val root = object1007(Json.parse(text1007(bytes), 4), ROOT_KEYS1007)
        require(root["imageExportJournalVersion"] == 1L)
        val plan = plan1007(root)
        val record = ImageJournalRecord1007(plan, ImageJournalPhase1007.valueOf(string1007(root, "phase")),
            nullable1007(root, "imageUri"), nullable1007(root, "creditsUri"))
        progress1007(record)
        return record
    }

    private fun plan1007(root: Map<*, *>): ImageJournalPlan1007 {
        val plan = ImageJournalPlan1007(string1007(root, "id"), string1007(root, "snapshot"),
            string1007(root, "element"), string1007(root, "sourceHash"),
            ImageMode1006.valueOf(string1007(root, "mode")), readArtifact1007(root["image"]),
            readArtifact1007(root["credits"]), string1007(root, "creditBase64"))
        require(TOKEN1007.matches(plan.id) && TOKEN1007.matches(plan.snapshot) && HASH1007.matches(plan.sourceHash))
        require(ScreenScope.entries.any { LookParts955.picture(it) == plan.element })
        require(plan.image.mime.startsWith("image/") && plan.image.bytes in 1..IMAGE_BYTES1006.toLong())
        require(plan.mode != ImageMode1006.PngCopy || plan.image.mime == "image/png")
        val extension = imageExtension1006(plan.image.mime)
        require(plan.image.name.endsWith("-${plan.id}.$extension") && NAME1007.matches(plan.image.name))
        val base = plan.image.name.removeSuffix(".$extension")
        require(plan.credits.name == "$base.credits.json" && plan.credits.mime == "application/json")
        require(plan.credits.bytes in 1..IMAGE_CREDITS_BYTES1006.toLong())
        credit1007(plan)
        return plan
    }

    private fun credit1007(plan: ImageJournalPlan1007) {
        require(plan.creditBase64.length <= BASE64_LIMIT1007)
        val bytes = Base64.decode(plan.creditBase64, Base64.NO_WRAP)
        require(Base64.encodeToString(bytes, Base64.NO_WRAP) == plan.creditBase64)
        require(bytes.size.toLong() == plan.credits.bytes)
        require(imageHex1006(MessageDigest.getInstance("SHA-256").digest(bytes)) == plan.credits.sha256)
        val credit = object1007(Json.parse(text1007(bytes), CREDIT_DEPTH1007), CREDIT_KEYS1007)
        require(credit["artifactType"] == "goldenage-image-credits" && credit["imageCreditsVersion"] == 1L)
        require(credit["sourceSha256"] == plan.sourceHash && credit["imageSha256"] == plan.image.sha256)
        require(credit["element"] == plan.element && credit["mode"] == plan.mode.name &&
            credit["mimeType"] == plan.image.mime)
        require(string1007(credit, "name").length <= NAME_LIMIT1007)
        val width = credit["width"] as? Long ?: error1007()
        val height = credit["height"] as? Long ?: error1007()
        require(width in 1..SOURCE_SIDE1007 && height in 1..SOURCE_SIDE1007 &&
            imageDimensions1006(width.toInt(), height.toInt()))
        require(plan.mode != ImageMode1006.PngCopy || maxOf(width, height) <= IMAGE_COPY_SIDE1006)
        val attribution = object1007(credit["attribution"], setOf("author", "credits"))
        val protected = LookCredits897(string1007(attribution, "author"), string1007(attribution, "credits"))
        require(LookReferences902.portable(string1007(credit, "name"), protected))
    }

    private fun progress1007(record: ImageJournalRecord1007) {
        require((record.imageUri != null) == (record.phase >= ImageJournalPhase1007.ImageInserted))
        require((record.creditsUri != null) == (record.phase >= ImageJournalPhase1007.CreditsInserted))
        listOfNotNull(record.imageUri, record.creditsUri).forEach {
            require(ITEM1007.matches(it) && (it.substringAfterLast('/').toLongOrNull() ?: 0L) > 0L)
        }
        require(record.imageUri == null || record.imageUri != record.creditsUri)
    }

    private fun artifact1007(value: ImageJournalArtifact1007) = linkedMapOf("name" to value.name,
        "mime" to value.mime, "bytes" to value.bytes, "sha256" to value.sha256)
    private fun readArtifact1007(value: Any?): ImageJournalArtifact1007 {
        val fields = object1007(value, setOf("name", "mime", "bytes", "sha256"))
        val hash = string1007(fields, "sha256").also { require(HASH1007.matches(it)) }
        return ImageJournalArtifact1007(string1007(fields, "name"), string1007(fields, "mime"),
            fields["bytes"] as? Long ?: error1007(), hash)
    }
    private fun object1007(value: Any?, keys: Set<String>): Map<*, *> =
        (value as? Map<*, *> ?: error1007()).also { require(it.keys == keys) }
    private fun string1007(fields: Map<*, *>, key: String): String = fields[key] as? String ?: error1007()
    private fun nullable1007(fields: Map<*, *>, key: String): String? =
        fields[key]?.let { it as? String ?: error1007() }
    private fun text1007(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
    private val TOKEN1007 = Regex("[0-9a-f]{32}")
    private val HASH1007 = Regex("[0-9a-f]{64}")
    private val NAME1007 = Regex("[A-Za-z0-9 _.-]{1,120}")
    private val ITEM1007 = Regex("content://media/external_primary/downloads/[1-9][0-9]{0,18}")
    private const val BASE64_LIMIT1007 = 21_848
    private const val CREDIT_DEPTH1007 = 3
    private const val NAME_LIMIT1007 = 48
    private const val SOURCE_SIDE1007 = 8_192
    private val ROOT_KEYS1007 = setOf("imageExportJournalVersion", "id", "snapshot", "element", "sourceHash", "mode",
        "image", "credits", "creditBase64", "phase", "imageUri", "creditsUri")
    private val CREDIT_KEYS1007 = setOf("artifactType", "imageCreditsVersion", "name", "element", "mode", "mimeType",
        "width", "height", "imageSha256", "sourceSha256", "attribution")
}

private fun error1007(): Nothing = throw IllegalArgumentException("Invalid image journal")
