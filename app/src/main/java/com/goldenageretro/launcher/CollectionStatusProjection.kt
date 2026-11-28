/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionCreateState
import com.goldenageretro.persistence.CollectionEditorFailure
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionNameView
import com.goldenageretro.persistence.CollectionPositionView
import com.goldenageretro.persistence.CollectionActiveView
import com.goldenageretro.persistence.CollectionMemberEditorView
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.CollectionOutcome

internal object CollectionStatusProjection {

    private fun mapFailure(failure: CollectionEditorFailure?): CollectionStatusNotice {
        return if (failure == null) {
            CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
        } else if (failure == CollectionEditorFailure.UNKNOWN) {
            CollectionStatusNotice(CollectionNoticePhase.UNCERTAIN, failure)
        } else {
            CollectionStatusNotice(CollectionNoticePhase.FAILED, failure)
        }
    }

    fun creation(state: CollectionCreateState): CollectionStatusNotice {
        return when (state) {
            is CollectionCreateState.Pending -> CollectionStatusNotice(CollectionNoticePhase.PENDING)
            is CollectionCreateState.Finished -> when (val result = state.result) {
                is CollectionCreateOutcome.Unknown -> CollectionStatusNotice(CollectionNoticePhase.UNCERTAIN, CollectionEditorFailure.UNKNOWN)
                is CollectionCreateOutcome.Written -> {
                    when (val write = result.write) {
                        is CollectionWrite.Durable -> {
                            if (write.revision > 0L && write.outcome == CollectionOutcome.APPLIED) {
                                CollectionStatusNotice(CollectionNoticePhase.KEPT)
                            } else {
                                CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                            }
                        }
                        is CollectionWrite.Conflict -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.CONFLICT)
                        is CollectionWrite.InvalidCommand -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID)
                        is CollectionWrite.OperationIdReused -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.OPERATION_REUSED)
                        is CollectionWrite.WrongGeneration -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.WRONG_GENERATION)
                        is CollectionWrite.OutcomeExpired -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.EXPIRED)
                        is CollectionWrite.Capacity -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.CAPACITY)
                        is CollectionWrite.RevisionExhausted -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.REVISION_EXHAUSTED)
                        is CollectionWrite.NotFound -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.NOT_FOUND)
                        is CollectionWrite.Inactive -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INACTIVE)
                        is CollectionWrite.Changed -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.CONFLICT)
                        is CollectionWrite.IdentityChanged -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID)
                        is CollectionWrite.NotPublished -> CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID)
                    }
                }
            }
        }
    }

    fun name(view: CollectionNameView): CollectionStatusNotice {
        return when (view.status) {
            CollectionEditorStatus.PENDING -> CollectionStatusNotice(CollectionNoticePhase.PENDING)
            CollectionEditorStatus.FAILED -> mapFailure(view.failure)
            CollectionEditorStatus.KEPT -> {
                if (view.failure != null) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                if (view.draftRevision < 0L || view.nameRevision < 0L) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                if (view.desired == view.durableDraft) {
                    if (view.desired == view.durableName) {
                        CollectionStatusNotice(CollectionNoticePhase.KEPT)
                    } else {
                        CollectionStatusNotice(CollectionNoticePhase.DRAFT_KEPT)
                    }
                } else {
                    CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
            }
        }
    }

    fun position(view: CollectionPositionView): CollectionStatusNotice {
        return when (view.status) {
            CollectionEditorStatus.PENDING -> CollectionStatusNotice(CollectionNoticePhase.PENDING)
            CollectionEditorStatus.FAILED -> mapFailure(view.failure)
            CollectionEditorStatus.KEPT -> {
                if (view.failure != null) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                if (view.revision < 0L || view.desired != view.durable) {
                    CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                } else {
                    CollectionStatusNotice(CollectionNoticePhase.KEPT)
                }
            }
        }
    }

    fun active(view: CollectionActiveView): CollectionStatusNotice {
        return when (view.status) {
            CollectionEditorStatus.PENDING -> CollectionStatusNotice(CollectionNoticePhase.PENDING)
            CollectionEditorStatus.FAILED -> mapFailure(view.failure)
            CollectionEditorStatus.KEPT -> {
                if (view.failure != null) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                if (view.revision < 0L || view.desired != view.durable) {
                    CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                } else {
                    CollectionStatusNotice(CollectionNoticePhase.KEPT)
                }
            }
        }
    }

    fun member(view: CollectionMemberEditorView): CollectionStatusNotice {
        return when (view.status) {
            CollectionEditorStatus.PENDING -> CollectionStatusNotice(CollectionNoticePhase.PENDING)
            CollectionEditorStatus.FAILED -> mapFailure(view.failure)
            CollectionEditorStatus.KEPT -> {
                if (view.failure != null) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                if (view.pairRevision < 0L || view.desired != view.durable) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                if (view.pairRevision == 0L && view.durable) {
                    return CollectionStatusNotice(CollectionNoticePhase.FAILED, CollectionEditorFailure.INVALID_ACKNOWLEDGMENT)
                }
                CollectionStatusNotice(CollectionNoticePhase.KEPT)
            }
        }
    }
}
