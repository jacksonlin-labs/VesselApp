/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc;

/**
 * The server-owned global job-id table (docs/02 §5), resolved by clients as "job". Every guest job
 * runs in the host's single real JobScheduler namespace, so (vuid, guest job id) is mapped to one
 * persisted global id here — collision-free across every guest and process, and reversible when
 * the real scheduler fires the job.
 */
interface IVJobService {
    /** The global id for a guest job, allocating a stable one; records the guest JobService class. */
    int toGlobal(int vuid, int guestJobId, String guestPackage, String serviceClass);

    /** {"vuid", "jobId", "package", "service"} for a global id, or null. */
    Bundle fromGlobal(int globalId);

    /** Forget a guest job (cancelled); returns its former global id, or -1. */
    int forget(int vuid, int guestJobId);

    /** Forget every job of a vuid (uninstalled). */
    void forgetAll(int vuid);
}
