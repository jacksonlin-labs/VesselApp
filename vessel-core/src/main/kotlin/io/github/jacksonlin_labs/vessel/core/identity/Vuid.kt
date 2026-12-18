/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.identity

/**
 * A guest's synthetic virtual uid (docs/01 §2). It identifies a guest *inside* Vessel; the
 * kernel uid is always the host's. Allocated from [FIRST_VUID] upward and keyed by the
 * guest's sharedUserId when present, else its package name — so every package in a
 * `sharedUserId` group shares one vuid, mirroring the platform's own uid-sharing rule.
 */
@JvmInline
value class Vuid(val value: Int) {
    init {
        require(value >= FIRST_VUID) { "vuid $value is below FIRST_VUID ($FIRST_VUID)" }
    }

    companion object {
        /** Android's first application uid; Vessel's vuids live in the same range by convention. */
        const val FIRST_VUID = 10000

        /** The allocation key for a package: its sharedUserId if it declares one, else its name. */
        fun key(packageName: String, sharedUserId: String?): String =
            sharedUserId?.takeIf { it.isNotEmpty() }?.let { "shared:$it" } ?: "pkg:$packageName"

        /**
         * The allocation key for one **clone** of a package (docs/01 §2): the base key plus the
         * clone index, so each clone (`userId`) of the same package gets a distinct vuid and thus a
         * distinct stub process and data dir. Clone 0 keeps the base key, so a single-instance
         * guest's vuid is unchanged.
         */
        fun key(packageName: String, sharedUserId: String?, cloneId: Int): String =
            key(packageName, sharedUserId).let { if (cloneId == 0) it else "$it:u$cloneId" }
    }
}
