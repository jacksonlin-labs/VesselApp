/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.net.Uri
import android.os.Binder
import android.os.IInterface
import android.util.Log
import io.github.jacksonlin_labs.vessel.compat.mirror.ContentResolverMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IContentObserverMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IContentServiceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IContentServiceStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceManagerMirror
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Content observers for a guest's own providers (docs/02 §4, §6). The system's content service keeps
 * observers per authority and, since Android 13, refuses to register one for an authority it cannot
 * find — and it has never heard of a guest's providers (Tasks: "Failed to find provider"). So for a
 * URI whose authority is a guest provider's, the `IContentService` client registers the observer
 * here and `notifyChange` dispatches it here, by the platform's rule (the URI itself, its ancestors
 * that watch descendants, and every observer below it); every other URI goes to the real service.
 *
 * Scope: observers and notifications within one guest process — where a provider and its own
 * observers normally live. A change in one process does not reach an observer in another.
 */
object GuestContentObservers {

    private const val TAG = "VesselContentObservers"

    private class Registration(val uri: Uri, val descendants: Boolean, val observer: Any, val userId: Int)

    private val registrations = CopyOnWriteArrayList<Registration>()

    @Volatile private var installed = false

    fun install(hostPackage: String) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val binder = ServiceManagerMirror.getService("content") ?: return
            val real = IContentServiceStubMirror.asInterface(binder) ?: return
            val type = IContentServiceMirror.type
            val proxy = Proxy.newProxyInstance(type.classLoader, arrayOf(type), Handler(real, hostPackage))
            val cached = object : Binder() {}
            cached.attachInterface(proxy as IInterface, "android.content.IContentService")
            ServiceManagerMirror.sCache.get()["content"] = cached
            runCatching { ContentResolverMirror.sContentService.set(proxy) }
            installed = true
        }
    }

    /** Whether [uri] names a provider of a guest bound in this process. */
    private fun isGuest(uri: Uri?): Boolean {
        val authority = uri?.authority ?: return false
        return GuestPackages.all().any { appInfo ->
            GuestManifests.of(appInfo)?.components?.any { c -> c.authority?.split(';')?.contains(authority) == true } == true
        }
    }

    private class Handler(private val real: Any, private val hostPackage: String) : InvocationHandler {
        private val identity = HostIdentityHandler(real, hostPackage)

        override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
            val a = args ?: arrayOf()
            when (method.name) {
                "registerContentObserver" -> {
                    val uri = a.getOrNull(0) as? Uri
                    if (isGuest(uri)) {
                        registrations += Registration(uri!!, a[1] as Boolean, a[2]!!, (a.getOrNull(3) as? Int) ?: 0)
                        return null
                    }
                }
                "unregisterContentObserver" -> {
                    val observer = a.getOrNull(0)
                    val binder = (observer as? IInterface)?.asBinder()
                    registrations.removeAll { (it.observer as? IInterface)?.asBinder() == binder }
                }
                "notifyChange" -> {
                    @Suppress("UNCHECKED_CAST")
                    val uris = (a.getOrNull(0) as? Array<Uri?>)?.filterNotNull().orEmpty()
                    val (guest, other) = uris.partition(::isGuest)
                    guest.forEach(::dispatch)
                    if (other.isEmpty()) return null
                    a[0] = other.toTypedArray()
                }
            }
            return try {
                identity.invoke(proxy, method, a)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }
    }

    /** The platform's matching: the URI, ancestors watching descendants, and everything below it. */
    private fun dispatch(changed: Uri) {
        val path = changed.pathSegments
        for (r in registrations) {
            if (r.uri.authority != changed.authority) continue
            val watched = r.uri.pathSegments
            val ancestorOrSelf = watched.size <= path.size && path.subList(0, watched.size) == watched
            val below = watched.size > path.size && watched.subList(0, path.size) == path
            val hit = (ancestorOrSelf && (watched.size == path.size || r.descendants)) || below
            if (!hit) continue
            runCatching { IContentObserverMirror.onChange(r.observer, false, changed, r.userId) }
                .onFailure { Log.w(TAG, "observer of $changed failed", it) }
        }
    }
}
