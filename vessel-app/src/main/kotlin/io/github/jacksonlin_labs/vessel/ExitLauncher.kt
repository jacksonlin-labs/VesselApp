/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.content.Intent
import android.util.Log

internal object ExitLauncher {
    /** Start the exit app's engine without its UI, from its known background entry (docs/10 §12.5). */
    fun launch(context: Context, vuid: Int): Boolean {
        val library = GuestLibrary(context)
        val packageName = library.packageOf(vuid) ?: return false
        val profile = ExitProfiles.of(packageName) ?: return false
        val failure = library.startGuestActivity(vuid, Intent(profile.startAction).setClassName(packageName, profile.startActivity))
        if (failure != null) Log.w("VesselRelay", "exit launch failed: $failure")
        return failure == null
    }

    fun vpnModeText(): String = L.text(
        "出口应用开着 VPN 模式，在 Vessel 里无法启动。请在它的设置里关闭 VPN 模式（Clash Meta 中叫\"Route System Traffic\"），再打开它并启动。",
        "The exit app has VPN mode on, which can't run in Vessel. Turn VPN mode off in its settings (Clash Meta calls it \"Route System Traffic\"), then open it and start it.")
}

/** Poll on a worker thread, counting probe time towards the timeout and always probing once. */
internal fun pollUntil(
    timeoutMs: Long,
    intervalMs: Long,
    now: () -> Long = System::currentTimeMillis,
    sleep: (Long) -> Unit = Thread::sleep,
    probe: () -> Boolean,
): Boolean {
    require(timeoutMs >= 0 && intervalMs > 0)
    val start = now()
    do {
        if (probe()) return true
        val remaining = timeoutMs - (now() - start)
        if (remaining <= 0) return false
        sleep(minOf(intervalMs, remaining))
    } while (now() - start < timeoutMs)
    return false
}
