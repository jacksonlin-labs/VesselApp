/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc

import android.os.IBinder
import java.util.concurrent.ConcurrentHashMap

/**
 * The server process's table of virtual-service binders, keyed by the names clients resolve
 * (`"activity"`, `"package"`, …). Lives in the `:core` process; `vessel-server` registers its
 * services here at startup, and [ServiceFetcher] serves them to clients (docs/01 §4).
 */
object ServiceRegistry {
    private val services = ConcurrentHashMap<String, IBinder>()

    fun register(name: String, binder: IBinder) {
        services[name] = binder
    }

    fun get(name: String): IBinder? = services[name]

    fun names(): Set<String> = services.keys.toSet()
}

/** The [IServiceFetcher] implementation backed by [ServiceRegistry]. */
class ServiceFetcher : IServiceFetcher.Stub() {
    override fun getService(name: String?): IBinder? = name?.let(ServiceRegistry::get)
}
