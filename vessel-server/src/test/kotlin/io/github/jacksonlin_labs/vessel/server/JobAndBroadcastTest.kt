/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.job.GuestJob
import io.github.jacksonlin_labs.vessel.core.job.JobIdRemapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Global job-id remap and broadcast action namespacing (docs/02 §5). */
class JobAndBroadcastTest {

    private val a = Vuid(10000)
    private val b = Vuid(10001)

    @Test fun colliding_guest_job_ids_get_distinct_stable_global_ids() {
        val r = JobIdRemapper()
        val ga = r.toGlobal(a, 1)
        val gb = r.toGlobal(b, 1)
        assertNotEquals(ga, gb)
        assertEquals(ga, r.toGlobal(a, 1)) // stable
        assertEquals(GuestJob(a, 1), r.fromGlobal(ga))
        assertEquals(GuestJob(b, 1), r.fromGlobal(gb))
    }

    @Test fun forget_removes_both_directions() {
        val r = JobIdRemapper()
        val g = r.toGlobal(a, 7)
        assertEquals(g, r.forget(a, 7))
        assertNull(r.fromGlobal(g))
        assertNotEquals(g, r.toGlobal(a, 7)) // a fresh id is allocated after forgetting
    }

    @Test fun forget_all_drops_only_that_guests_jobs() {
        val r = JobIdRemapper()
        val ga = r.toGlobal(a, 1)
        val gb = r.toGlobal(b, 1)
        r.forgetAll(a)
        assertNull(r.fromGlobal(ga))
        assertEquals(GuestJob(b, 1), r.fromGlobal(gb))
    }

    @Test fun remapper_restores_a_snapshot_and_continues_above_the_max() {
        val original = JobIdRemapper()
        original.toGlobal(a, 1); original.toGlobal(b, 2)
        val restored = JobIdRemapper(original.snapshot())
        assertEquals(original.toGlobal(a, 1), restored.toGlobal(a, 1))
        val fresh = restored.toGlobal(a, 99)
        assertNull("fresh id must not reuse an existing global", original.snapshot()[fresh]?.let { it })
    }

    @Test fun broadcast_actions_round_trip() {
        val ns = BroadcastActions.namespaced(a, "android.intent.action.BOOT_COMPLETED")
        assertEquals(a to "android.intent.action.BOOT_COMPLETED", BroadcastActions.parse(ns))
    }

    @Test fun broadcast_actions_preserve_delimiters_in_the_original_action() {
        val weird = "com.x.ACTION#with:separators.and#hashes"
        val ns = BroadcastActions.namespaced(b, weird)
        assertEquals(b to weird, BroadcastActions.parse(ns))
    }

    @Test fun a_non_namespaced_action_does_not_parse() {
        assertNull(BroadcastActions.parse("android.intent.action.VIEW"))
    }
}
