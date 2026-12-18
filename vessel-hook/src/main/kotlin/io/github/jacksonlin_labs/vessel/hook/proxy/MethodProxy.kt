/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.hook.proxy

import java.lang.reflect.Method

/**
 * Handles one intercepted method on a proxied system-service interface (docs/02 §2). The base
 * implementation calls the original method through to the real [target] unchanged; subclasses
 * override [invoke] to rewrite identity-carrying arguments (package name, uid, attribution)
 * before, and/or adjust the result after, the call.
 *
 * Framework-free (only `java.lang.reflect`), so the dispatch and rewrite logic is JVM-tested.
 */
abstract class MethodProxy {
    /** The name of the method this proxy intercepts. */
    abstract val name: String

    /** Invoked in place of the original call; [args] is never null (empty for no-arg methods). */
    open fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? =
        callThrough(target, method, args)

    protected fun callThrough(target: Any?, method: Method, args: Array<Any?>): Any? =
        method.invoke(target, *args)
}

/**
 * A ready-made [MethodProxy] that rewrites string arguments by exact match before calling
 * through — the common case of making a guest's calls carry the host identity (docs/02 §2/§8).
 */
class StringArgRewriteProxy(
    override val name: String,
    private val replacements: Map<String, String>,
) : MethodProxy() {
    override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
        ArgRewrite.replaceStrings(args, replacements)
        return callThrough(target, method, args)
    }
}
