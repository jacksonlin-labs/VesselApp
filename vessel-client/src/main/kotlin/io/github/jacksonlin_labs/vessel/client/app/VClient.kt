/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import android.app.Application
import android.content.pm.ApplicationInfo
import io.github.jacksonlin_labs.vessel.client.activity.GuestTaskDescription
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessClassifier
import io.github.jacksonlin_labs.vessel.client.hook.GuestClientHooks
import io.github.jacksonlin_labs.vessel.client.receiver.VReceiverManager
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.AppBindDataMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.CompatibilityInfoMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.LoadedApkMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ProcessMirror
import io.github.jacksonlin_labs.vessel.core.env.WebViewNamespace
import io.github.jacksonlin_labs.vessel.core.process.IsolatedInstances
import io.github.jacksonlin_labs.vessel.core.env.WebViewStorage

/**
 * Builds, inside a guest process, the runtime objects that make the process *be* the guest
 * (docs/02 §4): the guest `LoadedApk` (code, resources, classloader) and its `Application`.
 *
 * The mechanism rides the framework's own factory. `getPackageInfoNoCheck` constructs a
 * `LoadedApk` for the guest `ApplicationInfo` **and caches it in `ActivityThread` keyed by the
 * guest package name** — so when the real system later launches the (restored) guest Activity,
 * `ActivityThread.getPackageInfo` returns this same `LoadedApk`, instantiating the guest class
 * from the guest classloader. `makeApplication` then creates the guest `Application` (and runs
 * its `onCreate`, since the current `Instrumentation` is passed).
 *
 * Idempotent per package within the process (a `:pN` process hosts one guest identity in Phase 0);
 * the inbound activity hook calls [bindApplication] when the process is fresh (docs/02 §3).
 */
object VClient {

    private val lock = Any()
    private val applications = HashMap<String, Application>()

    /** True if the guest [packageName]'s Application is already bound in this process. */
    private val boundRevisions = mutableMapOf<String, String>()

    /** The argv block has a fixed size; a name that does not fit is not set, rather than cut short. */
    private fun setCmdline(cmdline: String, stubName: String) {
        runCatching {
            ProcessMirror.setArgV0(cmdline)
            if (java.io.File("/proc/self/cmdline").readText().trimEnd('\u0000') != cmdline) ProcessMirror.setArgV0(stubName)
        }
    }

    fun isBound(packageName: String): Boolean = synchronized(lock) { packageName in applications }

    /** The guest Application bound for [packageName], or null if [bindApplication] has not run. */
    fun application(packageName: String): Application? = synchronized(lock) { applications[packageName] }

    /** The guest packages bound in this process (one, except for a guest sharing a process name). */
    fun boundPackages(): List<String> = synchronized(lock) { applications.keys.toList() }

    /**
     * Bind the guest [appInfo]'s `Application` in this process, or return the already-bound one.
     * [processName] is the guest process this `:pN` hosts — the application's default one, or a
     * component's own `android:process` (docs/01 §2); it is what the guest's
     * `Application.getProcessName()` then reports, and which of its content providers install here.
     * [processKey] is the slot table's name for this process: [processName], or for an isolated
     * Service instance its own key ([IsolatedInstances]), which has no content providers.
     * @throws IllegalStateException if there is no current `ActivityThread` (not in an app process).
     */
    fun bindApplication(
        appInfo: ApplicationInfo,
        processName: String = appInfo.processName ?: appInfo.packageName,
        vuid: Int? = null,
        processKey: String = processName,
    ): Application = synchronized(lock) {
        if (VesselCore.attached && VesselCore.identity.stubSlot != null) {
            val record = checkNotNull(vuid?.let(GuestRecords::byVuid)) { "guest is no longer registered" }
            check(record.available && record.packageName == appInfo.packageName &&
                record.env.dataDir(record.userId, record.packageName).absolutePath == appInfo.dataDir) { "guest identity is unavailable" }
            applications[appInfo.packageName]?.let {
                check(boundRevisions[appInfo.packageName] == record.codeRevision.orEmpty()) { "共享版本已变化，请重新打开副本。" }
                return it
            }
            check(appInfo.metaData?.getString("vessel.internal.codeRevision") == record.codeRevision) { "共享版本已变化，请重新打开副本。" }
            boundRevisions[appInfo.packageName] = record.codeRevision.orEmpty()
            appInfo.metaData?.remove("vessel.internal.codeRevision")
            if (appInfo.metaData?.isEmpty == true) appInfo.metaData = null
            GuestProcess.requireAttach(record.vuid, processKey)
            GuestFileAccess.install(record)
            GuestNetRoute.install(record)
            if (record.userId == 0) io.github.jacksonlin_labs.vessel.core.server.VesselServer.packages {
                it.migrateLegacyWebView(record.vuid, processName)
            }
        }
        applications[appInfo.packageName]?.let { return it }

        // The framework validates the guest package against the PackageManager while building the
        // Application, and the guest's outbound calls must carry the host identity (docs/02 §2, §4,
        // §8). Ensure the client proxy roster (PM / AM / ATM) is installed before makeApplication.
        // The application's own <meta-data> (libraries read ApplicationInfo.metaData directly).
        if (appInfo.metaData == null) GuestManifests.of(appInfo)?.let { appInfo.metaData = GuestManifests.bundleOf(it.applicationMetaData) }
        GuestPackages.register(appInfo)
        GuestClientHooks.ensureInstalled(VesselCore.hostPackageName)
        // WebView keeps one data directory per (app, suffix) and refuses two processes at once; all
        // guest processes are the host app, so each gets its own suffix (docs/02 §4).
        android.webkit.WebView.setDataDirectorySuffix(WebViewNamespace.suffix(appInfo.dataDir, processKey))

        val activityThread = ActivityThreadMirror.current()
            ?: error("no current ActivityThread; cannot bind guest ${appInfo.packageName}")
        // The guest sees its own process name (a guest that skips init outside its main process
        // compares it with its package name). The kernel's cmdline stays the host's :pN, followed by
        // the guest process's suffix: Gecko's :media process asserts it ends with ":media" (docs/11 §2 D1).
        runCatching { ActivityThreadMirror.mBoundApplication.get(activityThread)?.let { AppBindDataMirror.processName.set(it, processName) } }
        if (VesselCore.attached) VesselCore.identity.stubSlot?.let { slot ->
            ProcessClassifier.stubCmdline(VesselCore.hostPackageName, slot, processName)?.let { setCmdline(it, ProcessClassifier.stubProcessName(VesselCore.hostPackageName, slot)) }
        }
        val compatInfo = CompatibilityInfoMirror.default.get()
        val loadedApk = ActivityThreadMirror.getPackageInfoNoCheck(activityThread, appInfo, compatInfo)
        val instrumentation = ActivityThreadMirror.mInstrumentation.get(activityThread)

        // Build the Application WITHOUT running onCreate yet (null instrumentation), so the guest's
        // content providers can be installed first — initialization providers (androidx.startup)
        // must run before Application.onCreate, as in the framework's own order (docs/02 §4).
        val application = LoadedApkMirror.makeApplication(loadedApk, false, null)
        applications[appInfo.packageName] = application
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) {
                io.github.jacksonlin_labs.vessel.client.activity.RunningGuest.resumedClass = activity.javaClass.name
                GuestProcess.current?.let { (id, process) ->
                    runCatching { GuestProcess.announce(id, process); VesselServer.activities { it.activityResumed(id) } }
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {
                io.github.jacksonlin_labs.vessel.client.activity.HCallback.ensureFirst()
            }
            override fun onActivityStarted(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, out: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        // The guest's own label and icon on its tasks in Recents (not the host stub's).
        runCatching { GuestTaskDescription.install(application) }

        // An isolated process runs no content providers (docs/10 §13).
        if (!IsolatedInstances.isInstance(processKey)) ProviderInstaller.installGuestProviders(application, appInfo, activityThread, processName, vuid)

        // Now run Application.onCreate (after providers), matching the framework order. A failure is
        // the guest's own crash; it is logged with the guest named (it used to vanish silently and
        // surface later as an unrelated NullPointerException).
        runCatching { instrumentation?.callApplicationOnCreate(application) }
            .onFailure { android.util.Log.e("VesselClient", "${appInfo.packageName}: Application.onCreate threw", it) }
        io.github.jacksonlin_labs.vessel.client.activity.HCallback.ensureFirst()

        // Register the guest's static manifest receivers dynamically (docs/02 §5). Registered on
        // the host context so the registration carries the host identity cleanly; the dispatcher
        // still instantiates the guest receiver from the guest classloader.
        val registrarContext = if (VesselCore.attached) VesselCore.hostContext else application
        VReceiverManager.registerStaticReceivers(registrarContext, appInfo, application.classLoader)
        application
    }
}
