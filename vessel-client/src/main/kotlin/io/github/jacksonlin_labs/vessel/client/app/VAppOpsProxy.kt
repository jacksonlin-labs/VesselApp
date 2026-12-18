/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import io.github.jacksonlin_labs.vessel.client.hook.BinderCacheHook
import io.github.jacksonlin_labs.vessel.compat.mirror.IAppOpsServiceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAppOpsServiceStubMirror

/**
 * Proxies the `IAppOpsService` client so a guest's app-ops calls carry the **host** package
 * (docs/02 §9). `AppOpsManager` methods (`checkOperation`, `noteOperation`, `checkPackage`, …) take
 * the package name; passed the guest's, the real service rejects it against the host UID. `AppOps`
 * has no process-wide singleton, so — like the job scheduler — it is hooked via `ServiceManager.sCache`
 * (a `Binder` whose `queryLocalInterface` returns the proxy), installed before the guest first uses it.
 *
 * Phase-1 scope: rewrite the calling package to the host so the calls succeed under the shared UID.
 */
object VAppOpsProxy {

    private const val IAPPOPS = "com.android.internal.app.IAppOpsService"

    @Volatile
    private var hook: BinderCacheHook? = null

    fun install(hostPackage: String) {
        val h = hook ?: synchronized(this) {
            hook ?: BinderCacheHook(
                serviceName = "appops",
                descriptor = IAPPOPS,
                iface = { IAppOpsServiceMirror.type },
                asInterface = IAppOpsServiceStubMirror::asInterface,
            ) { real -> HostIdentityHandler(real, hostPackage) }.also { hook = it }
        }
        h.install()
    }
}
