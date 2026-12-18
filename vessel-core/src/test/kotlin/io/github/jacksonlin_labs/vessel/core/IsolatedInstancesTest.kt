/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core

import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.IsolatedInstances
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool.Acquisition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Isolated Service instances: one slot-table key per instance, the declared name for the guest (docs/10 §13). */
class IsolatedInstancesTest {

    private val declared = "org.mozilla.firefox:isolatedTab_disable_art_image_0"

    @Test fun an_instance_key_keeps_the_declared_process_for_the_guest() {
        val key = IsolatedInstances.key(declared, "aa1e819ae30c44b89e991ce1b9fa1189")
        assertTrue(IsolatedInstances.isInstance(key))
        assertEquals(declared, IsolatedInstances.declaredProcess(key))
        assertFalse(IsolatedInstances.isInstance(declared))
        assertEquals(declared, IsolatedInstances.declaredProcess(declared))
    }

    @Test fun the_first_separator_splits_even_when_the_instance_name_has_one() {
        val key = IsolatedInstances.key(declared, "a#b")
        assertEquals(declared, IsolatedInstances.declaredProcess(key))
    }

    @Test fun instances_of_one_service_take_separate_slots_and_free_them_one_by_one() {
        val pool = StubProcessPool(8)
        val vuid = Vuid(10003)
        val a = ProcessKey(vuid, IsolatedInstances.key(declared, "a"))
        val b = ProcessKey(vuid, IsolatedInstances.key(declared, "b"))
        val slotA = (pool.acquire(a) as Acquisition.Started).record.slot
        val slotB = (pool.acquire(b) as Acquisition.Started).record.slot
        assertNotEquals(slotA, slotB)
        pool.release(a)
        assertEquals(slotB, pool.recordOf(b)?.slot)
        assertEquals(null, pool.recordOf(a))
    }
}
