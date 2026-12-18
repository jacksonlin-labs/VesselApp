# Provenance

Vessel is an independently authored, clean-room implementation of an in-process Android app-virtualization engine, licensed Apache-2.0. This file is the provenance record required by [docs/04 §3.1](docs/04-security-compliance-licensing.md). It is kept current: a change that adds a module or draws on a new design source updates it in the same pull request.

## Rules

1. **Never copy** VirtualApp (`com.lody.virtual`) or any GPL-3, unlicensed, or proprietary-claimed derivative of it: no code, resources, or verbatim structure. Do not open those sources while working on Vessel.
2. **Design references** are limited to:
   - the maintainers’ unpublished research notes and the docs in this repository, which describe mechanisms in prose with AOSP citations;
   - AOSP source and the public Android SDK documentation;
   - the Apache-2.0 BlackBox 2.1.0 tag and its Apache-2.0 forks — read for design only, then re-implemented independently.
3. **Every non-trivial source file** carries the header below. CI rejects files without it (P0.2).
4. **Every contributor attests** to these rules on every pull request ([CONTRIBUTING.md](CONTRIBUTING.md)).

Source-file header (adapt the comment syntax to the language):

```
Copyright 2026 The Vessel Authors
SPDX-License-Identifier: Apache-2.0

Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
```

## Design inputs by module

The table lists the design sources for each module. Names such as inprocess_engine_internals refer to the maintainers’ unpublished research notes, which describe mechanisms in prose with AOSP citations.

| Module | Design inputs | Implementation status |
|---|---|---|
| `vessel-app` | docs/04 §2 (capability contract); limits_detection_security_legal KQ1 | Capability UI + full instrumented suite incl. corpus, detection-honesty (P0–P2) |
| `vessel-client` | docs/02 §1, §3, §4, §8; inprocess_engine_internals §1, §3, §4, §8; android_platform_changes KQ1–KQ4 | Activity/service/receiver/job engine, hook registry, identity proxies, API 35–37 path, FGS guard + anchor (P0–P2) |
| `vessel-server` | docs/02 §3, §5, §9; inprocess_engine_internals §3, §5, §8 | Server bootstrap, job-id remap, broadcast namespacing (P0.8) |
| `vessel-pm` | docs/02 §6; inprocess_engine_internals §6; open_source_ecosystem KQ4; android_platform_changes KQ3, KQ5 | ARSCLib parser, install policy, FGS-type + 16 KB ELF gates (P0.6–P2.4) |
| `vessel-core` | docs/01 §4–§5; inprocess_engine_internals §1 | IPC bootstrap, vuid, VEnvironment, stub pool (P0.5) |
| `vessel-profile` | docs/09; AOSP DevicePolicyManager / work-profile provisioning documentation; publicly documented behavior of AOSP TestDPC and Island (both Apache-2.0) | Stage-A system space: work-profile setup callbacks, policy-free admin, cross-profile relay prototype, space-side operations (S01–S06); stage B: relay protocol v1 with version negotiation, personal-side state machine and records, bilingual text set (S12, S14, S21) |
| `vessel-compat` | docs/03 §7; android_platform_changes KQ2 | @Mirror adapter layer, MirrorCatalog verified on API 34–37 (P0.3–P2.5) |
| `vessel-hook` | docs/02 §2, docs/03 §3; inprocess_engine_internals §2; android_platform_changes KQ2; open_source_ecosystem KQ3 | Pinned bypass gate (real blocked-member probe), proxy base (P0.4, P2.5) |
| `vessel-native` | docs/02 §7, docs/03 §5; inprocess_engine_internals §7; full_system_container_internals §3; android_platform_changes KQ3 | 16 KB-aligned libc PLT filesystem routing via ByteHook (A2) |
| Build logic (`build-logic/`) | docs/04 §3.2, docs/05 §4 (NOTICE generation, license registry) | NOTICE/license, reflection-containment and provenance gates (P0.1, P2.5–P2.6) |

## Android compatibility notes

- **Framework facts for API 35–37** (member names, finality, hidden-API flags, `ActivityThread.H` codes, message payload shapes) were read from the devices' own `/system/framework/framework.jar` with the SDK's `dexdump` — AOSP-built framework code, used for facts only, never copied — and then asserted on-device by the compat-accessor test.
- **Framework facts for API 31–33** (compatibility measurements, docs/11 §3) were read the same way, including, for triage, `services.jar` (which system-service check a guest call tripped). The one structural difference found — Android 12/12L building the activity record in `LaunchActivityItem.preExecute` — is handled through mirrors declared for exactly API 31–32.
- **API 37's `IServiceConnection.connected` signature** (an added `IBinderSession`) was read the same way. That `INsdManager.connect` checks the calling package came from the platform's own remote exception during corpus triage; the identity hook is the engine's existing pattern, given the interface name.
- **bundletool** (Apache-2.0, Google) runs at build time only, to split the split-APK test fixture's App Bundle into an `.apks`; it is not a runtime dependency and ships in no APK.
- **The app corpus** (docs/05 §3) runs third-party FOSS apps from F-Droid (several GPL-licensed) as *test inputs* only. They are never committed (D4), and no code from them enters Vessel; running an app inside an engine is not incorporating it.

## Third-party code

The 2026-10-22 product-foundation changes (scoped file cleanup, resumable instance removal,
atomic table replacement and per-instance WebView/notification namespaces) are independently
authored from the existing repository's storage/lifecycle contracts and the storage and lifecycle design. These changes added no vendored source or runtime dependency. JVM and on-device fixtures use Vessel's own test guest.

Vessel contains no vendored third-party source. Runtime dependencies are consumed as published artifacts, each recorded with its license in [`licenses/dependencies.tsv`](licenses/dependencies.tsv); the build generates the distributable NOTICE from that registry.

## A2 file access and creation (2026-10-22)

The Java Os adapter uses AOSP Libcore's `os` / `compareAndSetOs` API contract;
Context directory behavior was checked against AOSP ContextImpl. Native routing is independently
authored against the NDK libc interfaces and ByteHook's public API documentation
(https://github.com/bytedance/bhook/tree/v1.1.2). ByteHook 1.1.2 and its ARM runtime
dependency ShadowHook 2.0.1 are pinned published MIT artifacts; their original license text
is included in `licenses/` and the distributed NOTICE. No hook-engine source is vendored.
The x86 Prefab workaround keeps ShadowHook runtime-only instead of modifying Gradle caches.
Creation journal/recovery and guest I/O fixtures are independently authored from the product design and existing repository contracts.

## B2 lifecycle, import and instance shortcuts (2026-10-22)

The maintenance ledger, pending-operation admission gates, import session persistence,
shortcut routing and UI changes are independently authored from Vessel's existing contracts
and the product design. Shortcut pinning and lifecycle semantics were checked against
Android's public ShortcutManager documentation:
https://developer.android.com/reference/android/content/pm/ShortcutManager
and https://developer.android.com/develop/ui/compose/system/shortcuts/creating-shortcuts.
Tests use only Vessel's own APK/APKS fixtures and a separate validation application ID.
This batch adds no runtime dependency or vendored source.

## B3 shared updates and diagnostics (2026-10-22)

Legacy WebView ownership inventory, shared update journaling and diagnostic event storage are
independently authored from the product design. APK signature verification uses the published
Apache-2.0 `com.android.tools.build:apksig:9.4.1` artifact. Its public verifier contract was checked
against AOSP: https://android.googlesource.com/platform/tools/apksig/+/refs/heads/main/src/main/java/com/android/apksig/ApkVerifier.java.
No third-party source is vendored. Signature rotation is conservatively rejected in this batch;
only identical verified current signer sets are accepted. Test APKs are Vessel-owned fixtures.

## R01–R04 product completion (2026-10-22)

Onboarding, bilingual product text, capability presentation, runtime ownership recovery,
recent-use state, stable notification IDs and deferred component endpoints are independently
authored from the subsystem design and existing repository contracts. Notification and
PendingIntent boundary signatures were checked against AOSP's published interfaces:
https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/INotificationManager.aidl,
https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/IActivityManager.aidl,
and https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/NotificationManager.java.
The API 37 `getNotificationChannelGroupsWithoutChannels` call was observed on the isolated
Pixel 7 test runtime; no third-party application implementation was read or copied.
Process leases use Linux process start ticks and boot identity, plus the observed host slot name.
New test fixtures and all bilingual prose are authored for Vessel; this batch adds no dependency.

### R05 installation and data verification (2026-10-23)

The storage reserve/preflight, failed-read workspace cleanup and source re-selection UI were independently authored. Tests use only Vessel-owned APKs and synthetic accounts/files: signed required-split and versioned split fixtures, Android-enforced URI grants, actual WebView CookieManager/localStorage, SQLite schema migration, and the system document picker. No external account credentials, third-party implementation code or runtime dependencies were added. Low-storage paths use an injected capacity reader and a transaction checkpoint exception; they do not fill the workstation or phone.

## System space, stage A (2026-10-25)

`vessel-profile` and `RuntimeMode` (in `vessel-core`) are independently authored from
[docs/09](docs/09-system-space.zh.md) and the Android SDK reference for `DevicePolicyManager`,
`DeviceAdminReceiver`, `CrossProfileApps`, `UserManager`, `PackageInstaller` and `AccountManager`
(https://developer.android.com/reference/android/app/admin/DevicePolicyManager,
https://developer.android.com/work/managed-profiles,
https://source.android.com/docs/devices/admin/provision). The relay's shape — a cross-profile
activity intent carrying a binder — is the mechanism docs/09 §6.1 describes from Island's public
behavior (Apache-2.0); no Island or TestDPC source was read or copied for this code. Shelter (GPL-3)
was not consulted. The module uses public
SDK APIs only (no reflection, no hidden API) and adds no dependency.

## System space, stage B — JVM batch (2026-10-25)

The Google-dependency signals and space recommendation (`vessel-pm` `GoogleDependencies`,
`SpacePlacement`), the detector list reader (`KnownDetectors`), the personal side's system-space
records and state machine, the relay protocol v1 and the bilingual text set are independently
authored from [docs/09](docs/09-system-space.zh.md) §6.3, §8–§10 and the stage-A findings. The
manifest names the signals look for (`com.google.android.gms.version`, `FirebaseInitProvider`,
`com.google.firebase.MESSAGING_EVENT`, `SignInHubActivity`, `com.android.vending.BILLING`,
`com.google.android.geo.API_KEY`) are those the Google Play services, Firebase and Maps SDK
documentation tells apps to declare (https://developers.google.com/android/guides/setup,
https://firebase.google.com/docs/cloud-messaging/android/client,
https://developer.android.com/google/play/billing/integrate,
https://developers.google.com/maps/documentation/android-sdk/get-api-key). `FLAG_SYSTEM` /
`FLAG_UPDATED_SYSTEM_APP` are the public `ApplicationInfo` constants. JSON is read with ARSCLib's
bundled parser (already a dependency) or a small flat-object codec written for this module; no
dependency is added. No Island, TestDPC or Shelter source was read for this batch.


## System space, stage B — client, interface and device batch (2026-10-25)

The relay client (`SpaceClient`), the sync layer (`SpaceSync`, `SpaceStore`, `SpaceSetup`), the
redacted diagnostics section and the system-space screens in the library are independently authored
from docs/09 §5–§10 and the hybrid-space design. Platform behavior they rely on was checked against
the Android SDK reference for `LauncherApps` (`getActivityList`, `startMainActivity`, badged icons),
`UserManager` (`isQuietModeEnabled`, `getUserRestrictions`, `getSerialNumberForUser`) and
`Settings.ACTION_APP_NOTIFICATION_SETTINGS`
(https://developer.android.com/reference/android/content/pm/LauncherApps,
https://developer.android.com/reference/android/os/UserManager), and observed on the isolated test
build on a Pixel 7 (cached-app freezer killing a frozen process on a synchronous binder call; the
cross-profile filter gap during re-registration). The briefcase badge drawable is Vessel's own
vector. No third-party source was read; no dependency was added.

### S25 contextual usage tips

The independently authored native coach marks in `UsageTips.kt` follow the contextual education principles in [Android onboarding guidance](https://developer.android.com/design/ui/mobile/guides/patterns/onboarding) and [Apple onboarding guidance](https://developer.apple.com/design/human-interface-guidelines/onboarding): short, optional, contextual and replayable. No external implementation or UI assets were copied. The bilingual content is derived from the actual Vessel v0.2.0 flows and docs/04 and docs/09.
