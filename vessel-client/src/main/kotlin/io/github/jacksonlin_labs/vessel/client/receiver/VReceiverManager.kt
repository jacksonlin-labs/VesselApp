/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Build
import io.github.jacksonlin_labs.vessel.client.app.VClient
import io.github.jacksonlin_labs.vessel.client.app.GuestManifests
import io.github.jacksonlin_labs.vessel.core.broadcast.ManifestBroadcastPolicy
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import java.util.concurrent.ConcurrentHashMap

/**
 * The receiver half of the component multiplexer (docs/02 §5), for a guest's **own** broadcasts:
 * the static manifest receivers, which the real system does not know about, are registered
 * **dynamically** inside the guest process for their app-defined actions, under a host-side
 * dispatcher that runs the guest `BroadcastReceiver` ([GuestReceiverDispatch.run]).
 *
 * System actions (`android.*`) are not registered here: the broadcast router in `:core` delivers
 * those to guests' static receivers whether or not the guest is running, by the platform's
 * manifest-receiver rules (`BroadcastRouter`, `ManifestBroadcastPolicy`), and registering them here
 * too would deliver twice. Each registration honors the declared export flag (Android 14 requires
 * one) and the filter's data schemes.
 */
object VReceiverManager {

    private val registered = ConcurrentHashMap.newKeySet<String>()

    /** Register the guest [appInfo]'s static receivers in this process. Idempotent per package. */
    fun registerStaticReceivers(context: Context, appInfo: ApplicationInfo, classLoader: ClassLoader) {
        if (!registered.add(appInfo.packageName)) return
        val pkg = GuestManifests.of(appInfo) ?: return

        for (component in pkg.components.filter { it.type == ComponentType.RECEIVER }) {
            val actions = component.intentActions.filterNot(ManifestBroadcastPolicy::isSystemAction)
            if (actions.isEmpty()) continue
            val filter = IntentFilter().apply {
                actions.forEach(::addAction)
                component.dataSchemes.forEach(::addDataScheme)
            }
            val dispatcher = GuestReceiverDispatcher(classLoader, component.className, appInfo.packageName)
            // Honor the guest's declared export flag (Android 14 requires it on every registration):
            // an exported guest receiver accepts broadcasts from other apps; otherwise same-UID only.
            val flag = if (component.exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(dispatcher, filter, flag)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    context.registerReceiver(dispatcher, filter)
                }
            }.onFailure { android.util.Log.e("VesselReceiver", "registerReceiver ${component.className} failed", it) }
        }
    }

    /** Runs the guest's real `BroadcastReceiver` for a delivered broadcast. */
    private class GuestReceiverDispatcher(
        private val classLoader: ClassLoader,
        private val className: String,
        private val guestPackage: String,
    ) : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // The guest's own Application as its context, so it sees the guest identity (the
            // dispatcher is registered on the host context, which reports the host package).
            GuestReceiverDispatch.run(this, VClient.application(guestPackage) ?: context, classLoader, className, intent)
        }
    }
}
