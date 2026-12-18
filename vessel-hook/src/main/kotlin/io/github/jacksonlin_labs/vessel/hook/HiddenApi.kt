/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.hook

import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * The seam through which [vessel-compat] resolves hidden framework members (docs/02 §2,
 * docs/03 §3). It exists so the adapter layer does not hard-depend on a specific bypass:
 * the production implementation (P0.4) is backed by AndroidHiddenApiBypass and can reach
 * "blocked" members; [DefaultHiddenApi] uses plain reflection and serves "unsupported"
 * (greylist) members and JVM unit tests.
 *
 * Install the production implementation once, early in process bootstrap, via [HiddenApis.install].
 */
interface HiddenApi {
    fun findClass(name: String): Class<*>
    fun declaredField(owner: Class<*>, name: String): Field
    fun declaredMethod(owner: Class<*>, name: String, parameterTypes: Array<Class<*>>): Method
}

/**
 * Plain-reflection [HiddenApi]. Correct for members the platform marks "unsupported"
 * (reflectable with a log warning) and for host-side JVM tests. It cannot reach members
 * the hidden-API policy marks "blocked" — those need the bypass-backed implementation,
 * which replaces this via [HiddenApis.install] in P0.4.
 */
object DefaultHiddenApi : HiddenApi {
    override fun findClass(name: String): Class<*> = Class.forName(name)

    override fun declaredField(owner: Class<*>, name: String): Field =
        owner.getDeclaredField(name).apply { isAccessible = true }

    override fun declaredMethod(owner: Class<*>, name: String, parameterTypes: Array<Class<*>>): Method =
        owner.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }
}

/** Process-wide holder for the active [HiddenApi]. */
object HiddenApis {
    @Volatile
    var current: HiddenApi = DefaultHiddenApi
        private set

    /** Install the production (bypass-backed) implementation. Call once at bootstrap. */
    fun install(hiddenApi: HiddenApi) {
        current = hiddenApi
    }
}
