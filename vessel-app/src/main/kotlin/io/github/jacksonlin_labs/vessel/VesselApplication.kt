/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Application
import android.content.Context
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessType
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode
import io.github.jacksonlin_labs.vessel.server.VServerBootstrap

/**
 * The host `Application`. Every Vessel process (UI, server, guest, child) starts here, so the
 * bootstrap runs from `attachBaseContext` — the earliest in-process point (docs/02 §1). The
 * server process additionally stands up the virtual system services.
 */
class VesselApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        L.init(base)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        val diagnosticDirectory = java.io.File(base.filesDir, "diagnostic-events")
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val process = getProcessName()
                val operation = if (process.endsWith(":core")) "server_crash" else if (process.substringAfterLast(":").matches(Regex("p[0-9]+"))) "guest_crash" else "host_crash"
                io.github.jacksonlin_labs.vessel.core.env.DiagnosticEvents(diagnosticDirectory).record(operation, "java_crash")
            }
            previousHandler?.uncaughtException(thread, error)
        }
        // In the work profile Vessel manages, this APK is only the system space's manager: no
        // hidden-API unseal, no :core server, no guest slots (docs/09 §3, §4.3).
        val mode = RuntimeMode.of(base)
        if (mode != RuntimeMode.Mode.PERSONAL) android.util.Log.i("VesselSpace", "process=${getProcessName()} mode=$mode")
        if (!RuntimeMode.runsEngine(mode)) return
        VesselCore.attach(this)
        if (VesselCore.identity.type == ProcessType.SERVER) {
            VServerBootstrap.start(this)
        }
    }
}
