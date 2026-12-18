/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client

import io.github.jacksonlin_labs.vessel.client.activity.StubActivityPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/** The stub class/process selection scheme (docs/02 §3). */
class StubActivityPolicyTest {

    private val pkg = "io.github.jacksonlin_labs.vessel"
    private val policy = StubActivityPolicy(pkg)

    @Test fun opaque_launch_picks_a_stub_activity_in_the_slot_process() {
        for (slot in 0 until StubActivityPolicy.DECLARED_STUB_PROCESSES) {
            val target = policy.choose(processSlot = slot, translucent = false)
            assertEquals(slot, target.processSlot)
            assertEquals("$pkg:p$slot", target.processName)
            assertEquals("io.github.jacksonlin_labs.vessel.client.activity.stub.StubActivity\$P$slot", target.activityClassName)
        }
    }

    @Test fun translucent_launch_picks_a_dialog_stub() {
        for (slot in 0 until StubActivityPolicy.DECLARED_STUB_PROCESSES) {
            val target = policy.choose(processSlot = slot, translucent = true)
            assertEquals("$pkg:p$slot", target.processName)
            assertEquals("io.github.jacksonlin_labs.vessel.client.activity.stub.StubDialogActivity\$P$slot", target.activityClassName)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun a_slot_beyond_the_pool_is_rejected() {
        policy.choose(processSlot = StubActivityPolicy.DECLARED_STUB_PROCESSES, translucent = false)
    }
}
