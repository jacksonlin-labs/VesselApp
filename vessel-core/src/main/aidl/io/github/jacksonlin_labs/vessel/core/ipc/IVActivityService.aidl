/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc;

/**
 * The server-owned stub-process table (docs/01 §2, §8), resolved by clients as "activity": which
 * guest process-identity (vuid + process name) occupies which :pN slot. Launches, service starts
 * and broadcast deliveries from any process acquire slots here, so two processes never place
 * different guests in one slot.
 */
interface IVActivityService {
    /**
     * Acquire the slot for (vuid, processName): its running slot, a free one, or the least recently
     * used unpinned one (evicted). Returns {slot, started (1 = a new process must start there),
     * evictedVuid (or 0)}; slot is -1 when every slot is pinned.
     */
    int notificationId(int vuid, int id);
    Bundle notificationOriginal(int vuid, int globalId);
    Bundle runtimeState(int vuid);
    void activityResumed(int vuid);

    int[] acquireSlot(int vuid, String processName);

    /** The slot (vuid, processName) holds, or -1. */
    int slotOf(int vuid, String processName);

    /** Who holds a slot: {"vuid": int, "process": String}, or null when it is free. */
    Bundle identityOf(int slot);

    /**
     * A :pN process announces it now runs (vuid, processName); [token] is a binder owned by that
     * process, so the server frees the slot when the process dies.
     */
    void attachProcess(int slot, int vuid, String processName, IBinder token);

    /** Pin or unpin a running identity (a pinned one is never evicted). */
    void setPinned(int vuid, String processName, boolean pinned);

    /** Free the slot held by (vuid, processName). */
    void releaseSlot(int vuid, String processName);

    /**
     * The stub Service index in [slot] standing in for the guest Service [serviceClass] of (vuid,
     * processName): the one it already has there, else a free one; -1 when all are taken. Every
     * process sees the same assignment, so the slot's process recognizes a stub it did not start
     * itself (a bind or start from another guest process, or a sticky restart).
     */
    int assignServiceStub(int slot, int vuid, String processName, String serviceClass);

    /** {"vuid", "process", "service"} assigned to a slot's stub Service [index], or null. */
    Bundle serviceStubOf(int slot, int index);

    /**
     * A guest process installed one of its own content providers (experiment, docs/10 N0): its
     * binder, so a sibling guest process of the same instance can reach it. Dropped when it dies.
     */
    void publishProvider(int vuid, String authority, IBinder provider);

    /** The provider binder (vuid, authority) published, or null. */
    IBinder providerOf(int vuid, String authority);
}
