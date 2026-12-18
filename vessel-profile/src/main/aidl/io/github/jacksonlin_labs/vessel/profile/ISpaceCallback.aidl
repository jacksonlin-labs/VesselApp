/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile;

/**
 * Implemented by the personal side; handed across in the relay intent (docs/09 §6.1, §6.3).
 * APPEND ONLY, like ISpaceService.
 */
oneway interface ISpaceCallback {
    /** [protocolVersion]: the space side's SpaceProtocol.VERSION; the client negotiates from it. */
    void onConnected(IBinder service, int protocolVersion);
    void onAppsChanged();
}
