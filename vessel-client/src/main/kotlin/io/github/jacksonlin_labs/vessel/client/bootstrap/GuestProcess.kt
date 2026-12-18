/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.bootstrap

import android.os.Binder
import android.util.Log
import io.github.jacksonlin_labs.vessel.core.server.VesselServer

/**
 * This `:pN` process's guest identity as the `:core` server's slot table knows it (docs/01 §2, §8).
 * When the process binds a guest — for an Activity, a Service, a broadcast or a job — it [announce]s
 * (vuid, process name) with a token binder whose death tells the server the slot is free again, so
 * a launch from any other process sees the truth about what runs where.
 */
object GuestProcess {

    private val token = Binder()

    @Volatile private var announced: Pair<Int, String>? = null

    /** The (vuid, guest process name) this process runs, once announced. */
    val current: Pair<Int, String>? get() = announced

    /**
     * `:core` verifies this process's lifetime from `/proc/<pid>/stat` (PID plus start time, so a
     * reused PID is never taken for this process). A non-debuggable app's processes are not
     * dumpable, which makes `/proc/<pid>` root-owned and hidden from the rest of the UID; the
     * release build then refused every guest ("cannot verify process lifetime"). Dumpable again —
     * what a debug build is — the server can read it. Same UID only: SELinux still forbids
     * app-to-app ptrace, and guests already share Vessel's UID and data (docs/04 §1).
     */
    private val visibleToServer: Unit by lazy {
        runCatching { android.system.Os.prctl(android.system.OsConstants.PR_SET_DUMPABLE, 1, 0, 0, 0) }
            .onFailure { Log.w("VesselGuestProcess", "cannot make the process visible to :core", it) }
        Unit
    }

    /** Admission must succeed before any guest Application/provider code runs. */
    fun requireAttach(vuid: Int, processName: String) {
        val identity = vuid to processName
        val slot = if (VesselCore.attached) VesselCore.identity.stubSlot else null
        slot ?: return
        visibleToServer
        check(announced == null || announced == identity) { "process already belongs to another instance" }
        VesselServer.activities { it.attachProcess(slot, vuid, processName, token) }
        announced = identity
    }

    fun announce(vuid: Int, processName: String) {
        val identity = vuid to processName

        val slot = if (VesselCore.attached) VesselCore.identity.stubSlot else null
        slot ?: return
        visibleToServer
        runCatching { VesselServer.activities { it.attachProcess(slot, vuid, processName, token) } }
            .onSuccess { announced = identity }
            .onFailure { Log.w("VesselGuestProcess", "attach to server failed", it) }
    }

    /**
     * A network exit's process must not be evicted while it serves (docs/10 §12.1 P5): when this
     * process starts a foreground service and its instance is the exit (policy PROVIDER), it is
     * pinned in the slot table until it dies. Only that process — Clash Meta's `:background`, not
     * its UI — so the exit costs one slot.
     */
    fun pinIfNetworkExit() {
        val (vuid, processName) = announced ?: return
        if (pinned) return
        val provider = runCatching { VesselServer.net { it.policyOf(vuid) } }.getOrNull() == POLICY_PROVIDER
        if (!provider) return
        runCatching { VesselServer.activities { it.setPinned(vuid, processName, true) } }
            .onSuccess { pinned = true; Log.i("VesselGuestProcess", "pinned network exit $processName") }
    }

    @Volatile private var pinned = false
    private const val POLICY_PROVIDER = 2
}
