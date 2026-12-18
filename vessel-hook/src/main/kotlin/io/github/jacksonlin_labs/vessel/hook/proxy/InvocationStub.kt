/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.hook.proxy

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * The [InvocationHandler] behind a proxied system-service singleton (docs/02 §2). A method with
 * a registered [MethodProxy] is dispatched to it; every other method passes straight through to
 * the real [target], so proxying is opt-in per method and the uncovered surface behaves normally.
 *
 * Framework-free; the dispatch is JVM-tested with a plain interface.
 */
class InvocationStub(private val target: Any?) : InvocationHandler {

    private val proxies = HashMap<String, MethodProxy>()

    fun addProxy(proxy: MethodProxy): InvocationStub = apply { proxies[proxy.name] = proxy }

    fun addProxies(vararg proxies: MethodProxy): InvocationStub = apply { proxies.forEach(::addProxy) }

    fun proxy(name: String): MethodProxy? = proxies[name]

    override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
        val safeArgs = args ?: EMPTY
        // A proxied method's result is final, null included (a void method, or "no such entry"): it
        // must never fall through to the real call as well.
        val handler = proxies[method.name]
        return try {
            if (handler != null) handler.invoke(target, method, safeArgs) else method.invoke(target, *safeArgs)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            // Unwrap so the proxied interface throws what the real method threw.
            throw e.cause ?: e
        }
    }

    private companion object {
        val EMPTY = emptyArray<Any?>()
    }
}

/** Builds a dynamic proxy implementing [interfaces], dispatched through [stub]. */
object BinderProxies {
    fun create(interfaces: Array<Class<*>>, stub: InvocationStub): Any =
        Proxy.newProxyInstance(interfaces.first().classLoader, interfaces, stub)

    inline fun <reified T : Any> create(target: T, stub: InvocationStub): T =
        create(arrayOf(T::class.java), stub) as T
}
