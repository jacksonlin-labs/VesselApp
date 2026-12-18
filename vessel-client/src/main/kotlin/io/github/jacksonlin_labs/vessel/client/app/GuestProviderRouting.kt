/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.Intent
import android.content.pm.ProviderInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.ContentProviderHolderMirror
import io.github.jacksonlin_labs.vessel.core.broadcast.GuestBroadcast
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType

/**
 * Routes a guest's own content provider declared in
 * another of its processes (Clash Meta's `PreferenceProvider`/`StatusProvider` in `:background`,
 * read from its UI process). The real system never registered the authority — or, with the same app
 * also installed on the phone, resolves it to *that* app and refuses the host UID — so
 * `getContentProvider` is answered here: from the binder the provider's process published to the
 * server ([ProviderInstaller]), waking that process first if it is not running.
 */
object GuestProviderRouting {

    /** The receiver class of a wake-only delivery: the process binds the guest (installing its providers) and stops. */
    const val WAKE_RECEIVER = "io.github.jacksonlin_labs.vessel.client.WakeForProvider"

    /** [route]'s answer when the call is not for a sibling guest process's provider. */
    val NOT_ROUTED = Any()

    private const val WAIT_MS = 10_000L
    private const val TAG = "VesselProviderRouting"

    /**
     * `getContentProvider(caller, callingPackage, authority, userId, stable)`: a holder for the guest
     * provider, null when it cannot be reached (natively: "Failed to find provider info"), or
     * [NOT_ROUTED] for everything else.
     */
    fun route(args: Array<Any?>): Any? {
        if (!VesselCore.attached) return NOT_ROUTED
        val authority = args.getOrNull(2) as? String ?: return NOT_ROUTED
        val (vuid, myProcess) = GuestProcess.current ?: return NOT_ROUTED
        val appInfo = GuestRecords.byVuid(vuid)?.let { GuestPackages.find(it.packageName) } ?: return NOT_ROUTED
        val manifest = GuestManifests.of(appInfo) ?: return NOT_ROUTED
        val component = manifest.components.firstOrNull {
            it.type == ComponentType.PROVIDER && it.authority?.split(';')?.contains(authority) == true
        } ?: return NOT_ROUTED
        val process = component.processName ?: manifest.applicationProcess ?: appInfo.packageName
        if (process == myProcess) return NOT_ROUTED // installed here; the framework finds it locally

        val binder = providerOf(vuid, authority) ?: run {
            Log.i(TAG, "$authority: waking $process")
            GuestBroadcast.send(VesselCore.hostContext, GuestBroadcast.Delivery(vuid, appInfo.packageName, process, WAKE_RECEIVER, Intent(WAKE_RECEIVER)))
            val deadline = SystemClock.uptimeMillis() + WAIT_MS
            var found: IBinder? = null
            while (found == null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(50)
                found = providerOf(vuid, authority)
            }
            found
        } ?: run {
            Log.w(TAG, "$authority: $process did not publish it within ${WAIT_MS}ms")
            return null
        }
        val info = ProviderInfo().apply {
            packageName = appInfo.packageName; name = component.className; this.authority = component.authority
            applicationInfo = appInfo; processName = process; exported = component.exported; enabled = true
            grantUriPermissions = component.grantUriPermissions
        }
        return ContentProviderHolderMirror.of(info, binder)
    }

    private fun providerOf(vuid: Int, authority: String): IBinder? =
        runCatching { VesselServer.activities { it.providerOf(vuid, authority) } }.getOrNull()
}
