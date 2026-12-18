/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service

import android.content.pm.ApplicationInfo
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.app.GuestManifests
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror
import io.github.jacksonlin_labs.vessel.core.process.IsolatedInstances
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType

/**
 * A guest's `isolatedProcess` Services, run degraded (docs/10 §6, §13). Vessel cannot give a guest an
 * isolated UID of its own, so an isolated Service runs in an ordinary `:pN` slot with the guest's
 * other processes' permissions. What it keeps from the platform's contract:
 *
 *  - **Instances.** `bindIsolatedService`/`bindServiceInstance` with an instance name gets a process
 *    of its own per instance ([IsolatedInstances] key), as natively; the guest sees the declared
 *    process name. Gecko runs every isolated content process this way, as instances of one declared
 *    Service named by a random UUID.
 *  - **Lifetime.** The platform kills an isolated process once nothing keeps its Service alive. An
 *    instance's slot process does the same after its last guest Service stops ([onServiceStopped]),
 *    so finished instances do not sit in the 8-slot pool as cached processes.
 *  - `useAppZygote` is not emulated: there is no app zygote, the Service starts in a normal process
 *    and the guest's zygote preload never runs (docs/10 §13).
 */
object IsolatedServices {

    private const val TAG = "VesselIsolated"

    /** On for every guest since it passed the engine and R07 regressions (docs/10 §13.2). */
    fun enabled(): Boolean = VesselCore.attached

    /** True if the guest declares [serviceClass] with `android:isolatedProcess="true"`. */
    fun isIsolated(appInfo: ApplicationInfo, serviceClass: String): Boolean =
        GuestManifests.of(appInfo)?.components?.any { it.type == ComponentType.SERVICE && it.className == serviceClass && it.isolatedProcess } == true

    /**
     * After the framework handled a `STOP_SERVICE` in this process: an isolated instance's process
     * with no guest Service left ends, as the platform ends an isolated process. The slot is freed by
     * the attach token's death (`:core`), the guest's connection hears `onServiceDisconnected` only
     * if it is still bound — which a stop rules out.
     */
    fun onServiceStopped() {
        val (_, processKey) = GuestProcess.current ?: return
        if (!IsolatedInstances.isInstance(processKey)) return
        val activityThread = ActivityThreadMirror.current() ?: return
        val anyGuest = ActivityThreadMirror.mServices.get(activityThread).values.any { GuestPackages.find(it.packageName) != null }
        if (anyGuest) return
        Log.i(TAG, "isolated instance $processKey has no Service left; ending its process")
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
