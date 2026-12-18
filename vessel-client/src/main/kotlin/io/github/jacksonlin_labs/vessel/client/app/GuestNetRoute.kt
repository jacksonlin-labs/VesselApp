/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.nativebridge.NativeBridge

/**
 * Network isolation in a guest process (docs/10 §4.3, §12.2): when the instance's policy is PROXY,
 * NetShim is installed with file routing, before any guest code runs, and sends the process's
 * outbound TCP through the NetRelay. Fail-closed: if the relay cannot be had, NetShim still goes in,
 * aimed at an endpoint nothing serves, so the guest's connections fail rather than leave directly.
 * The process also stops seeing the device's own proxy (a Wi-Fi proxy setting), which would
 * otherwise take its traffic to a local-network address the shim leaves direct.
 *
 * The relay's address is not fixed for the process's life. :core pushes it to [processToken]
 * whenever a relay comes up and tells it when the relay is gone. A process left without one —
 * started while Vessel was in the background, where Android refuses to start the relay's
 * foreground service, or whose relay died — asks again once it is in the foreground ([retry]).
 * Before this, such a process (Firefox's main process, which does all its networking) failed
 * every connection until it was restarted.
 */
object GuestNetRoute {
    private const val TAG = "VesselNet"
    private const val POLICY_PROXY = 1

    /** Nothing listens here and the registry does not exist: every routed connection is refused. */
    private const val CLOSED_PORT = 1
    private const val CLOSED_REGISTRY = "/nonexistent/vessel-net-closed"

    /** :core → [processToken]: the relay's endpoint changed (`{port, registry}`, or null). */
    const val ENDPOINT = 1
    private const val RETRY_MS = 1_000L

    private var installed = false

    /**
     * Lives as long as this process: :core stops the relay a little after the last one dies. :core
     * also calls it with the relay's current endpoint ([ENDPOINT]: a Bundle, null when the relay is gone).
     */
    private val processToken = object : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
            if (code != ENDPOINT) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != android.os.Process.myUid()) return false
            use(data.readBundle(javaClass.classLoader))
            return true
        }
    }

    private var vuid = 0
    @Volatile private var connected = false
    private var retrying = false

    /** True once this process's traffic is isolated: it must not see the device's proxy either. */
    @Volatile var hidesDeviceProxy = false
        private set

    @Synchronized internal fun install(record: GuestRecord) {
        if (installed || !VesselCore.attached) return
        if (VesselServer.net { it.policyOf(record.vuid) } != POLICY_PROXY) return
        vuid = record.vuid
        val endpoint = ask()
        NativeBridge.installNetShim(CLOSED_PORT, CLOSED_REGISTRY, record.vuid)
        ignoreDeviceProxy()
        hidesDeviceProxy = true
        installed = true
        use(endpoint)
        val main = Handler(Looper.getMainLooper())
        main.postDelayed(object : Runnable {
            override fun run() {
                Log.i(TAG, NativeBridge.netShimStats())
                main.postDelayed(this, 60_000)
            }
        }, 30_000)
    }

    private fun ask(): android.os.Bundle? = runCatching { VesselServer.net { it.relayEndpoint(vuid, processToken) } }
        .onFailure { Log.w(TAG, "relay unavailable", it) }.getOrNull()

    /** Aim NetShim at [endpoint], or at nothing (fail-closed) and start asking again when it is null. */
    @Synchronized private fun use(endpoint: android.os.Bundle?) {
        if (!installed) return
        val registry = endpoint?.getString("registry")
        val port = endpoint?.getInt("port")?.takeIf { it in 1..65535 && registry != null }
        NativeBridge.updateNetShim(port ?: CLOSED_PORT, if (port != null) registry!! else CLOSED_REGISTRY)
        connected = port != null
        if (connected) Log.i(TAG, "relay 127.0.0.1:$port") else { Log.w(TAG, "no relay yet; connections fail until there is one"); retry() }
    }

    /**
     * While there is no relay, ask :core for one every [RETRY_MS] that this process is in the
     * foreground — then Android lets :core start the relay. Asking from the background would only
     * be refused again.
     */
    private fun retry() {
        if (retrying) return
        retrying = true
        Thread(::retryUntilConnected, "vessel-net-retry").apply { isDaemon = true }.start()
    }

    private fun retryUntilConnected() {
        while (true) {
            synchronized(this) { if (connected) { retrying = false; return } }
            Thread.sleep(RETRY_MS)
            val state = android.app.ActivityManager.RunningAppProcessInfo()
            android.app.ActivityManager.getMyMemoryState(state)
            if (!connected && state.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) ask()?.let(::use)
        }
    }

    /**
     * Java's view of the device proxy. Gecko and OkHttp ask [java.net.ProxySelector]; the
     * framework fills it from `ConnectivityManager.getDefaultProxy()`, which the connectivity hook
     * answers with no proxy for this process (so a later proxy-change broadcast restores nothing).
     */
    private fun ignoreDeviceProxy() {
        listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort", "http.nonProxyHosts", "https.nonProxyHosts")
            .forEach(System::clearProperty)
        java.net.ProxySelector.setDefault(object : java.net.ProxySelector() {
            override fun select(uri: java.net.URI?): List<java.net.Proxy> = listOf(java.net.Proxy.NO_PROXY)
            override fun connectFailed(uri: java.net.URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) {}
        })
        // Java's own DNS cache would keep a fake address past an instance restart (docs/10 §12.3).
        java.security.Security.setProperty("networkaddress.cache.ttl", "60")
    }
}
