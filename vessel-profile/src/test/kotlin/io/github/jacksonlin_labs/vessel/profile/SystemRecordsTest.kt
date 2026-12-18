/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The `space` column and the system-space rows (docs/09 §9). */
class SystemRecordsTest {

    /** A POSIX path that is absolute on this host too (java.io.File wants a drive letter on Windows). */
    private fun abs(path: String) = java.io.File(path).absolutePath

    private val engine = GuestRecord(
        vuid = 10001, key = "k1", packageName = "com.example.chat", userId = 0, abi = "arm64-v8a",
        envRoot = abs("/data/user/0/vessel/files/vessel"), apkPath = abs("/data/user/0/vessel/files/vessel/app/com.example.chat/base.apk"),
        splitNames = listOf("config.en"), splitPaths = listOf(abs("/data/user/0/vessel/files/vessel/app/com.example.chat/split_config.en.apk")),
        displayName = "Work", favorite = true,
    )
    private val row = SystemRecord("com.google.android.youtube", displayName = "Second", label = "YouTube", addedAt = 100,
        source = SystemSource.PREINSTALLED, state = SystemRecordState.PRESENT, lastSeenAt = 200)

    @Test fun engine_rows_of_every_past_width_are_the_vessel_space() {
        val full = engine.toLine()
        for (width in listOf(7, 9, 10, 16)) {
            val old = full.split('\t').take(width).joinToString("\t")
            assertEquals("width $width", RecordSpace.VESSEL, RecordSpace.of(old))
            assertNotNull("the engine still reads its own $width-column row", GuestRecord.fromLine(old))
            assertNull("an engine row is never a system row", SystemRecord.fromLine(old))
        }
        assertEquals(RecordSpace.VESSEL, RecordSpace.of(""))
    }

    @Test fun system_rows_round_trip_and_are_not_engine_rows() {
        val line = row.toLine()
        assertEquals("system\tcom.google.android.youtube\tSecond\tYouTube\t100\tpreinstalled\tpresent\t200", line)
        assertEquals(RecordSpace.SYSTEM, RecordSpace.of(line))
        assertEquals(row, SystemRecord.fromLine(line))
        assertNull("the engine table would skip such a line, not misread it", GuestRecord.fromLine(line))
    }

    @Test fun malformed_system_rows_are_skipped() {
        for (bad in listOf(
            "system\tcom.x",                                                  // too short
            "system\tnot a package\t\t\t1\tplay\tpresent\t1",
            "system\tcom.x.y\t\t\t1\tsideload\tpresent\t1",                   // unknown source
            "system\tcom.x.y\t\t\t1\tplay\tlost\t1",                          // unknown state
            "system\tcom.x.y\t\t\tsoon\tplay\tpresent\t1",
        )) assertNull(bad, SystemRecord.fromLine(bad))
        assertEquals(listOf(row), SystemRecords.parse(listOf(engine.toLine(), "system\tcom.x", row.toLine(), "")))
    }

    @Test fun parse_keeps_one_row_per_package_the_last_written() {
        val renamed = row.copy(displayName = "Renamed")
        assertEquals(listOf(renamed), SystemRecords.parse(listOf(row.toLine(), renamed.toLine())))
    }

    @Test fun names_cannot_break_the_line_format() {
        for (bad in listOf("a\tb", "a\nb", "x".repeat(65))) {
            assertEquals(bad, true, runCatching { row.copy(displayName = bad) }.isFailure)
        }
    }

    @Test fun reconcile_takes_the_space_as_the_truth() {
        val pending = SystemRecord("com.example.maps", addedAt = 50, source = SystemSource.PLAY, state = SystemRecordState.PENDING_PLAY, lastSeenAt = 50)
        val gone = SystemRecord("com.example.gone", addedAt = 10, source = SystemSource.EXTERNAL, state = SystemRecordState.PRESENT, lastSeenAt = 10)
        val listing = listOf(
            SpaceApp("com.android.vending", "Play Store", system = true, addedByVessel = false),   // the space's own app
            SpaceApp("com.google.android.youtube", "YouTube 2", system = true, addedByVessel = true),
            SpaceApp("com.example.notes", "Notes", system = false, addedByVessel = false),        // installed in the space by the user
            SpaceApp("com.google.android.keep", "Keep", system = true, addedByVessel = true),
        )
        val out = SystemRecords.reconcile(listOf(row, pending, gone), listing, now = 900)
        assertEquals(listOf("com.example.maps", "com.example.notes", "com.google.android.keep", "com.google.android.youtube"), out.map { it.packageName })
        val youtube = out.single { it.packageName == "com.google.android.youtube" }
        assertEquals("the user's name and add time survive", row.copy(label = "YouTube 2", lastSeenAt = 900), youtube)
        assertEquals(pending, out.single { it.packageName == "com.example.maps" })
        assertEquals(SystemSource.EXTERNAL, out.single { it.packageName == "com.example.notes" }.source)
        assertEquals(SystemSource.PREINSTALLED, out.single { it.packageName == "com.google.android.keep" }.source)
    }

    @Test fun a_pending_play_install_turns_present_when_it_appears() {
        val pending = SystemRecord("com.example.maps", addedAt = 50, source = SystemSource.PLAY, state = SystemRecordState.PENDING_PLAY, lastSeenAt = 50)
        val out = SystemRecords.reconcile(listOf(pending), listOf(SpaceApp("com.example.maps", "Maps", system = false, addedByVessel = false)), 70)
        assertEquals(listOf(pending.copy(label = "Maps", state = SystemRecordState.PRESENT, lastSeenAt = 70)), out)
    }

    @Test fun space_removal_marks_then_upsert_and_remove_keep_one_per_package() {
        assertEquals(listOf(row.copy(state = SystemRecordState.SPACE_REMOVED)), SystemRecords.spaceRemoved(listOf(row)))
        val renamed = row.copy(displayName = "Again")
        assertEquals(listOf(renamed), SystemRecords.upsert(listOf(row), renamed))
        assertEquals(emptyList<SystemRecord>(), SystemRecords.remove(listOf(row), row.packageName))
    }
}
