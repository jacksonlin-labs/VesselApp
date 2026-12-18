/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service.anchor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.ServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.util.Log

internal object AnchorText {
    fun channel(english: Boolean): String = if (english) "Apps running in Vessel" else "Vessel 里运行的应用"
    fun title(english: Boolean): String = if (english) "Vessel is keeping apps running" else "Vessel 正在保持应用运行"
    fun text(english: Boolean, n: Int): String = if (!english) "$n 个应用进程正在后台工作"
        else if (n == 1) "1 app process doing background work" else "$n app processes doing background work"
}

/**
 * The host's foreground-service anchor (docs/01 §8, docs/03 §6, P2.3). Android 14+ freezes a
 * process once it is cached, so a guest doing background work in a `:pN` stub process (a started
 * Service whose Activity has gone away) is frozen mid-work. Natively that guest would be its own
 * app with its own process state; inside Vessel it inherits the stub process's.
 *
 * While any slot holds guest background work this service runs in the foreground — with a
 * user-visible notification saying so — and **binds** a tiny [AnchorTarget] in each held `:pN`.
 * A process bound by a foreground-service process is not cached, so the freezer leaves it alone.
 * When the last slot is released it stops. It extends nothing the platform budgets: guest FGS
 * time limits still apply ([FgsTimeoutGuard][io.github.jacksonlin_labs.vessel.client.service.FgsTimeoutGuard]).
 *
 * Runs in `:core`, the long-lived server process. Driven only by [FgsAnchor].
 */
class FgsAnchorService : Service() {

    private val bound = HashMap<Int, ServiceConnection>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val slot = intent?.getIntExtra(FgsAnchor.EXTRA_SLOT, -1) ?: -1
        when (intent?.action) {
            // HOLD is a startForegroundService, so it must promote (platform requirement). RELEASE is
            // a plain startService and promotes nothing: when no anchor is running (its HOLD was
            // refused, or :core restarted) it creates this service only to stop it, and a
            // startForeground from the background there would throw and take :core down.
            FgsAnchor.ACTION_HOLD -> if (promote() && slot >= 0) hold(slot)
            FgsAnchor.ACTION_RELEASE -> if (slot >= 0) release(slot)
        }
        if (bound.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            refreshNotification()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        for (connection in bound.values) runCatching { unbindService(connection) }
        bound.clear()
        super.onDestroy()
    }

    private fun hold(slot: Int) {
        if (slot in bound) return
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}

            // The held :pN died (crash or kill), so no STOP_SERVICE will ever release it: drop the
            // slot now — and unbind, or BIND_AUTO_CREATE would restart an empty guest process.
            override fun onServiceDisconnected(name: ComponentName?) = dropDead(slot)
            override fun onBindingDied(name: ComponentName?) = dropDead(slot)
        }
        val target = Intent().setClassName(packageName, AnchorTarget.className(slot))
        if (bindService(target, connection, Context.BIND_AUTO_CREATE)) {
            bound[slot] = connection
        } else {
            Log.w(TAG, "could not bind the anchor target for :p$slot")
        }
    }

    private fun release(slot: Int) {
        bound.remove(slot)?.let { runCatching { unbindService(it) } }
    }

    private fun dropDead(slot: Int) {
        release(slot)
        if (bound.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            refreshNotification()
        }
    }

    /** False when the platform refuses the foreground start (Android 12+); the guest then runs unanchored. */
    private fun promote(): Boolean = try {
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        true
    } catch (e: ServiceStartNotAllowedException) {
        Log.w(TAG, "foreground start refused by the platform", e)
        false
    }

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val english = getSharedPreferences("product", MODE_PRIVATE).getString("language", "zh") == "en"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, AnchorText.channel(english), NotificationManager.IMPORTANCE_LOW))
        val n = bound.size
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(AnchorText.title(english))
            .setContentText(AnchorText.text(english, n))
            .setOngoing(true)
            .build()
    }

    /** `bindService` target in each `:pN` slot: an empty binder whose only job is to be bound. */
    open class AnchorTarget : Service() {
        override fun onBind(intent: Intent?): IBinder = Binder()

        class P0 : AnchorTarget()
        class P1 : AnchorTarget()
        class P2 : AnchorTarget()
        class P3 : AnchorTarget()
        class P4 : AnchorTarget()
        class P5 : AnchorTarget()
        class P6 : AnchorTarget()
        class P7 : AnchorTarget()

        companion object {
            fun className(slot: Int): String = "${AnchorTarget::class.java.name}\$P$slot"
        }
    }

    private companion object {
        const val TAG = "VesselFgsAnchor"
        const val CHANNEL = "vessel.anchor"
        const val NOTIFICATION_ID = 0x7e55e1
    }
}
