/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteCallbackList

/**
 * The space side's service (docs/09 §4.1, §6.3). The binder is a process singleton so it outlives
 * the relay activity that handed it over; the service component keeps it bindable in-profile.
 */
class SpaceService : Service() {
    override fun onCreate() { super.onCreate(); SpaceTrace.event(this, "service_create") }
    override fun onBind(intent: Intent): IBinder = SpaceBinder.get(applicationContext)
    override fun onDestroy() { SpaceTrace.event(this, "service_destroy"); super.onDestroy() }
}

internal class SpaceBinder private constructor(private val context: Context) : ISpaceService.Stub() {

    private val callbacks = RemoteCallbackList<ISpaceCallback>()
    @Volatile private var watching = false

    private fun <T> checked(name: String, block: () -> T): T {
        if (!SpaceProtocol.callerIsSelf(context)) {
            SpaceTrace.event(context, "call_rejected", "op=$name uid=${getCallingUid()}")
            throw SecurityException("system space calls are accepted from Vessel only")
        }
        return block()
    }

    override fun protocolVersion() = checked("protocolVersion") { SpaceProtocol.VERSION }
    override fun minProtocolVersion() = checked("minProtocolVersion") { SpaceProtocol.MIN_VERSION }
    override fun state(): Bundle = checked("state") { SpaceOwner.state(context) }
    override fun listApps(): List<Bundle> = checked("listApps") { SpaceOwner.listApps(context) }
    override fun addFromDevice(pkg: String): Bundle = checked("addFromDevice") { SpaceOwner.addFromDevice(context, pkg) }

    // A background service may not start an activity (BAL, stage A): the slot stays, the answer is fixed.
    override fun launch(pkg: String): Bundle = checked("launch") { SpaceProtocol.result(SpaceProtocol.UNSUPPORTED, "use_launcher_apps") }

    override fun launchIntent(pkg: String): PendingIntent? = checked("launchIntent") {
        val intent = SpaceOwner.launchIntentFor(context, pkg) ?: return@checked null
        PendingIntent.getActivity(context, pkg.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            .also { SpaceTrace.event(context, "launch_intent_created", "pkg=$pkg") }
    }

    // Removal hides the app in the space (docs/09 §16 decision 6): no uninstall permission is requested.
    override fun remove(pkg: String): Bundle = checked("remove") { SpaceOwner.hide(context, pkg) }

    override fun wipeSpace() = checked("wipeSpace") { SpaceOwner.wipe(context) }

    override fun addCallback(callback: ISpaceCallback) = checked("addCallback") {
        callbacks.register(callback)
        watchPackages()
        Unit
    }

    override fun removeCallback(callback: ISpaceCallback) = checked("removeCallback") { callbacks.unregister(callback); Unit }

    override fun retryPlay(): Bundle = checked("retryPlay") { SpaceOwner.retryPlay(context) }

    fun appsChanged(reason: String) {
        SpaceTrace.event(context, "apps_changed", reason)
        val n = callbacks.beginBroadcast()
        try { repeat(n) { runCatching { callbacks.getBroadcastItem(it).onAppsChanged() } } } finally { callbacks.finishBroadcast() }
    }

    private fun watchPackages() {
        if (watching) return
        watching = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = appsChanged("${intent.action?.substringAfterLast('.')} ${intent.data?.schemeSpecificPart}")
        }
        // System broadcasts reach a not-exported receiver.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    companion object {
        @Volatile private var instance: SpaceBinder? = null
        fun get(context: Context): SpaceBinder = instance ?: synchronized(this) {
            instance ?: SpaceBinder(context.applicationContext).also { instance = it }
        }
        fun existing(): SpaceBinder? = instance
    }
}
