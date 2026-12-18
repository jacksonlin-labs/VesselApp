/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.ComponentName
import android.os.Binder
import android.os.IInterface
import io.github.jacksonlin_labs.vessel.compat.mirror.IAppWidgetServiceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAppWidgetServiceStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceManagerMirror
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * The `IAppWidgetService` client for guests (docs/02 §11, docs/04 §2). Home-screen widgets cannot
 * work in a virtual space — the system binds a widget provider it finds in the *real*
 * PackageManager — and the capability screen says so. What a guest must not do is crash for asking:
 * many apps call `AppWidgetManager.getAppWidgetIds(<own provider>)` on resume, which the real
 * service rejects with `SecurityException` for a package it has never installed.
 *
 * So a call naming one of the guest's own providers gets the truthful answer — **no widgets bound**
 * (empty ids/list, false, 0) — and every other call carries the host package, like the other
 * identity proxies. Hooked through the `ServiceManager.sCache` binder cache before guest code runs.
 */
object VAppWidgetProxy {

    private const val SERVICE = "appwidget"
    private const val DESCRIPTOR = "com.android.internal.appwidget.IAppWidgetService"

    @Volatile
    private var installed = false

    fun install(hostPackage: String) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val realBinder = ServiceManagerMirror.getService(SERVICE) ?: return
            val real = IAppWidgetServiceStubMirror.asInterface(realBinder) ?: return
            val iface = IAppWidgetServiceMirror.type
            val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), Handler(real, hostPackage))
            val fakeBinder = object : Binder() {}
            fakeBinder.attachInterface(proxy as IInterface, DESCRIPTOR)
            ServiceManagerMirror.sCache.get()[SERVICE] = fakeBinder
            installed = true
        }
    }

    private class Handler(private val target: Any, private val hostPackage: String) : InvocationHandler {
        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val a = args ?: emptyArray()
            if (a.any { it is ComponentName && GuestPackages.find(it.packageName) != null }) {
                noWidgets(method.returnType)?.let { return it }
            }
            for (i in a.indices) {
                val v = a[i]
                if (v is String && GuestPackages.find(v) != null) a[i] = hostPackage
            }
            return try {
                method.invoke(target, *a)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }

        /** "No widgets bound" for the return types that can express it; null = pass through. */
        private fun noWidgets(type: Class<*>): Any? = when (type) {
            IntArray::class.java -> IntArray(0)
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            List::class.java -> emptyList<Any>()
            Void.TYPE -> Unit
            else -> null
        }
    }
}
