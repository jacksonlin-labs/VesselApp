/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.nativebridge.NativeBridge
import io.github.jacksonlin_labs.vessel.server.net.Egress
import io.github.jacksonlin_labs.vessel.server.net.NetRelay
import io.github.jacksonlin_labs.vessel.server.net.Scheme
import java.io.File
import java.util.concurrent.Executors

/**
 * The :net process (docs/10 §4.1, §12.5): a `specialUse` foreground service hosting [NetRelay] and
 * NetShim's registration socket. Started by :core when the first PROXY guest process asks for the
 * relay, stopped by :core after the last one has gone. Its notification says network isolation is
 * running; a second one appears when the exit cannot be reached. Copy follows docs/10 §1.
 */
class NetRelayService : Service() {
    private var relay: NetRelay? = null
    private var registry: String? = null
    private val worker = Executors.newSingleThreadExecutor()

    /** :core's handle on the relay: 1 = re-arm the exit auto-start (one-way), 2 = status. */
    private val control = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = when (code) {
            CONTROL_REARM -> { relay?.rearm(); true }
            CONTROL_STATUS -> { reply?.writeBundle(status()); true }
            else -> super.onTransact(code, data, reply, flags)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_RUNNING, L.text("网络隔离", "Network isolation"), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, L.text("网络出口提醒", "Network exit alerts"), NotificationManager.IMPORTANCE_DEFAULT))
        startForeground(ID_RUNNING, Notification.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_shield_check)
            .setContentTitle(L.text("网络隔离运行中", "Network isolation is on"))
            .setContentText(L.text("Vessel 里开启了网络隔离的应用正在使用你选择的网络出口", "Apps in Vessel with network isolation use the network exit you chose"))
            .setOngoing(true).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        worker.execute(::startRelay)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (startId > 1) worker.execute(::reportAgain)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        relay?.stop()
        worker.shutdownNow()
        super.onDestroy()
        // :net exists only for the relay. Ending the process once the stop is done makes every way the
        // relay can stop reach :core as the control binder's death (VNetService forgets the endpoint).
        android.os.Handler(mainLooper).post { android.os.Process.killProcess(android.os.Process.myPid()) }
    }

    private fun startRelay() {
        val dir = File(filesDir, "vessel/net").apply { mkdirs() }
        val registry = File(dir, "relay.sock").path
        val opened = NativeBridge.openRelayRegistry(registry)
        if (opened != 0) { Log.e(TAG, "registration socket failed: $opened"); stopSelf(); return }
        val r = NetRelay(
            egress = ::currentExit,
            takeRegistration = { port, timeout -> NativeBridge.takeRegistration(port, timeout) },
            launchExit = ::launchExit,
            onExitDown = ::notifyExitDown,
            log = { Log.w(TAG, it) },
        )
        relay = r
        val port = r.start()
        this.registry = registry
        runCatching { VesselServer.net { it.relayReady(port, registry, control) } }
            .onFailure { Log.e(TAG, "cannot report to :core", it); stopSelf() }
        Log.i(TAG, "relay on 127.0.0.1:$port, registry $registry")
    }

    /**
     * Started again while running: :core asked for the relay without knowing it — it was restarted
     * and lost the endpoint — so report it again rather than leaving :core to time out (and every new
     * PROXY process to fail closed) while the relay is up.
     */
    private fun reportAgain() {
        val r = relay ?: return
        val path = registry ?: return
        runCatching { VesselServer.net { it.relayReady(r.start(), path, control) } }
            .onFailure { Log.w(TAG, "cannot report to :core again", it) }
    }

    private fun currentExit(): Egress? = runCatching { VesselServer.net { it.egress() } }.getOrNull()?.let { b ->
        when (b.getString("kind")) {
            "app" -> Egress.App(b.getInt("vuid"), b.getInt("port"), b.getBoolean("autoStart", true))
            "address" -> Egress.Address(Scheme.valueOf(b.getString("scheme", "socks5").uppercase()), b.getString("host", ""), b.getInt("port"))
            else -> null
        }
    }

    private fun launchExit(exit: Egress.App): Boolean = ExitLauncher.launch(applicationContext, exit.vuid)

    private fun notifyExitDown() {
        val exit = currentExit() as? Egress.App
        val vpnMode = exit != null && runCatching { VesselServer.net { it.egress() }?.getBoolean("vpnRefused") }.getOrNull() == true
        val open = exit?.let {
            PendingIntent.getActivity(this, 0, InstanceShortcuts.intent(this, it.vuid), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val builder = Notification.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle(L.text("网络出口未就绪", "Network exit not ready"))
            .setContentText(exitDownText(vpnMode))
            .setStyle(Notification.BigTextStyle().bigText(exitDownText(vpnMode)))
            .setAutoCancel(true)
        if (open != null) builder.setContentIntent(open).addAction(Notification.Action.Builder(null, L.text("打开出口应用", "Open exit app"), open).build())
        getSystemService(NotificationManager::class.java).notify(ID_EXIT_DOWN, builder.build())
    }

    private fun exitDownText(vpnMode: Boolean): String = if (vpnMode) {
        ExitLauncher.vpnModeText()
    } else {
        L.text("开启网络隔离的应用暂时无法联网。打开出口应用并启动后再试。", "Apps with network isolation can't connect yet. Open the exit app, start it, and try again.")
    }

    private fun status(): Bundle = Bundle().apply {
        val r = relay ?: return@apply
        putString("state", r.state.name)
        putLong("forwarded", r.forwarded.get()); putLong("unregistered", r.unregistered.get()); putLong("failed", r.failed.get())
        putLong("bytesUp", r.bytesUp.get()); putLong("bytesDown", r.bytesDown.get())
        putLong("rejectedRegistrations", NativeBridge.rejectedRegistrations())
    }

    companion object {
        private const val TAG = "VesselRelay"
        private const val CHANNEL_RUNNING = "vessel.network"
        private const val CHANNEL_ALERT = "vessel.network.alert"
        private const val ID_RUNNING = 0x4E01
        private const val ID_EXIT_DOWN = 0x4E02
        private const val CONTROL_REARM = 1
        private const val CONTROL_STATUS = 2
    }
}

/** Apps Vessel knows how to start as a network exit without their UI (docs/10 §12.5). */
internal object ExitProfiles {
    data class Profile(val startActivity: String, val startAction: String, val defaultPort: Int)

    private val known = mapOf(
        "com.github.metacubex.clash.meta" to Profile(
            startActivity = "com.github.kr328.clash.ExternalControlActivity",
            startAction = "com.github.metacubex.clash.meta.action.START_CLASH",
            defaultPort = 7890,
        ),
    )

    fun of(packageName: String): Profile? = known[packageName]
}
