# 03 — Android compatibility

How Vessel stays runnable from Android 12 (API 31) through Android 17 (API 37) and the next release. This is the document that governs the project's recurring cost: the compatibility strategy, the version matrix, the hidden-API dependency, the hook/bypass stack, and the adapter-layer contract that localizes all of it.

---

## 1. The governing fact: the host's target SDK decides guest behavior

Every guest runs inside a host process, under the host's Linux UID **and the host's `targetSdkVersion`**. Therefore:

- Every **TARGET-gated** platform behavior change is switched by the *host's* manifest, not the guest's. A host targeting API 36 drags every guest — even an old API-28 guest — into Android 14/15/16 semantics (foreground-service types, receiver export flags, read-only dynamic code loading, FGS timeouts, edge-to-edge, orientation-ignored-on-tablets).
- Every **DEVICE-gated** change applies on that OS version regardless of target.
- The host can *shield* guests from target-N-only behaviors only by not targeting N itself.

**Vessel's target-SDK policy.** Because Vessel distributes off-Play ([04 §4](04-security-compliance-licensing.md)), it is not forced onto the latest target by Play deadlines. It targets **API 36**, deliberately staying one below 37, to avoid the three target-37-only behaviors that are most hostile to the engine (reflective writes to `static final` fields forbidden; a lock-free `MessageQueue` whose legacy field is always null; natively-loaded `.so` required read-only). It must still handle all **DEVICE-gated** Android 17 changes, because those apply whenever the engine runs on a 17 device. This policy is revisited only if a future requirement forces target 37, which would open a dedicated work item (the static-final-field rule in particular changes how a few singletons are handled).

## 2. Version behavior matrix (what the host must handle)

DEVICE = applies on that OS version for all apps. TARGET = applies because Vessel's host manifest targets API 36.

| Version | DEVICE-gated (Vessel runs on this OS) | TARGET-gated (Vessel targets ≤36, so these apply) |
|---|---|---|
| **17 (API 37)**, stable 2026-06-16 | Per-process memory limits (cgroup v2); SMS-OTP withheld 3 h; cross-profile loopback blocked; background-audio hardening | *Avoided by targeting ≤36:* static-final fields unmodifiable; lock-free `MessageQueue`; read-only native `.so`; same-UID task rules; mandatory local-network permission |
| **16 (API 36)** | **Intent-redirection hardening by default** (opt-out exists; directly affects the Activity engine, [02 §3](02-subsystem-design.md)); ART changes shipped via Play system updates (breaks hidden-API bypass out-of-band — R1); 16 KB page compat mode; ordered-broadcast priority same-process only; Advanced Protection mode blocks "install unknown apps" | Strict intent matching (opt-in); orientation/resizability ignored on large screens |
| **15 (API 35)** | Force-stop cancels all of the host's PendingIntents (so all guests' at once); min installable target 24; background network throws | Data-sync/media-processing FGS 6 h/24 h with `onTimeout`; `BOOT_COMPLETED` FGS-type limits; secured background-activity-launch |
| **14 (API 34)** | Context-registered broadcasts queued while cached; own-app-only background kill | **FGS types required**; implicit intents reach only exported components; **receiver export flag required**; **read-only dynamic code loading** |
| **13 (API 33)** | `POST_NOTIFICATIONS` runtime permission (host must hold it); `sharedUserId` deprecated | Granular media permissions |
| **12 (API 31)** | Untrusted-touch blocking; **phantom-process cap (§6)** | `android:exported` mandatory on filtered components; PendingIntent mutability; FGS not startable from background |

Source: android_platform_changes KQ1/KQ4. Each row maps to concrete work items in the subsystem docs.

## 3. The hidden-API dependency and the hook/bypass stack

The engine needs a small set of framework internals that the public SDK does not expose. Most of what it touches is reachable by ordinary reflection (the platform marks them "unsupported" — usable with a log warning). A minority is "blocked" and needs a bypass.

**The bypass.** A single, maintained, pure-Java hidden-API bypass (AndroidHiddenApiBypass, Apache-2.0, currently tracking Android 1.0–17) is the only durable option. Two facts make this a managed risk rather than a foundation:

1. Google ships ART changes out-of-band via Play system updates to all Android 12+ devices, so the bypass can break on a device whose OS version never changed. It has broken once before (early 2025) and been fixed. **This is risk R1 and the reason Vessel pins a tested bypass version and minimizes reliance on ART struct layout.**
2. Google names the bypass library by its Maven coordinate in Android 16 release notes and the Play Console flags apps that bundle it — a non-issue for off-Play distribution but a hard blocker for any Play ambition, reinforcing the off-Play decision.

**The hook stack** (all permissively licensed; see [04 §3](04-security-compliance-licensing.md) for the license audit):

| Need | Library | License | Status |
|---|---|---|---|
| Hidden-API bypass | AndroidHiddenApiBypass v6.2 | Apache-2.0 | Tracks to Android 17 |
| Native PLT hook | ByteHook v1.1.2 | MIT | Android 4.1–17, 16 KB |
| Native inline hook | ShadowHook v2.0.1 | MIT | Android 4.1–17 QPR1, 16 KB |
| ART method hook (only where field writes don't suffice) | LSPlant (from `master`) | LGPL-3 | 5.0–17 on master; ship as separate `.so` |
| APK/resource parsing | ARSCLib v1.4.0 | Apache-2.0 | Active, pure-Java |

Deliberately avoided: Pine/SandHook (non-OSI "Anti-996" license; also lag a version), the GPL VirtualApp lineage, and abandoned inline-hook engines. Rationale in [04 §3](04-security-compliance-licensing.md). Source: open_source_ecosystem KQ3/KQ6.

## 4. What breaks on a new release (the recurring work)

The research record (the only continuous one is the closed commercial engine's changelog, cross-read with the open projects' issue trackers) shows the same categories break every major release:

1. **Activity transaction layout** — the client-side transaction object and activity-record fields ([02 §3](02-subsystem-design.md)). Highest churn.
2. **New/renamed system-service client singletons** — one new identity-carrying service to proxy ([02 §2](02-subsystem-design.md)).
3. **Package-parsing internals** — largely neutralized by using public parsing API ([02 §6](02-subsystem-design.md)), which is why that choice matters.
4. **ART internals for method hooks** — tracked by keeping the hook libraries current.
5. **Native toolchain** — 16 KB alignment, read-only native `.so` (17), seccomp.

**Effort shape** (from the commercial record): a first "boots and launches on the new release" pass is a few weeks for a team that already owns a full engine; keeping ~40 proxied services and the anti-tamper surface working is a permanent cadence of roughly 30–50 fixes across a major-release year. Source: open_source_ecosystem KQ5.

## 5. 64-bit and page-size hardware reality

- **64-bit-only devices** (Pixel 7+, 2022 onward) run no 32-bit code at all. A guest with only 32-bit native libraries cannot run there; Vessel refuses it on such devices and otherwise runs it via a **separate 32-bit helper APK** (one host process is one ABI; this is why every engine ships two packages).
- **16 KB page devices** (shipping since Android 15 on some Pixels; Play mandates 16 KB-aligned native code for updates from 2027-02-01) require 16 KB-aligned guest native libraries. Vessel's own native code is built 16 KB-aligned; a guest whose `.so` are only 4 KB-aligned may be refused or compat-flagged per device.

Source: android_platform_changes KQ3; full_system_container_internals §3.

**Measured (P2.4, API-37 16 KB-page emulator).** A 4 KB-aligned `.so` loaded into Vessel's process fails `dlopen` ("program alignment (4096) cannot be smaller than system page size (16384)"): the platform's 4 KB compatibility mode is chosen per *app* at launch from the host APK, so a guest library never gets it. With the linker in `fatal` mode (`bionic.linker.16kb.app_compat.enabled=fatal`) the same load **aborts the whole process**. Hence the install gate reads each 64-bit guest library's ELF `PT_LOAD` alignment and refuses misaligned ones on 16 KB devices; Vessel's own `libvessel.so` is 16 KB-aligned and the full suite passes in `fatal` mode.

### 5.1 The 32-bit helper APK — scope (P2.4)

- **Why it must be a separate APK.** A process has one ABI, fixed by the zygote that forks it; the host's 64-bit processes cannot load 32-bit code. Only an APK whose primary ABI is 32-bit (`android:use32bitAbi="true"`, 32-bit-only `abiFilters`) gets 32-bit processes.
- **Where it can exist at all.** Only devices with a 32-bit runtime (`Build.SUPPORTED_32_BIT_ABIS` non-empty). The Pixel 7+ and the current Android emulator images (including x86_64 API 34–37, whose ABI list is `x86_64,arm64-v8a`) have none, so there the answer is the refusal path, implemented and tested on the Pixel 7.
- **Shape.** `vessel-helper32`: the same `vessel-client`/`vessel-core`/`vessel-hook` modules built for `armeabi-v7a`/`x86`, declaring its own `:pN` stub grid. It runs under **its own UID** (not `sharedUserId`, which is deprecated and cannot be retrofitted onto an installed host), holds 32-bit guests' code and data in its own private storage, and takes launch/install commands from the host over a binder guarded by a **signature-level permission**. The host's `:core` stays the authority for the package list; the capability classifier routes a 32-bit-only guest to it (`AbiSelection.Chosen(viaHelper32 = true)`).
- **Status.** Not built. Until it is, the classifier **refuses** such a guest with the reason "needs the Vessel 32-bit helper, which is not available yet" rather than calling it Supported. Building it needs a test device with a 32-bit runtime (docs/11 §2 D3).

## 6. The phantom-process cap

Android 12+ kills app-forked child processes beyond a global cap of 32 (across all apps), with CPU-based kills, and the Android 14+ cached-app freezer freezes the whole UID cgroup once the host is cached. For the **in-process engine** this is mostly benign: guest Activities/Services run in Vessel's own `:pN` processes, which are ordinary app processes, not phantoms. It bites only when a guest forks its own native children (and for the Phase-4 container, where it is a first-class problem). Mitigations: keep `STUB_PROCESS_COUNT` modest, hold a foreground service while guests do background work, and offer (never require) a user-driven ADB-over-Wireless-Debugging helper to lift the cap. Source: full_system_container_internals §3(h); android_platform_changes KQ3.

## 7. The adapter-layer contract (`vessel-compat`)

This is the mechanism that keeps the recurring cost bounded and auditable.

- **One accessor per hidden member, per API-level variant.** A compile-time annotation processor generates a typed accessor from a declaration of the member and the API levels it exists on. A member missing on a declared level is a **build failure**, surfaced at compile time, not a runtime crash in the field.
- **No reflection outside `vessel-compat`.** Enforced by a lint/CI rule (`[05 §4](05-testing-ci.md)`). Any subsystem needing a hidden member adds an accessor; it never reflects inline.
- **A per-version porting runbook** lives beside the module. Porting to a new release is: (a) run the engine on the new release's beta with the hidden-API policy set to "warn" to surface newly-restricted members; (b) diff the system-service client singletons against the new `android.jar`; (c) check the activity-transaction field layout; (d) re-run the detection self-test and a Play-Integrity honesty check ([05](05-testing-ci.md)); (e) rebuild native with the new NDK for alignment. Each step maps to a subsystem above.
- **Version-gated registration.** The hook registry and service roster register entries behind `SDK_INT` gates, so a single build runs across API 31–37 and light-up is data-driven.

The result: a new Android release is an edit concentrated in `vessel-compat` plus a handful of registry entries, not a codebase-wide hunt — which is the difference between a project that survives the treadmill and one that stalls after one release.
