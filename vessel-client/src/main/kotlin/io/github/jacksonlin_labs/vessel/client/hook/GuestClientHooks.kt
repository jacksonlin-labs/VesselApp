/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import android.app.ActivityManager
import io.github.jacksonlin_labs.vessel.client.activity.GuestTaskDescription
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.GuestContentObservers
import io.github.jacksonlin_labs.vessel.client.app.HostIdentityHandler
import io.github.jacksonlin_labs.vessel.client.app.VAmIdentityProxy
import io.github.jacksonlin_labs.vessel.client.app.VAppOpsProxy
import io.github.jacksonlin_labs.vessel.client.app.VAppWidgetProxy
import io.github.jacksonlin_labs.vessel.client.app.VNotificationManagerProxy
import io.github.jacksonlin_labs.vessel.client.app.VPackageManagerProxy
import io.github.jacksonlin_labs.vessel.client.job.VJobScheduler
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityClientControllerSingletonMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityClientMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityTaskManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ActivityThreadMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAlarmManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAlarmManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ISessionManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IConnectivityManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IConnectivityManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IVpnManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IVpnManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.INfcAdapterMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.INfcAdapterStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.INsdManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.INsdManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IShortcutServiceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IShortcutServiceStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IRoleManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IRoleManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAccountManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAccountManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IClipboardMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IClipboardStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IInputMethodManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IInputMethodManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAudioServiceMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAudioServiceStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAutoFillManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IAutoFillManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IRestrictionsManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IRestrictionsManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ILocaleManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ILocaleManagerStubMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.UriGrantsManagerMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ISessionMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.ISessionManagerStubMirror
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * The Phase-0/1 system-service-client proxy roster (docs/02 §2) and the single place it is wired
 * into the [HookRegistry]. Each entry names the service, its seam, its SDK range, and the handler
 * that does the per-service work; the registry owns the install mechanics and SDK gate.
 *
 * Today the roster covers the singletons the activity-launch path needs plus the Android 11/12+
 * permission-manager and activity-client clients (P2.1); it is the structure
 * the full ~40-service roster (P1.1) grows into — a new service is one more [ServiceHook] here.
 * [ensureInstalled] is idempotent and retried from several bootstrap points, since a singleton may
 * not exist yet the first time (e.g. `sPackageManager` before the process touches the PM).
 */
object GuestClientHooks {

    @Volatile
    private var configured = false

    /** Configure the roster once (keyed to [hostPackage]) and (re)install any pending hooks. */
    fun ensureInstalled(hostPackage: String) {
        if (!configured) {
            synchronized(this) {
                if (!configured) {
                    HookRegistry.configure(roster(hostPackage))
                    configured = true
                }
            }
        }
        HookRegistry.install()
        // The job-scheduler client has no process-wide singleton, so it is hooked separately via
        // the ServiceManager binder cache rather than through a ServiceHook (docs/02 §5). The
        // notification client is lazily created, so it is forced and wrapped on its own (docs/02 §5, §9).
        VJobScheduler.install(hostPackage)
        VNotificationManagerProxy.install(hostPackage)
        VAppOpsProxy.install(hostPackage)
        VAppWidgetProxy.install(hostPackage)
        GuestContentObservers.install(hostPackage)
        identityBinderHooks(hostPackage).forEach { it.install() }
    }

    @Volatile
    private var binderHooks: List<BinderCacheHook>? = null

    /**
     * Identity-only clients hooked through the binder cache (no singleton): a guest's calls name the
     * guest package, which the real service rejects against the host UID (docs/02 §8).
     */
    private fun identityBinderHooks(hostPackage: String): List<BinderCacheHook> =
        binderHooks ?: synchronized(this) {
            binderHooks ?: listOf(
                // Media sessions (MediaSession / media3 MediaSessionService create one in onCreate).
                BinderCacheHook(
                    serviceName = "media_session",
                    descriptor = "android.media.session.ISessionManager",
                    iface = { ISessionManagerMirror.type },
                    asInterface = ISessionManagerStubMirror::asInterface,
                ) { real ->
                    // The session it creates carries the package on its own calls too (API 31+:
                    // setMediaButtonReceiver checks it against the session's — the host).
                    HostIdentityHandler(real, hostPackage) { method, result ->
                        if (method.name == "createSession" && result != null) {
                            Proxy.newProxyInstance(ISessionMirror.type.classLoader, arrayOf(ISessionMirror.type), HostIdentityHandler(result, hostPackage))
                        } else {
                            null
                        }
                    }
                },
                // Alarms: set/cancel/canScheduleExactAlarms name the calling package (API 31 rejects
                // canScheduleExactAlarms for a package the UID does not own).
                BinderCacheHook(
                    serviceName = "alarm",
                    descriptor = "android.app.IAlarmManager",
                    iface = { IAlarmManagerMirror.type },
                    asInterface = IAlarmManagerStubMirror::asInterface,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                // Found by the app corpus: connectivity, shortcuts, roles, accounts, app restrictions,
                // per-app locales — each names the calling package (docs/03 §4 category 2).
                BinderCacheHook(
                    serviceName = "connectivity",
                    descriptor = "android.net.IConnectivityManager",
                    iface = { IConnectivityManagerMirror.type },
                    asInterface = IConnectivityManagerStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real ->
                    val identity = HostIdentityHandler(real, hostPackage)
                    // Experiment (docs/10 N0): a redirected guest sees no device proxy (a Wi-Fi proxy
                    // setting); Gecko reads it through ConnectivityManager.getDefaultProxy().
                    java.lang.reflect.InvocationHandler { proxy, method, args ->
                        if (io.github.jacksonlin_labs.vessel.client.app.GuestNetRoute.hidesDeviceProxy &&
                            method.name in setOf("getProxyForNetwork", "getGlobalProxy")) null
                        else identity.invoke(proxy, method, args)
                    }
                },
                // VPN: answered by Vessel itself, never forwarded with a rewritten identity (docs/10 §12.6).
                BinderCacheHook(
                    serviceName = "vpn_management",
                    descriptor = "android.net.IVpnManager",
                    iface = { IVpnManagerMirror.type },
                    asInterface = IVpnManagerStubMirror::asInterface,
                    sinceSdk = 31,
                ) { real -> GuestVpnHandler(real) },
                // NFC: reader mode names the calling package (absent on devices without NFC).
                BinderCacheHook(
                    serviceName = "nfc",
                    descriptor = "android.nfc.INfcAdapter",
                    iface = { INfcAdapterMirror.type },
                    asInterface = INfcAdapterStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                // Network service discovery: the connectivity module checks `connect`'s package (it is
                // a mainline module, so this follows the module's version, not the API level).
                BinderCacheHook(
                    serviceName = "servicediscovery",
                    descriptor = "android.net.nsd.INsdManager",
                    iface = { INsdManagerMirror.type },
                    asInterface = INsdManagerStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                BinderCacheHook(
                    serviceName = "shortcut",
                    descriptor = "android.content.pm.IShortcutService",
                    iface = { IShortcutServiceMirror.type },
                    asInterface = IShortcutServiceStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> GuestShortcuts.handler(real, hostPackage) },
                BinderCacheHook(
                    serviceName = "role",
                    descriptor = "android.app.role.IRoleManager",
                    iface = { IRoleManagerMirror.type },
                    asInterface = IRoleManagerStubMirror::asInterface,
                    sinceSdk = 29,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                BinderCacheHook(
                    serviceName = "account",
                    descriptor = "android.accounts.IAccountManager",
                    iface = { IAccountManagerMirror.type },
                    asInterface = IAccountManagerStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                // Clipboard: hasPrimaryClip/getPrimaryClip name the calling package. TextView asks
                // whether it can paste whenever a text field is described for accessibility or
                // long-pressed, so without this a guest crashed under TalkBack (found with AnkiDroid).
                BinderCacheHook(
                    serviceName = "clipboard",
                    descriptor = "android.content.IClipboard",
                    iface = { IClipboardMirror.type },
                    asInterface = IClipboardStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                // Input method: the EditorInfo a text field starts input with names the guest, and the
                // service rejects a package the UID does not own, so no keyboard ever came up in any guest.
                BinderCacheHook(
                    serviceName = "input_method",
                    descriptor = "com.android.internal.view.IInputMethodManager",
                    iface = { IInputMethodManagerMirror.type },
                    asInterface = IInputMethodManagerStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> GuestInputMethod.handler(real, hostPackage) },
                // Audio: requestAudioFocus names the calling package and the service notes
                // TAKE_AUDIO_FOCUS for it under the calling UID, so a guest that plays media threw a
                // SecurityException on its first focus request (found with Firefox).
                BinderCacheHook(
                    serviceName = "audio",
                    descriptor = "android.media.IAudioService",
                    iface = { IAudioServiceMirror.type },
                    asInterface = IAudioServiceStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                // Autofill: a guest session names a component the system cannot resolve; it is
                // reported disabled instead of timing out on the main thread (GuestAutofill).
                BinderCacheHook(
                    serviceName = "autofill",
                    descriptor = "android.view.autofill.IAutoFillManager",
                    iface = { IAutoFillManagerMirror.type },
                    asInterface = IAutoFillManagerStubMirror::asInterface,
                    sinceSdk = 26,
                ) { real -> GuestAutofill.handler(real, hostPackage) },
                BinderCacheHook(
                    serviceName = "restrictions",
                    descriptor = "android.content.IRestrictionsManager",
                    iface = { IRestrictionsManagerMirror.type },
                    asInterface = IRestrictionsManagerStubMirror::asInterface,
                    sinceSdk = 1,
                ) { real -> HostIdentityHandler(real, hostPackage) },
                BinderCacheHook(
                    serviceName = "locale",
                    descriptor = "android.app.ILocaleManager",
                    iface = { ILocaleManagerMirror.type },
                    asInterface = ILocaleManagerStubMirror::asInterface,
                    sinceSdk = 33,
                ) { real -> HostIdentityHandler(real, hostPackage) },
            ).filter { it.appliesHere }.also { binderHooks = it }
        }

    /** Host identity on every call, plus the guest's label/icon filled into its task descriptions. */
    private fun activityClientHandler(real: Any, hostPackage: String): InvocationHandler {
        val identity = HostIdentityHandler(real, hostPackage)
        return InvocationHandler { proxy, method, args ->
            if (method.name.startsWith("setTaskDescription") && args != null) {
                for (i in args.indices) {
                    (args[i] as? ActivityManager.TaskDescription)?.let { args[i] = GuestTaskDescription.fill(it) }
                }
            }
            identity.invoke(proxy, method, args)
        }
    }

    private fun roster(hostPackage: String): List<ServiceHook> = listOf(
        // PackageManager client: answer the framework's guest-package queries (docs/02 §4, §6).
        ServiceHook(
            name = "package",
            seam = ClientSeam.StaticField(ActivityThreadMirror.sPackageManager),
        ) { real -> VPackageManagerProxy.handler(real) },

        // ActivityManager client: carry the host identity on a guest's outbound calls (docs/02 §8).
        ServiceHook(
            name = "activity",
            seam = ClientSeam.Singleton(ActivityManagerMirror.iActivityManagerSingleton),
        ) { real -> VAmIdentityProxy.handler(real, hostPackage) },

        // ActivityTaskManager client: intercept startActivity (Android 10+, docs/02 §2–§3).
        ServiceHook(
            name = "activity_task",
            seam = ClientSeam.Singleton(ActivityTaskManagerMirror.iActivityTaskManagerSingleton),
            sinceSdk = 29,
        ) { real -> VActivityManager.taskManagerHandler(real) },

        // ActivityClientController (Android 12+): the controller an Activity calls directly. Its
        // singleton has the mKnownInstance fast-path cache, so both are replaced (docs/02 §2).
        ServiceHook(
            name = "activity_client",
            seam = ClientSeam.CachedSingleton(
                ActivityClientMirror.interfaceSingleton,
                ActivityClientControllerSingletonMirror.mKnownInstance,
            ),
            sinceSdk = 31,
        ) { real -> activityClientHandler(real, hostPackage) },

        // URI grants (Android 10+): persisted-URI-permission calls name the calling package (docs/02 §8).
        ServiceHook(
            name = "uri_grants",
            seam = ClientSeam.Singleton(UriGrantsManagerMirror.iUriGrantsManagerSingleton),
            sinceSdk = 29,
        ) { real -> HostIdentityHandler(real, hostPackage) },

        // Permission-manager client (Android 11+): guest-package arguments carry the host (docs/02 §8).
        ServiceHook(
            name = "permissionmgr",
            seam = ClientSeam.StaticField(ActivityThreadMirror.sPermissionManager, ActivityThreadMirror::getPermissionManager),
            sinceSdk = 30,
        ) { real -> HostIdentityHandler(real, hostPackage) },
    )
}
