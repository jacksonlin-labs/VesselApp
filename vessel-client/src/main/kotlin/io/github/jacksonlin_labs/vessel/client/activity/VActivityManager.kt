/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.client.app.GuestInfoFactory
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.client.app.GuestRecords
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.client.hook.GuestVpnPolicy
import io.github.jacksonlin_labs.vessel.client.bootstrap.EngineHealth
import io.github.jacksonlin_labs.vessel.client.hook.GuestClientHooks
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityTaskManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.SingletonMirror
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.SlotProcesses
import io.github.jacksonlin_labs.vessel.hook.proxy.ArgRewrite
import io.github.jacksonlin_labs.vessel.hook.proxy.InvocationStub
import io.github.jacksonlin_labs.vessel.hook.proxy.MethodProxy
import java.lang.reflect.Method

/**
 * The outbound half of the activity engine (docs/01 §7, docs/02 §3): it rewrites a guest Activity
 * launch onto a host stub component and stashes the guest's real intent + `ActivityInfo` for the
 * inbound hook to restore. Two ways in, sharing one routing path:
 *
 *  - [startActivity] — the explicit launcher entry (the UI / space manager launches a guest).
 *  - the `IActivityTaskManager` proxy installed by [install] — intercepts a launch issued by guest
 *    code already running, looks the target up in [GuestRegistry], and rewrites it in place before
 *    forwarding to the real service as the host.
 *
 * Since Android 10, `startActivity` travels over `IActivityTaskManager`, so that is the singleton
 * proxied (docs/02 §2). The slot table is the `:core` server's ([ServerSlots]).
 */
object VActivityManager {

    private val lock = Any()

    @Volatile private var routerReady = false
    private lateinit var hostPackage: String
    private lateinit var router: GuestLaunchRouter
    private lateinit var appContext: Context

    /**
     * Set up routing state and install the client proxy roster (via the registry). Idempotent and
     * safe from any bootstrap point; the `activity_task` hook in the roster is what proxies
     * `startActivity`, so routing must be ready before it fires (ensured by ordering here).
     */
    fun install(context: Context) {
        synchronized(lock) {
            if (!routerReady) {
                hostPackage = context.packageName
                appContext = context.applicationContext ?: context
                // Slots come from the server's table, so the launcher, guests and the broadcast router
                // agree on which guest occupies which :pN (docs/01 §4).
                router = GuestLaunchRouter(ServerSlots, StubActivityPolicy(hostPackage))
                routerReady = true
            }
        }
        GuestClientHooks.ensureInstalled(hostPackage)
    }

    /** The dispatching handler for the `"activity_task"` hook: reroutes guest-origin `startActivity`. */
    fun taskManagerHandler(real: Any): java.lang.reflect.InvocationHandler {
        val dispatch = InvocationStub(real).addProxy(StartActivityInterceptor)
        // Every IActivityTaskManager call a guest makes names the guest as the calling package; the
        // system checks it against the host UID, so it must carry the host (docs/02 §8).
        return java.lang.reflect.InvocationHandler { proxy, method, args ->
            args?.let { a ->
                for (i in a.indices) {
                    val v = a[i]
                    if (v is String && GuestPackages.find(v) != null) a[i] = hostPackage
                }
            }
            dispatch.invoke(proxy, method, args)
        }
    }

    /**
     * Rewrite [realIntent] (an explicit guest-component launch) onto a stub component for the
     * guest identity, stashing the real launch for inbound restoration. Returns the stub `Intent`
     * to hand the real system, or null if the stub pool is exhausted.
     */
    fun buildLaunch(
        realIntent: Intent,
        vuid: Vuid,
        spec: GuestAppSpec,
        env: VEnvironment,
        userId: Int,
    ): Intent? {
        check(routerReady) { "VActivityManager.install(context) must run first" }
        val className = realIntent.component?.className
            ?: error("a guest launch intent needs an explicit component")
        val activityInfo = GuestInfoFactory.activityInfo(spec, className, env, userId)
        val routing = router.route(vuid, activityInfo.processName ?: spec.processName, translucent = StubActivityPolicy.isTranslucentTheme(activityInfo.theme))
            ?: return null
        // A new identity takes this slot (a fresh slot, or an evicted idle guest's): any :pN process
        // still alive there belongs to someone else — an evicted guest, one left from an earlier
        // session, or one the pool lost track of — and must die first, or the new guest lands in a
        // process still bound to the old one (docs/01 §8).
        if (routing.grant.started && !SlotProcesses.kill(appContext, routing.grant.slot)) {
            io.github.jacksonlin_labs.vessel.core.server.VesselServer.activities {
                it.releaseSlot(vuid.value, activityInfo.processName ?: spec.processName)
            }
            return null
        }
        val stub = Intent()
            .setClassName(hostPackage, routing.stub.activityClassName)
            .setFlags(realIntent.flags)
            .setData(Uri.Builder().scheme(DOCUMENT_SCHEME).authority(vuid.value.toString()).appendPath(spec.packageName).build())
        LaunchStash.stash(stub, LaunchRecord(realIntent, activityInfo, vuid.value, spec.activityThemes))
        return stub
    }

    /**
     * Explicit launcher entry: build the stub launch and start it as the host. [firstFrameReport], for
     * the corpus harness, asks the inbound hook to report the guest's first frame there ([FirstFrameProbe]).
     * @throws io.github.jacksonlin_labs.vessel.client.bootstrap.EngineUnavailableException if the engine
     *   is not healthy on this device build ([EngineHealth]).
     */
    fun startActivity(
        context: Context,
        realIntent: Intent,
        vuid: Vuid,
        spec: GuestAppSpec,
        env: VEnvironment,
        userId: Int,
        firstFrameReport: String? = null,
    ): Boolean {
        // Refuse up front, naming what is broken, if an ART/bypass change broke the engine (risk R1).
        EngineHealth.requireHealthy()
        val stub = buildLaunch(realIntent, vuid, spec, env, userId) ?: return false
        firstFrameReport?.let { stub.putExtra(LaunchStash.EXTRA_FIRST_FRAME_REPORT, it) }
        // A document launch (the launcher's "open this app") gets one task per guest identity: every
        // launch into a slot names the same stub component, so the stub carries the identity as its
        // document URI — otherwise the system would match an unrelated stub task and swallow the launch.
        if (realIntent.flags and Intent.FLAG_ACTIVITY_NEW_DOCUMENT != 0) {
            stub.data = Uri.Builder().scheme(DOCUMENT_SCHEME).authority(vuid.value.toString()).appendPath(spec.packageName).build()
        }
        context.startActivity(stub)
        return true
    }

    private const val DOCUMENT_SCHEME = "vessel-guest"

    /** The current `IActivityTaskManager` instance (our proxy after [install]); for tests/diagnostics. */
    fun interceptedService(): Any? =
        SingletonMirror.get(ActivityTaskManagerMirror.iActivityTaskManagerSingleton.get())

    /**
     * Intercepts `IActivityTaskManager.startActivity` from guest code: if the launch targets a
     * registered guest and is not already rewritten, replaces the `Intent` argument with a stubbed
     * one (stashing the real launch) and forwards the call unchanged otherwise.
     */
    private object StartActivityInterceptor : MethodProxy() {
        override val name = "startActivity"

        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            replaceVpnConsentScreen(args)
            rewriteIfGuestLaunch(args)
            return callThrough(target, method, args)
        }
    }

    /**
     * A guest whose `VpnService.prepare()` Vessel answered "not consented" then opens the system VPN
     * consent screen, which would ask the user to let *Vessel* run a VPN. It is never opened: the
     * guest gets Vessel's own notice instead, which finishes with `RESULT_CANCELED` — what the guest
     * sees natively when the user declines (docs/10 §4.4, §12.6).
     */
    private fun replaceVpnConsentScreen(args: Array<Any?>) {
        val index = ArgRewrite.firstIndexOfType(args, Intent::class.java)
        val intent = args.getOrNull(index) as? Intent ?: return
        val component = intent.component
        if (!GuestVpnPolicy.isConsentScreen(component?.packageName, component?.className)) return
        args[index] = Intent().setClassName(VesselCore.hostPackageName, GuestVpnPolicy.NOTICE_ACTIVITY)
            .putExtra(GuestVpnPolicy.EXTRA_NOTICE, GuestVpnPolicy.NOTICE_VPN)
    }

    /**
     * A system Settings page a guest opens for its own package (`package:<guest>`, or the app-package
     * extra) does not exist for the system, which shows a blank page. The guest's permissions are the
     * host's (docs/04 §1), so the host's page is the true one — including a disabled switch for a
     * special access Vessel does not hold (all-files access).
     */
    private fun redirectOwnSettings(intent: Intent) {
        if (intent.action?.startsWith("android.settings.") != true) return
        val data = intent.data
        if (data?.scheme == "package" && data.schemeSpecificPart?.let(GuestPackages::find) != null)
            intent.setDataAndType(Uri.fromParts("package", hostPackage, null), intent.type)
        for (key in listOf(android.provider.Settings.EXTRA_APP_PACKAGE, "app_package"))
            if (intent.getStringExtra(key)?.let(GuestPackages::find) != null) intent.putExtra(key, hostPackage)
    }

    private fun rewriteIfGuestLaunch(args: Array<Any?>) {
        if (!routerReady) return
        val index = ArgRewrite.firstIndexOfType(args, Intent::class.java)
        if (index < 0) return
        val intent = args[index] as? Intent ?: return
        if (LaunchStash.isStashed(intent)) return // already a stub launch
        redirectOwnSettings(intent)
        val component = intent.component ?: return
        // Inside a :pN process: a guest launching one of its own Activities stays in this process,
        // on this process's own stub slot, as this clone (docs/02 §3). Checked first: the server's
        // set may hold several clones of the package.
        val running = RunningGuest.find(component.packageName)
        val slot = if (VesselCore.attached) VesselCore.identity.stubSlot else null
        if (running != null && slot != null) {
            // The same guest, but an Activity declared in another of its processes: that process's
            // own slot, as this clone (docs/01 §2).
            val ref = GuestRecords.byVuid(running.vuid)?.let(GuestRecords::refOf)
            if (ref != null && ref.spec.processOf(component.className) != running.template.processName) {
                args[index] = buildLaunch(intent, ref.vuid, ref.spec, ref.env, ref.userId) ?: return
                return
            }
        }
        if (running == null || slot == null) {
            // Any other guest — installed by this process or another (the server's set).
            val ref = GuestRegistry.find(component.packageName) ?: return
            args[index] = buildLaunch(intent, ref.vuid, ref.spec, ref.env, ref.userId) ?: return
            return
        }
        val info = RunningGuest.activityInfoFor(running, component.className)
        // Every guest Activity in a slot is the same stub class to the system, so SINGLE_TOP toward
        // another guest class would be delivered to the caller's onNewIntent instead of creating the
        // target (K-9 forwarding from MainActivity and finishing: nothing was left on screen).
        val flags = if (intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0 && component.className != RunningGuest.resumedClass)
            intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP.inv() else intent.flags
        val stub = Intent()
            .setClassName(hostPackage, StubActivityPolicy(hostPackage).choose(slot, translucent = false).activityClassName)
            .setFlags(flags)
        LaunchStash.stash(stub, LaunchRecord(intent, info, running.vuid, running.activityThemes))
        args[index] = stub
    }
}
