/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core

import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool.Acquisition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stub-process pool: reuse, LRU eviction, the concurrency cap (docs/01 §2, §8). */
class StubProcessPoolTest {

    private val a = ProcessKey(Vuid(10000), "com.a")
    private val b = ProcessKey(Vuid(10001), "com.b")
    private val c = ProcessKey(Vuid(10002), "com.c")

    private fun started(x: Acquisition) = x as Acquisition.Started

    @Test fun the_default_pool_uses_all_eight_declared_slots_before_evicting() {
        val pool = StubProcessPool.default()
        assertEquals(8, pool.size)
        assertEquals(StubProcessPool.DECLARED_SLOTS, pool.size)
        for (slot in 0 until pool.size) {
            val process = started(pool.acquire(ProcessKey(Vuid(10000 + slot), "com.guest$slot")))
            assertEquals(slot, process.record.slot)
            assertNull(process.evicted)
        }
        assertEquals(0, pool.freeSlots())
        val next = started(pool.acquire(ProcessKey(Vuid(10008), "com.next")))
        assertEquals(0, next.record.slot)
        assertEquals(ProcessKey(Vuid(10000), "com.guest0"), next.evicted?.key)
    }

    @Test fun starts_processes_in_distinct_slots_with_incrementing_vpids() {
        val pool = StubProcessPool(2)
        val sa = started(pool.acquire(a))
        val sb = started(pool.acquire(b))
        assertEquals(StubProcessPool.FIRST_VPID, sa.record.vpid)
        assertEquals(sa.record.vpid + 1, sb.record.vpid)
        assertTrue(sa.record.slot != sb.record.slot)
        assertEquals(0, pool.freeSlots())
    }

    @Test fun reuses_a_running_process_without_a_new_vpid() {
        val pool = StubProcessPool(2)
        val sa = started(pool.acquire(a))
        val reused = pool.acquire(a)
        assertTrue(reused is Acquisition.Reused)
        assertEquals(sa.record.slot, (reused as Acquisition.Reused).record.slot)
        assertEquals(sa.record.vpid, reused.record.vpid)
    }

    @Test fun evicts_the_least_recently_used_unpinned_process_when_full() {
        val pool = StubProcessPool(2)
        val sa = started(pool.acquire(a))
        val sb = started(pool.acquire(b))
        pool.acquire(a) // touch A so B is now the LRU
        val sc = started(pool.acquire(c))
        assertEquals(b, sc.evicted?.key)
        assertEquals(sb.record.slot, sc.record.slot)
        assertNull(pool.recordOf(b))
        assertEquals(sa.record.slot, pool.recordOf(a)?.slot)
    }

    @Test fun the_requesting_process_is_never_evicted_for_its_own_child() {
        // Firefox's main process asked first, so it is the LRU; its next content process must not evict it.
        val pool = StubProcessPool(2)
        val main = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox")))
        started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab0")))
        val next = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab1"), protectedSlots = setOf(main.record.slot)))
        assertEquals(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab0"), next.evicted?.key)
        assertEquals(main.record.slot, pool.recordOf(ProcessKey(Vuid(10005), "org.mozilla.firefox"))?.slot)
    }

    @Test fun a_content_process_never_evicts_the_main_process_on_screen() {
        // N1 S1 rerun: every slot held by Firefox or the pinned exit; a content process (not the main
        // one) asked for another, and the LRU was the main process showing the page.
        val pool = StubProcessPool(4)
        val main = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox")))
        val oldTab = ProcessKey(Vuid(10005), "org.mozilla.firefox:tab0")
        started(pool.acquire(oldTab))
        val tab = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab1")))
        val exit = ProcessKey(Vuid(10004), "com.github.metacubex.clash.meta:background")
        started(pool.acquire(exit)); pool.setPinned(exit, true)
        val next = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab2"),
            protectedSlots = setOf(tab.record.slot, main.record.slot)))
        assertEquals(oldTab, next.evicted?.key)
        assertEquals(main.record.slot, pool.recordOf(ProcessKey(Vuid(10005), "org.mozilla.firefox"))?.slot)
    }

    @Test fun nothing_but_protected_and_pinned_slots_means_exhausted_not_the_screen_evicted() {
        val pool = StubProcessPool(3)
        val main = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox")))
        val tab = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab0")))
        val exit = ProcessKey(Vuid(10004), "com.github.metacubex.clash.meta:background")
        started(pool.acquire(exit)); pool.setPinned(exit, true)
        assertTrue(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab1"),
            protectedSlots = setOf(tab.record.slot, main.record.slot)) is Acquisition.Exhausted)
    }

    @Test fun an_unavailable_slot_is_neither_taken_nor_closes_the_pool() {
        // A slot holding a process the pool does not own stays untouched; acquisition goes on elsewhere.
        val pool = StubProcessPool(3)
        started(pool.acquire(a))
        val sb = started(pool.acquire(b, unavailableSlots = setOf(1)))
        assertEquals(2, sb.record.slot)
        val sc = started(pool.acquire(c, unavailableSlots = setOf(1)))
        assertEquals(a, sc.evicted?.key)
        assertNull(pool.recordOf(a))
        assertEquals(1, pool.freeSlots())
    }

    @Test fun another_instances_idle_process_goes_before_the_requesters_own() {
        val pool = StubProcessPool(3)
        val ownOld = ProcessKey(Vuid(10005), "org.mozilla.firefox:tab0")
        val exitUi = ProcessKey(Vuid(10004), "com.github.metacubex.clash.meta")
        started(pool.acquire(ownOld))
        started(pool.acquire(exitUi))
        started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox")))
        val next = started(pool.acquire(ProcessKey(Vuid(10005), "org.mozilla.firefox:tab1")))
        assertEquals(exitUi, next.evicted?.key)
        assertEquals(0, pool.recordOf(ownOld)?.slot)
    }

    @Test fun only_the_protected_slot_left_unpinned_means_exhausted() {
        val pool = StubProcessPool(2)
        val sa = started(pool.acquire(a))
        pool.acquire(b); pool.setPinned(b, true)
        assertTrue(pool.acquire(c, protectedSlots = setOf(sa.record.slot)) is Acquisition.Exhausted)
    }

    @Test fun a_fully_pinned_pool_is_exhausted() {
        val pool = StubProcessPool(2)
        pool.acquire(a); pool.acquire(b)
        pool.setPinned(a, true); pool.setPinned(b, true)
        assertTrue(pool.acquire(c) is Acquisition.Exhausted)
    }

    @Test fun releasing_a_process_frees_its_slot_for_reuse_without_eviction() {
        val pool = StubProcessPool(2)
        pool.acquire(a); pool.acquire(b)
        pool.release(a)
        assertEquals(1, pool.freeSlots())
        val sc = started(pool.acquire(c))
        assertNull(sc.evicted)
    }

    @Test fun two_clones_of_one_package_occupy_two_slots() {
        val pool = StubProcessPool(2)
        val clone0 = started(pool.acquire(ProcessKey(Vuid(10010), "com.game")))
        val clone1 = started(pool.acquire(ProcessKey(Vuid(10011), "com.game")))
        assertTrue(clone0.record.slot != clone1.record.slot)
    }
}
