/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import java.io.File

/**
 * A trivial guest static `BroadcastReceiver` for the P1.2 receiver-multiplexer test. It is declared
 * only in the guest manifest (the real system never sees it); Vessel registers it dynamically in
 * the guest process. Reaching [onReceive] for its custom action is the success condition, signalled
 * by writing the marker file whose path arrives in the broadcast.
 */
class GuestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val marker = intent.getStringExtra(EXTRA_MARKER) ?: return
        runCatching { File(marker).writeText("received:${context.packageName}:${Process.myPid()}") }
            .onFailure { android.util.Log.e("VesselTestGuest", "receiver marker write failed", it) }
    }

    companion object {
        const val ACTION = "io.github.jacksonlin_labs.vessel.testguest.PING"
        const val EXTRA_MARKER = "vessel.test.rcv_marker"
    }
}
