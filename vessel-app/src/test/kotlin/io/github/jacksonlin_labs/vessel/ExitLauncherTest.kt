/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import org.junit.Assert.*
import org.junit.Test

class ExitLauncherTest {
    @Test fun immediate_success_does_not_sleep() {
        var probes = 0
        assertTrue(pollUntil(10_000, 500, now = { 0L }, sleep = { fail("Unexpected sleep") }) {
            probes++
            true
        })
        assertEquals(1, probes)
    }

    @Test fun success_after_several_probes_stops_polling() {
        var clock = 0L
        var probes = 0
        assertTrue(pollUntil(10_000, 500, now = { clock }, sleep = { clock += it }) {
            ++probes == 4
        })
        assertEquals(4, probes)
        assertEquals(1500L, clock)
    }

    @Test fun timeout_stops_at_deadline_and_caps_last_sleep() {
        var clock = 0L
        var probes = 0
        assertFalse(pollUntil(1200, 500, now = { clock }, sleep = { clock += it }) {
            probes++
            false
        })
        assertEquals(3, probes)
        assertEquals(1200L, clock)
    }

    @Test fun probe_time_counts_towards_timeout() {
        var clock = 0L
        var probes = 0
        assertFalse(pollUntil(1000, 500, now = { clock }, sleep = { fail("Unexpected sleep") }) {
            probes++
            clock += 1000
            false
        })
        assertEquals(1, probes)
    }

    @Test fun zero_timeout_still_probes_once() {
        var probes = 0
        assertFalse(pollUntil(0, 500, now = { 0L }, sleep = { fail("Unexpected sleep") }) {
            probes++
            false
        })
        assertEquals(1, probes)
        assertTrue(pollUntil(0, 500, now = { 0L }, sleep = { fail("Unexpected sleep") }) { true })
    }
}
