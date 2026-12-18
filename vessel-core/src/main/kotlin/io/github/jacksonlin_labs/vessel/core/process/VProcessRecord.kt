/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.process

import io.github.jacksonlin_labs.vessel.core.identity.Vuid

/**
 * The identity of one guest process inside Vessel: a [Vuid] plus the guest's process name
 * (`android:process`, defaulting to the package name). Two clones of one package, or one
 * package's `:remote` process, are distinct keys and so occupy distinct stub slots.
 */
data class ProcessKey(val vuid: Vuid, val processName: String)

/**
 * A live guest process occupying one host stub slot (`:pN`, docs/01 §2). [vpid] is Vessel's
 * synthetic process id; [slot] is the stub-pool index. [pinned] marks a process that must
 * not be evicted (e.g. it has a foreground component); unpinned processes are LRU-evictable
 * when the pool is full (docs/01 §8).
 */
data class VProcessRecord(
    val key: ProcessKey,
    val vpid: Int,
    val slot: Int,
    val pinned: Boolean,
    /** Monotonic stamp of last acquisition/touch; higher is more recent. Internal to the pool. */
    val lastUsedSeq: Long,
)
