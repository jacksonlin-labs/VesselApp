/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * The personal side's system-space files (docs/09 §9): `files/system-space.json` ([SpaceStatus]) and
 * `files/system-space-apps.tsv` ([SystemRecord] rows). Each write replaces the whole file atomically
 * (temporary file, sync, rename), so a crash leaves the old or the new content, never a mix.
 */
class SpaceStore(context: Context) {
    private val dir = context.applicationContext.filesDir
    private val statusFile = File(dir, STATUS_FILE)
    private val tableFile = File(dir, TABLE_FILE)

    fun status(): SpaceStatus = synchronized(lock) { SpaceStatus.fromJson(statusFile.takeIf { it.isFile }?.readText()) }

    /** Applies [event] and persists the result; returns the new status. */
    fun apply(event: SpaceEvent, now: Long = System.currentTimeMillis()): SpaceStatus = synchronized(lock) {
        val before = status()
        val after = SpaceStateMachine.reduce(before, event, now)
        if (after != before) write(statusFile, after.toJson())
        // The space was removed outside Vessel: its rows are shown once as removed.
        if (after.removedNotice && !before.removedNotice) writeRows(SystemRecords.spaceRemoved(rows()))
        if (event == SpaceEvent.Wiped || (event == SpaceEvent.NoticesShown && before.removedNotice)) writeRows(emptyList())
        after
    }

    fun rows(): List<SystemRecord> = synchronized(lock) { SystemRecords.parse(tableFile.takeIf { it.isFile }?.readLines().orEmpty()) }

    fun updateRows(change: (List<SystemRecord>) -> List<SystemRecord>): List<SystemRecord> = synchronized(lock) {
        change(rows()).also(::writeRows)
    }

    private fun writeRows(rows: List<SystemRecord>) = write(tableFile, rows.joinToString("") { it.toLine() + "\n" })

    private fun write(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out -> out.write(text.toByteArray()); out.fd.sync() }
        check(tmp.renameTo(target)) { "could not replace ${target.name}" }
    }

    companion object {
        const val STATUS_FILE = "system-space.json"
        const val TABLE_FILE = "system-space-apps.tsv"
        private val lock = Any()
    }
}
