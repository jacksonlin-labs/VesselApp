/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import java.io.File
import java.io.IOException

/** Leave room for durable task/transaction records; ENOSPC races still propagate to the caller. */
object ImportStorage {
    const val RESERVE_BYTES = 16L * 1024 * 1024
    fun requireSpace(directory: File, bytes: Long, available: (File) -> Long = { it.usableSpace }) {
        require(bytes >= 0)
        var existing = directory
        while (!existing.exists() && existing.parentFile != null) existing = existing.parentFile!!
        val free = available(existing)
        if (bytes > free || free - bytes < RESERVE_BYTES) throw IOException("Insufficient storage space")
    }
}
