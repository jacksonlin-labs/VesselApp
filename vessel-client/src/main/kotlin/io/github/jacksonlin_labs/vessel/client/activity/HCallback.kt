/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import io.github.jacksonlin_labs.vessel.compat.mirror.NewIntentItemMirror
import android.os.Handler
import android.os.Message
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.app.VClient
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.client.service.FgsTimeoutGuard
import io.github.jacksonlin_labs.vessel.client.service.anchor.FgsAnchor
import io.github.jacksonlin_labs.vessel.client.service.ServiceStash
import io.github.jacksonlin_labs.vessel.client.service.IsolatedServices
import io.github.jacksonlin_labs.vessel.client.service.VServiceManager
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityClientRecordMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.CompatibilityInfoMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.SdkLevel
import io.github.jacksonlin_labs.vessel.compat.mirror.BindServiceDataMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ClientTransactionMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.CreateServiceDataMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.HandlerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.LaunchActivityItemMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceArgsDataMirror

/**
 * The inbound half of the activity engine (docs/01 §7, docs/02 §3): a [Handler.Callback] installed
 * on `ActivityThread.mH` that restores a guest launch just before the framework builds the activity
 * record. When the real system schedules the stub Activity into this `:pN` process, it delivers an
 * `EXECUTE_TRANSACTION` message carrying a `ClientTransaction`. We find its `LaunchActivityItem`,
 * recover the guest's real intent + `ActivityInfo` from the stub intent's stash, bind the guest
 * `Application` if the process is fresh, and swap `mIntent`/`mInfo` back to the guest's values —
 * which remain writable through API 36 by deliberate AOSP decision, and are confirmed so on API 37
 * (docs/03 §1).
 *
 * The callback returns the delegate's result (false when there is none), so `ActivityThread.H`
 * still handles the message normally; the engine only mutates the transaction in flight.
 */
object HCallback {

    /** `ActivityThread.H` message codes, stable across API 28–37 (docs/02 §3, §5). */
    private const val EXECUTE_TRANSACTION = 159
    private const val CREATE_SERVICE = 114
    private const val SERVICE_ARGS = 115
    private const val BIND_SERVICE = 121
    private const val STOP_SERVICE = 116

    @Volatile
    private var installed = false

    val isInstalled: Boolean get() = installed

    /** Install the callback on this process's main-thread handler. Idempotent; call once at bootstrap. */
    fun install() {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val activityThread = ActivityThreadMirror.current() ?: return
            val handler = ActivityThreadMirror.mH.get(activityThread) ?: return
            val existing = HandlerMirror.mCallback.get(handler)
            HandlerMirror.mCallback.set(handler, Chained(existing))
            installed = true
        }
    }

    /**
     * Put our callback back in front if guest code replaced it. Apps and their libraries install
     * their own `mH` callback without chaining (AnkiDroid did, in Application.onCreate); every later
     * guest launch then ran as the bare stub — a blank screen. Theirs keeps running after ours.
     */
    fun ensureFirst() {
        if (!installed) return
        val handler = ActivityThreadMirror.current()?.let { ActivityThreadMirror.mH.get(it) } ?: return
        val current = HandlerMirror.mCallback.get(handler)
        if (current is Chained) return
        Log.i("VesselHCallback", "guest replaced the main-thread callback (${current?.javaClass?.name}); chaining it behind the engine")
        HandlerMirror.mCallback.set(handler, Chained(current))
    }

    /** Preserves any pre-existing callback; ours runs first, then chains to it. */
    private class Chained(private val delegate: Handler.Callback?) : Handler.Callback {
        override fun handleMessage(msg: Message): Boolean {
            // Mutate the payload in flight, then let ActivityThread.H handle the message normally.
            // A restore failure must never drop the framework's own handling.
            when (msg.what) {
                EXECUTE_TRANSACTION -> runCatching { restoreGuestLaunch(msg.obj); restoreNewIntents(msg.obj) }
                    .onFailure { Log.e("VesselHCallback", "restoreGuestLaunch failed", it) }
                CREATE_SERVICE -> runCatching { restoreCreateService(msg.obj) }
                    .onFailure { Log.e("VesselHCallback", "restoreCreateService failed", it) }
                SERVICE_ARGS -> runCatching { restoreServiceArgs(msg.obj) }
                    .onFailure { Log.e("VesselHCallback", "restoreServiceArgs failed", it) }
                BIND_SERVICE -> runCatching { restoreBindService(msg.obj) }
                    .onFailure { Log.e("VesselHCallback", "restoreBindService failed", it) }
                STOP_SERVICE -> runCatching { releaseAnchorAfterStop() }
                    .onFailure { Log.e("VesselHCallback", "anchor release failed", it) }
                FgsTimeoutGuard.TIMEOUT_SERVICE, FgsTimeoutGuard.TIMEOUT_SERVICE_FOR_TYPE ->
                    runCatching { FgsTimeoutGuard.onTimeoutMessage(msg.obj) }
                        .onFailure { Log.e("VesselHCallback", "FGS timeout guard failed", it) }
            }
            return delegate?.handleMessage(msg) ?: false
        }
    }

    /** `CREATE_SERVICE`: swap the stub `ServiceInfo` for the guest's, binding the app if fresh (docs/02 §5). */
    private fun restoreCreateService(data: Any?) {
        data ?: return
        val stubInfo = CreateServiceDataMirror.info.get(data) ?: return
        val guestInfo = VServiceManager.guestServiceInfo(stubInfo.name) ?: return // not a Vessel service
        val process = guestInfo.processName ?: guestInfo.packageName
        // The slot table's key: the declared process, or an isolated Service instance's own.
        val processKey = VServiceManager.processKeyForStub(stubInfo.name) ?: process
        if (!VClient.isBound(guestInfo.applicationInfo.packageName)) {
            VClient.bindApplication(guestInfo.applicationInfo, process, VServiceManager.vuidForStub(stubInfo.name), processKey)
        }
        // A Service started from another process (or restarted by the system) may be what started
        // this :pN: tell the slot table who runs here.
        VServiceManager.vuidForStub(stubInfo.name)?.let { GuestProcess.announce(it, processKey) }
        CreateServiceDataMirror.info.set(data, guestInfo)
        // Guest background work in this :pN: hold the freezer anchor for the slot (docs/01 §8, P2.3).
        anchorSlot()?.let { FgsAnchor.hold(VesselCore.hostContext, it) }
    }

    /** After the framework handles a `STOP_SERVICE`, release the anchor if no guest Service is left. */
    private fun releaseAnchorAfterStop() {
        val slot = anchorSlot() ?: return
        mainHandler.post {
            runCatching { FgsAnchor.releaseIfIdle(VesselCore.hostContext, slot) }
            // An isolated Service instance's process ends with its last Service (docs/10 §13).
            runCatching { IsolatedServices.onServiceStopped() }.onFailure { Log.e("VesselHCallback", "isolated instance stop failed", it) }
        }
    }

    private fun anchorSlot(): Int? = if (VesselCore.attached) VesselCore.identity.stubSlot else null

    private val mainHandler by lazy { Handler(android.os.Looper.getMainLooper()) }

    /** `SERVICE_ARGS`: restore the guest's real start intent for `onStartCommand` (docs/02 §5). */
    private fun restoreServiceArgs(data: Any?) {
        data ?: return
        val args = ServiceArgsDataMirror.args.get(data) ?: return
        val real = ServiceStash.restore(args) ?: return
        if (!RedispatchGuard.admitService(real, hostPackage() ?: return)) return
        ServiceArgsDataMirror.args.set(data, real)
    }

    /** `BIND_SERVICE`: restore the guest's real bind intent for `onBind` (docs/02 §5). */
    private fun restoreBindService(data: Any?) {
        data ?: return
        val intent = BindServiceDataMirror.intent.get(data) ?: return
        val real = ServiceStash.restore(intent) ?: return
        if (!RedispatchGuard.admitService(real, hostPackage() ?: return)) return
        // The guest publishes its binder for the intent it sees; the system's bind record is the stub's.
        VServiceManager.rememberBind(real, intent)
        BindServiceDataMirror.intent.set(data, real)
    }

    /** Existing tasks receive NewIntentItem rather than a new Activity launch. Preserve ReferrerIntent's type. */
    private fun restoreNewIntents(transaction: Any?) {
        transaction ?: return
        val mine = GuestProcess.current?.first ?: return
        for (item in ClientTransactionMirror.activityItems(transaction).orEmpty()) {
            if (item == null || !NewIntentItemMirror.type.isInstance(item)) continue
            val accepted = NewIntentItemMirror.intents.get(item).orEmpty().filter { wrapped ->
                val record = LaunchStash.restore(wrapped) ?: return@filter true
                if (record.vuid != mine || !RedispatchGuard.admitActivity(record.realIntent, record.activityInfo,
                        VesselCore.hostPackageName, VesselCore.hostContext.dataDir.path)) return@filter false
                val real = record.realIntent
                wrapped.action = real.action; wrapped.setDataAndType(real.data, real.type)
                wrapped.identifier = real.identifier; wrapped.component = real.component; wrapped.setPackage(real.`package`)
                wrapped.flags = real.flags; wrapped.selector = real.selector; wrapped.clipData = real.clipData
                wrapped.sourceBounds = real.sourceBounds
                wrapped.categories?.toList()?.forEach(wrapped::removeCategory)
                real.categories?.forEach(wrapped::addCategory)
                wrapped.replaceExtras(real.extras)
                true
            }
            NewIntentItemMirror.intents.set(item, accepted)
        }
    }

    private fun restoreGuestLaunch(transaction: Any?) {
        transaction ?: return
        val item = findLaunchActivityItem(transaction) ?: return
        val stubIntent = LaunchActivityItemMirror.mIntent.get(item) ?: return
        val record = LaunchStash.restore(stubIntent) ?: run {
            // Not a Vessel launch — leave untouched. A stub without its stash runs as a blank screen.
            if (stubIntent.component?.className?.startsWith(StubActivityPolicy.STUB_PACKAGE) == true)
                Log.w("VesselHCallback", "stub launch without a readable stash: ${stubIntent.component?.className} extras=${runCatching { stubIntent.extras?.keySet() }.getOrNull()}")
            return
        }

        // Re-dispatch only a stash that resolves inside the space; this also applies the Android 16
        // intent-redirection opt-out to the validated intent (docs/02 §3, P2.2).
        val host = hostPackage() ?: return
        if (!RedispatchGuard.admitActivity(record.realIntent, record.activityInfo, host, VesselCore.hostContext.dataDir.path)) return

        // Bind the guest Application first if this :pN process is fresh (docs/02 §3). This also
        // caches the guest LoadedApk in ActivityThread, so the framework then instantiates the
        // guest Activity from the guest classloader.
        if (!VClient.isBound(record.activityInfo.packageName)) {
            VClient.bindApplication(record.activityInfo.applicationInfo, record.activityInfo.processName ?: record.activityInfo.packageName, record.vuid)
        }

        // Remember the running guest, so its own later launches stay in this process (docs/02 §3).
        RunningGuest.record(record)
        // ...and tell the server's slot table what really runs in this :pN (docs/01 §8).
        GuestProcess.announce(record.vuid, record.activityInfo.processName ?: record.activityInfo.packageName)

        stubIntent.getStringExtra(LaunchStash.EXTRA_FIRST_FRAME_REPORT)?.let { report ->
            VClient.application(record.activityInfo.packageName)?.let { FirstFrameProbe.watch(it, report) }
        }

        LaunchActivityItemMirror.mIntent.set(item, record.realIntent)
        LaunchActivityItemMirror.mInfo.set(item, record.activityInfo)
        if (SdkLevel.current in PREBUILT_RECORD_SDKS) patchPrebuiltRecord(transaction, record)
    }

    /** Android 12/12L build the activity record in `preExecute`, before this hook runs (docs/02 §3). */
    private val PREBUILT_RECORD_SDKS = 31..32

    /**
     * Re-point the record `LaunchActivityItem.preExecute` already built from the stub values (API
     * 31–32): its intent, its info, and its `LoadedApk` — the guest's, which the bind above created and
     * the framework cached — so `performLaunchActivity` instantiates the guest class from the guest
     * classloader, as it does on other levels from the restored item.
     */
    private fun patchPrebuiltRecord(transaction: Any, record: LaunchRecord) {
        val activityThread = ActivityThreadMirror.current() ?: return
        val token = ClientTransactionMirror.activityToken(transaction) ?: return
        val r = ActivityThreadMirror.getLaunchingActivity(activityThread, token) ?: return
        ActivityClientRecordMirror.intent.set(r, record.realIntent)
        ActivityClientRecordMirror.activityInfo.set(r, record.activityInfo)
        val compat = CompatibilityInfoMirror.default.get()
        ActivityClientRecordMirror.packageInfo.set(r, ActivityThreadMirror.getPackageInfoNoCheck(activityThread, record.activityInfo.applicationInfo, compat))
    }

    /** The host package, or null outside a Vessel-bootstrapped process (nothing can be validated). */
    private fun hostPackage(): String? = if (VesselCore.attached) VesselCore.hostPackageName else null

    /**
     * The `LaunchActivityItem` in the transaction (docs/02 §3): read from the callback list on
     * API ≤ 34 and from the unified `getTransactionItems()` list on API 35+ — the accessor picks
     * the variant for the running level.
     */
    private fun findLaunchActivityItem(transaction: Any): Any? {
        val items = ClientTransactionMirror.activityItems(transaction) ?: return null
        return items.firstOrNull { it != null && LaunchActivityItemMirror.type.isInstance(it) }
    }
}
