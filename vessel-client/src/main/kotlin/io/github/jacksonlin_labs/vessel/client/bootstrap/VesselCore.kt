/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.bootstrap

import android.app.Application
import android.content.Context
import io.github.jacksonlin_labs.vessel.client.activity.HCallback
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate

/**
 * The process-wide bootstrap entry (docs/02 §1), called from the host `Application` at
 * `attachBaseContext` — the earliest in-process point, before any framework-client or guest
 * code runs. It unseals hidden-API access and classifies the process; the per-process-type
 * hook installation and service bootstrap are layered on in later Phase-0 steps.
 *
 * Idempotent and safe to call from any of the four process kinds.
 */
object VesselCore {

    @Volatile
    var attached = false
        private set

    /** The current process's role, valid after [attach]. */
    lateinit var identity: ProcessIdentity
        private set

    /** The host package name (the Linux-UID identity every OS call must carry), valid after [attach]. */
    lateinit var hostPackageName: String
        private set

    /** The host application context — used where an OS call must come from the host (e.g. receiver registration). */
    lateinit var hostContext: Context
        private set

    fun attach(context: Context) {
        if (attached) return
        synchronized(this) {
            if (attached) return
            // Unseal first: classification and everything after may reach non-SDK members.
            HiddenApiGate.unseal()
            hostPackageName = context.packageName
            hostContext = context
            identity = ProcessClassifier.classify(currentProcessName(context), context.packageName)
            // Every process reaches the :core server's shared state (packages, slots, jobs; docs/01 §4).
            VesselServer.init(context)

            // A guest :pN process must have the inbound activity hook live before the real system
            // delivers the launch transaction (docs/02 §3). attachBaseContext runs during
            // handleBindApplication, before the first EXECUTE_TRANSACTION, so this is in time. The
            // outbound routing + client proxy roster are set up too (hooks whose singleton is not
            // yet created are retried when the guest Application is bound).
            if (identity.type == ProcessType.GUEST) {
                VActivityManager.install(context)
                HCallback.install()
            }

            attached = true
        }
    }

    /** The current process name (`Application.getProcessName()` is public since API 28; minSdk is 31). */
    private fun currentProcessName(context: Context): String =
        Application.getProcessName() ?: context.packageName
}
