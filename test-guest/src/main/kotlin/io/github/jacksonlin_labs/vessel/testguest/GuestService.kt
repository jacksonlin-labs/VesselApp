/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import java.io.File

/**
 * A trivial guest started-Service for the P1.2 service-multiplexer test. When Vessel routes a
 * guest `startService` into a `:pN` process and the framework instantiates this class from the
 * guest classloader, reaching [onStartCommand] is the success condition — signalled, as the guest
 * Activity does, by writing a marker file whose path arrives in the intent.
 */
class GuestService : Service() {

    /** A trivial local binder so a guest bind completes and `onServiceConnected` fires. */
    inner class LocalBinder : Binder()

    override fun onBind(intent: Intent?): IBinder {
        intent?.getStringExtra(EXTRA_BIND_MARKER)?.let { marker ->
            runCatching { File(marker).writeText("bound:$packageName:${Process.myPid()}") }
                .onFailure { android.util.Log.e("VesselTestGuest", "bind marker write failed", it) }
        }
        return LocalBinder()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_MARKER)?.let { marker ->
            runCatching { File(marker).writeText("started:$packageName:${Process.myPid()}") }
                .onFailure { android.util.Log.e("VesselTestGuest", "service marker write failed", it) }
        }
        intent?.getStringExtra(EXTRA_FGS_MARKER)?.let { marker -> goForeground(marker) }
        // P2.3: stay in the foreground (dataSync) and — like a guest written before Android 15 —
        // never handle onTimeout; record onDestroy so the test sees who stopped it, and when.
        val hold = intent?.getStringExtra(EXTRA_FGS_HOLD_MARKER)
        if (hold != null) {
            destroyMarker = intent.getStringExtra(EXTRA_DESTROY_MARKER)
            holdForeground(hold)
            return START_NOT_STICKY
        }
        // P2.3: plain background work — stay started (not foreground) until stopped from outside.
        intent?.getStringExtra(EXTRA_BG_MARKER)?.let { marker ->
            runCatching { File(marker).writeText("bg:$packageName:${Process.myPid()}") }
            return START_NOT_STICKY
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private var destroyMarker: String? = null

    override fun onDestroy() {
        destroyMarker?.let { runCatching { File(it).writeText("destroyed:$packageName:${Process.myPid()}") } }
        super.onDestroy()
    }

    private fun holdForeground(marker: String) {
        runCatching {
            startForeground(2, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            // The system's view (getForegroundServiceType asks the AM): proves the promotion took.
            File(marker).writeText("held:type=$foregroundServiceType:$packageName:${Process.myPid()}")
        }.onFailure { android.util.Log.e("VesselTestGuest", "hold startForeground failed", it) }
    }

    private fun notification(): Notification {
        val channelId = "vessel.test.fgs"
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(channelId, "Vessel test", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Vessel guest FGS")
            .build()
    }

    /** Promote to a foreground service with a type — exercising FGS support (docs/02 §5). */
    private fun goForeground(marker: String) {
        runCatching {
            val notification = notification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(1, notification)
            }
            // The system's view of the promotion (getForegroundServiceType asks the AM), not just
            // "startForeground did not throw" — a dropped call would report 0 here.
            File(marker).writeText("foreground:$packageName:${Process.myPid()}:type=$foregroundServiceType")
            @Suppress("DEPRECATION")
            stopForeground(STOP_FOREGROUND_REMOVE)
        }.onFailure { android.util.Log.e("VesselTestGuest", "startForeground failed", it) }
    }

    companion object {
        /** Start-intent extra carrying the absolute path of the service's marker file. */
        const val EXTRA_MARKER = "vessel.test.svc_marker"

        /** Bind-intent extra: the client's ServiceConnection writes the connected component here. */
        const val EXTRA_BIND_MARKER = "vessel.test.bind_marker"

        /** Start-intent extra: the service writes here after a successful startForeground. */
        const val EXTRA_FGS_MARKER = "vessel.test.fgs_marker"

        /** Start-intent extra: go foreground and stay there (no onTimeout handling); written once held. */
        const val EXTRA_FGS_HOLD_MARKER = "vessel.test.fgs_hold_marker"

        /** Start-intent extra: stay started in the background (no FGS); written once running. */
        const val EXTRA_BG_MARKER = "vessel.test.bg_marker"

        /** Start-intent extra: the service writes here from onDestroy. */
        const val EXTRA_DESTROY_MARKER = "vessel.test.destroy_marker"
    }
}
