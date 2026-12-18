# 02 — Subsystem design

Engineering specification for each Vessel subsystem: its purpose, the design decisions, the module interface, and where the per-Android-version cost concentrates.

**Altitude note.** This document describes design and responsibilities. The exact hidden framework fields, methods and per-API variants are catalogued in the maintainers’ unpublished research notes and implemented in `vessel-compat`. All hidden API access goes through that adapter layer ([03 §7](03-android-compatibility.md)).

---

## 0. Subsystem catalogue

| # | Subsystem | Module | Primary risk / version-sensitivity |
|---|---|---|---|
| 1 | Bootstrap & process classification | `vessel-client` | Low; stable across versions |
| 2 | Binder-proxy registry | `vessel-hook` + `vessel-compat` | High; a new identity-carrying service singleton appears most releases |
| 3 | Activity engine | `vessel-client` + `vessel-server` | Highest; `ClientTransaction` layout changed on 9/15/16 |
| 4 | Application / LoadedApk builder | `vessel-client` | Medium; `getPackageInfoNoCheck` gained an overload on 14 |
| 5 | Service / Receiver / Job multiplexer | `vessel-client` + `vessel-server` | Medium-high; FGS types (14), receiver export (14), FGS timeouts (15) |
| 6 | Virtual PackageManager & installer | `vessel-pm` | Medium; de-risked by using public parsing API |
| 7 | Filesystem redirection | `vessel-native` | Medium; toolchain (16 KB), native-DCL read-only (17) |
| 8 | Identity & permissions | `vessel-client` + `vessel-server` | Medium; `AttributionSource` plumbing (11+) |
| 9 | Notifications / AppOps / Accounts | `vessel-server` | Low-medium; `POST_NOTIFICATIONS` (13) |
| 10 | GMS integration (optional) | `vessel-gms` | External; depends on Google |
| 11 | The hard limits (what is *not* built) | — | Structural |

---

## 1. Bootstrap & process classification

**Purpose.** Turn each host process into the right kind of Vessel participant before any guest or framework-client code runs.

**Design decisions.**
- Hook at the host `Application.attachBaseContext`, the earliest in-process point. Classify the process (UI / server / guest / child) by its process name, then install only the hooks that process needs.
- Hidden-API access is required for the engine to function and is wrapped in a single gate (`vessel-hook`), backed by a maintained bypass library ([03 §3](03-android-compatibility.md)). Treat this as an external dependency with its own CI health check, because Google ships ART changes out-of-band via Play system updates on Android 12+ and can break the bypass on any device at any time — this is **risk R1**.
- The server process is lazy: it starts the first time any client resolves a V-service.

**Interface.** `VesselCore.attach(Context)` (called from the host `Application`), `ProcessType ProcessClassifier.classify()`, `IServiceFetcher ServiceBootstrap.connect()` (the `ContentProvider.call → IBinder-in-Bundle` bootstrap from [01 §4](01-architecture.md)).

**References.** inprocess_engine_internals §1.

## 2. Binder-proxy registry

**Purpose.** Make the guest's calls to system services carry the *guest's* identity to Vessel's virtual services (or to the real system, rewritten to the host) instead of leaking the host identity or crashing.

**Design decisions.**
- The framework caches each system-service client as a process-wide singleton. The registry replaces each identity-carrying singleton once, early, with a dynamic proxy whose per-method handlers rewrite the package-name / uid / attribution arguments. This is a well-understood, finite list.
- **The list is version-indexed.** Android adds an identity-carrying client singleton most releases (examples: an activity-task client on 10, an activity-client controller on 12, a permission-manager client on 11, attribution plumbing on 11+). Each such addition is one new entry in the registry plus one `vessel-compat` accessor. Budget this as recurring work, not a one-time build.
- On Android 12+ some client singletons have a fast-path cache in addition to the main instance field; the registry must cover **both** or calls slip past the proxy. This is the single most common "works then silently stops working" bug when porting to a new release; it is a required checklist item in the per-version porting runbook ([03 §7](03-android-compatibility.md)).
- Argument rewriting must handle the structured `AttributionSource` introduced on Android 11+, not only string package arguments.

**Interface.** `HookRegistry.install(ProcessType)`, `ServiceProxy register(name, proxyFactory)`, a declarative per-method rewrite table per service interface.

**Version-sensitivity.** High. The maintenance runbook item "diff the system-service client singletons against the new `android.jar`" ([03 §7](03-android-compatibility.md)) exists specifically for this subsystem.

**References.** inprocess_engine_internals §2; android_platform_changes KQ2 (hidden-API status of each singleton).

## 3. Activity engine

**Purpose.** Let a guest `Activity` launch and run even though the real system has never heard of the guest's components.

**Design decisions.**
- The host manifest pre-declares a pool of stub `Activity` classes per guest process (`:pN`), in two theme flavours (opaque and translucent/dialog) with a wide `configChanges` mask so the guest's own configuration changes do not restart the stub. The pool size is the concurrency cap from [01 §2](01-architecture.md).
- **Outbound:** a guest `startActivity` is intercepted at the activity-manager proxy; the real intent and `ActivityInfo` are stashed and the launch is rewritten to a chosen stub component. The virtual activity-manager does the task / `launchMode` / `taskAffinity` bookkeeping itself (the real system only sees stub tasks).
- **Inbound:** when the framework schedules the stub into the target process, a callback on the main thread's message handler restores the guest's real intent and `ActivityInfo` inside the client-side transaction before the framework builds the activity record. If the guest's `Application` is not yet bound in that process, bind it first and re-queue the message.
- **Per-version transaction handling is the highest-churn code in the project.** The client-side transaction object's item list changed shape across releases: the field the executor iterates differs on Android 15+ from the one on ≤14, and both must be handled. The load-bearing enabling fact is that the two fields the engine must restore (the item's intent and activity-info) remain writable through Android 16 by deliberate AOSP decision (comment `b/170729553`). If a future release makes them final, this subsystem needs a different approach (e.g. constructing the item fresh) — tracked as a watch-item in the risk register.
- **Android 16 intent-redirection hardening:** the engine's stash-real-intent-in-extras pattern is exactly what Android 16 hardens by default. The documented platform opt-out is applied to the engine's own re-dispatched intents *after* validating the target resolves inside the space. Validate with the platform `StrictMode` detectors in CI.

**Interface.** `VActivityManager.startActivity(...)`, `VActivityStack` (task/launchMode/affinity model), `HCallback` (the main-thread message interceptor), `IStubActivityPolicy chooseStub(theme, process)`.

**Version-sensitivity.** Highest. See the per-version table in [03 §1](03-android-compatibility.md) for the exact transaction-field deltas; the field names and AOSP branch verifications are in inprocess_engine_internals §3 and android_platform_changes KQ2.

**References.** inprocess_engine_internals §3; android_platform_changes KQ1/KQ2/KQ4.

## 4. Application / LoadedApk builder

**Purpose.** Construct, inside a guest process, the runtime objects that make the process *be* the guest: its `ApplicationInfo`, a real `LoadedApk`, its class loader and resources, a proxied `Instrumentation`, and its content providers — all before `Application.onCreate`.

**Design decisions.**
- Fabricate the guest `ApplicationInfo` (source dirs, split dirs, native-lib dir, data dirs, target SDK, flags, signing info) from the installed `VPackage`.
- Build the `LoadedApk` through the framework's own no-check factory method. That method gained an additional overload on Android 14; the engine uses the form present and reachable on every target version (the two-argument form) and routes the choice through `vessel-compat`.
- Overwrite the bound-application record so the framework's "current package name" reports the guest, not just the initial-application field — otherwise libraries that query the current package leak the host name.
- Proxy `Instrumentation` to fix each `Context`'s package identity as activities/application are created: the operation/base package stays the **host** (so OS-level permission and app-ops checks succeed under the host UID), while the public `getPackageName()` returns the **guest**. This asymmetry is deliberate and is the crux of making a guest behave normally under a borrowed UID.
- Install the guest's content providers (including `androidx.startup` initialization providers) in framework order, before `Application.onCreate`.
- Set each guest process's WebView data-directory suffix so multiple guest processes using WebView do not collide.
- On Android 14+, mark the guest's dex/apk read-only before class-loading (platform requirement); on Android 17 target, the same for natively-loaded `.so`.
- Apply the guest's target SDK to the runtime so ART applies the guest's compatibility behaviour — but note this is bounded by the *host's* manifest target for all TARGET-gated behaviours ([03 §1](03-android-compatibility.md)).

**Interface.** `VClient.bindApplication(VPackage, processName)`, `AppInstrumentation` (the `Instrumentation` proxy), `ContextFixer.fix(Context)`, `ProviderInstaller.install(...)`.

**References.** inprocess_engine_internals §4; android_platform_changes KQ2 (`getPackageInfoNoCheck` overload), KQ3 (read-only DCL).

## 5. Service / Receiver / Job multiplexer

**Purpose.** Run guest Services, static Receivers, and scheduled Jobs, none of which the real system knows about, by multiplexing them through host-declared stub components.

**Design decisions.**
- **Services:** pre-declared stub Services per process delegate to a dispatcher that instantiates and drives the real guest Service. Service-connection objects are wrapped so a bind from one guest to another's service works across virtual processes.
- **Foreground services (Android 14+):** every FGS type the engine wants to offer guests must be declared on the stub services, with the matching `FOREGROUND_SERVICE_*` permission held by the host; the guest's requested type is forwarded through the foreground-service proxy. A guest FGS type the host did not declare is unavailable. On Android 15, respect the data-sync / media-processing time budgets and the `BOOT_COMPLETED` type restrictions.
- **Receivers:** static manifest receivers are registered dynamically at runtime under namespaced actions, with the Android 14+ exported/not-exported flag set on every registration. System broadcasts are mapped to namespaced equivalents; `BOOT_COMPLETED` / `PACKAGE_ADDED` are synthesized by the engine at guest launch/install.
- **Jobs:** guest jobs are remapped onto a single stub job service with a global job-id table, so multiple guests' job ids do not collide.
- **Alarms / PendingIntents:** guest alarm and notification PendingIntents are rewritten to host stub targets carrying the real target as extras. Note the Android 15 rule that a single force-stop of the host cancels *all* guests' PendingIntents at once — document this as a known limitation.

**Interface.** `VService` dispatcher + stub pool, `BroadcastRouter`, `VJobScheduler`, `PendingIntentStore`.

**Version-sensitivity.** Medium-high, concentrated in the FGS-type mapping (14) and FGS timeout handling (15). The reference engines predate FGS-type enforcement, so this is net-new design — see android_platform_changes KQ4.

**References.** inprocess_engine_internals §5; android_platform_changes KQ1/KQ4.

## 6. Virtual PackageManager & installer

**Purpose.** Parse, store, and serve guest package metadata; install from an APK file or by cloning an installed app; answer the guest's PackageManager queries from Vessel's own package set.

**Design decisions.**
- **Parse with public API.** Use `AssetManager.openXmlResourceParser(String)` (public) plus the Apache-2.0 ARSCLib for resources, instead of the hidden `PackageParser`. This is the single most important de-risking choice in the whole engine: the hidden parser was rewritten on Android 13 (to `ParsingPackage`) and broke every engine that reflected it. Only `Resources` construction for an uninstalled APK still needs a hidden call, isolated in `vessel-compat`.
- **Two install modes:** install-by-path (copy a user-supplied APK into the space — self-contained) and clone-installed (reference an installed app's base.apk — no copy, but tied to the host-installed version).
- **Split APKs / App Bundles:** support multiple split APKs and split class loaders. This is net-new relative to the Apache-2.0 reference lineage (which does not implement multi-APK install) and is scoped as its own work item.
- **ABI selection** by host process bitness; ship a **separate 32-bit helper APK** for 32-bit-only guests, and refuse them on 64-bit-only devices where no 32-bit runtime exists ([03 §8](03-android-compatibility.md)).
- **Report the guest's real signing certificate** for signature queries, so license/signature checks that read the guest cert see the true one.
- **Package visibility:** preserve guest-package answers and filter real-system query results in guest processes according to the phone-app visibility setting below.

**Interface.** `VPackageManager` (query API mirroring the framework), `PackageInstaller.install(source, mode, userId)`, `VPackage` model, `ApkParser` (public-API based).

**References.** inprocess_engine_internals §6; open_source_ecosystem KQ4 (public parsing API); android_platform_changes KQ3/KQ5.

### 6.1 Phone-app visibility

By default, guest PackageManager queries hide other non-system apps installed on the phone. The same rule applies to every phone app, without singling out any app or category ([04 §2](04-security-compliance-licensing.md)). Vessel itself and its engine remain visible, as do registered guests (other instances in Vessel), the current WebView provider, the `android` package, and apps with `FLAG_SYSTEM` or `FLAG_UPDATED_SYSTEM_APP`. Host processes retain their normal view, including “add from phone.”

Settings → Privacy → “Let instances see your phone's apps” disables this filtering. The Boolean `show_phone_apps` in the host's `product` preferences defaults to false and is read lazily once per guest process. A change applies to instances opened afterwards; end and reopen a running instance to apply it.

This filters package/application lookup, installed-app lists, component queries, and intent query/resolution results; it is query-level privacy, **not a security boundary**. An app that already knows a package can still start it by explicit Intent. `getPackagesForUid` for other UIDs and content-provider access by a known authority are not filtered.

## 7. Filesystem redirection

**Purpose.** Make the guest's canonical data paths (`/data/data/<pkg>`, `/data/user/0/<pkg>`, external storage) resolve into Vessel's private per-guest tree ([01 §5](01-architecture.md)), transparently to guest Java and native code.

**Design decisions.**
- Redirect at two layers: the Java I/O layer (the framework's OS-call wrapper and the Java filesystem natives), and the native libc path functions via PLT/inline hooks. The native hooks use maintained MIT-licensed hook libraries (ByteHook/ShadowHook) rather than an abandoned inline-hook engine.
- Re-apply native hooks when the guest `dlopen`s new libraries.
- Keep a seccomp-based syscall-trap as a **completeness backstop only** — it catches raw syscalls from statically-linked native code that PLT/inline hooks miss, but it is far too slow to be the primary redirector and is scoped accordingly. (Design rationale, with the measured alternatives ruled out — ptrace/PRoot too slow, Syscall User Dispatch unavailable on arm64 Android — is in full_system_container_internals §3 and inprocess_engine_internals §7.)
- Toolchain: all `vessel-native` libraries built 16 KB-page-aligned and arm64-first, with a 32-bit build for the helper APK ([03 §8](03-android-compatibility.md)).

**Interface.** `NativeBridge.enableRedirect(rules)`, `IORule(from, to, mode)`, `NativeBridge.onSoLoaded(name, handle)`.

**Version-sensitivity.** Medium, concentrated in the toolchain (16 KB alignment, Android 15+; `fatal` mode on 17) and the Android 17 target-37 read-only-native-`.so` rule.

**References.** inprocess_engine_internals §7; full_system_container_internals §3 (mechanism feasibility); android_platform_changes KQ3.

## 8. Identity & permissions

**Purpose.** Present a coherent guest identity (package name, uid, app-info uid) to guest code, and satisfy the guest's runtime-permission requests under the host's granted permissions.

**Design decisions.**
- The host statically declares the **union** of permissions any guest might need. Guest runtime-permission requests are intercepted and resolved against the host's holdings (auto-granted where the host holds them, or routed to a stub consent flow). This means the host's own Play/review posture is evaluated against that broad permission set — a distribution constraint, not just a technical one ([04](04-security-compliance-licensing.md)).
- Guest-visible uid and calling-uid are presented as the guest's synthetic vuid where the framework exposes them; the kernel uid remains the host's (intrinsic to the model).
- App-ops and permission-check calls are package-rewritten so they succeed under the host identity.

**Interface.** `VPermissionManager`, `IdentityFixer`, runtime-permission interception in the activity-manager proxy.

**Version-sensitivity.** Medium: `AttributionSource` (11+), granular media permissions (13), the Android 13 `POST_NOTIFICATIONS` runtime permission the host must hold.

**References.** inprocess_engine_internals §8; android_platform_changes KQ5.

## 9. Notifications / AppOps / Accounts

**Purpose.** Let guests post notifications, note app-ops, and manage accounts without colliding across clones.

**Design decisions.**
- **Notifications:** namespace each guest's notification ids, tags, and channels so two clones do not overwrite each other; remap icon/`RemoteViews` resources so they resolve against the guest's resources; re-issue under the host package (the host holds `POST_NOTIFICATIONS` on 13+).
- **AppOps:** package-rewrite note/check calls to the host.
- **Accounts:** a virtual account service parses the guest's authenticator metadata and stores accounts per clone, routing the add-account UI through a stub.

**Interface.** `VNotificationManager`, `VAppOps`, `VAccountManager`.

**References.** inprocess_engine_internals §8.

## 10. GMS integration (optional, `vessel-gms`)

**Purpose.** Best-effort Google Play services for guests that need them.

**Design decisions.**
- Clone GMS / GSF / Vending *into* the space as guests (the reference approach) rather than proxying to the device's GMS.
- Expect **partial** results: FCM can work if the cloned GMS stays alive, but Google Sign-In, Play Billing, and Play Integrity bind to the *host's* identity and will not carry the guest's — these are in the "cannot cover" set (§11, [04 §2](04-security-compliance-licensing.md)). Do not advertise them as working.

**Status.** Optional, Phase 3+. Fragile and dependent on Google; isolate so a GMS break does not destabilize the core.

**References.** inprocess_engine_internals §8 (GMS handling); android_platform_changes KQ8 (Play Integrity verdict semantics).

## 10a. System space (`vessel-profile`)

**Purpose.** A second backend for apps the in-process engine cannot serve honestly — those needing a Google identity (Sign-In, FCM, Billing, Play Integrity's app verdict) or known to detect virtual environments. Vessel creates an Android work profile ("system space"), becomes its profile owner, and puts apps there as real installs; Google services then work as the system provides them.

**Design decisions.** Public `DevicePolicyManager` / `PackageManager` / `UserManager` / `CrossProfileApps` / `LauncherApps` APIs only. A preinstalled app is switched on in the space (`enableSystemApp`); any other app is installed from the space's own Play Store (a non-affiliated profile owner cannot copy or silently uninstall apps); removal hides the app. The personal side reaches the space through a cross-profile activity intent carrying a binder (protocol v1, version-negotiated, same-app checked by uid arithmetic). The add flow recommends a space from manifest signals (§10 GMS flows are exactly what the system space serves); the library shows instances of both spaces in one list. The engine is untouched: in the space, `RuntimeMode` stops it and its components are disabled.

**References.** [09](09-system-space.md) (design and verification findings).

## 11. The hard limits — what is deliberately *not* built

Stated so no one scopes them in by accident. The dividing line: **client-side** services (the guest calls out) are virtualizable; **server-initiated** bindings (the system calls into a guest-registered component looked up by real package) are not, because registration lives in the real PackageManager keyed by the real package.

Not virtualizable in-process, and offered only as host-level features if at all: input methods, accessibility services, always-on VPN, device admin / DPC, quick-settings tiles, notification listeners, autofill services, home-screen widgets under the guest identity, App Links / Digital Asset Links verification for guest domains, Telecom connection services, NFC HCE.

Partial-only, documented as such: FCM push, Google Sign-In, Play Billing, Play Integrity, passkeys / Credential Manager, hardware Key Attestation, Widevine L1, multi-process apps with isolated renderers.

Refused up front: apps declaring `REQUIRE_SECURE_ENV`; 32-bit-only apps on 64-bit-only devices; (device-dependent) 4 KB-aligned native apps on 16 KB-page devices.

**References.** inprocess_engine_internals §9; limits_detection_security_legal KQ1; the user-facing contract is in [04 §2](04-security-compliance-licensing.md).
