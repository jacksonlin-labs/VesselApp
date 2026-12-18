/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.app.VClient
import java.io.File

/**
 * The gate every stashed intent passes before the engine re-dispatches it into a guest component
 * (docs/02 §3, P2.2). Vessel's stash-the-real-intent-in-extras pattern is exactly the nested-intent
 * shape Android 16's intent-redirection hardening targets, so the engine:
 *
 *  1. **validates the target resolves inside the space** — the restored intent names a guest
 *     component (never the host, never an outside app) whose code lives in Vessel's private storage
 *     and which matches the info being restored; a payload that fails is *not* restored (the
 *     message runs as the inert stub), so the stash cannot be used as a redirection gadget; and only
 *     then
 *  2. **applies the platform opt-out** (`Intent.removeLaunchSecurityProtection()`, API 36+) to the
 *     validated intent, the documented way for an app to vouch for a nested intent it re-dispatches.
 *
 * The StrictMode side of the contract — the engine itself never *launches* an intent unparceled
 * from another intent's extras; it always launches a freshly built stub — is asserted by the
 * instrumented `IntentRedirectionTest` with `detectUnsafeIntentLaunch` on.
 */
object RedispatchGuard {

    private const val TAG = "VesselRedispatch"

    /**
     * Admit a restored guest Activity launch: [realIntent] must target exactly [info]'s component,
     * a non-host package whose `sourceDir` is under the host's [hostDataDir]. Applies the opt-out
     * when admitted.
     */
    fun admitActivity(realIntent: Intent, info: ActivityInfo, hostPackage: String, hostDataDir: String): Boolean {
        val component = realIntent.component
        val ok = InSpace.activity(
            componentPackage = component?.packageName,
            componentClass = component?.className,
            infoPackage = info.packageName,
            infoName = info.name,
            sourceDir = info.applicationInfo?.sourceDir,
            hostPackage = hostPackage,
            hostDataDir = hostDataDir,
        )
        return admit(ok, realIntent)
    }

    /**
     * Admit a restored guest Service start/bind intent: it must name a non-host guest package whose
     * Application is already bound in this process (`CREATE_SERVICE` admitted it from the engine's
     * own stub→guest table first). Applies the opt-out when admitted.
     */
    fun admitService(realIntent: Intent, hostPackage: String): Boolean {
        val pkg = realIntent.component?.packageName
        val ok = InSpace.service(pkg, hostPackage) && VClient.isBound(pkg!!)
        return admit(ok, realIntent)
    }

    private fun admit(ok: Boolean, intent: Intent): Boolean {
        if (!ok) {
            Log.w(TAG, "refusing to re-dispatch a stashed intent that does not resolve in-space: $intent")
            return false
        }
        releaseProtection(intent)
        return true
    }

    /** The Android 16 opt-out, applied only to an intent the engine has validated. */
    private fun releaseProtection(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) intent.removeLaunchSecurityProtection()
    }

    /** The pure in-space rules, separated from the framework types so they are JVM-testable. */
    object InSpace {
        fun activity(
            componentPackage: String?,
            componentClass: String?,
            infoPackage: String?,
            infoName: String?,
            sourceDir: String?,
            hostPackage: String,
            hostDataDir: String,
        ): Boolean {
            if (componentPackage == null || componentClass == null || sourceDir == null) return false
            if (componentPackage == hostPackage) return false
            if (componentPackage != infoPackage || componentClass != infoName) return false
            return isUnder(sourceDir, hostDataDir)
        }

        fun service(componentPackage: String?, hostPackage: String): Boolean =
            componentPackage != null && componentPackage != hostPackage

        /** True if [path] is [root] or inside it, after resolving `..` and symlinks. */
        fun isUnder(path: String, root: String): Boolean {
            val p = File(path).canonicalFile
            val r = File(root).canonicalFile
            var f: File? = p
            while (f != null) {
                if (f == r) return true
                f = f.parentFile
            }
            return false
        }
    }
}
