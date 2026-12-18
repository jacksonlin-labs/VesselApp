/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.AttributionSource
import android.os.Process
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Wraps a real `IContentProvider` so a guest's provider operations present the **host** identity at
 * the system boundary (docs/02 §8). Since Android 11, every `IContentProvider` method
 * (`call`/`query`/`insert`/…) takes an `AttributionSource` first argument carrying the caller's
 * package; a guest's context supplies the guest package, which the system rejects against the host
 * UID. This proxy rebuilds any guest `AttributionSource` as `(host uid, host package)` before
 * forwarding — the guest keeps its own visible package name, while the call that actually crosses
 * into the real system is attributed to the host.
 */
object VProviderIdentity {

    /** A host-identity proxy over [provider] (an `IContentProvider`). */
    fun wrap(provider: Any, hostPackage: String): Any =
        Proxy.newProxyInstance(
            provider.javaClass.classLoader,
            provider.javaClass.interfaces,
            HostAttributionHandler(provider, hostPackage),
        )

    private class HostAttributionHandler(
        private val target: Any,
        private val hostPackage: String,
    ) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val a = args ?: EMPTY
            for (i in a.indices) {
                val v = a[i]
                if (v is AttributionSource && v.packageName?.let(GuestPackages::find) != null) {
                    a[i] = AttributionSource.Builder(Process.myUid())
                        .setPackageName(hostPackage)
                        .build()
                } else if (v is String && GuestPackages.find(v) != null) {
                    a[i] = hostPackage
                }
            }
            return try {
                method.invoke(target, *a)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }

        private companion object {
            val EMPTY = emptyArray<Any?>()
        }
    }
}
