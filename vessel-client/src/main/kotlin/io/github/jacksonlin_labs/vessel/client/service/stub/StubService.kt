/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service.stub

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Host-declared stub Service placeholders: a pool of [StubServicePolicy.STUBS_PER_SLOT][io.github.jacksonlin_labs.vessel.client.service.StubServicePolicy.STUBS_PER_SLOT]
 * per `:pN` process (`P<slot>S<index>`, docs/02 §5), so several guest Services run at once in one
 * guest process. A guest `startService`/`bindService` is rewritten onto one of these so the real
 * system schedules a service into the guest's `:pN`; the inbound hook then substitutes the guest's
 * `ServiceInfo` at `CREATE_SERVICE`, so the framework instantiates the **guest** Service from the
 * guest classloader and this class is never actually constructed (the scheme the stub Activities use).
 */
open class StubService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    class P0S0 : StubService()
    class P0S1 : StubService()
    class P0S2 : StubService()
    class P0S3 : StubService()
    class P1S0 : StubService()
    class P1S1 : StubService()
    class P1S2 : StubService()
    class P1S3 : StubService()
    class P2S0 : StubService()
    class P2S1 : StubService()
    class P2S2 : StubService()
    class P2S3 : StubService()
    class P3S0 : StubService()
    class P3S1 : StubService()
    class P3S2 : StubService()
    class P3S3 : StubService()
    class P4S0 : StubService()
    class P4S1 : StubService()
    class P4S2 : StubService()
    class P4S3 : StubService()
    class P5S0 : StubService()
    class P5S1 : StubService()
    class P5S2 : StubService()
    class P5S3 : StubService()
    class P6S0 : StubService()
    class P6S1 : StubService()
    class P6S2 : StubService()
    class P6S3 : StubService()
    class P7S0 : StubService()
    class P7S1 : StubService()
    class P7S2 : StubService()
    class P7S3 : StubService()
}
