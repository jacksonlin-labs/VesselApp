/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.process

import io.github.jacksonlin_labs.vessel.core.identity.Vuid

/**
 * Maps guest process-identities ([ProcessKey]) onto a fixed pool of host stub processes
 * (`:p0 … :p(size-1)`, docs/01 §2). The pool size is the hard concurrency cap
 * (8 declared and active by default, well under the Android 12+ phantom-process cap of 32,
 * docs/03 §6). Launching a guest component [acquire]s its slot: a running matching process is
 * reused, else a free slot is taken, else the least-recently-used unpinned process is evicted
 * (docs/01 §8). When every slot is pinned, the pool is [Acquisition.Exhausted].
 *
 * Framework-free and thread-safe (the server reaches it from binder threads), so it is
 * unit-tested on the JVM.
 */
class StubProcessPool(val size: Int) {

    init {
        require(size > 0) { "stub pool size must be positive, was $size" }
    }

    /** Outcome of [acquire]. */
    sealed interface Acquisition {
        /** The identity already had a running process; its slot is reused. */
        data class Reused(val record: VProcessRecord) : Acquisition

        /** A new process was started, evicting [evicted] first if the pool was full. */
        data class Started(val record: VProcessRecord, val evicted: VProcessRecord?) : Acquisition

        /** No slot was free and every occupied slot is pinned; the caller must wait or fail. */
        data object Exhausted : Acquisition
    }

    private val lock = Any()
    private val bySlot = arrayOfNulls<VProcessRecord>(size)
    private val byKey = HashMap<ProcessKey, Int>()
    private var seq = 0L
    private var nextVpid = FIRST_VPID

    /**
     * [protectedSlots] are never the eviction victim: the requesting process's own slot (a guest
     * process starting one of its own child processes must not be the one evicted for it) and the
     * slots whose activities are on screen (a browser's next tab must not end the browser itself).
     * [unavailableSlots] look free here but hold a process the pool does not own (one whose owner
     * could not be verified after a restart): they are neither taken nor evicted.
     */
    fun acquire(key: ProcessKey, protectedSlots: Set<Int> = emptySet(), unavailableSlots: Set<Int> = emptySet()): Acquisition = synchronized(lock) {
        byKey[key]?.let { slot ->
            val touched = bySlot[slot]!!.copy(lastUsedSeq = ++seq)
            bySlot[slot] = touched
            return Acquisition.Reused(touched)
        }

        val free = bySlot.indices.firstOrNull { bySlot[it] == null && it !in unavailableSlots } ?: -1
        if (free >= 0) return start(key, free, evicted = null)

        val victimSlot = lruUnpinnedSlot(key.vuid, protectedSlots) ?: return Acquisition.Exhausted
        val evicted = bySlot[victimSlot]!!
        byKey.remove(evicted.key)
        return start(key, victimSlot, evicted)
    }

    /** Set [ProcessKey.pinned]; a pinned process is never evicted. No-op if not running. */
    fun setPinned(key: ProcessKey, pinned: Boolean): Unit = synchronized(lock) {
        byKey[key]?.let { slot -> bySlot[slot] = bySlot[slot]!!.copy(pinned = pinned) }
    }

    /**
     * Record that [key] runs in [slot] — a process is known to be there (it attached to the server) —
     * displacing whatever the pool had in that slot and moving [key] off any other slot.
     */
    fun place(key: ProcessKey, slot: Int): VProcessRecord = synchronized(lock) {
        require(slot in 0 until size) { "slot $slot out of range 0..${size - 1}" }
        byKey.remove(key)?.let { bySlot[it] = null }
        bySlot[slot]?.let { byKey.remove(it.key) }
        VProcessRecord(key, vpid = nextVpid++, slot = slot, pinned = false, lastUsedSeq = ++seq).also {
            bySlot[slot] = it
            byKey[key] = slot
        }
    }

    /** Free the slot held by [key] (its process died or was stopped). */
    fun release(key: ProcessKey): Unit = synchronized(lock) {
        byKey.remove(key)?.let { slot -> bySlot[slot] = null }
    }

    fun recordOf(key: ProcessKey): VProcessRecord? = synchronized(lock) { byKey[key]?.let { bySlot[it] } }

    fun running(): List<VProcessRecord> = synchronized(lock) { bySlot.filterNotNull() }

    fun freeSlots(): Int = synchronized(lock) { bySlot.count { it == null } }

    private fun start(key: ProcessKey, slot: Int, evicted: VProcessRecord?): Acquisition.Started {
        val record = VProcessRecord(key, vpid = nextVpid++, slot = slot, pinned = false, lastUsedSeq = ++seq)
        bySlot[slot] = record
        byKey[key] = slot
        return Acquisition.Started(record, evicted)
    }

    /**
     * The eviction victim: the least recently used unpinned process outside [protectedSlots],
     * taken from another instance than [requester] when there is one — an idle process of some
     * other app goes before one of the requester's own (a browser's next tab must not evict its
     * previous one while another app's idle process could go).
     */
    private fun lruUnpinnedSlot(requester: Vuid, protectedSlots: Set<Int>): Int? {
        val candidates = bySlot.withIndex().filter { (i, r) -> r != null && !r.pinned && i !in protectedSlots }
        return candidates.filter { it.value!!.key.vuid != requester }.ifEmpty { candidates }
            .minByOrNull { it.value!!.lastUsedSeq }?.index
    }

    companion object {
        const val FIRST_VPID = 1

        /**
         * Eight stub process slots the host manifest declares (`:p0`…`:p7`), all active at runtime.
         * Also bounds the client's stub naming policies. Expand it with the manifest grid.
         */
        const val DECLARED_SLOTS = 8

        /** Default concurrency cap: the full declared grid, under the phantom-process cap of 32. */
        const val DEFAULT_SIZE = DECLARED_SLOTS

        /**
         * Stub Services each slot declares (`StubService$P<n>S<i>`): how many guest Services can run at
         * once in one guest process (docs/02 §5). Kept in lockstep with the manifest grid.
         */
        const val SERVICE_STUBS_PER_SLOT = 4

        fun default() = StubProcessPool(DEFAULT_SIZE)
    }
}

/** Convenience: acquire by raw vuid + process name. */
fun StubProcessPool.acquire(vuid: Vuid, processName: String): StubProcessPool.Acquisition =
    acquire(ProcessKey(vuid, processName))
