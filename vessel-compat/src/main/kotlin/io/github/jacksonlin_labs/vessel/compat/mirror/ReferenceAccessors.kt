/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder

/**
 * Hand-written reference accessors for the load-bearing hook points (docs/01 §7,
 * docs/02 §2–§3). Their purpose is to **freeze the handle contract** so the binder-proxy
 * registry, activity engine, and other subsystems can be written against stable accessor
 * signatures before the KSP generator (rest of P0.3) exists. The generator will emit
 * accessors of exactly this shape.
 *
 * Hidden member types (`IPackageManager`, `IServiceManager`, the transaction item types)
 * are surfaced as [Any] or a public supertype; the owning classes are named only by string.
 */

/** `android.app.ActivityThread` — the per-process framework anchor. */
@MirrorClass("android.app.ActivityThread")
object ActivityThreadMirror : Mirror() {
    /** `static IPackageManager sPackageManager` — the PMS client singleton (docs/02 §2). */
    val sPackageManager = staticField<Any>("sPackageManager")

    /**
     * `static IPermissionManager sPermissionManager` (API 30+) — the permission-manager client the
     * `PermissionManager` and attribution-source check paths reach (docs/02 §2, §8). Proxied so a
     * guest-package argument carries the host package at the boundary.
     */
    val sPermissionManager = staticField<Any>("sPermissionManager", sinceSdk = 30)

    /** `static IPermissionManager getPermissionManager()` (API 30+) — creates [sPermissionManager] if null. */
    private val getPermissionManager = staticMethod("getPermissionManager", sinceSdk = 30)
    fun getPermissionManager(): Any? = getPermissionManager.invoke(null)

    /** `static ActivityThread currentActivityThread()`. */
    private val currentActivityThread = staticMethod("currentActivityThread")
    fun current(): Any? = currentActivityThread.invoke(null)

    /** `final Handler mH` — the main-thread message handler the engine hooks (docs/02 §3). */
    val mH = instanceField<Handler>("mH")

    /**
     * `final ArrayMap<IBinder, Service> mServices` — the process's live Service instances by token.
     * The FGS-timeout guard (Android 15+, docs/02 §5) looks up the guest Service a
     * `TIMEOUT_SERVICE*` message names.
     */
    val mServices = instanceField<Map<IBinder, android.app.Service>>("mServices")

    /**
     * `AppBindData mBoundApplication` — the process's bind record. Its `processName` is what
     * `Application.getProcessName()` reports; the engine sets it to the guest's own process name
     * ([AppBindDataMirror]) so a guest's "am I in my main process?" check sees its own name, not the
     * host's `:pN` (docs/02 §4). `/proc/self/cmdline` stays the host's `:pN`, followed by the guest's
     * process suffix when it has one ([ProcessMirror], docs/11 §2 D1).
     */
    val mBoundApplication = instanceField<Any>("mBoundApplication")

    /** `Instrumentation mInstrumentation` — passed to `makeApplication` so guest onCreate runs. */
    val mInstrumentation = instanceField<Instrumentation>("mInstrumentation")

    /**
     * `LoadedApk getPackageInfoNoCheck(ApplicationInfo, CompatibilityInfo)` — the framework's own
     * no-check factory the Application/LoadedApk builder uses (docs/02 §4). The two-argument form
     * is present and reachable on every target version (an extra overload arrived on API 34). The
     * returned `LoadedApk` is surfaced as [Any] and driven through [LoadedApkMirror].
     */
    private val getPackageInfoNoCheck =
        method("getPackageInfoNoCheck", ApplicationInfo::class.java, cls("android.content.res.CompatibilityInfo"))

    fun getPackageInfoNoCheck(activityThread: Any, appInfo: ApplicationInfo, compatInfo: Any): Any =
        getPackageInfoNoCheck.invoke(activityThread, appInfo, compatInfo)!!

    /**
     * `void installContentProviders(Context, List<ProviderInfo>)` — the framework's own routine that
     * instantiates each provider and runs its `onCreate` (docs/02 §4). The engine calls it for the
     * guest's providers before the guest `Application.onCreate`, so initialization providers (e.g.
     * `androidx.startup`) run in framework order.
     */
    private val installContentProviders =
        method("installContentProviders", android.content.Context::class.java, List::class.java)

    fun installContentProviders(activityThread: Any, context: android.content.Context, providers: List<*>) {
        installContentProviders.invoke(activityThread, context, providers)
    }

    /**
     * `IContentProvider acquireExistingProvider(Context, String auth, int userId, boolean stable)` —
     * a provider this process already installed, by authority. Used to publish a guest's own
     * provider to its sibling guest processes (experiment, docs/10 N0).
     */
    private val acquireExistingProvider = method(
        "acquireExistingProvider", android.content.Context::class.java, String::class.java,
        Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!,
    )

    fun acquireExistingProvider(activityThread: Any, context: android.content.Context, authority: String, userId: Int): Any? =
        acquireExistingProvider.invoke(activityThread, context, authority, userId, true)

    /**
     * `ActivityClientRecord getLaunchingActivity(IBinder token)` — **API 31–32 only** (Android 12/12L).
     * There `LaunchActivityItem.preExecute` builds the activity record from the item's intent/info on
     * the binder thread, *before* `EXECUTE_TRANSACTION` reaches `mH`, and `execute()` fetches it by
     * token; so restoring the item alone is too late and the pre-built record is patched as well
     * (docs/02 §3). API 33 moved the construction back into `execute()` (read from the API-31/32/33
     * framework.jar with dexdump; BLOCKED, so reached through the bypass).
     */
    private val getLaunchingActivity = method("getLaunchingActivity", IBinder::class.java, sinceSdk = 31, untilSdk = 32)
    fun getLaunchingActivity(activityThread: Any, token: IBinder): Any? = getLaunchingActivity.invoke(activityThread, token)
}

/**
 * `android.app.ActivityThread$ActivityClientRecord` — the client-side activity record. Patched only
 * on API 31–32, where it exists before the inbound hook runs ([ActivityThreadMirror.getLaunchingActivity]):
 * its intent, info and `LoadedApk` are re-pointed at the guest, as the item's would be.
 */
@MirrorClass("android.app.ActivityThread\$ActivityClientRecord")
object ActivityClientRecordMirror : Mirror() {
    val intent = instanceField<Intent>("intent")
    val activityInfo = instanceField<ActivityInfo>("activityInfo")
    val packageInfo = instanceField<Any>("packageInfo")
}

/**
 * `android.app.LoadedApk` — a loaded guest package's code/resources/classloader. The builder
 * turns the `LoadedApk` from `getPackageInfoNoCheck` into the guest `Application` here (docs/02
 * §4). `makeApplication(boolean, Instrumentation)` is present on every target level, API 34–37
 * (API 35 added `makeApplicationInner` beside it; the public-shaped two-argument form stays and is
 * what the engine uses — verified by the compat-accessor test on 34, 35, 36 and 37).
 */
@MirrorClass("android.app.LoadedApk")
object LoadedApkMirror : Mirror() {
    private val makeApplication =
        method("makeApplication", Boolean::class.javaPrimitiveType!!, Instrumentation::class.java)

    fun makeApplication(loadedApk: Any, forceDefaultAppClass: Boolean, instrumentation: Instrumentation?): Application =
        makeApplication.invoke(loadedApk, forceDefaultAppClass, instrumentation) as Application

    /**
     * `String mPackageName` — the package a `ContextImpl` built from this `LoadedApk` reports as
     * both its own and its op/attribution package. The engine sets it to the host so a guest's
     * contexts carry the host identity on OS calls (docs/02 §4, §8). The field is `final`; reached
     * through the bypass with `setAccessible`, which ART honors for instance fields.
     */
    val mPackageName = instanceField<String>("mPackageName")
}

/** `android.content.res.CompatibilityInfo` — its `DEFAULT_COMPATIBILITY_INFO` feeds the builder. */
@MirrorClass("android.content.res.CompatibilityInfo")
object CompatibilityInfoMirror : Mirror() {
    val default = staticField<Any>("DEFAULT_COMPATIBILITY_INFO")
}

/**
 * `android.content.pm.ApplicationInfo` — `credentialProtectedDataDir` is a hidden field the engine
 * sets when fabricating a guest's `ApplicationInfo` (docs/02 §4): `ContextImpl` resolves to
 * credential-protected storage by default, so leaving it null risks a null data dir. The public
 * fields (sourceDir, dataDir, deviceProtectedDataDir, …) are set directly without an accessor.
 */
@MirrorClass("android.content.pm.ApplicationInfo")
object ApplicationInfoMirror : Mirror() {
    val credentialProtectedDataDir = instanceField<String>("credentialProtectedDataDir")
}

/**
 * `android.app.ActivityManager` — `IActivityManagerSingleton` is the process-wide `IActivityManager`
 * client (process/service operations). Proxied as system-service-client coverage grows (docs/02 §2).
 */
@MirrorClass("android.app.ActivityManager")
object ActivityManagerMirror : Mirror() {
    val iActivityManagerSingleton = staticField<Any>("IActivityManagerSingleton")
}

/**
 * `android.app.ActivityTaskManager` — `IActivityTaskManagerSingleton` holds the process-wide
 * `IActivityTaskManager` client. Since Android 10, `Activity`/`Instrumentation` route `startActivity`
 * through **this** service (not `IActivityManager`), so it is the one the activity engine proxies
 * to intercept a guest's outbound launch (docs/02 §2–§3).
 */
@MirrorClass("android.app.ActivityTaskManager", sinceSdk = 29)
object ActivityTaskManagerMirror : Mirror() {
    val iActivityTaskManagerSingleton = staticField<Any>("IActivityTaskManagerSingleton")
}

/**
 * `android.app.UriGrantsManager` — `IUriGrantsManagerSingleton` holds the `IUriGrantsManager` client
 * behind `ContentResolver.getPersistedUriPermissions` / `takePersistableUriPermission`, whose calls
 * name the calling package (docs/02 §8). BLOCKED on API 31–37, so reached through the bypass.
 */
@MirrorClass("android.app.UriGrantsManager", sinceSdk = 29)
object UriGrantsManagerMirror : Mirror() {
    val iUriGrantsManagerSingleton = staticField<Any>("IUriGrantsManagerSingleton")
}

/**
 * `android.util.Singleton` — the lazy single-instance holder used by `IActivityManagerSingleton`
 * and other framework client singletons. The engine reads/forces `get()` and replaces `mInstance`
 * with a proxy (docs/02 §2).
 */
@MirrorClass("android.util.Singleton", sinceSdk = 21)
object SingletonMirror : Mirror() {
    val mInstance = instanceField<Any>("mInstance")
    private val get = method("get")
    fun get(singleton: Any): Any? = get.invoke(singleton)
}

/**
 * `android.app.NotificationManager` — `sService` is the process-wide `INotificationManager` client.
 * Proxied so a guest's notification calls (needed for foreground services) carry the host package
 * at the system boundary (docs/02 §5, §9).
 */
@MirrorClass("android.app.NotificationManager")
object NotificationManagerMirror : Mirror() {
    val sService = staticField<Any>("sService")

    /** `static INotificationManager getService()` — creates [sService] if null. */
    private val getService = staticMethod("getService")
    fun getService(): Any? = getService.invoke(null)
}

/**
 * `android.app.Notification` — a guest-built notification names the **guest** package in its icons
 * (`Icon(RESOURCE, pkg=guest)`) and its builder `ApplicationInfo` extra; the real SystemUI cannot
 * load resources of a package the system has never installed and crashes the posting process. The
 * notification remapper swaps them for host-loadable equivalents in place (docs/02 §9).
 */
@MirrorClass("android.app.Notification")
object NotificationMirror : Mirror() {
    val channelId = instanceField<String>("mChannelId")
    val groupKey = instanceField<String>("mGroupKey")
    val mSmallIcon = instanceField<android.graphics.drawable.Icon>("mSmallIcon")
    val mLargeIcon = instanceField<android.graphics.drawable.Icon>("mLargeIcon")

    /** `EXTRA_BUILDER_APPLICATION_INFO` — the extras key of the builder's `ApplicationInfo`. */
    val extraBuilderApplicationInfo = staticField<String>("EXTRA_BUILDER_APPLICATION_INFO")
}

/**
 * `android.app.ContentProviderHolder` — the result of `IActivityManager.getContentProvider`. Its
 * `provider` (an `IContentProvider`) is swapped for a host-identity wrapper so a guest's provider
 * calls carry the host `AttributionSource` at the system boundary (docs/02 §8).
 */
@MirrorClass("android.app.ContentProviderHolder", sinceSdk = 26)
object ContentProviderHolderMirror : Mirror() {
    val provider = instanceField<Any>("provider")

    /** `static Creator<ContentProviderHolder> CREATOR` — builds a holder for a guest's own provider binder. */
    val CREATOR = staticField<android.os.Parcelable.Creator<*>>("CREATOR")

    /**
     * A holder for [info] served by [provider] (another guest process's provider binder), with no
     * reference counting against the system, which never heard of it. Built through the class's own
     * parcel constructor: info, provider, connection, noReleaseNeeded, mLocal.
     */
    fun of(info: android.content.pm.ProviderInfo, provider: android.os.IBinder): Any {
        val parcel = android.os.Parcel.obtain()
        try {
            info.writeToParcel(parcel, 0)
            parcel.writeStrongBinder(provider)
            parcel.writeStrongBinder(null)
            parcel.writeInt(1)
            parcel.writeInt(0)
            parcel.setDataPosition(0)
            return CREATOR.get().createFromParcel(parcel)!!
        } finally {
            parcel.recycle()
        }
    }
}

/**
 * `android.app.ActivityThread$CreateServiceData` — the `CREATE_SERVICE` message payload. The
 * service engine swaps its `info` (a stub `ServiceInfo`) for the guest's own, so the framework
 * instantiates the guest Service from the guest classloader (docs/02 §5) — the same substitution
 * the activity engine does for `LaunchActivityItem.mInfo`.
 */
@MirrorClass("android.app.ActivityThread\$CreateServiceData")
object CreateServiceDataMirror : Mirror() {
    val info = instanceField<ServiceInfo>("info")
}

/**
 * `android.app.ActivityThread$ServiceArgsData` — the `SERVICE_ARGS` (`onStartCommand`) payload. The
 * engine restores its `args` from the stubbed launch to the guest's real intent (docs/02 §5).
 */
@MirrorClass("android.app.ActivityThread\$ServiceArgsData")
object ServiceArgsDataMirror : Mirror() {
    val args = instanceField<Intent>("args")
}

/**
 * `android.app.ActivityThread$BindServiceData` — the `BIND_SERVICE` payload. The engine restores
 * its `intent` from the stubbed bind to the guest's real bind intent, so the guest Service's
 * `onBind` sees it (docs/02 §5).
 */
@MirrorClass("android.app.ActivityThread\$BindServiceData")
object BindServiceDataMirror : Mirror() {
    val intent = instanceField<Intent>("intent")
}

/**
 * `android.app.job.JobInfo` — the job-scheduler multiplexer rewrites a guest's `JobInfo` in place
 * onto the host stub `JobService` (`service`) under a remapped global `jobId` (docs/02 §5). Both
 * are `final`; reached through the bypass with `setAccessible`.
 */
@MirrorClass("android.app.job.JobInfo", sinceSdk = 21)
object JobInfoMirror : Mirror() {
    val jobId = instanceField<Int>("jobId")
    val service = instanceField<ComponentName>("service")
}

/**
 * `android.app.job.JobParameters` — when a multiplexed job fires on the stub `JobService`, the
 * dispatcher rewrites `jobId` from the global id back to the guest's own, so the guest `JobService`
 * sees the id it scheduled (docs/02 §5).
 */
@MirrorClass("android.app.job.JobParameters", sinceSdk = 21)
object JobParametersMirror : Mirror() {
    val jobId = instanceField<Int>("jobId")
}

/** `android.os.ServiceManager` — `sCache` holds the process's service-binder cache (docs/02 §2). */
@MirrorClass("android.os.ServiceManager")
object ServiceManagerMirror : Mirror() {
    val sCache = staticField<MutableMap<String, IBinder>>("sCache")

    private val getService = staticMethod("getService", String::class.java)

    /** `static IBinder getService(String name)` — the system service binder, or null. */
    fun getService(name: String): IBinder? = getService.invoke(null, name) as IBinder?
}

/** `android.os.Handler` — `mCallback` is the interception seam on `mH` (docs/02 §3). */
@MirrorClass("android.os.Handler")
object HandlerMirror : Mirror() {
    val mCallback = instanceField<Handler.Callback>("mCallback")
}

/**
 * `android.app.servertransaction.LaunchActivityItem` — the client-side launch transaction
 * item. The engine restores the guest's real intent and activity-info here on the inbound
 * path (docs/01 §7, docs/02 §3).
 *
 * `mIntent`/`mInfo` are writable **through API 36** by deliberate AOSP decision: Android keeps
 * them non-final to avoid app-compatibility regressions (b/170729553), and Vessel targets ≤36
 * (docs/03 §1). **API 37 is declared explicitly, not inherited**: the AOSP comment promises
 * nothing past 36, so 37 was checked on its own — the fields are still `private`, non-final, on
 * the API-37 framework (dexdump of the Pixel 7 `framework.jar`), and the
 * compat-accessor test re-asserts it on every API-37 image. 38+ throws
 * [MirrorUnavailableException] until the same check is repeated for it — the watch-item in
 * docs/02 §3 (if a release makes them final, the item must be constructed fresh instead).
 */
@MirrorClass("android.app.servertransaction.LaunchActivityItem", sinceSdk = 28)
object LaunchActivityItemMirror : Mirror() {
    /** The last API level on which `mIntent`/`mInfo` are confirmed non-final (see above). */
    const val WRITABLE_UNTIL_SDK = 37

    val mIntent = instanceField<Intent>("mIntent", untilSdk = WRITABLE_UNTIL_SDK)
    val mInfo = instanceField<ActivityInfo>("mInfo", untilSdk = WRITABLE_UNTIL_SDK)
}

/**
 * `android.app.servertransaction.ClientTransaction` — the client-side transaction whose item
 * list the engine scans for the `LaunchActivityItem` to restore (docs/02 §3). Two variants:
 *
 *  - **API 28–34:** the activity-lifecycle items are in `mActivityCallbacks`, which
 *    `TransactionExecutor.executeCallbacks` iterates.
 *  - **API 35+:** Android 15 bundles every item (callbacks and lifecycle state alike) into one
 *    ordered list that the executor walks via `getTransactionItems()`. `mActivityCallbacks`
 *    survives as a deprecated field but is no longer what the system server fills, so the
 *    engine reads the new list there ([docs/03 §1](../../../../../../../../docs/03-android-compatibility.md)).
 *
 * Use [activityItems] rather than either handle directly: it picks the variant for the running
 * API level.
 */
@MirrorClass("android.app.servertransaction.ClientTransaction", sinceSdk = 28)
object ClientTransactionMirror : Mirror() {
    /** API level from which the unified item list is the one the executor runs. */
    const val ITEM_LIST_SINCE_SDK = 35

    val mActivityCallbacks = instanceField<MutableList<Any?>>("mActivityCallbacks", untilSdk = ITEM_LIST_SINCE_SDK - 1)

    /** `List<ClientTransactionItem> getTransactionItems()` (API 35+). */
    val getTransactionItems = method("getTransactionItems", sinceSdk = ITEM_LIST_SINCE_SDK)

    /** `IBinder getActivityToken()` — the transaction's target activity (until API 34, one per transaction). */
    private val getActivityToken = method("getActivityToken", untilSdk = ITEM_LIST_SINCE_SDK - 1)
    fun activityToken(transaction: Any): IBinder? = getActivityToken.invoke(transaction) as IBinder?

    /** The items the framework's executor will run for [transaction], on the running API level. */
    @Suppress("UNCHECKED_CAST")
    fun activityItems(transaction: Any): List<Any?>? =
        if (SdkLevel.current >= ITEM_LIST_SINCE_SDK) {
            getTransactionItems.invoke(transaction) as List<Any?>?
        } else {
            mActivityCallbacks.get(transaction)
        }
}

/**
 * `android.app.ActivityClient` (API 31+) — the client for `IActivityClientController`, the
 * activity-lifecycle controller an `Activity` talks to directly (finish, resume reporting, task
 * description, caller queries) since Android 12 (docs/02 §2). Its `INTERFACE_SINGLETON` is a
 * `Singleton` subclass with an extra **fast-path cache**, `mKnownInstance`, which `ActivityThread`
 * fills at bind time and `getActivityClientController()` consults *before* `get()`. A proxy that
 * swaps only `mInstance` is silently bypassed once `mKnownInstance` is set — the "works then
 * stops working" port bug docs/02 §2 names — so the registry replaces both
 * ([ActivityClientControllerSingletonMirror]).
 */
@MirrorClass("android.app.ActivityClient", sinceSdk = 31)
object ActivityClientMirror : Mirror() {
    val interfaceSingleton = staticField<Any>("INTERFACE_SINGLETON")
}

/** `android.app.ActivityClient$ActivityClientControllerSingleton` — holds the `mKnownInstance` fast path. */
@MirrorClass("android.app.ActivityClient\$ActivityClientControllerSingleton", sinceSdk = 31)
object ActivityClientControllerSingletonMirror : Mirror() {
    val mKnownInstance = instanceField<Any>("mKnownInstance")
}

/**
 * AIDL client interfaces that have no process-wide singleton and are hooked through the
 * `ServiceManager.sCache` binder cache instead (docs/02 §2, §5, §9): the engine needs the interface
 * `Class` (to build the proxy) and `Stub.asInterface(IBinder)` (to wrap the real binder). Reached
 * here, not by inline reflection in the client.
 */
@MirrorClass("android.app.job.IJobScheduler")
object IJobSchedulerMirror : Mirror()

@MirrorClass("android.app.job.IJobScheduler\$Stub")
object IJobSchedulerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

@MirrorClass("com.android.internal.app.IAppOpsService")
object IAppOpsServiceMirror : Mirror()

@MirrorClass("com.android.internal.app.IAppOpsService\$Stub")
object IAppOpsServiceStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

@MirrorClass("com.android.internal.appwidget.IAppWidgetService")
object IAppWidgetServiceMirror : Mirror()

@MirrorClass("com.android.internal.appwidget.IAppWidgetService\$Stub")
object IAppWidgetServiceStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.content.pm.BaseParceledListSlice` — what `IPackageManager.query*` return on API 31+. The
 * PM proxy appends a guest's own matching components to the real (empty) result (docs/02 §6): the
 * list is replaced through `mList`, since the real slice may wrap an immutable empty list.
 */
@MirrorClass("android.content.pm.BaseParceledListSlice")
object BaseParceledListSliceMirror : Mirror() {
    val mList = instanceField<MutableList<Any?>>("mList")
}

@MirrorClass("android.media.session.ISessionManager")
object ISessionManagerMirror : Mirror()

/**
 * `android.media.session.ISession` — the session `ISessionManager.createSession` returns. Its calls
 * name the session's package too (`setMediaButtonReceiver(pi, sessionPackageName)`, which the
 * service checks against the package the session was created for — the host), so it carries the
 * host identity like its manager (docs/02 §8).
 */
@MirrorClass("android.media.session.ISession")
object ISessionMirror : Mirror()

/** `android.app.IAlarmManager` — hooked through the binder cache; its calls name the calling package. */
@MirrorClass("android.app.IAlarmManager")
object IAlarmManagerMirror : Mirror()

@MirrorClass("android.app.IAlarmManager\$Stub")
object IAlarmManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

@MirrorClass("android.media.session.ISessionManager\$Stub")
object ISessionManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.content.BroadcastReceiver` — the pending result the framework hands a receiver it
 * dispatches. Vessel dispatches a guest receiver itself (from a host stub receiver or a dynamic
 * registration, docs/02 §5), so it passes the stub's own `PendingResult` on: a guest that calls
 * `goAsync()` then finishes the real broadcast, and one that does not is finished after `onReceive`,
 * exactly as `ActivityThread.handleReceiver` does.
 */
@MirrorClass("android.content.BroadcastReceiver")
object BroadcastReceiverMirror : Mirror() {
    private val setPendingResult = method("setPendingResult", cls("android.content.BroadcastReceiver\$PendingResult"))
    private val getPendingResult = method("getPendingResult")

    fun setPendingResult(receiver: android.content.BroadcastReceiver, result: android.content.BroadcastReceiver.PendingResult?) {
        setPendingResult.invoke(receiver, result)
    }

    fun getPendingResult(receiver: android.content.BroadcastReceiver): android.content.BroadcastReceiver.PendingResult? =
        getPendingResult.invoke(receiver) as android.content.BroadcastReceiver.PendingResult?
}

/** `android.app.ActivityThread$AppBindData` — `processName` backs `Application.getProcessName()`. */
@MirrorClass("android.app.ActivityThread\$AppBindData")
object AppBindDataMirror : Mirror() {
    val processName = instanceField<String>("processName")
}

/**
 * `android.os.Process` — `setArgV0(String)` rewrites the process's argv block, which is what
 * `/proc/self/cmdline` reports (and renames the calling thread). The framework calls it with the
 * process name at bind; a guest stub calls it again to append the guest's process suffix to its
 * `:pN` name (docs/11 §2 D1).
 */
@MirrorClass("android.os.Process")
object ProcessMirror : Mirror() {
    private val setArgV0 = staticMethod("setArgV0", String::class.java)
    fun setArgV0(text: String) { setArgV0.invoke(null, text) }
}

/**
 * `android.app.IServiceConnection` — the binder a `bindService` hands the system, whose
 * `connected(ComponentName, IBinder, boolean)` the system calls back (API 37:
 * `connected(ComponentName, IBinder, IBinderSession, boolean)`, read from its `framework.jar`). A guest's bind is made on a
 * host stub Service, so the system reports the stub's name; the engine wraps the connection in a
 * binder-level forwarder that reports the guest's own component instead (docs/02 §5). The interface
 * `Class` builds the stand-in the bind call carries; the transaction code is read from the stub.
 */
@MirrorClass("android.app.IServiceConnection")
object IServiceConnectionMirror : Mirror() {
    /** The AIDL descriptor (the interface's name). */
    const val DESCRIPTOR = "android.app.IServiceConnection"
}

@MirrorClass("android.app.IServiceConnection\$Stub")
object IServiceConnectionStubMirror : Mirror() {
    /** `TRANSACTION_connected` (1 on API 31–37; MAX-TARGET-O, so reached through the bypass). */
    val transactionConnected = staticField<Int>("TRANSACTION_connected")
}

/*
 * Identity-only system-service clients hooked through the binder cache (docs/02 §2, §8): each names
 * the calling package, which the real service checks against the host UID. The engine needs the
 * interface `Class` and `Stub.asInterface`. Found by the app corpus (docs/03 §4 category 2).
 */

/** `android.net.IConnectivityManager` ("connectivity"): network capability/callback calls name the calling package. */
@MirrorClass("android.net.IConnectivityManager")
object IConnectivityManagerMirror : Mirror()

@MirrorClass("android.net.IConnectivityManager\$Stub")
object IConnectivityManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.net.IVpnManager` ("vpn_management", API 31+): a guest's `VpnService.prepare()` and
 * `establish()` reach the system through it. Vessel answers them itself so no guest can raise the
 * system VPN consent screen or a VPN in Vessel's name (docs/10 §4.4, §12.6).
 */
@MirrorClass("android.net.IVpnManager", sinceSdk = 31)
object IVpnManagerMirror : Mirror()

@MirrorClass("android.net.IVpnManager\$Stub", sinceSdk = 31)
object IVpnManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.net.nsd.INsdManager` ("servicediscovery", in the connectivity module): `connect` names the
 * calling package, which the module checks against the UID (KDE Connect's mDNS discovery on API 37).
 */
@MirrorClass("android.net.nsd.INsdManager")
object INsdManagerMirror : Mirror()

@MirrorClass("android.net.nsd.INsdManager\$Stub")
object INsdManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.nfc.INfcAdapter` ("nfc"; the NFC mainline module from API 36): reader-mode and other
 * calls name the calling package, which the service checks against the UID (OpenKeychain's
 * security-token screen, found on a Pixel 7 — emulators have no NFC service, so the hook is a no-op).
 */
@MirrorClass("android.nfc.INfcAdapter")
object INfcAdapterMirror : Mirror()

@MirrorClass("android.nfc.INfcAdapter\$Stub")
object INfcAdapterStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `android.content.pm.IShortcutService` ("shortcut"): every call is checked against the calling package. */
@MirrorClass("android.content.pm.IShortcutService")
object IShortcutServiceMirror : Mirror()

@MirrorClass("android.content.pm.IShortcutService\$Stub")
object IShortcutServiceStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `android.app.role.IRoleManager` ("role"): isRoleHeld and friends check the package against the caller. */
@MirrorClass("android.app.role.IRoleManager", sinceSdk = 29)
object IRoleManagerMirror : Mirror()

@MirrorClass("android.app.role.IRoleManager\$Stub", sinceSdk = 29)
object IRoleManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `android.accounts.IAccountManager` ("account"): account queries carry the op package. */
@MirrorClass("android.accounts.IAccountManager")
object IAccountManagerMirror : Mirror()

@MirrorClass("android.accounts.IAccountManager\$Stub")
object IAccountManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `android.content.IClipboard` ("clipboard"): every call names the calling package, checked against the UID. */
@MirrorClass("android.content.IClipboard")
object IClipboardMirror : Mirror()

@MirrorClass("android.content.IClipboard\$Stub")
object IClipboardStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `com.android.internal.view.IInputMethodManager` ("input_method"): starting input passes an
 * `EditorInfo` whose `packageName` the service checks against the calling UID.
 */
@MirrorClass("com.android.internal.view.IInputMethodManager")
object IInputMethodManagerMirror : Mirror()

@MirrorClass("com.android.internal.view.IInputMethodManager\$Stub")
object IInputMethodManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.app.LoadedApk$ReceiverDispatcher$InnerReceiver` — the `IIntentReceiver` a runtime
 * registration hands the system; `mDispatcher` reaches the dispatcher that runs the app's receiver.
 */
@MirrorClass("android.app.LoadedApk\$ReceiverDispatcher\$InnerReceiver")
object InnerReceiverMirror : Mirror() {
    val mDispatcher = instanceField<java.lang.ref.WeakReference<*>>("mDispatcher")
}

/**
 * `android.app.LoadedApk$ReceiverDispatcher` — `mReceiver` is the `BroadcastReceiver` it runs for each
 * delivery (`final`; set through the bypass with `setAccessible`, which ART honors for instance fields).
 */
@MirrorClass("android.app.LoadedApk\$ReceiverDispatcher")
object ReceiverDispatcherMirror : Mirror() {
    val mReceiver = instanceField<android.content.BroadcastReceiver>("mReceiver")
}

/**
 * `android.media.IAudioService` ("audio"): audio focus, volume and mode calls name the calling
 * package, which the service checks against the calling UID through AppOps (`TAKE_AUDIO_FOCUS`).
 */
@MirrorClass("android.media.IAudioService")
object IAudioServiceMirror : Mirror()

@MirrorClass("android.media.IAudioService\$Stub")
object IAudioServiceStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.view.autofill.IAutoFillManager` ("autofill"): sessions name the Activity component, which
 * the service resolves as an installed package; a guest's is not one.
 */
@MirrorClass("android.view.autofill.IAutoFillManager")
object IAutoFillManagerMirror : Mirror()

@MirrorClass("android.view.autofill.IAutoFillManager\$Stub")
object IAutoFillManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `com.android.internal.os.IResultReceiver`: how synchronous-over-oneway system calls answer. */
@MirrorClass("com.android.internal.os.IResultReceiver")
object IResultReceiverMirror : Mirror() {
    private val send = method("send", Int::class.javaPrimitiveType!!, android.os.Bundle::class.java)
    fun send(receiver: Any, resultCode: Int) { send.invoke(receiver, resultCode, null) }
}

/** `android.content.IRestrictionsManager` ("restrictions"): getApplicationRestrictions names the package. */
@MirrorClass("android.content.IRestrictionsManager")
object IRestrictionsManagerMirror : Mirror()

@MirrorClass("android.content.IRestrictionsManager\$Stub")
object IRestrictionsManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `android.app.ILocaleManager` ("locale"): per-app locale calls are checked against the caller. */
@MirrorClass("android.app.ILocaleManager", sinceSdk = 33)
object ILocaleManagerMirror : Mirror()

@MirrorClass("android.app.ILocaleManager\$Stub", sinceSdk = 33)
object ILocaleManagerStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/**
 * `android.content.pm.IPackageInstaller` — what `IPackageManager.getPackageInstaller()` returns; its
 * calls (`getMySessions(installerPackageName, …)`) name the caller's package, so the PM proxy wraps
 * it with the host identity (docs/02 §8).
 */
@MirrorClass("android.content.pm.IPackageInstaller")
object IPackageInstallerMirror : Mirror()

/**
 * The content service's client side (docs/02 §4): `ContentResolver.sContentService` is the process's
 * `IContentService`; guest-authority observers are kept in-process instead of being registered with
 * a system that has never heard of the authority ([IContentObserverMirror] delivers them).
 */
@MirrorClass("android.content.ContentResolver")
object ContentResolverMirror : Mirror() {
    val sContentService = staticField<Any>("sContentService")
}

@MirrorClass("android.content.IContentService")
object IContentServiceMirror : Mirror()

@MirrorClass("android.content.IContentService\$Stub")
object IContentServiceStubMirror : Mirror() {
    private val asInterface = staticMethod("asInterface", IBinder::class.java)
    fun asInterface(binder: IBinder): Any? = asInterface.invoke(null, binder)
}

/** `android.database.IContentObserver.onChange(boolean selfChange, Uri uri, int userId)`. */
@MirrorClass("android.database.IContentObserver")
object IContentObserverMirror : Mirror() {
    private val onChange = method("onChange", Boolean::class.javaPrimitiveType!!, android.net.Uri::class.java, Int::class.javaPrimitiveType!!)
    fun onChange(observer: Any, selfChange: Boolean, uri: android.net.Uri, userId: Int) {
        onChange.invoke(observer, selfChange, uri, userId)
    }
}

/** Only identity fields are changed; parcel copies preserve platform channel settings. */
@MirrorClass("android.app.NotificationChannel")
object NotificationChannelMirror : Mirror() {
    val id = instanceField<String>("mId")
    val parentId = instanceField<String>("mParentId")
}
@MirrorClass("android.app.NotificationChannelGroup")
object NotificationGroupMirror : Mirror() { val id = instanceField<String>("mId") }

@MirrorClass("android.app.servertransaction.NewIntentItem", sinceSdk = 28)
object NewIntentItemMirror : Mirror() { val intents = instanceField<List<android.content.Intent>>("mIntents") }
