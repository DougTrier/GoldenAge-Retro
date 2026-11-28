/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRefusal
import com.goldenageretro.persistence.ManualRestoreIssue
import java.util.UUID

/** The bundled Manual's content revision: raised whenever a topic id or text changes, so old anchors are not reused. */
internal const val MANUAL_CONTENT_REVISION = 2

/** What the Manual pane shows for a place and its search answer (baseline 178). */
internal enum class ManualView { Reading, Results, NoResults, TooLong, InvalidQuery, Article }

/**
 * The Manual search's rules (baselines 178 and 178C1): pure, so every change of place is decided here and nowhere else.
 * The view is derived from the place and the engine's own answer; typing, clearing, opening and Back are the only
 * changes a reader makes, and scrolling only moves the anchor of the view that is showing: the reading page's, the
 * result list's, or the open article's.
 */
internal object ManualPlaceRules {
    fun view(place: ManualPlace, answer: ManualSearchResult): ManualView = when {
        place.open != null -> ManualView.Article
        answer is ManualSearchResult.NoQuery -> ManualView.Reading
        answer is ManualSearchResult.TooLong -> ManualView.TooLong
        answer is ManualSearchResult.InvalidQuery -> ManualView.InvalidQuery
        answer is ManualSearchResult.Matches && answer.topics.isEmpty() -> ManualView.NoResults
        else -> ManualView.Results
    }

    /**
     * New words: the old selection, the old result list's position and any open article belong to the old words. The
     * reading anchor stays.
     */
    fun typed(place: ManualPlace, query: String): ManualPlace = if (query == place.query) place
        else place.copy(query = query, selected = null, open = null, article = null, results = null)

    /** Clear: back to reading where the reader was. */
    fun cleared(place: ManualPlace): ManualPlace =
        place.copy(query = "", selected = null, open = null, article = null, results = null)

    /** Opening a topic selects it, so Back returns focus to it; its article starts at its top; the list stays put. */
    fun opened(place: ManualPlace, topic: String): ManualPlace =
        place.copy(selected = topic, open = topic, article = null)

    /**
     * Back from an article to the words that found it, at the result list's own place; null when there is no article
     * to leave (the page's Back).
     */
    fun back(place: ManualPlace): ManualPlace? = place.open?.let { place.copy(open = null, article = null) }

    /** The reader moved within the view that is showing; other anchors are untouched. */
    fun moved(place: ManualPlace, anchor: ManualAnchor, view: ManualView): ManualPlace = when (view) {
        ManualView.Article -> if (anchor.topic == place.open) place.copy(article = anchor) else place
        ManualView.Reading -> place.copy(reading = anchor)
        ManualView.Results, ManualView.NoResults -> place.copy(results = anchor)
        ManualView.TooLong, ManualView.InvalidQuery -> place
    }
}

/**
 * The remembered place's state, as the reader sees it. [Queued]: the newest place is admitted but not yet submitted;
 * [Pending]: submitted, not yet durable. Neither is kept.
 */
internal enum class ManualKeepStatus { Idle, Queued, Pending, Kept, Failed, Unknown, NotKeepable, ReadOnly }

/** What restoring found that the reader should know; never an empty success. */
internal enum class ManualRestoreNotice { None, Unread, Newer, TopicGone, DataMismatch, Updated }

/** What the keeper does next with a finished keep. */
internal enum class ManualKeepStep { Done, Rebase, Retry, Stop }

/**
 * Only the latest keep decides the status: an older keep's completion never changes it, so an earlier result cannot
 * overwrite what a newer intent shows (baseline 178; INV-90/91).
 */
internal data class ManualKeepState(val latest: UUID? = null, val status: ManualKeepStatus = ManualKeepStatus.Idle) {
    fun submitted(operation: UUID) = ManualKeepState(operation, if (status == ManualKeepStatus.ReadOnly) status
        else ManualKeepStatus.Pending)

    /**
     * A newer place was admitted (baseline 178C1): no operation is latest until it is submitted, so no earlier keep's
     * completion can change the status. A newer version's place stays read-only.
     */
    fun queued() = ManualKeepState(null, if (status == ManualKeepStatus.ReadOnly) status else ManualKeepStatus.Queued)

    fun refused(reason: ManualRefusal) = copy(status = refusal(reason))

    /** [result] of [operation], and what to do next; ignored when [operation] is no longer the latest. */
    fun finished(operation: UUID, result: ManualKeepResult, rebasesLeft: Int,
        retried: Boolean): Pair<ManualKeepState, ManualKeepStep> {
        if (operation != latest) return this to ManualKeepStep.Stop
        return when (result) {
            is ManualKeepResult.Kept -> copy(status = ManualKeepStatus.Kept) to ManualKeepStep.Done
            is ManualKeepResult.Superseded -> this to ManualKeepStep.Stop
            is ManualKeepResult.Conflict, ManualKeepResult.Expired, is ManualKeepResult.PredecessorFailed ->
                if (rebasesLeft > 0) this to ManualKeepStep.Rebase
                else copy(status = ManualKeepStatus.Failed) to ManualKeepStep.Stop
            is ManualKeepResult.Unknown ->
                if (result.retryable && !retried) this to ManualKeepStep.Retry
                else copy(status = ManualKeepStatus.Unknown) to ManualKeepStep.Stop
            is ManualKeepResult.Refused -> copy(status = refusal(result.reason)) to ManualKeepStep.Stop
        }
    }

    private fun refusal(reason: ManualRefusal) = when (reason) {
        ManualRefusal.NotRepresentable -> ManualKeepStatus.NotKeepable
        ManualRefusal.NewerCheckpoint -> ManualKeepStatus.ReadOnly
        else -> ManualKeepStatus.Failed
    }

    companion object {
        /** Rebases allowed for one intent after a conflict, an expired epoch or a failed predecessor. */
        const val REBASES = 2
    }
}

/** Restore errors take priority; updated text is distinct from a genuinely missing topic. */
internal fun restoreNotice(issues: Set<ManualRestoreIssue>): ManualRestoreNotice = when {
    ManualRestoreIssue.NewerCheckpoint in issues -> ManualRestoreNotice.Newer
    ManualRestoreIssue.InvalidCheckpoint in issues -> ManualRestoreNotice.Unread
    ManualRestoreIssue.LookupFailed in issues -> ManualRestoreNotice.DataMismatch
    ManualRestoreIssue.ContentUpdated in issues && ManualRestoreIssue.TopicMissing !in issues -> ManualRestoreNotice.Updated
    issues.any { it in TOPIC_ISSUES } -> ManualRestoreNotice.TopicGone
    else -> ManualRestoreNotice.None
}

private val TOPIC_ISSUES = setOf(ManualRestoreIssue.TopicMissing,
    ManualRestoreIssue.AnchorMissing, ManualRestoreIssue.SelectionMissing, ManualRestoreIssue.ArticleFallback)

/** The words for a restore notice; none for [ManualRestoreNotice.None]. */
internal fun noticeText(notice: ManualRestoreNotice): Int? = when (notice) {
    ManualRestoreNotice.None -> null
    ManualRestoreNotice.Unread -> R.string.manual_place_unread
    ManualRestoreNotice.Newer -> R.string.manual_place_newer
    ManualRestoreNotice.TopicGone -> R.string.manual_topic_gone
    ManualRestoreNotice.DataMismatch -> R.string.manual_place_mismatch
    ManualRestoreNotice.Updated -> R.string.manual1229_content_updated
}

/**
 * The words for a keep status: Queued and Pending both read as still keeping (neither is kept), Kept and Idle say
 * nothing aloud. A newer version's place is said once: by the restore notice when it shows, else here.
 */
internal fun statusText(status: ManualKeepStatus, notice: ManualRestoreNotice): Int? = when (status) {
    ManualKeepStatus.Queued, ManualKeepStatus.Pending -> R.string.manual_place_pending
    ManualKeepStatus.Failed -> R.string.manual_place_not_kept
    ManualKeepStatus.Unknown -> R.string.manual_place_unknown
    ManualKeepStatus.NotKeepable -> R.string.manual_search_not_kept
    ManualKeepStatus.ReadOnly -> R.string.manual_place_newer.takeIf { notice != ManualRestoreNotice.Newer }
    ManualKeepStatus.Idle, ManualKeepStatus.Kept -> null
}
