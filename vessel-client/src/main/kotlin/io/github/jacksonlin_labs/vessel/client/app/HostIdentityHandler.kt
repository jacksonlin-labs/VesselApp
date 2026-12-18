/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * The plain boundary-identity handler (docs/02 §2, §8): forwards every call to the real client,
 * rewriting any guest-package `String` argument to the host package so the real system accepts
 * it under the shared host UID. Used by the client proxies whose only job is identity — AppOps,
 * the permission manager, the activity-client controller, media sessions, alarms.
 *
 * [results] may replace a call's result — e.g. wrap a returned client interface whose own calls
 * carry the package too (a media session's `ISession`).
 */
class HostIdentityHandler(
    private val target: Any,
    private val hostPackage: String,
    private val results: ((Method, Any?) -> Any?)? = null,
) : InvocationHandler {
    override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
        val a = args ?: EMPTY
        for (i in a.indices) {
            val v = a[i]
            if (v is String && GuestPackages.find(v) != null) a[i] = hostPackage
        }
        val result = try {
            method.invoke(target, *a)
        } catch (e: InvocationTargetException) {
            throw e.cause ?: e
        }
        return results?.invoke(method, result) ?: result
    }

    private companion object {
        val EMPTY = emptyArray<Any?>()
    }
}
