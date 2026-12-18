/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service

import android.app.Service
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror

/**
 * Android 15 foreground-service time budgets for guests (docs/02 §5, docs/03 §2, P2.3).
 *
 * Because the host targets API 36, the platform applies the Android 15 `dataSync` /
 * `mediaProcessing` budget (6 h per 24 h) to every guest FGS — even a guest written for an older
 * API that has never heard of `Service.onTimeout(int, int)`. When the budget runs out the system
 * calls `onTimeout`, then, if the service has not stopped a few seconds later
 * (`fgs_crash_extra_wait_duration`, 10 s), crashes the **whole hosting process** — which in Vessel
 * is a `:pN` stub process possibly shared by other guest components.
 *
 * The guard keeps the platform's contract without that collateral damage: the framework still
 * delivers `onTimeout` to the guest first (a guest that handles it behaves exactly as natively);
 * [GRACE_MS] later, if the guest Service is still alive, the engine stops it on the guest's behalf
 * (`stopForeground(REMOVE)` + `stopSelf()`), inside the platform's crash window. Nothing is
 * extended or hidden: the budget is the platform's, enforced on time.
 */
object FgsTimeoutGuard {

    private const val TAG = "VesselFgsTimeout"

    /** `ActivityThread.H` codes (API 35+; `obj` = service token, `arg1` = startId), checked on 35–37. */
    const val TIMEOUT_SERVICE = 167
    const val TIMEOUT_SERVICE_FOR_TYPE = 172

    /** Well inside the platform's 10 s `fgs_crash_extra_wait_duration`, after the guest's own chance. */
    const val GRACE_MS = 3_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Called by the inbound hook *before* the framework dispatches the timeout to the guest, so the
     * guest's own `onTimeout` runs first; schedules the enforcement check.
     */
    fun onTimeoutMessage(token: Any?) {
        val binder = token as? IBinder ?: return
        val service = liveService(binder) ?: return
        if (GuestPackages.find(service.packageName) == null) return // not a guest Service
        main.postDelayed({ enforce(binder) }, GRACE_MS)
    }

    private fun enforce(token: IBinder) {
        val service = liveService(token) ?: return // the guest stopped itself in time — nothing to do
        Log.w(TAG, "guest ${service.javaClass.name} did not stop after onTimeout; stopping it within the platform budget")
        runCatching { service.stopForeground(Service.STOP_FOREGROUND_REMOVE) }
        runCatching { service.stopSelf() }
    }

    private fun liveService(token: IBinder): Service? {
        val activityThread = ActivityThreadMirror.current() ?: return null
        return ActivityThreadMirror.mServices.get(activityThread)[token]
    }
}
