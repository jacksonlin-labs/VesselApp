/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc;

/**
 * The "net" V-service: network isolation's policy, exit and relay (docs/10 §12.4, §12.5). Policy
 * values: 0 DIRECT, 1 PROXY, 2 PROVIDER.
 */
interface IVNetService {
    /** An instance's policy; DIRECT unless set. */
    int policyOf(int vuid);

    /** Set DIRECT or PROXY; takes effect the next time the instance starts. PROVIDER comes only from setEgress. */
    void setPolicy(int vuid, int policy);

    /**
     * The configured exit, or null: {"kind": "app", "vuid": int, "port": int, "autoStart": boolean}
     * or {"kind": "address", "scheme": "socks5"|"http", "host": String, "port": int}.
     */
    Bundle egress();

    /**
     * Set (same shape as egress()) or clear (null) the exit. With "restoreOnDeath": IBinder, the exit
     * is only lent to that binder's owner (a device test): if the owner dies before anyone sets the
     * exit again, the exit from before is restored.
     */
    void setEgress(in Bundle egress);

    /**
     * For a PROXY instance's process at startup: {"port": int, "registry": String} of the running
     * relay, starting it if needed and waiting up to a few seconds. Null when the instance is not
     * PROXY or the relay cannot start; the caller then fails closed. [process] is a binder the
     * guest process owns: the relay stops a little after the last such process dies. :core also
     * calls it (one-way transaction 1, a Bundle or null) whenever the relay comes up or goes away,
     * so the process follows a relay that started late or restarted on another port.
     */
    Bundle relayEndpoint(int vuid, IBinder process);

    /**
     * The relay (:net) reports it is listening: its TCP port, registration socket path and a control
     * binder (transaction 1 = re-arm the exit auto-start, one-way; 2 = status Bundle).
     */
    void relayReady(int port, String registry, IBinder control);

    /** State machine state and counters for the diagnostics page. */
    Bundle status();

    /**
     * A guest process of [vuid] asked for a system VPN and Vessel refused (docs/10 §12.6). When
     * [vuid] is the exit app, egress() then carries "vpnRefused": true for a short while, so the
     * "exit not ready" notice can name VPN mode as the reason.
     */
    oneway void vpnRefused(int vuid);
}
