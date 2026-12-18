# 01 — Architecture

This document defines Vessel's runtime shape: the process model, the module decomposition, how components find each other, and the end-to-end flows for install and launch. Per-subsystem internals are in [02](02-subsystem-design.md); the version-adapter contract that pervades everything is in [03](03-android-compatibility.md).

---

## 1. One-paragraph model

Vessel turns one host APK into a miniature operating system. At the top-level process it hooks the Android framework before any guest code runs. A dedicated **server process** hosts Vessel's own re-implementations of the system services a guest talks to (a virtual ActivityManager, PackageManager, etc.). Guest apps run in a pool of pre-declared **stub processes** whose client-side binder proxies are rewired to call Vessel's server instead of the real `system_server`. The guest believes it is a normally-installed app; the real system only ever sees the host package and its stub components.

## 2. Process model

A Vessel installation runs up to four kinds of process, all under the host's single Linux UID:

```
┌────────────────────────────────────────────────────────────────────┐
│ Host UID (one Linux uid for everything below)                        │
│                                                                      │
│  ┌───────────────┐      ┌────────────────────────────────────────┐  │
│  │  UI process   │      │  Server process  (:core)                │  │
│  │  (launcher,   │◄────►│  VActivityManager  VPackageManager      │  │
│  │   space mgmt) │ IPC  │  VUserManager      VAppManager          │  │
│  └───────────────┘      │  VJobScheduler     VNotificationManager │  │
│                         │  VAccountManager   VStorage / VAppOps   │  │
│  ┌───────────────┐      │  BroadcastRouter   PendingIntentStore   │  │
│  │ Guest process │◄────►│                                         │  │
│  │  :p0  (vuid A)│ IPC  └────────────────────────────────────────┘  │
│  ├───────────────┤               ▲                                   │
│  │ Guest process │               │ real binder to the REAL system    │
│  │  :p1  (vuid B)│───────────────┼──────────────► system_server      │
│  └───────────────┘   (identity rewritten to host at the boundary)    │
└──────────────────────────────────────────────────────────────────────┘
```

- **UI process** (main): Vessel's own launcher, space/clone manager, installer UI, settings. Ordinary app process.
- **Server process** (`:core`): the "virtual system_server." Single process, started on demand, hosts all V-services. Reached by clients through a `ContentProvider.call(...)` that returns an `IBinder` in a `Bundle` — the one legal way to bootstrap a private binder without `ServiceManager.addService` (which an app may not call).
- **Guest processes** (`:p0 … :pN`): pre-declared in the host manifest with `android:process=":pN"`. Each hosts one guest process-identity (a guest package's `:process`, or the same package as a different clone). A synthetic **vuid** (virtual uid, allocated from 10000 upward, keyed by package/`sharedUserId`) identifies the guest inside Vessel; the kernel UID is always the host's.
- **Child processes**: anything the guest itself forks (e.g. WebView's sandboxed renderer, native helpers). These count against the Android 12+ phantom-process cap — see [03 §6](03-android-compatibility.md).

**Stub-pool sizing.** The number of `:pN` processes is a hard concurrency cap (existing engines fix it at 50 per component type). Vessel makes it a build constant `STUB_PROCESS_COUNT` (default 32 to stay clear of the phantom cap; configurable). Running more distinct guest process-identities than the pool size requires eviction of idle ones.

## 3. Module decomposition

Ten modules. Dependencies point downward; the adapter layer (`vessel-compat`) is the only module allowed to reference hidden framework internals.

```
          ┌───────────────────────────────────────────────┐
          │  app  (launcher UI, installer UX, settings)    │
          └───────────────────────────────────────────────┘
                              │
   ┌──────────────────────────────────────────────────────────────┐
   │  client (runs inside each guest process)                       │
   │   • Bootstrap/process classifier                               │
   │   • Hook registry  • Activity engine  • App/LoadedApk builder  │
   │   • Service/Receiver/Job multiplexer  • Identity/permissions    │
   └──────────────────────────────────────────────────────────────┘
          │                                   │
   ┌───────────────┐                  ┌──────────────────────────────┐
   │ server        │                  │ pm (package manager)          │
   │  V-services   │                  │  AXML/ARSC parser, installer   │
   └───────────────┘                  └──────────────────────────────┘
          │                                   │
   ┌──────────────────────────────────────────────────────────────┐
   │  core  (IPC plumbing, vuid/vpid, VEnvironment paths, models)   │
   └──────────────────────────────────────────────────────────────┘
          │                        │                      │
   ┌──────────────┐    ┌───────────────────┐    ┌───────────────────┐
   │ compat       │    │ hook              │    │ native (JNI/C++)   │
   │ (adapter     │    │ (bypass + proxy   │    │ (libc redirect,    │
   │  layer: all  │    │  base classes)    │    │  dlopen re-hook,    │
   │  reflection) │    │                   │    │  seccomp backstop)  │
   └──────────────┘    └───────────────────┘    └───────────────────┘
```

| Module | Responsibility | Key dependency |
|---|---|---|
| `vessel-app` | End-user UI: space list, install-from-APK / clone-installed, multi-clone, settings | `client` |
| `vessel-client` | Everything that runs inside a guest process: bootstrap, hooks, Activity/Service/Provider wiring, Instrumentation proxy, identity | `core`, `hook`, `compat`, `native` |
| `vessel-server` | Virtual system services (AMS/PMS/UMS/Job/Notification/Account/AppOps/Storage), broadcast router, PendingIntent store | `core`, `pm`, `compat` |
| `vessel-pm` | APK parsing (public `openXmlResourceParser` + ARSCLib), install-by-path / clone-installed, ABI selection, signature extraction | `core`, `compat` |
| `vessel-core` | IPC bootstrap (`ContentProvider.call`→`IBinder`), vuid/vpid allocation, `VEnvironment` path model, shared AIDL/parcelables | `compat` |
| `vessel-compat` | **The adapter layer.** Every reflective access to a hidden field/method, one accessor per API-level variant. Nothing else reflects. | `hook` |
| `vessel-hook` | Binder-proxy base classes (`MethodProxy`, dynamic-proxy builder, fake-IBinder), hidden-API bypass integration | `native` |
| `vessel-native` | JNI: libc PLT/inline redirect (ByteHook/ShadowHook), `dlopen` re-hook, Java `Os`/`UnixFileSystem` hooks, seccomp-`RET_TRAP` backstop, uid/`getCallingUid` JNI patch | — |
| `vessel-gms` (optional) | Clone-in of GMS/GSF/Vending, FCM plumbing | `client`, `pm` |
| `vessel-container` (optional, Phase 4) | redroid-based full-system guest fallback | separate (unimplemented) |
| `vessel-profile`  | A second runtime backend: an Android work profile with Vessel as profile owner; DeviceAdminReceiver, provisioning activities, cross-profile relay (AIDL protocol v1), space-side management service, the personal side's state machine and records. The same APK runs on both sides: in the work profile `RuntimeMode` keeps the engine off and its `:core`/`:pN` components are disabled there, so only the main process runs. Zero hidden API, no dependency on the engine modules | `core` (`pm` for tests only); see [09](09-system-space.md) |

### 3.1 The adapter-layer rule (non-negotiable)

Every hidden-API access goes through `vessel-compat` as a named accessor with per-version implementations selected by `Build.VERSION.SDK_INT`. No other module reflects. Rationale: the per-version maintenance cost is *entirely* concentrated in changed hidden fields and new binder interfaces; isolating it in one module turns each Android release into an edit to one package instead of a hunt across the codebase. This mirrors the "mirror class" practice both reference engines use (VirtualApp hand-writes ~182; BlackBox generates them with an annotation processor). Vessel uses a **compile-time annotation processor** (`@Mirror` → generated typed accessor) so a missing field on a given API level is a build/CI failure, not a runtime crash. See [03 §7](03-android-compatibility.md).

## 4. Component discovery (how processes find the server)

1. Guest/UI process starts. `vessel-client` runs at `Application.attachBaseContext` (before any framework-client or guest code), unseals hidden-API access, and classifies the process.
2. If it is not the server, it calls `ContentProvider.call()` against the Vessel `BinderProvider` (authority `${applicationId}.vessel.core`), passing method `"@"`. The provider — which lives in the `:core` server process, so the call forces that process to start — returns an `IServiceFetcher` binder inside the result `Bundle` (via `BundleCompat.putBinder`).
3. The client caches the fetcher and resolves each V-service (`fetcher.getService("activity")`, `"package"`, …). A retry/backoff wraps the race where the server provider is not yet up.
4. The client installs all binder proxies (§ [02 §2](02-subsystem-design.md)) so the guest's later `getSystemService(...)` / framework-client calls transparently reach the V-services.

Binders survive the server dying: a client re-calls the provider with retry. The server persists its state (installed packages, uid list, jobs, accounts) to `VEnvironment` `.ini`/proto files so a restart is transparent.

## 5. On-disk layout (`VEnvironment`)

Everything lives under the host's private storage; nothing is mounted (apps have no mount capability — [03 §6](03-android-compatibility.md)).

```
<hostDataDir>/vessel/
  data/
    user/<userId>/<guestPkg>/           # guest's /data/data/<pkg> (files, databases, shared_prefs, cache)
    user_de/<userId>/<guestPkg>/        # device-encrypted equivalent
  app/<guestPkg>/
    base.apk  split_*.apk               # guest code (marked read-only before classloading — Android 14+)
    lib/<abi>/                          # extracted native libs
    oat/<abi>/                          # dex2oat output
  opt/                                  # dalvik-cache for guests
  external/<userId>/<guestPkg>/         # maps to guest /sdcard/Android/data/<pkg>
  system/
    packages.proto  uid-list.ini  jobs.proto  accounts.ini  device-info.ini
```

`userId` is Vessel's own multi-user index (clone index), unrelated to the OS's multi-user. Path redirection ([02 §7](02-subsystem-design.md)) maps the guest's canonical paths (`/data/data/<pkg>`, `/data/user/0/<pkg>`, `/sdcard/Android/data/<pkg>`) onto this tree.

## 6. End-to-end flow: install

```
User picks APK file  (or "clone installed app X")
        │
        ▼
vessel-pm.install(path | installedPkg, userId)
  1. Parse manifest via AssetManager.openXmlResourceParser("AndroidManifest.xml")
     + ARSCLib for resources  → VPackage model
  2. Policy gate: read REQUIRE_SECURE_ENV → if set, REFUSE (show reason)       ← [04]
  3. ABI select: pick arm64 if host is 64-bit & apk has arm64; else 32-bit
     → on zygote64 device with 32-bit-only apk: REFUSE                         ← [03 §8]
  4. 16 KB gate: if device is 16 KB-page and apk .so are 4 KB-aligned: warn/refuse
  5. Copy base.apk (+splits) into VEnvironment/app/<pkg>/, chmod read-only
  6. Extract native libs for chosen ABI into .../lib/<abi>/
  7. Record real signing certificate (for GET_SIGNING_CERTIFICATES)
  8. Allocate vuid (keyed by package / sharedUserId)
  9. Persist VPackage to server; broadcast synthetic PACKAGE_ADDED to guests
```

## 7. End-to-end flow: launch an Activity

```
Guest (or launcher) calls startActivity(realIntent)
        │  intercepted by the ActivityManager binder proxy (client side)
        ▼
VActivityManager.startActivity (server)
  1. Resolve realIntent against VPackageManager.queryIntentActivities
  2. Task/launchMode/affinity bookkeeping in VActivityStack
  3. Choose a stub process :pN and a stub Activity class by theme
     (opaque StubActivity$CN vs translucent StubDialog$CN)
  4. Rewrite the launch to (hostPkg, stubClass); stash realIntent+ActivityInfo in extras
        │  real binder to REAL ActivityManager, identity = host
        ▼
REAL system_server schedules the stub Activity into process :pN
        │  EXECUTE_TRANSACTION delivered to ActivityThread.mH
        ▼
vessel-client HCallback (Handler.Callback on mH)
  5. If guest Application not yet bound in :pN → bind it, re-queue message
  6. Locate the LaunchActivityItem in the transaction's item list
     (getTransactionItems() on 15+, else mActivityCallbacks on ≤14)
  7. Swap mIntent/mInfo back to the guest's real values (still writable through 16)
  8. On 16+: removeLaunchSecurityProtection() on the extracted nested intent
        ▼
Framework builds ActivityClientRecord from the (now real) item → guest Activity runs
```

The two-sided deception (rewrite outbound, restore inbound) and the per-version transaction handling are specified in full in [02 §3](02-subsystem-design.md).

## 8. Concurrency and lifecycle

- **Server is single-threaded-per-service** behind binder; V-services use the same locking discipline as their AOSP counterparts (coarse per-service lock, short critical sections).
- **Process reuse**: `VActivityManager` keeps a `vpid → (vuid, processName)` table; launching a guest component finds a running matching process or allocates a free stub slot. Idle stub processes are eligible for eviction under pressure.
- **Foreground-service anchor**: because the Android 14+ cached-app freezer freezes the whole UID cgroup once the host is cached (killing background guests), Vessel holds a foreground service while any guest runs background work, respecting Android 15 FGS timeouts ([03 §4](03-android-compatibility.md)).
- **Crash isolation**: a guest crash takes down only its `:pN` process (and any guest sharing it). The server and UI survive. A server crash is recovered by client re-bootstrap.

## 9. Trust boundary (stated plainly)

There is **no trust boundary between guests, or between a guest and the host** — all share one UID and one file namespace, and the host pre-holds the union of all guest permissions. This is intrinsic to the in-process model and is the subject of [04 §1](04-security-compliance-licensing.md). The only real boundary is between the whole Vessel UID and the rest of the device, enforced by the OS exactly as for any app.
