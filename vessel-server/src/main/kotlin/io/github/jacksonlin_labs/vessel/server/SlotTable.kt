/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool

/**
 * The server's stub-process table (docs/01 §2, §8): the one [StubProcessPool] every process
 * acquires `:pN` slots from, plus which slots have a live, attached process. A process attaches
 * with a token whose death frees its slot ([processDied]); an attach generation guards against a
 * late death notice freeing a slot a newer process has since taken. Framework-free; JVM-tested.
 */
class SlotTable(val size: Int, private val serviceStubs: Int = StubProcessPool.SERVICE_STUBS_PER_SLOT) {

    /** Result of [acquire]: the slot (-1 when exhausted), whether a process must start there, and who was evicted. */
    data class Grant(val slot: Int, val started: Boolean, val evicted: ProcessKey?)

    private val lock = Any()
    private val pool = StubProcessPool(size)
    private val attachGeneration = HashMap<Int, Long>()
    private var generation = 0L
    // Only explicit, confirmed stops leave a tombstone. Lost server state never implies ownership.
    private val retiredSlots = HashSet<Int>()
    fun wasRetired(slot: Int): Boolean = synchronized(lock) { slot in retiredSlots && identityOf(slot) == null }

    /** A slot's stub Service assignments: index → (guest process identity, guest Service class). */
    private val stubs = HashMap<Int, Array<Pair<ProcessKey, String>?>>()

    fun acquire(key: ProcessKey, protectedSlots: Set<Int> = emptySet(), unavailableSlots: Set<Int> = emptySet()): Grant = synchronized(lock) {
        when (val a = pool.acquire(key, protectedSlots, unavailableSlots)) {
            is StubProcessPool.Acquisition.Reused -> Grant(a.record.slot, started = false, evicted = null)
            is StubProcessPool.Acquisition.Started -> {
                retiredSlots.remove(a.record.slot)
                attachGeneration.remove(a.record.slot)
                clearStubsUnlessOwnedBy(a.record.slot, key)
                Grant(a.record.slot, started = true, evicted = a.evicted?.key)
            }
            StubProcessPool.Acquisition.Exhausted -> Grant(-1, started = false, evicted = null)
        }
    }

    fun isPinned(key: ProcessKey): Boolean = synchronized(lock) { pool.recordOf(key)?.pinned == true }
    fun restoreServiceStub(slot: Int, index: Int, key: ProcessKey, name: String) = synchronized(lock) {
        stubs.getOrPut(slot) { arrayOfNulls(serviceStubs) }[index] = key to name
    }

    fun slotOf(key: ProcessKey): Int = synchronized(lock) { pool.recordOf(key)?.slot ?: -1 }

    fun identityOf(slot: Int): ProcessKey? = synchronized(lock) { pool.running().firstOrNull { it.slot == slot }?.key }

    /**
     * A process in [slot] runs [key]. If the table had the slot for someone else (a process started
     * outside the table, e.g. the system restarting a task), the table adopts what really runs there.
     * Returns the attach generation to pass back to [processDied].
     */
    fun attach(slot: Int, key: ProcessKey): Long = synchronized(lock) {
        retiredSlots.remove(slot)
        if (identityOf(slot) != key) {
            pool.place(key, slot)
            clearStubsUnlessOwnedBy(slot, key)
        }
        (++generation).also { attachGeneration[slot] = it }
    }

    fun processDied(slot: Int, generation: Long): Unit = synchronized(lock) {
        if (attachGeneration[slot] != generation) return
        attachGeneration.remove(slot)
        identityOf(slot)?.let(pool::release)
    }

    fun setPinned(key: ProcessKey, pinned: Boolean): Unit = synchronized(lock) { pool.setPinned(key, pinned) }

    fun release(key: ProcessKey): Unit = synchronized(lock) { pool.release(key) }

    fun slotsOf(vuid: Int): List<Int> = synchronized(lock) {
        pool.running().filter { it.key.vuid.value == vuid }.map { it.slot }
    }

    /** Explicit removal also forgets sticky-service ownership, unlike an ordinary process death. */
    fun forgetGuest(vuid: Int, stoppedSlots: List<Int> = emptyList()): Unit = synchronized(lock) {
        stoppedSlots.forEach { slot ->
            check(identityOf(slot)?.vuid?.value in listOf(null, vuid)) { "cannot retire a reassigned slot" }
            retiredSlots += slot
        }
        pool.running().filter { it.key.vuid.value == vuid }.forEach {
            retiredSlots += it.slot
            attachGeneration.remove(it.slot)
            pool.release(it.key)
        }
        for (row in stubs.values) for (i in row.indices) {
            if (row[i]?.first?.vuid?.value == vuid) row[i] = null
        }
    }

    /**
     * The stub Service index in [slot] for guest Service [serviceClass] of [key]: its existing one,
     * else the first free; -1 when all are taken. Assignments outlive the process (the system may
     * restart a sticky Service into a fresh one) and are dropped when the slot goes to someone else.
     */
    fun assignServiceStub(slot: Int, key: ProcessKey, serviceClass: String): Int = synchronized(lock) {
        val row = stubs.getOrPut(slot) { arrayOfNulls(serviceStubs) }
        row.indexOfFirst { it == key to serviceClass }.takeIf { it >= 0 }?.let { return it }
        val free = row.indexOfFirst { it == null }
        if (free >= 0) row[free] = key to serviceClass
        free
    }

    fun serviceStubOf(slot: Int, index: Int): Pair<ProcessKey, String>? = synchronized(lock) { stubs[slot]?.getOrNull(index) }

    private fun clearStubsUnlessOwnedBy(slot: Int, key: ProcessKey) {
        val row = stubs[slot] ?: return
        for (i in row.indices) if (row[i]?.first != key) row[i] = null
    }
}
