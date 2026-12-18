/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitVpnRefusalsTest {
    private var now = 1_000_000L
    private val refusals = ExitVpnRefusals { now }

    @Test fun a_refusal_counts_within_the_window_only() {
        refusals.refused(10002)
        assertTrue(refusals.recently(10002))
        now += ExitVpnRefusals.WINDOW_MS
        assertTrue(refusals.recently(10002))
        now += 1
        assertFalse(refusals.recently(10002))
    }

    @Test fun refusals_are_per_instance_and_can_be_forgotten() {
        refusals.refused(10002)
        assertFalse(refusals.recently(10003))
        refusals.forget(10002)
        assertFalse(refusals.recently(10002))
    }
}
