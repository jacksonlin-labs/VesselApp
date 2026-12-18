/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.job

import io.github.jacksonlin_labs.vessel.core.identity.Vuid

/** A guest's own job as it identifies it: its [Vuid] and the guest-chosen job id. */
data class GuestJob(val vuid: Vuid, val guestJobId: Int)

/**
 * Remaps guest `JobScheduler` ids onto a single global id space (docs/02 §5). All guests are
 * multiplexed through one stub job service, so two guests both scheduling job id 1 must not
 * collide: each `(vuid, guestJobId)` gets a stable, unique global id, reversible so a fired
 * global job can be routed back to the owning guest.
 *
 * Framework-free and thread-safe (the server reaches it from binder threads); unit-tested on
 * the JVM.
 *
 * @param existing a persisted global→guest map to restore (docs/01 §5, `jobs.proto`).
 */
class JobIdRemapper(existing: Map<Int, GuestJob> = emptyMap()) {

    private val lock = Any()
    private val toGlobalMap = HashMap<GuestJob, Int>()
    private val fromGlobalMap = HashMap<Int, GuestJob>()
    private var nextGlobal = FIRST_GLOBAL_JOB_ID

    init {
        for ((global, guest) in existing.entries.sortedBy { it.key }) {
            require(global >= FIRST_GLOBAL_JOB_ID) { "restored global job id $global is below FIRST_GLOBAL_JOB_ID" }
            require(fromGlobalMap.put(global, guest) == null) { "duplicate global job id $global" }
            require(toGlobalMap.put(guest, global) == null) { "duplicate guest job $guest" }
            if (global >= nextGlobal) nextGlobal = global + 1
        }
    }

    /** The global id for a guest job, allocating a stable one on first request. */
    fun toGlobal(vuid: Vuid, guestJobId: Int): Int = synchronized(lock) {
        val guest = GuestJob(vuid, guestJobId)
        toGlobalMap[guest]?.let { return it }
        val global = nextGlobal++
        toGlobalMap[guest] = global
        fromGlobalMap[global] = guest
        global
    }

    /** The guest job a fired global id belongs to, or null if unknown. */
    fun fromGlobal(globalId: Int): GuestJob? = synchronized(lock) { fromGlobalMap[globalId] }

    /** Drop one mapping (the guest cancelled the job). Returns its former global id, if any. */
    fun forget(vuid: Vuid, guestJobId: Int): Int? = synchronized(lock) {
        toGlobalMap.remove(GuestJob(vuid, guestJobId))?.also { fromGlobalMap.remove(it) }
    }

    /** Drop every mapping for a guest (it was stopped or uninstalled). */
    fun forgetAll(vuid: Vuid): Unit = synchronized(lock) {
        val gone = toGlobalMap.keys.filter { it.vuid == vuid }
        for (guest in gone) toGlobalMap.remove(guest)?.let { fromGlobalMap.remove(it) }
    }

    /** A copy of the global→guest mapping, for persistence. */
    fun snapshot(): Map<Int, GuestJob> = synchronized(lock) { HashMap(fromGlobalMap) }

    companion object {
        const val FIRST_GLOBAL_JOB_ID = 1
    }
}
