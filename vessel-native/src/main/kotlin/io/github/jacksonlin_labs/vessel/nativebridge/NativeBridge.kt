/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.nativebridge

import com.bytedance.android.bytehook.ByteHook

/** Process-lifetime filesystem routing. Must be installed before loading any guest code. */
object NativeBridge {
    private val library by lazy { System.loadLibrary("vessel") }
    fun load() = library

    @Synchronized fun installRedirects(sources: Array<String>, targets: Array<String>) {
        require(sources.size == targets.size && sources.isNotEmpty())
        check(ByteHook.init() == 0) { "Cannot initialize native file routing" }
        load()
        check(install(sources, targets) == 0) { "Cannot install native file routing" }
    }
    private external fun install(sources: Array<String>, targets: Array<String>): Int

    /**
     * NetShim (docs/10 §12.2): send this guest process's non-local TCP to the NetRelay on
     * 127.0.0.1:[relayPort], registering each connection at the datagram socket [registry].
     * Installed once, before guest code runs, for an instance whose network policy is PROXY.
     */
    @Synchronized fun installNetShim(relayPort: Int, registry: String, vuid: Int) {
        check(ByteHook.init() == 0) { "Cannot initialize native hooks" }
        load()
        check(installNet(relayPort, registry, vuid) == 0) { "Cannot install network isolation" }
    }

    /** Point the installed NetShim at a relay that (re)started on [relayPort] / [registry]. */
    @Synchronized fun updateNetShim(relayPort: Int, registry: String) {
        check(updateNet(relayPort, registry) == 0) { "Cannot update network isolation" }
    }

    /** NetShim's counters, one line. */
    fun netShimStats(): String = netStats()

    /** NetRelay (:net): listen for NetShim registrations at [path]. Returns 0 or a negative errno. */
    fun openRelayRegistry(path: String): Int { load(); return registryOpen(path) }

    /** NetRelay: "vuid|host|port" registered for a connection from 127.0.0.1:[srcPort], waiting up to [timeoutMs]. */
    fun takeRegistration(srcPort: Int, timeoutMs: Int): String? = registryTake(srcPort, timeoutMs)

    /** NetRelay: datagrams rejected (foreign sender or malformed). */
    fun rejectedRegistrations(): Long = registryRejected()

    private external fun installNet(relayPort: Int, registry: String, vuid: Int): Int
    private external fun updateNet(relayPort: Int, registry: String): Int
    private external fun netStats(): String
    private external fun registryOpen(path: String): Int
    private external fun registryTake(srcPort: Int, timeoutMs: Int): String?
    private external fun registryRejected(): Long
}
