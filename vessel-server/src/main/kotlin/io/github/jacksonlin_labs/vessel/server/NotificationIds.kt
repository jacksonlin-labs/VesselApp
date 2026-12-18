/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import java.io.File

/** Monotonic negative IDs, disjoint from host IDs; never recycled after instance deletion. */
internal class NotificationIds(private val file: File) {
    private fun rows() = TableFile.read(file).map { it.split("\t").map(String::toInt) }
    fun global(vuid: Int, id: Int): Int {
        val rows = rows()
        rows.firstOrNull { it[0] == vuid && it[1] == id }?.let { return it[2] }
        val next = (rows.minOfOrNull { it[2] } ?: -1_000_000) - 1
        check(next > Int.MIN_VALUE) { "notification identity capacity exhausted" }
        TableFile.write(file, (rows + listOf(listOf(vuid, id, next))).map { it.joinToString("\t") })
        return next
    }
    fun local(vuid: Int, global: Int): Int? = rows().firstOrNull { it[0] == vuid && it[2] == global }?.get(1)
}
