/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ProviderInfo
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType

/**
 * Installs a guest's declared content providers in the guest process (docs/02 §4). The real system
 * never registered them, so the engine drives the framework's own `installContentProviders`, which
 * instantiates each provider and runs its `onCreate` — in manifest order and, per [VClient], before
 * the guest `Application.onCreate`, so initialization providers (e.g. `androidx.startup`) run as they
 * would natively.
 *
 * Publishing their authorities to the real ActivityManager is rejected for a guest authority under
 * the host UID; that is caught. Their binders are published to Vessel's server instead, so sibling
 * guest processes can resolve them through [GuestProviderRouting].
 */
object ProviderInstaller {

    /** Install the providers of [appInfo] that run in [processName] (their `android:process`, else the app's). */
    fun installGuestProviders(context: Context, appInfo: ApplicationInfo, activityThread: Any, processName: String, vuid: Int? = null) {
        val pkg = GuestManifests.of(appInfo) ?: return
        val defaultProcess = pkg.applicationProcess ?: pkg.packageName
        val providers = pkg.components
            .filter { it.type == ComponentType.PROVIDER && !it.authority.isNullOrEmpty() }
            .filter { (it.processName ?: defaultProcess) == processName }
            .map { component ->
                providerInfo(appInfo, component.className, component.authority!!, component.exported, processName).apply {
                    // What FileProvider / DocumentsProvider check in attachInfo, and the access rules.
                    grantUriPermissions = component.grantUriPermissions
                    readPermission = component.readPermission ?: component.permission
                    writePermission = component.writePermission ?: component.permission
                }
            }
        // One at a time: installContentProviders stops at the first provider that throws (or at the
        // authority publish the system rejects for a guest), which would leave the rest uninstalled
        // and the guest's own ContentResolver calls to them failing ("Failed to find provider").
        for (provider in providers) {
            runCatching { ActivityThreadMirror.installContentProviders(activityThread, context, listOf(provider)) }
                .onFailure { android.util.Log.w("VesselProvider", "${provider.name}: install or publish failed (publish is expected to be rejected)", it) }
        }
        if (vuid != null && VesselCore.attached) publish(context, activityThread, vuid, providers)
    }

    /**
     * Hand each installed provider's binder to the server, so the instance's
     * other guest processes reach it ([GuestProviderRouting]) — natively the system's provider
     * registry does this, and it refuses a guest authority under the host UID.
     */
    private fun publish(context: Context, activityThread: Any, vuid: Int, providers: List<ProviderInfo>) {
        for (provider in providers) {
            for (authority in provider.authority.split(';')) {
                runCatching {
                    val local = ActivityThreadMirror.acquireExistingProvider(activityThread, context, authority, appUserId(provider.applicationInfo))
                        as? android.os.IInterface ?: return@runCatching
                    VesselServer.activities { it.publishProvider(vuid, authority, local.asBinder()) }
                }.onFailure { android.util.Log.w("VesselProvider", "$authority: cannot publish to sibling processes", it) }
            }
        }
    }

    private fun appUserId(appInfo: ApplicationInfo): Int = appInfo.uid / 100_000

    private fun providerInfo(appInfo: ApplicationInfo, className: String, authority: String, exported: Boolean, process: String) =
        ProviderInfo().apply {
            packageName = appInfo.packageName
            name = className
            this.authority = authority
            applicationInfo = appInfo
            processName = process
            enabled = true
            this.exported = exported
        }
}
