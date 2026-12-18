/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.bootstrap

import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorCatalog
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorDefect
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorVerifier
import io.github.jacksonlin_labs.vessel.compat.mirror.SdkLevel
import io.github.jacksonlin_labs.vessel.hook.DefaultHiddenApi
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate

/**
 * The engine's runtime health check for risk R1 (docs/03 §3). Google ships ART changes
 * out-of-band through Play system updates, so the hidden-API bypass — or any mirrored member — can
 * stop working on a device whose Android version never changed. On API 35+ the load-bearing launch
 * members (`ClientTransaction.getTransactionItems`, the `ActivityClient` fast path,
 * `sPermissionManager`) are policy-**blocked**, so a broken bypass breaks every guest launch.
 *
 * [check] runs, once per process, the same verification the compat-accessor test runs in CI: the
 * bypass probe plus [MirrorVerifier] over the whole [MirrorCatalog] at this device's level. An
 * unhealthy engine refuses to launch guests with the exact unresolved members
 * ([EngineUnavailableException]) instead of crashing mid-launch inside a guest process.
 */
object EngineHealth {

    data class Report(val sdk: Int, val bypassOk: Boolean, val defects: List<MirrorDefect>) {
        val defectCount: Int get() = defects.size
        val healthy: Boolean get() = bypassOk && defects.isEmpty()

        fun describe(): String = buildString {
            append("Vessel's engine cannot run on this device build (API $sdk)")
            if (!bypassOk) append("; the hidden-API bypass is not working")
            if (defects.isNotEmpty()) append("; unresolved framework members: ").append(defects.joinToString("; "))
        }
    }

    @Volatile
    private var cached: Report? = null

    fun check(): Report = cached ?: synchronized(this) {
        cached ?: run {
            val bypassOk = HiddenApiGate.verify()
            val sdk = SdkLevel.current
            val defects = if (bypassOk) MirrorVerifier.verify(MirrorCatalog.all, sdk, DefaultHiddenApi) else emptyList()
            Report(sdk, bypassOk, defects)
        }.also { cached = it }
    }

    /** Throw [EngineUnavailableException] unless the engine is healthy on this device. */
    fun requireHealthy() {
        val report = check()
        if (!report.healthy) throw EngineUnavailableException(report.describe())
    }
}

/** The engine cannot run guests on this device build (risk R1); the message names what is broken. */
class EngineUnavailableException(message: String) : IllegalStateException(message)
