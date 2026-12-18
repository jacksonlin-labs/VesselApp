/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.process.StubProcessPool
import io.github.jacksonlin_labs.vessel.core.server.VesselServer

/** A `:pN` slot granted to a guest process-identity; [started] = no process for it runs there yet. */
data class SlotGrant(val slot: Int, val started: Boolean)

/**
 * Where slots come from: the `:core` server's table in production ([ServerSlots], so every process
 * agrees on which guest occupies which slot — docs/01 §4), or a local [StubProcessPool] (JVM tests).
 * Returns null when every slot is pinned.
 */
fun interface SlotSource {
    fun acquire(key: ProcessKey): SlotGrant?

    companion object {
        /** A process-local pool (tests, or a single process). */
        fun of(pool: StubProcessPool) = SlotSource { key ->
            when (val a = pool.acquire(key)) {
                is StubProcessPool.Acquisition.Started -> SlotGrant(a.record.slot, started = true)
                is StubProcessPool.Acquisition.Reused -> SlotGrant(a.record.slot, started = false)
                StubProcessPool.Acquisition.Exhausted -> null
            }
        }
    }
}

/** The server's slot table (docs/01 §2, §8). */
object ServerSlots : SlotSource {
    override fun acquire(key: ProcessKey): SlotGrant? {
        val r = VesselServer.activities { it.acquireSlot(key.vuid.value, key.processName) }
        return if (r[0] < 0) null else SlotGrant(r[0], started = r[1] == 1)
    }
}

/**
 * Resolves a guest Activity launch to the host stub component it will be rewritten onto
 * (docs/02 §3), by tying together the slot table and the stub-selection policy: it acquires (or
 * reuses) a `:pN` slot for the guest's process identity, then names the stub class for that slot
 * and theme. The outbound rewrite in `VActivityManager` turns this [Routing] into the actual stub
 * `Intent` (with the guest's real intent stashed); the inbound transaction hook restores it on the
 * other side.
 *
 * Framework-free, so it is unit-tested on the JVM against a local [StubProcessPool].
 */
class GuestLaunchRouter(
    private val slots: SlotSource,
    private val policy: StubActivityPolicy,
) {
    constructor(pool: StubProcessPool, policy: StubActivityPolicy) : this(SlotSource.of(pool), policy)

    data class Routing(val stub: StubTarget, val grant: SlotGrant)

    /**
     * Route a launch for the guest identity ([vuid], [processName]); [translucent] selects the
     * dialog stub flavour. Returns null when the pool is exhausted (every slot pinned), which
     * the caller surfaces as a launch failure rather than evicting a foreground guest.
     */
    fun route(vuid: Vuid, processName: String, translucent: Boolean): Routing? {
        val grant = slots.acquire(ProcessKey(vuid, processName)) ?: return null
        return Routing(policy.choose(grant.slot, translucent), grant)
    }
}
