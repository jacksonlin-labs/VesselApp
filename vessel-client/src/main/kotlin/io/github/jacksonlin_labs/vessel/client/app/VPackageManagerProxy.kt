/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ComponentInfo
import android.content.pm.ProviderInfo
import android.os.Bundle
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.BaseParceledListSliceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IPackageInstallerMirror
import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.hook.proxy.InvocationStub
import io.github.jacksonlin_labs.vessel.hook.proxy.MethodProxy
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method

/**
 * Proxies the process-wide `IPackageManager` client singleton (`ActivityThread.sPackageManager`,
 * docs/02 §2) so the framework's own guest-package queries are answered from Vessel's set instead
 * of the real system's, which has never heard of the guest.
 *
 * It covers the calls the Application builder trips over: `LoadedApk` validates the package via
 * `getPackageInfo` while creating the guest `Application`, and would otherwise throw "is package not
 * installed?". For a registered guest ([GuestPackages]) we return a minimal fabricated
 * `PackageInfo`/`ApplicationInfo`. Real-system query results are filtered for phone-app privacy
 * inside guest processes (docs/02 §6); the host retains its normal view.
 *
 * Installed through the [HookRegistry][io.github.jacksonlin_labs.vessel.client.hook.HookRegistry]
 * as the `"package"` service hook (seam: `ActivityThread.sPackageManager`); this object now
 * contributes only the dispatching handler.
 */
object VPackageManagerProxy {

    /** The dispatching handler for the `"package"` hook, passing non-guest calls through to [real]. */
    fun handler(real: Any): InvocationHandler =
        InvocationStub(real).addProxies(
            GetPackageInfo,
            GetApplicationInfo,
            GetPackageUid,
            ListQuery("getInstalledPackages"),
            ListQuery("getInstalledApplications"),
            QueryIntent("queryIntentServices", ComponentType.SERVICE),
            QueryIntent("queryIntentActivities", ComponentType.ACTIVITY),
            ListQuery("queryIntentReceivers"),
            ListQuery("queryIntentContentProviders"),
            ResolveQuery("resolveIntent"),
            ResolveQuery("resolveService"),
            ComponentInfoQuery("getProviderInfo", ComponentType.PROVIDER),
            ComponentInfoQuery("getServiceInfo", ComponentType.SERVICE),
            ComponentInfoQuery("getActivityInfo", ComponentType.ACTIVITY),
            ComponentInfoQuery("getReceiverInfo", ComponentType.RECEIVER),
            GetComponentEnabledSetting,
            SetComponentEnabledSetting,
            GetPackageInstaller,
            ResolveContentProvider,
            UidNames("getNameForUid"),
            UidNames("getPackagesForUid"),
        )

    private fun applicationInfo(result: Any?): ApplicationInfo? = when (result) {
        is ApplicationInfo -> result
        is PackageInfo -> result.applicationInfo
        is ComponentInfo -> result.applicationInfo
        is ResolveInfo -> result.activityInfo?.applicationInfo ?: result.serviceInfo?.applicationInfo
            ?: result.providerInfo?.applicationInfo
        else -> null
    }

    private fun filterInfo(result: Any?): Any? =
        result.takeUnless { PhoneAppVisibility.hidden(applicationInfo(it)) }

    private fun filterList(result: Any?): Any? {
        if (result == null || GuestProcess.current == null) return result
        val current = BaseParceledListSliceMirror.mList.get(result) ?: return result
        val visible = current.filterNot { PhoneAppVisibility.hidden(applicationInfo(it)) }
        if (visible.size != current.size) BaseParceledListSliceMirror.mList.set(result, ArrayList(visible))
        return result
    }

    private class ListQuery(override val name: String) : MethodProxy() {
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? =
            filterList(callThrough(target, method, args))
    }

    private class ResolveQuery(override val name: String) : MethodProxy() {
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? =
            filterInfo(callThrough(target, method, args))
    }

    /**
     * Inside a guest process, its own UID (the host's) names the guest, as an app's own UID does
     * natively: apps verify a caller with `getNameForUid(Binder.getCallingUid()) == getPackageName()`
     * (Nextcloud's own provider returned a null Cursor for every in-app query otherwise).
     * `getPackagesForUid` keeps the host package after the guest's, for framework code that looks
     * for it. Other UIDs, and the host and `:core` processes, pass through.
     */
    private class UidNames(override val name: String) : MethodProxy() {
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val uid = args.firstOrNull() as? Int
            val guest = if (uid == android.os.Process.myUid() && io.github.jacksonlin_labs.vessel.client.bootstrap.GuestProcess.current != null)
                VClient.boundPackages().firstOrNull() else null
            guest ?: return callThrough(target, method, args)
            return if (name == "getNameForUid") guest else
                ((listOf(guest) + ((callThrough(target, method, args) as? Array<*>)?.filterIsInstance<String>().orEmpty())).distinct().toTypedArray())
        }
    }

    /** `getPackageInstaller()`: the installer client names the calling package too; it carries the host. */
    private object GetPackageInstaller : MethodProxy() {
        override val name = "getPackageInstaller"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val real = callThrough(target, method, args) ?: return null
            if (!VesselCore.attached) return real
            val type = IPackageInstallerMirror.type
            return java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type), HostIdentityHandler(real, VesselCore.hostPackageName))
        }
    }

    /**
     * A guest's own component enabled states (an app toggling its launcher alias or an optional
     * component): the real system has no such component and throws, so they are kept here, per
     * process (docs/02 §6). Default: as the manifest declares.
     */
    private val componentStates = java.util.concurrent.ConcurrentHashMap<ComponentName, Int>()

    private object GetComponentEnabledSetting : MethodProxy() {
        override val name = "getComponentEnabledSetting"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val cn = args.firstOrNull { it is ComponentName } as? ComponentName ?: return callThrough(target, method, args)
            if (GuestPackages.find(cn.packageName) == null) return callThrough(target, method, args)
            return componentStates[cn] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
    }

    private object SetComponentEnabledSetting : MethodProxy() {
        override val name = "setComponentEnabledSetting"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val cn = args.firstOrNull { it is ComponentName } as? ComponentName ?: return callThrough(target, method, args)
            if (GuestPackages.find(cn.packageName) == null) return callThrough(target, method, args)
            (args.firstOrNull { it is Int } as? Int)?.let { componentStates[cn] = it }
            return null
        }
    }

    /**
     * `get{Provider,Service,Activity,Receiver}Info(ComponentName, flags, userId)` for one of a guest's
     * own components, answered from its manifest (with `<meta-data>`) — the real system would throw
     * `NameNotFoundException`. Most visibly `androidx.startup`, whose `InitializationProvider` reads
     * its initializer list this way before the guest's Application runs (docs/02 §4).
     */
    private class ComponentInfoQuery(override val name: String, private val type: ComponentType) : MethodProxy() {
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val cn = args.firstOrNull { it is ComponentName } as? ComponentName ?: return callThrough(target, method, args)
            val appInfo = GuestPackages.find(cn.packageName) ?: return filterInfo(callThrough(target, method, args))
            val c = GuestManifests.of(appInfo)?.components?.firstOrNull { it.type == type && it.className == cn.className }
                ?: return filterInfo(callThrough(target, method, args))
            return componentInfo(appInfo, c, type)
        }
    }

    /** One of a guest's own components as the platform describes it, with its `<meta-data>`. */
    private fun componentInfo(appInfo: ApplicationInfo, c: io.github.jacksonlin_labs.vessel.pm.model.VComponent, type: ComponentType): ComponentInfo {
            val meta = GuestManifests.bundleOf(c.metaData)
            val info: ComponentInfo = when (type) {
                ComponentType.PROVIDER -> ProviderInfo().apply {
                    authority = c.authority; grantUriPermissions = c.grantUriPermissions
                    readPermission = c.readPermission ?: c.permission; writePermission = c.writePermission ?: c.permission
                }
                ComponentType.SERVICE -> ServiceInfo()
                ComponentType.ACTIVITY, ComponentType.RECEIVER -> ActivityInfo().apply { theme = c.theme }
            }.apply { labelRes = c.labelRes; icon = c.icon }
            return info.apply {
                packageName = appInfo.packageName; name = c.runnableClassName; applicationInfo = appInfo
                exported = c.exported; enabled = true; processName = appInfo.processName; metaData = meta
            }
    }

    /**
     * `resolveContentProvider(authority, flags, userId)` for a guest's own authority, from its
     * manifest. androidx `FileProvider` (and LeakCanary's copy in AnkiDroid) reads its paths
     * `<meta-data>` this way when attached; unanswered, the provider failed to install and the app's
     * own file sharing could not work.
     */
    private object ResolveContentProvider : MethodProxy() {
        override val name = "resolveContentProvider"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val authority = args.firstOrNull() as? String ?: return callThrough(target, method, args)
            for (appInfo in GuestPackages.all()) {
                val c = GuestManifests.of(appInfo)?.components?.firstOrNull {
                    it.type == ComponentType.PROVIDER && it.authority?.split(';')?.contains(authority) == true
                } ?: continue
                return componentInfo(appInfo, c, ComponentType.PROVIDER)
            }
            return filterInfo(callThrough(target, method, args))
        }
    }

    /**
     * `queryIntent{Services,Activities}(intent, …)` (API 31+: returns a `ParceledListSlice`). The real
     * system has never seen a guest's components, so an intent aimed at a guest package (by package
     * or component) is answered from the guest's own manifest — e.g. media3 resolving its
     * `MediaSessionService`, or an app checking which of its Activities handle an action. The guest's
     * matches are appended after filtering the real result for phone-app privacy.
     */
    private class QueryIntent(override val name: String, private val type: ComponentType) : MethodProxy() {
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val result = filterList(callThrough(target, method, args))
            val intent = args.firstOrNull { it is Intent } as? Intent ?: return result
            val pkg = intent.component?.packageName ?: intent.`package` ?: return result
            val appInfo = GuestPackages.find(pkg) ?: return result
            val matches = guestMatches(appInfo, intent, type)
            if (matches.isEmpty() || result == null) return result
            val current = BaseParceledListSliceMirror.mList.get(result) ?: emptyList<Any?>()
            BaseParceledListSliceMirror.mList.set(result, ArrayList<Any?>(current).apply { addAll(matches) })
            return result
        }
    }

    private fun guestMatches(appInfo: ApplicationInfo, intent: Intent, type: ComponentType): List<ResolveInfo> {
        val manifest = GuestManifests.of(appInfo) ?: return emptyList()
        return manifest.components
            .filter { it.type == type && it.targetActivity == null }
            .filter { c ->
                intent.component?.let { it.className == c.className }
                    ?: (intent.action != null && intent.action in c.intentActions)
            }
            .map { c ->
                ResolveInfo().apply {
                    if (type == ComponentType.SERVICE) {
                        serviceInfo = ServiceInfo().apply {
                            packageName = appInfo.packageName; name = c.className; applicationInfo = appInfo
                            exported = c.exported; enabled = true; processName = appInfo.processName
                        }
                    } else {
                        activityInfo = ActivityInfo().apply {
                            packageName = appInfo.packageName; name = c.className; applicationInfo = appInfo
                            exported = c.exported; enabled = true; processName = appInfo.processName; theme = c.theme
                        }
                    }
                }
            }
    }

    /** `getPackageInfo(packageName, flags, userId)` → a fabricated `PackageInfo` for a guest. */
    private object GetPackageInfo : MethodProxy() {
        override val name = "getPackageInfo"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            guestAppInfo(args)?.let { return packageInfoFor(it, (args.getOrNull(1) as? Number)?.toLong() ?: 0L) }
            return filterInfo(callThrough(target, method, args))
        }
    }

    /** `getApplicationInfo(packageName, flags, userId)` → the guest's own `ApplicationInfo`. */
    private object GetApplicationInfo : MethodProxy() {
        override val name = "getApplicationInfo"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            guestAppInfo(args)?.let { return it }
            return filterInfo(callThrough(target, method, args))
        }
    }

    private object GetPackageUid : MethodProxy() {
        override val name = "getPackageUid"
        override fun invoke(target: Any?, method: Method, args: Array<Any?>): Any? {
            val result = callThrough(target, method, args)
            if (!VesselCore.attached || GuestProcess.current == null || PhoneAppVisibility.showPhoneApps ||
                guestAppInfo(args) != null || (result as? Int ?: -1) < 0) return result
            val pkg = args.firstOrNull { it is String } as? String ?: return result
            if (pkg == VesselCore.hostPackageName || pkg == "android") return result
            // Use the real interface, preserving userId and the API's int/long flag type.
            val lookup = method.declaringClass.methods.firstOrNull {
                it.name == "getApplicationInfo" && it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] in arrayOf(Int::class.javaPrimitiveType, Long::class.javaPrimitiveType) &&
                    it.parameterTypes[2] == Int::class.javaPrimitiveType
            } ?: return result
            val flags: Any = if (lookup.parameterTypes[1] == Long::class.javaPrimitiveType) 0L else 0
            val userId = args.lastOrNull { it is Int } ?: return result
            val info = callThrough(target, lookup, arrayOf(pkg, flags, userId)) as? ApplicationInfo
            return if (PhoneAppVisibility.hidden(info)) -1 else result
        }
    }

    /** The registered guest `ApplicationInfo` named by the call's first String argument, or null. */
    private fun guestAppInfo(args: Array<Any?>): ApplicationInfo? =
        (args.getOrNull(0) as? String)?.let(GuestPackages::find)

    private fun packageInfoFor(appInfo: ApplicationInfo, flags: Long): PackageInfo = PackageInfo().apply {
        packageName = appInfo.packageName
        applicationInfo = appInfo
        // The installed splits, as Play Core / SplitCompat read them to learn which modules are present.
        appInfo.splitNames?.let { names -> splitNames = names; splitRevisionCodes = IntArray(names.size) }
        // sharedUserId left null: LoadedApk.initializeJavaContextClassLoader then uses the guest's
        // own classloader (non-shared path) — the behaviour the engine needs (docs/02 §4).

        // Version, install time and requested permissions as the platform reports them for an
        // installed package, read from the guest's own APK. Apps use versionName for about screens
        // and debug gates (a null one crashed Shattered Pixel Dungeon at its first scene).
        manifestInfo(appInfo.sourceDir)?.let { apk ->
            versionName = apk.versionName
            longVersionCode = apk.longVersionCode
            // Permissions Vessel withholds (all-files access, SMS, ...) can never be granted to a guest,
            // so they are not reported as requested: apps then take their no-permission path
            // (AnkiDroid keeps its collection in app storage instead of insisting on all-files access).
            if (flags and PackageManager.GET_PERMISSIONS.toLong() != 0L) apk.requestedPermissions
                ?.filterNot { it in io.github.jacksonlin_labs.vessel.pm.install.HostPermissions.WITHHELD }?.toTypedArray()?.let { requested ->
                requestedPermissions = requested
                // Guests run under the host UID, so a guest holds exactly what the host was granted.
                requestedPermissionsFlags = IntArray(requested.size) { i ->
                    if (VesselCore.attached && VesselCore.hostContext.checkSelfPermission(requested[i]) == PackageManager.PERMISSION_GRANTED)
                        PackageInfo.REQUESTED_PERMISSION_GRANTED else 0
                }
            }
        }
        java.io.File(appInfo.sourceDir).lastModified().takeIf { it > 0 }?.let { firstInstallTime = it; lastUpdateTime = it }

        // The guest's own components, when asked for (docs/10 §12.1). Gecko counts its
        // content-process services from `services`; null made it throw before any child started.
        GuestManifests.of(appInfo)?.components?.let { all ->
            fun of(type: ComponentType) = all.filter { it.type == type && it.targetActivity == null }
                .map { c -> componentInfo(appInfo, c, type).also { it.processName = c.processName ?: appInfo.processName } }
            if (flags and PackageManager.GET_SERVICES.toLong() != 0L) services = of(ComponentType.SERVICE).map { it as ServiceInfo }.toTypedArray()
            if (flags and PackageManager.GET_ACTIVITIES.toLong() != 0L) activities = of(ComponentType.ACTIVITY).map { it as ActivityInfo }.toTypedArray()
            if (flags and PackageManager.GET_RECEIVERS.toLong() != 0L) receivers = of(ComponentType.RECEIVER).map { it as ActivityInfo }.toTypedArray()
            if (flags and PackageManager.GET_PROVIDERS.toLong() != 0L) providers = of(ComponentType.PROVIDER).map { it as ProviderInfo }.toTypedArray()
        }

        // Signatures are the guest APK's REAL ones (docs/02 §6, docs/04 §6), read from the installed
        // APK itself — never the host's and never fabricated, so signature/licence checks see the truth.
        val sigFlags = flags and SIGNATURE_FLAGS
        if (sigFlags != 0L) {
            realSigning(appInfo.sourceDir, sigFlags)?.let {
                signatures = it.signatures
                signingInfo = it.signingInfo
            }
        }
    }

    private val manifests = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, PackageInfo>>()

    /** The guest APK's manifest-level facts, parsed once per installed file version. */
    private fun manifestInfo(apkPath: String): PackageInfo? {
        val stamp = java.io.File(apkPath).lastModified()
        manifests[apkPath]?.takeIf { it.first == stamp }?.let { return it.second }
        return realSigning(apkPath, PackageManager.GET_PERMISSIONS.toLong())?.also { manifests[apkPath] = stamp to it }
    }

    /** Parse [apkPath]'s signing block in-process (public `getPackageArchiveInfo`; no binder call). */
    private fun realSigning(apkPath: String, flags: Long): PackageInfo? {
        if (!VesselCore.attached) return null
        val pm = VesselCore.hostContext.packageManager
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(flags))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkPath, flags.toInt())
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private const val SIGNATURE_FLAGS = (PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES).toLong()
}
