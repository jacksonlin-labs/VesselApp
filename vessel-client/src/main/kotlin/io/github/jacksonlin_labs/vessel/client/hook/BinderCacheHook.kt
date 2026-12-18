/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceManagerMirror
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * A system-service client with no process-wide singleton, hooked through the `ServiceManager.sCache`
 * binder cache (docs/02 §2): the cache entry becomes a local `Binder` whose `queryLocalInterface`
 * returns a Vessel proxy, so every manager the process creates *afterwards* wraps the proxy. It must
 * therefore be installed before guest code first obtains the manager. Idempotent.
 */
class BinderCacheHook(
    private val serviceName: String,
    private val descriptor: String,
    private val iface: () -> Class<*>,
    private val asInterface: (IBinder) -> Any?,
    /** First API level the service and its interface exist on. */
    private val sinceSdk: Int = 1,
    private val handlerFactory: (real: Any) -> InvocationHandler,
) {
    /** Whether this hook exists on the running API level. */
    val appliesHere: Boolean get() = android.os.Build.VERSION.SDK_INT >= sinceSdk

    @Volatile
    var installed = false
        private set

    fun install(): Boolean {
        if (installed) return true
        synchronized(this) {
            if (installed) return true
            val realBinder = ServiceManagerMirror.getService(serviceName) ?: return false
            val real = asInterface(realBinder) ?: return false
            val type = iface()
            val proxy = Proxy.newProxyInstance(type.classLoader, arrayOf(type), handlerFactory(real))
            val fakeBinder = object : Binder() {}
            fakeBinder.attachInterface(proxy as IInterface, descriptor)
            ServiceManagerMirror.sCache.get()[serviceName] = fakeBinder
            installed = true
            return true
        }
    }
}
