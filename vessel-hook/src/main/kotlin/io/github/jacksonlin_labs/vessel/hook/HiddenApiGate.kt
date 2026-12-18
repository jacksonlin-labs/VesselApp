/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.hook

import android.os.Build
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * The single gate that unseals non-SDK (hidden) API access for the whole process (docs/02 §1,
 * docs/03 §3). Every reflective reach into a framework internal goes through [vessel-compat]'s
 * accessors, which resolve via [HiddenApis]; this gate is what makes the "blocked" ones
 * resolvable at all.
 *
 * It is backed by AndroidHiddenApiBypass (pinned — risk R1, docs/03 §3): exempting the empty
 * prefix lifts the deny/max-target restriction for every package, after which ordinary
 * reflection ([DefaultHiddenApi]) reaches blocked members too, so no separate bypass-backed
 * [HiddenApi] implementation is needed. Call [unseal] once, as early as possible in process
 * bootstrap, before any accessor is used.
 */
object HiddenApiGate {

    @Volatile
    private var unsealed = false

    val isUnsealed: Boolean get() = unsealed

    /** Lift hidden-API restrictions for this process. Idempotent; safe to call from any process. */
    fun unseal() {
        if (unsealed) return
        synchronized(this) {
            if (unsealed) return
            // minSdk is 31, so enforcement is always present; the guard documents the boundary.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Empty prefix == exempt all packages (the library's documented "unseal everything").
                HiddenApiBypass.addHiddenApiExemptions("")
            }
            unsealed = true
        }
    }

    /**
     * Confirm a representative blocked member is now reachable — the CI/startup health check for
     * risk R1 (an out-of-band ART change can break the bypass on any Android 12+ device). Returns
     * true if [unseal] has taken effect. Does not throw.
     */
    fun verify(): Boolean = try {
        unseal()
        // A member the policy actually BLOCKS (measured on API 37), so this fails if the bypass does:
        // an "unsupported" member would resolve even with the bypass broken and prove nothing.
        Class.forName("android.app.ActivityThread").getDeclaredMethod("getPermissionManager")
        true
    } catch (_: Throwable) {
        false
    }
}
