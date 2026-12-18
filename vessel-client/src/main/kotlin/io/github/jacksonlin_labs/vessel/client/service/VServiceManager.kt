/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.RunningGuest
import io.github.jacksonlin_labs.vessel.client.app.GuestInfoFactory
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.client.app.GuestRecords
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.core.process.IsolatedInstances
import io.github.jacksonlin_labs.vessel.core.process.SlotProcesses
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.proxy.ArgRewrite
import java.util.concurrent.ConcurrentHashMap

/**
 * The service half of the component multiplexer (docs/02 §5). It mirrors the activity engine: a
 * guest `startService`/`bindService` is rewritten onto a host stub Service in the `:pN` slot of the
 * guest process the Service runs in, so the real system creates it there, and the inbound
 * `CREATE_SERVICE`/`SERVICE_ARGS`/`BIND_SERVICE` hooks restore the guest's `ServiceInfo` and intents
 * so the framework runs the guest Service.
 *
 *  - **Process:** a Service declaring `android:process` runs in its own guest process — its own slot
 *    — not the caller's (docs/01 §2). The slot is the server's ([VesselServer]).
 *  - **Stub pool:** each slot declares [StubServicePolicy.STUBS_PER_SLOT] stub Services, so several
 *    guest Services run at once in one process. Which stub stands for which guest Service is the
 *    server's table, so the slot's process recognizes a stub another process started (a bind from a
 *    guest's other process, a sticky restart).
 */
object VServiceManager {

    private const val TAG = "VesselServices"

    /** stub-service class name → the guest `ServiceInfo` the inbound hook substitutes at CREATE_SERVICE. */
    private val pending = ConcurrentHashMap<String, ServiceInfo>()

    /** stub-service class name → the vuid of the guest it runs. */
    private val stubVuids = ConcurrentHashMap<String, Int>()

    /**
     * The guest `ServiceInfo` mapped to [stubClassName] — known here (this process started it), else
     * resolved from the server's stub table — or null if the stub is not a Vessel guest Service.
     */
    fun guestServiceInfo(stubClassName: String): ServiceInfo? = pending[stubClassName] ?: resolveStub(stubClassName)

    /** stub-service class name → the slot-table key of the guest process it runs in ([IsolatedInstances]). */
    private val processKeys = ConcurrentHashMap<String, String>()

    /** The vuid of the guest a stub runs, once [guestServiceInfo] resolved it. */
    fun vuidForStub(stubClassName: String): Int? = stubVuids[stubClassName]

    /**
     * The slot-table key of the guest process a stub runs in, once [guestServiceInfo] resolved it:
     * the declared process, or an isolated Service instance's own key. The guest's `ServiceInfo`
     * carries the declared name either way.
     */
    fun processKeyForStub(stubClassName: String): String? = processKeys[stubClassName]

    /** The guest Service component a stub class stands in for, or null. */
    fun guestComponentForStub(stubClassName: String): ComponentName? =
        guestServiceInfo(stubClassName)?.let { ComponentName(it.packageName, it.name) }

    /**
     * The host stub component standing in for the guest Service [guest], or null if [guest] is not
     * a multiplexed guest Service in this process. A running guest Service's own calls back into
     * the AM (`startForeground` → `setServiceForeground`, `stopSelf` → `stopServiceToken`,
     * `getForegroundServiceType`) name `ComponentName(guestPkg, guestClass)` beside the service
     * token; the system looks the record up **by name**, so the name must be the stub's or the call
     * is silently ignored. The `IActivityManager` proxy rewrites it through here (docs/02 §5).
     */
    fun stubComponentFor(guest: ComponentName): ComponentName? {
        for ((stubClass, info) in pending) {
            if (info.packageName == guest.packageName && info.name == guest.className) {
                return ComponentName(VesselCore.hostPackageName, stubClass)
            }
        }
        return null
    }

    /**
     * Rewrite a `startService` call's `Intent` onto a host stub Service (stashing the real intent).
     * Called from the `IActivityManager` proxy before the identity rewrite.
     */
    fun rewriteStartService(args: Array<Any?>): Rewrite = rewriteServiceIntent(args)

    /**
     * Rewrite a `bindService` call's `Intent` onto the stub Service (as [rewriteStartService]), so the
     * real system binds the stub and the inbound hooks run the guest Service's `onBind`. The
     * connection is wrapped by the caller ([ServiceConnections]) so `onServiceConnected` reports the
     * guest's component, not the stub's.
     */
    fun rewriteBindService(args: Array<Any?>, instanceNameIndex: Int = -1): Rewrite =
        rewriteServiceIntent(args, instanceNameIndex = instanceNameIndex)

    internal fun rewriteDeferred(args: Array<Any?>, vuid: Int): Boolean = rewriteServiceIntent(args, vuid) == Rewrite.REWRITTEN

    /**
     * What a start/bind rewrite did. [REFUSED]: the call names a guest Service that could not be
     * placed (no slot or stub free); it must fail, never reach the system with the guest's component
     * — that would address the same package installed on the device, outside Vessel.
     */
    enum class Rewrite { NOT_GUEST, REWRITTEN, REFUSED }

    private fun rewriteServiceIntent(args: Array<Any?>, forcedVuid: Int? = null, instanceNameIndex: Int = -1): Rewrite {
        if (!VesselCore.attached) return Rewrite.NOT_GUEST
        val index = ArgRewrite.firstIndexOfType(args, Intent::class.java)
        if (index < 0) return Rewrite.NOT_GUEST
        val intent = args[index] as? Intent ?: return Rewrite.NOT_GUEST
        if (ServiceStash.isStashed(intent)) return Rewrite.NOT_GUEST
        val component = intent.component ?: return Rewrite.NOT_GUEST
        if (component.packageName == VesselCore.hostPackageName) return Rewrite.NOT_GUEST

        // The guest: this process's own clone when it names itself, else the space's record.
        val ownVuid = forcedVuid ?: RunningGuest.find(component.packageName)?.vuid
            ?: GuestProcess.current?.first?.takeIf { GuestPackages.find(component.packageName) != null }
        val ref = (ownVuid?.let { GuestRecords.byVuid(it)?.let(GuestRecords::refOf) }) ?: GuestRegistry.find(component.packageName) ?: return Rewrite.NOT_GUEST
        val vuid = ownVuid ?: ref.vuid.value
        // An instance of an isolated Service (docs/10 §6, §13) runs in an ordinary stub process of its
        // own. The stub is not isolated, so the system must not see the instance name (it rejects one
        // on a non-isolated service). A non-isolated guest Service keeps it and fails as it would natively.
        val declared = ref.spec.processOf(component.className)
        val info = GuestInfoFactory.serviceInfo(ref.spec, component.className, ref.env, ref.userId)
        val instanceName = (args.getOrNull(instanceNameIndex) as? String)?.takeIf {
            instanceNameIndex >= 0 && IsolatedServices.enabled() && IsolatedServices.isIsolated(info.applicationInfo, component.className)
        }
        val process = if (instanceName != null) IsolatedInstances.key(declared, instanceName) else declared

        val slot = slotFor(vuid, process) ?: return Rewrite.REFUSED
        val stubIndex = runCatching { VesselServer.activities { it.assignServiceStub(slot, vuid, process, component.className) } }
            .getOrElse { if (slot == VesselCore.identity.stubSlot) 0 else -1 }
        if (stubIndex < 0) {
            Log.w(TAG, "no free stub Service in slot $slot for ${component.className}")
            return Rewrite.REFUSED
        }
        val stubClassName = StubServicePolicy.stubClassName(slot, stubIndex)
        if (slot == VesselCore.identity.stubSlot) remember(stubClassName, info.also { it.processName = declared }, vuid, process)
        if (instanceName != null) {
            args[instanceNameIndex] = null
            Log.i(TAG, "isolated ${component.className} instance $instanceName -> slot $slot")
        }

        // Without the guest's extras: they travel only inside the stashed real intent, which the guest
        // unparcels with its own class loader. A copy on the stub was unparcelled with Vessel's when the
        // stash was read; on API 32 and lower that reads every extra, and a guest Parcelable failed
        // (KeePassDX's credentials) — the guest Service then got the stub intent.
        val stub = Intent(intent).replaceExtras(null as android.os.Bundle?).setClassName(VesselCore.hostPackageName, stubClassName)
        ServiceStash.stash(stub, intent)
        args[index] = stub
        return Rewrite.REWRITTEN
    }

    /** restored real bind intent → the stub intent the system bound (its bind record's key). */
    private val binds = ConcurrentHashMap<Intent.FilterComparison, Intent>()

    /** Remember the stub intent a guest Service's `onBind` intent was restored from (inbound `BIND_SERVICE`). */
    fun rememberBind(real: Intent, stub: Intent) {
        binds[Intent.FilterComparison(Intent(real))] = stub
    }

    /**
     * `publishService(token, intent, binder)` / `unbindFinished(token, intent, …)` from a guest
     * Service name the guest's own intent; the system finds the bind record by the stub's, so the
     * binder was never delivered and `onServiceConnected` never ran. Put the stub intent back.
     */
    fun rewriteBindReply(args: Array<Any?>) {
        val i = ArgRewrite.firstIndexOfType(args, Intent::class.java)
        if (i < 0) return
        val intent = args[i] as? Intent ?: return
        binds[Intent.FilterComparison(intent)]?.let { args[i] = it }
    }

    /** The slot of guest process (vuid, process): this one if it is that process, else the server's (started if needed). */
    private fun slotFor(vuid: Int, process: String): Int? {
        val mine = VesselCore.identity.stubSlot
        if (mine != null && GuestProcess.current == (vuid to process)) return mine
        val grant = runCatching { VesselServer.activities { it.acquireSlot(vuid, process) } }
            .onFailure { Log.w(TAG, "slot for $process unavailable", it) }.getOrNull() ?: return null
        if (grant[0] < 0) { Log.w(TAG, "no slot for $process: pool exhausted"); return null }
        if (grant[1] == 1 && !SlotProcesses.kill(VesselCore.hostContext, grant[0])) {
            Log.w(TAG, "slot ${grant[0]} for $process: previous process did not exit")
            VesselServer.activities { it.releaseSlot(vuid, process) }
            return null
        }
        return grant[0]
    }

    /** A stub this process did not start itself: who it runs, from the server's stub table. */
    private fun resolveStub(stubClassName: String): ServiceInfo? {
        val (slot, index) = StubServicePolicy.parse(stubClassName) ?: return null
        val entry = runCatching { VesselServer.activities { it.serviceStubOf(slot, index) } }.getOrNull() ?: return null
        val vuid = entry.getInt("vuid")
        val ref = GuestRecords.byVuid(vuid)?.let(GuestRecords::refOf) ?: return null
        val info = GuestInfoFactory.serviceInfo(ref.spec, entry.getString("service") ?: return null, ref.env, ref.userId)
        // The process the stub was assigned for: the manifest's, or an isolated instance's own key.
        val process = entry.getString("process") ?: info.processName ?: info.packageName
        info.processName = IsolatedInstances.declaredProcess(process)
        remember(stubClassName, info, vuid, process)
        return info
    }

    private fun remember(stubClassName: String, info: ServiceInfo, vuid: Int, processKey: String) {
        pending[stubClassName] = info
        stubVuids[stubClassName] = vuid
        processKeys[stubClassName] = processKey
    }
}
