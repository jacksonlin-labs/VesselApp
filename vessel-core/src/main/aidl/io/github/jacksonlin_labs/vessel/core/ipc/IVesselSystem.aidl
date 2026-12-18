/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc;

/**
 * The server's own diagnostics/liveness service, resolved by clients as "system" (docs/01 §4).
 * The first real V-service; it proves the register -> discover -> cross-process call path that
 * every other virtual service rides on.
 */
interface IVesselSystem {
    /** The pid of the :core server process (differs from any client's pid). */
    int serverPid();
}
