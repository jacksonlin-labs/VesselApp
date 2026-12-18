/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.util.Log
import io.github.jacksonlin_labs.vessel.core.broadcast.GuestBroadcast
import io.github.jacksonlin_labs.vessel.core.broadcast.ManifestBroadcastPolicy
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.pm.install.ApkSet
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.ParsedApk
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import java.io.File
import java.util.concurrent.Executors

/**
 * The broadcast router (docs/01 §2, docs/02 §5), in `:core`: real system broadcasts reach guests'
 * **static** receivers, and the engine synthesizes the package broadcasts a guest would see on a
 * native install — whether or not the guest is running, since delivery wakes the guest's `:pN`
 * ([GuestBroadcast]).
 *
 *  - **Routed:** the system actions installed guests' manifest receivers declare. The ones the
 *    platform delivers to manifest receivers even when the app is not running (boot, time, time
 *    zone, locale, next alarm — [HOST_MANIFEST_ACTIONS]) arrive through the host's own manifest
 *    receiver ([HostBroadcastReceiver]), which starts `:core`; the rest are registered dynamically
 *    while `:core` runs. Delivery follows the platform's manifest-receiver rules for the guest's
 *    target SDK ([ManifestBroadcastPolicy]) and the guest's own declared permission (no
 *    `BOOT_COMPLETED` to a guest that did not request `RECEIVE_BOOT_COMPLETED`).
 *  - **Synthesized:** `PACKAGE_ADDED` / `PACKAGE_REPLACED` / `PACKAGE_REMOVED` /
 *    `PACKAGE_FULLY_REMOVED` to other guests when a guest is installed or removed, and
 *    `MY_PACKAGE_REPLACED` to a reinstalled guest — again only where the platform would deliver
 *    them to a manifest receiver.
 *
 * `BOOT_COMPLETED` is forwarded while the host is still handling its own (the host's receiver holds
 * the broadcast open until the deliveries are sent), so a guest starting a foreground service from
 * it gets exactly the platform's FGS-from-boot rules (Android 15 forbids the types in
 * `FgsTypePolicy.bootRestricted`), neither more nor less.
 */
object BroadcastRouter {

    /** System broadcasts the host declares in its manifest (they are exempt from the implicit-broadcast limits). */
    val HOST_MANIFEST_ACTIONS = setOf(
        ManifestBroadcastPolicy.BOOT_COMPLETED,
        ManifestBroadcastPolicy.TIMEZONE_CHANGED,
        ManifestBroadcastPolicy.TIME_SET,
        ManifestBroadcastPolicy.LOCALE_CHANGED,
        ManifestBroadcastPolicy.NEXT_ALARM_CLOCK_CHANGED,
    )

    /** Permissions a receiver of an action needs (`<uses-permission>` in the guest, as natively). */
    private val ACTION_PERMISSION = mapOf(
        ManifestBroadcastPolicy.BOOT_COMPLETED to "android.permission.RECEIVE_BOOT_COMPLETED",
        ManifestBroadcastPolicy.LOCKED_BOOT_COMPLETED to "android.permission.RECEIVE_BOOT_COMPLETED",
    )

    /** One guest manifest receiver for system actions. */
    data class Target(
        val vuid: Int,
        val packageName: String,
        val processName: String,
        val receiverClass: String,
        val actions: Set<String>,
        val schemes: Set<String>,
        val targetSdk: Int,
        val permissions: Set<String>,
    ) {
        fun matches(intent: Intent): Boolean =
            intent.action in actions && (if (schemes.isEmpty()) intent.data == null else intent.scheme in schemes)
    }

    private lateinit var context: Context
    private lateinit var packages: PackageTable
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "vessel-broadcast-router") }

    @Volatile private var targets: List<Target> = emptyList()
    private var dynamic: BroadcastReceiver? = null

    @Volatile var started = false
        private set

    fun start(context: Context, packages: PackageTable) {
        this.context = context.applicationContext ?: context
        this.packages = packages
        started = true
        refresh()
    }

    /**
     * Re-read every installed guest's manifest receivers and re-register for their system actions.
     * All router work runs in order on one background thread (parsing manifests must not hold up
     * `:core`'s main thread), so a broadcast queued after a refresh is routed against its result.
     */
    fun refresh() = io.execute(::reload)

    private fun reload() {
        targets = packages.list().flatMap(::targetsOf)
        dynamic?.let { runCatching { context.unregisterReceiver(it) } }
        dynamic = null
        val wanted = targets.filter { t -> t.actions.any { ManifestBroadcastPolicy.deliverable(it, t.targetSdk) } }
        val actions = wanted.flatMap { it.actions }.filter { it !in HOST_MANIFEST_ACTIONS && it !in SYNTHESIZED }.toSet()
        if (actions.isEmpty()) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = route(intent)
        }
        val plain = IntentFilter().apply { actions.forEach(::addAction) }
        val withData = IntentFilter().apply {
            actions.forEach(::addAction)
            wanted.flatMap { it.schemes }.distinct().forEach(::addDataScheme)
        }
        // System broadcasts reach a not-exported registration; other apps' broadcasts must not.
        register(receiver, plain)
        if (withData.countDataSchemes() > 0) register(receiver, withData)
        dynamic = receiver
    }

    /** A routed system broadcast, from the dynamic registration or the host's manifest receiver. */
    fun route(intent: Intent, onSent: (() -> Unit)? = null) {
        val action = intent.action ?: return onSent?.invoke() ?: Unit
        io.execute {
            try {
                for (t in targets) {
                    if (!t.matches(intent) || !ManifestBroadcastPolicy.deliverable(action, t.targetSdk)) continue
                    if (ACTION_PERMISSION[action]?.let { it !in t.permissions } == true) continue
                    deliver(t, Intent(intent))
                }
            } finally {
                onSent?.invoke()
            }
        }
    }

    /** A guest was installed ([replacing] = over an existing install of the same vuid). */
    fun packageInstalled(record: GuestRecord, replacing: Boolean) {
        refresh()
        val data = Uri.fromParts("package", record.packageName, null)
        if (replacing) io.execute {
            targets.filter { it.vuid == record.vuid && ManifestBroadcastPolicy.MY_PACKAGE_REPLACED in it.actions }
                .forEach { t -> deliver(t, Intent(ManifestBroadcastPolicy.MY_PACKAGE_REPLACED)) }
        }
        val added = Intent(ManifestBroadcastPolicy.PACKAGE_ADDED, data).putExtra(Intent.EXTRA_UID, record.vuid).putExtra(Intent.EXTRA_REPLACING, replacing)
        synthesize(record.vuid, added)
        if (replacing) synthesize(record.vuid, Intent(ManifestBroadcastPolicy.PACKAGE_REPLACED, data).putExtra(Intent.EXTRA_UID, record.vuid))
    }

    /** A guest was removed. */
    fun packageRemoved(record: GuestRecord) {
        val data = Uri.fromParts("package", record.packageName, null)
        synthesize(record.vuid, Intent(ManifestBroadcastPolicy.PACKAGE_REMOVED, data).putExtra(Intent.EXTRA_UID, record.vuid).putExtra(Intent.EXTRA_DATA_REMOVED, true))
        synthesize(record.vuid, Intent(ManifestBroadcastPolicy.PACKAGE_FULLY_REMOVED, data).putExtra(Intent.EXTRA_UID, record.vuid))
        refresh()
    }

    /** Send a synthesized package broadcast about [aboutVuid] to every *other* guest that would get it. */
    private fun synthesize(aboutVuid: Int, intent: Intent) = io.execute {
        for (t in targets) {
            if (t.vuid == aboutVuid || !t.matches(intent)) continue
            if (!ManifestBroadcastPolicy.deliverable(intent.action!!, t.targetSdk)) continue
            deliver(t, Intent(intent))
        }
    }

    private fun deliver(t: Target, intent: Intent) {
        val delivery = GuestBroadcast.Delivery(t.vuid, t.packageName, t.processName, t.receiverClass, intent)
        if (!GuestBroadcast.send(context, delivery)) Log.w(TAG, "no slot to deliver ${intent.action} to ${t.packageName}")
    }

    private fun targetsOf(record: GuestRecord): List<Target> = runCatching {
        if (!File(record.apkPath).isFile) return emptyList() // its space was removed
        val parser = ArscApkParser()
        val pkg = ApkSet(
            ParsedApk(File(record.apkPath), parser.parse(File(record.apkPath))),
            record.splitPaths.map { ParsedApk(File(it), parser.parse(File(it))) },
        ).pkg
        pkg.components
            .filter { it.type == ComponentType.RECEIVER }
            .mapNotNull { c ->
                val actions = c.intentActions.filter(ManifestBroadcastPolicy::isSystemAction).toSet()
                if (actions.isEmpty()) return@mapNotNull null
                Target(
                    vuid = record.vuid, packageName = pkg.packageName,
                    processName = c.processName ?: pkg.applicationProcess ?: pkg.packageName,
                    receiverClass = c.className, actions = actions, schemes = c.dataSchemes,
                    targetSdk = pkg.targetSdk, permissions = pkg.requestedPermissions.toSet(),
                )
            }
    }.onFailure { Log.w(TAG, "cannot read receivers of ${record.packageName}", it) }.getOrDefault(emptyList())

    private fun register(receiver: BroadcastReceiver, filter: IntentFilter) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag") context.registerReceiver(receiver, filter)
            }
        }.onFailure { Log.w(TAG, "registerReceiver failed", it) }
    }

    /** Package broadcasts Vessel synthesizes itself (the real ones are about real packages). */
    private val SYNTHESIZED = setOf(
        ManifestBroadcastPolicy.PACKAGE_ADDED, ManifestBroadcastPolicy.PACKAGE_REPLACED, ManifestBroadcastPolicy.PACKAGE_REMOVED,
        ManifestBroadcastPolicy.PACKAGE_FULLY_REMOVED, ManifestBroadcastPolicy.MY_PACKAGE_REPLACED,
    )

    private const val TAG = "VesselBroadcastRouter"
}

/**
 * The host's manifest receiver for the system broadcasts the platform delivers to a not-running app
 * (boot, time, time zone, locale, next alarm; [BroadcastRouter.HOST_MANIFEST_ACTIONS]). Declared in
 * `:core`, so it starts the server; it holds the broadcast open until the guest deliveries are sent.
 */
class HostBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // The system space's manager side runs no engine and has no guests to forward to (docs/09 §3).
        if (!io.github.jacksonlin_labs.vessel.core.env.RuntimeMode.runsEngine(context)) return
        VServerBootstrap.start(context)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) return BroadcastRouter.refresh() // Vessel itself updated
        val pending = goAsync()
        BroadcastRouter.route(intent) { pending.finish() }
    }
}
