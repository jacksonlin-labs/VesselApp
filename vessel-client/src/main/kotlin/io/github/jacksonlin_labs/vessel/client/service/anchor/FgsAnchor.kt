/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service.anchor

import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror

/**
 * Client side of the freezer anchor ([FgsAnchorService]): a `:pN` slot is *held* while a guest
 * Service runs in it and *released* when the last one stops. The inbound hook drives it from
 * `CREATE_SERVICE` / `STOP_SERVICE` (docs/02 §5), so guest background work is covered without the
 * guest doing anything.
 *
 * Best-effort by design: the platform may refuse a foreground-service start from a background
 * process (Android 12+); that is logged and the guest simply runs unanchored, as it would have.
 */
object FgsAnchor {

    const val ACTION_HOLD = "io.github.jacksonlin_labs.vessel.anchor.HOLD"
    const val ACTION_RELEASE = "io.github.jacksonlin_labs.vessel.anchor.RELEASE"
    const val EXTRA_SLOT = "slot"

    private const val TAG = "VesselFgsAnchor"

    fun hold(context: Context, slot: Int) = send(context, ACTION_HOLD, slot)

    fun release(context: Context, slot: Int) = send(context, ACTION_RELEASE, slot)

    /** Release [slot] if no guest Service is still alive in this process (after a `STOP_SERVICE`). */
    fun releaseIfIdle(context: Context, slot: Int) {
        val activityThread = ActivityThreadMirror.current() ?: return
        val anyGuest = ActivityThreadMirror.mServices.get(activityThread).values
            .any { GuestPackages.find(it.packageName) != null }
        if (!anyGuest) release(context, slot)
    }

    private fun send(context: Context, action: String, slot: Int) {
        val intent = Intent(action)
            .setClassName(context.packageName, FgsAnchorService::class.java.name)
            .putExtra(EXTRA_SLOT, slot)
        // HOLD may have to bring the anchor up, so it is a foreground start. RELEASE is a plain start:
        // it may still reach an anchor that is not running (a refused HOLD), which then just stops.
        runCatching { if (action == ACTION_HOLD) context.startForegroundService(intent) else context.startService(intent) }
            .onFailure { Log.w(TAG, "anchor $action for :p$slot refused by the platform", it) }
    }
}
