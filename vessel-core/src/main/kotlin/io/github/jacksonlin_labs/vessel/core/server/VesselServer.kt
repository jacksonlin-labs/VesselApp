/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.server

import android.content.Context
import android.os.DeadObjectException
import android.os.IBinder
import io.github.jacksonlin_labs.vessel.core.ipc.IVActivityService
import io.github.jacksonlin_labs.vessel.core.ipc.IVJobService
import io.github.jacksonlin_labs.vessel.core.ipc.IVNetService
import io.github.jacksonlin_labs.vessel.core.ipc.IVPackageService
import io.github.jacksonlin_labs.vessel.core.ipc.ServiceBootstrap

/**
 * The client side of the `:core` server's V-services (docs/01 §4), for every Vessel process: the
 * launcher, each `:pN` guest process, and `:core` itself. Resolves each service once through the
 * [ServiceBootstrap] (`ContentProvider.call → IBinder`, which starts `:core` on first use) and, if
 * the server died, reconnects and retries the call once — the server re-reads its persisted state,
 * so a restart is transparent (docs/01 §4).
 */
object VesselServer {

    const val SERVICE_PACKAGE = "package"
    const val SERVICE_ACTIVITY = "activity"
    const val SERVICE_JOB = "job"
    const val SERVICE_NET = "net"

    @Volatile private var bootstrap: ServiceBootstrap? = null

    /** Bind to the host [context]'s server; idempotent, called from each process's bootstrap. */
    fun init(context: Context) {
        if (bootstrap == null) synchronized(this) {
            if (bootstrap == null) bootstrap = ServiceBootstrap(context.applicationContext ?: context, maxAttempts = 20, backoffMillis = 100)
        }
    }

    val isInitialized: Boolean get() = bootstrap != null

    fun <T> packages(call: (IVPackageService) -> T): T = withService(SERVICE_PACKAGE, IVPackageService.Stub::asInterface, call)
    fun <T> activities(call: (IVActivityService) -> T): T = withService(SERVICE_ACTIVITY, IVActivityService.Stub::asInterface, call)
    fun <T> jobs(call: (IVJobService) -> T): T = withService(SERVICE_JOB, IVJobService.Stub::asInterface, call)

    /** Network isolation (docs/10 §12.4). */
    fun <T> net(call: (IVNetService) -> T): T = withService(SERVICE_NET, IVNetService.Stub::asInterface, call)

    private fun <S, T> withService(name: String, asInterface: (IBinder) -> S, call: (S) -> T): T {
        val boot = bootstrap ?: error("VesselServer.init(context) has not run in this process")
        var last: DeadObjectException? = null
        repeat(3) {
            try {
                val binder = boot.service(name) ?: error("server service '$name' is not registered")
                return call(asInterface(binder))
            } catch (e: DeadObjectException) {
                // The server died (possibly before its death notice reached us): reconnect, which
                // restarts :core, and retry once it is back.
                last = e
                boot.reset()
            }
        }
        throw last!!
    }
}

/** Vuids from the server's persisted allocator (docs/01 §4): the same key gets the same vuid in every process. */
object ServerVuids : io.github.jacksonlin_labs.vessel.core.identity.VuidSource {
    override fun getOrAllocate(key: String) =
        io.github.jacksonlin_labs.vessel.core.identity.Vuid(VesselServer.packages { it.allocateVuid(key) })
}
