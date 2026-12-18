/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.util.Log
import io.github.jacksonlin_labs.vessel.core.ipc.IVNetService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The "net" V-service in :core (docs/10 §12.4, §12.5): network-isolation policy and exit, persisted
 * in [NetTable], and the NetRelay process's lifecycle. The relay (:net, [RELAY_SERVICE]) is
 * started by the first PROXY guest process that asks for it and stopped [IDLE_STOP_MS] after the
 * last one has died. [isAvailable] answers whether an instance still exists.
 */
internal class VNetService(
    private val context: Context,
    private val table: NetTable,
    private val isAvailable: (Int) -> Boolean,
) : IVNetService.Stub() {

    private class Relay(val port: Int, val registry: String, val control: IBinder)

    private val lock = Object()
    private var relay: Relay? = null
    private var ready = CountDownLatch(1)
    private val proxied = HashSet<IBinder>()
    private val main = Handler(Looper.getMainLooper())
    private val vpnRefusals = ExitVpnRefusals(android.os.SystemClock::elapsedRealtime)
    private val restarts = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "vessel-net-restart").apply { isDaemon = true } }
    private var loanHolder: Pair<IBinder, IBinder.DeathRecipient>? = null

    override fun policyOf(vuid: Int): Int = table.policyOf(vuid).ordinal

    override fun setPolicy(vuid: Int, policy: Int) {
        require(policy == NetPolicy.DIRECT.ordinal || policy == NetPolicy.PROXY.ordinal) { "policy must be DIRECT or PROXY" }
        require(isAvailable(vuid)) { "no such instance" }
        table.setPolicy(vuid, NetPolicy.entries[policy])
    }

    override fun egress(): Bundle? = when (val e = table.egress()) {
        null -> null
        is Egress.App -> Bundle().apply {
            putString("kind", "app"); putInt("vuid", e.vuid); putInt("port", e.port); putBoolean("autoStart", e.autoStart)
            putBoolean("vpnRefused", vpnRefusals.recently(e.vuid))
        }
        is Egress.Address -> Bundle().apply { putString("kind", "address"); putString("scheme", e.scheme.name.lowercase()); putString("host", e.host); putInt("port", e.port) }
    }

    override fun setEgress(egress: Bundle?) {
        val parsed = egress?.let {
            when (it.getString("kind")) {
                "app" -> Egress.App(it.getInt("vuid"), it.getInt("port"), it.getBoolean("autoStart", true)).also { a -> require(isAvailable(a.vuid)) { "no such instance" } }
                "address" -> Egress.Address(Scheme.valueOf(checkNotNull(it.getString("scheme")).uppercase()), checkNotNull(it.getString("host")), it.getInt("port"))
                else -> throw IllegalArgumentException("unknown exit kind")
            }
        }
        val holder = egress?.getBinder("restoreOnDeath")
        synchronized(lock) {
            loanHolder?.let { (binder, recipient) -> runCatching { binder.unlinkToDeath(recipient, 0) } }
            loanHolder = null
            if (holder == null || parsed == null) { table.setEgress(parsed); return }
            table.lend(parsed)
            val recipient = IBinder.DeathRecipient { endLoan(holder) }
            // A holder already dead gets no loan: the exit from before comes straight back.
            runCatching { holder.linkToDeath(recipient, 0); loanHolder = holder to recipient }.onFailure { restoreLoan() }
        }
    }

    /**
     * The exit lent to a device test ("restoreOnDeath", [NetTable.lend]) comes back when the test's
     * process dies without setting the exit again — killed mid-run, the cable pulled — so a test's
     * address is never left in the user's settings. A loan whose holder died with :core itself (a
     * force-stop, a new instrumentation run) is restored when :core starts again ([init]).
     */
    private fun endLoan(holder: IBinder) = synchronized(lock) {
        if (loanHolder?.first !== holder) return@synchronized
        loanHolder = null
        restoreLoan()
    }

    private fun restoreLoan() {
        runCatching { table.restoreLoan { it !is Egress.App || isAvailable(it.vuid) } }.onFailure { Log.w(TAG, "lent exit not restored", it) }
    }

    init {
        restoreLoan()
    }

    override fun relayEndpoint(vuid: Int, process: IBinder?): Bundle? {
        if (table.policyOf(vuid) != NetPolicy.PROXY || process == null) return null
        synchronized(lock) {
            if (proxied.add(process)) runCatching { process.linkToDeath({ processDied(process) }, 0) }.onFailure { proxied.remove(process) }
        }
        val current = synchronized(lock) { relay } ?: startRelay() ?: return null
        // A PROXY instance (re)starting: the exit may be launched automatically once more (§12.5).
        runCatching { current.control.transact(CONTROL_REARM, Parcel.obtain(), null, FLAG_ONEWAY) }
        return Bundle().apply { putInt("port", current.port); putString("registry", current.registry) }
    }

    override fun relayReady(port: Int, registry: String, control: IBinder) {
        val r = Relay(port, registry, control)
        synchronized(lock) {
            relay = r
            ready.countDown()
        }
        runCatching { control.linkToDeath({ relayDied(r) }, 0) }.onFailure { relayDied(r) }
        announce(r)
    }

    /**
     * Tell every PROXY process where the relay now is ([r]), or that there is none. A process keeps
     * the endpoint it was started with otherwise, so one started while the relay could not be (Vessel
     * in the background) or that outlived its relay would fail every connection until it restarted.
     */
    private fun announce(r: Relay?) {
        val endpoint = r?.let { Bundle().apply { putInt("port", it.port); putString("registry", it.registry) } }
        for (process in synchronized(lock) { proxied.toList() }) {
            val data = Parcel.obtain()
            try {
                data.writeBundle(endpoint)
                process.transact(PROCESS_ENDPOINT, data, null, FLAG_ONEWAY)
            } catch (e: Exception) {
                Log.w(TAG, "relay endpoint not delivered", e)
            } finally { data.recycle() }
        }
    }

    override fun status(): Bundle = Bundle().apply {
        putString("policyTable", if (table.readOnly) "read-only" else "ok")
        putIntArray("proxied", table.proxiedInstances().toIntArray())
        val current = synchronized(lock) { putInt("proxyProcesses", proxied.size); relay }
        putBoolean("relayRunning", current != null)
        current?.let { r ->
            val data = Parcel.obtain(); val reply = Parcel.obtain()
            try {
                if (r.control.transact(CONTROL_STATUS, data, reply, 0)) reply.readBundle(javaClass.classLoader)?.let(::putAll)
            } catch (e: Exception) {
                Log.w(TAG, "relay status unavailable", e)
            } finally { data.recycle(); reply.recycle() }
        }
    }

    override fun vpnRefused(vuid: Int) {
        if ((table.egress() as? Egress.App)?.vuid == vuid) vpnRefusals.refused(vuid)
    }

    /** An instance was removed: forget its policy, and the exit if it was the exit app. */
    fun instanceRemoved(vuid: Int) {
        vpnRefusals.forget(vuid)
        runCatching { table.removeInstance(vuid) }.onFailure { Log.w(TAG, "net policy of $vuid not cleared", it) }
    }

    private fun startRelay(): Relay? {
        val latch = synchronized(lock) { relay?.let { return it }; ready }
        runCatching { context.startForegroundService(Intent().setClassName(context.packageName, RELAY_SERVICE)) }
            .onFailure { Log.w(TAG, "cannot start the relay", it); return null }
        if (!latch.await(START_WAIT_MS, TimeUnit.MILLISECONDS)) { Log.w(TAG, "relay did not report in time"); return null }
        return synchronized(lock) { relay }
    }

    /** The relay died under running PROXY processes: they hear so, and a new relay is tried (it may be refused in the background). */
    private fun relayDied(r: Relay) {
        val orphaned = synchronized(lock) {
            (relay === r).also { if (it) { relay = null; ready = CountDownLatch(1) } } && proxied.isNotEmpty()
        }
        if (!orphaned) return
        announce(null)
        restarts.execute { startRelay() }
    }

    private fun processDied(process: IBinder) {
        val idle = synchronized(lock) { proxied.remove(process); proxied.isEmpty() }
        if (idle) main.postDelayed({ stopIfIdle() }, IDLE_STOP_MS)
    }

    private fun stopIfIdle() {
        // Forget the relay as it is stopped: its port closes now, but its process may linger cached,
        // so no binder death would ever tell the next PROXY process that the endpoint is gone.
        val stop = synchronized(lock) {
            (proxied.isEmpty() && relay != null).also { if (it) { relay = null; ready = CountDownLatch(1) } }
        }
        if (stop) runCatching { context.stopService(Intent().setClassName(context.packageName, RELAY_SERVICE)) }
    }

    companion object {
        private const val TAG = "VesselNetService"
        const val RELAY_SERVICE = "io.github.jacksonlin_labs.vessel.NetRelayService"
        const val CONTROL_REARM = 1
        const val CONTROL_STATUS = 2
        /** To a PROXY process's token (GuestNetRoute.ENDPOINT): the relay's `{port, registry}` Bundle, or null. */
        const val PROCESS_ENDPOINT = 1
        private const val START_WAIT_MS = 5_000L
        private const val IDLE_STOP_MS = 5_000L
    }
}
