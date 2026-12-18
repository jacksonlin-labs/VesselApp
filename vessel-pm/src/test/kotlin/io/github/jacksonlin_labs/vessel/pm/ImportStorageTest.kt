/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.ImportStorage
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class ImportStorageTest {
    @Test fun preserves_room_for_recovery_records_and_handles_large_requests_without_overflow() {
        val dir = File(System.getProperty("java.io.tmpdir"), "missing-r05/child")
        ImportStorage.requireSpace(dir, 42) { ImportStorage.RESERVE_BYTES + 42 }
        assertTrue(runCatching { ImportStorage.requireSpace(dir, 43) { ImportStorage.RESERVE_BYTES + 42 } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { ImportStorage.requireSpace(dir, Long.MAX_VALUE) { Long.MAX_VALUE } }.exceptionOrNull() is IOException)
        var observed: File? = null
        ImportStorage.requireSpace(dir, 0) { observed = it; Long.MAX_VALUE }
        assertTrue(observed!!.exists())
    }
}
