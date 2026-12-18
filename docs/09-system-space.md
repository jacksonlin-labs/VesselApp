# 09 — System space (work profile backend): technical design and architecture

Chinese original: [09-system-space.zh.md](09-system-space.zh.md).

Status: **System space shipped with v0.2.0.** Provisioning and relay were verified on real Pixel 7 (API 37) and Pixel 5 (API 34) devices and on API 31/33/34/35/36 emulators on 2026-10-25. Google-account sign-in remains unverified. Findings identify the device and version, with results in §15.

---

## 1. Goals and non-goals

**Goals.** Without changing the existing in-process engine, give Vessel a second runtime backend: the work profile (managed profile) provided by the Android system, with Vessel as its profile owner. Apps put into it are genuinely installed inside that profile, with their own UID, data directory, and GMS and Play Store instances; Google sign-in, FCM push, Play in-app billing, and Play Integrity's app-identity verdict are all handled by the system. In Vessel, the user sees a "system space", listed alongside the existing "Vessel space" in the same app library.

**Non-goals.**
- Do not run the Vessel engine inside the system space; Vessel on the space side is purely a management end.
- Do not hide the system's "work profile" wording or the briefcase badge; do not disguise it as vendor-style dual apps.
- Do not create an AOSP clone profile, a Private Space, or a second work profile (these need signature permissions or are not allowed by the system).
- Do not manage Google account contents on the user's behalf; do not sync personal accounts into the space.
- Do not promise that a target app's terms of service change because of the installation method; do no anti-detection of any kind.
- Do not change any existing behavior, constraint, or policy position of the Vessel space (`REQUIRE_SECURE_ENV` is still refused in the Vessel space).

## 2. Terminology

| User-facing term | Technical term | Notes |
| --- | --- | --- |
| Vessel space | In-process engine (existing `vessel-client/server/core/pm/hook/native`) | Instances run inside Vessel's processes and UID |
| System space | Android managed profile (work profile), with Vessel as profile owner | The system calls it a "work profile"; the UI must disclose this correspondence plainly during the setup flow |
| Instance | One app instance in either space | Vessel space: at most 2 of the same package; system space: 1 of the same package |
| Personal side | Vessel's process in the primary user (user 0) | The Vessel the user opens day to day |
| Space side | The same Vessel APK's process in the managed profile | Copied and installed automatically by the system during provisioning; runs only management code |
| Relay | The cross-profile channel between the personal side and the space side | §6 |

The UI may show **only** the three terms "Vessel space / system space / instance", plus a one-time explanation of the system's "work profile" name; DPC, profile owner, managed profile, and provisioning do not appear in any user-visible text.

## 3. Overall architecture

```
Primary user (user 0)                          managed profile (user N, created by the system)
┌─────────────────────────────────┐            ┌────────────────────────────────────────┐
│ Vessel (personal side)          │            │ Vessel (space side = profile owner)    │
│  ├ library / add / manage UI    │            │  ├ SpaceAdminReceiver                  │
│  ├ existing engine :core /      │   relay    │  ├ two provisioning Activities         │
│  │  instance processes          │            │                                        │
│  ├ SpaceClient (new) ───────────┼────────────┼─▶ SpaceService (new)                   │
│  └ local records: space=SYSTEM  │   Binder   │  └ admin UI (minimal: account/status)  │
│    entries                      │            │                                        │
└─────────────────────────────────┘            │                                        │
                                               │ Play Store / GMS (system apps, enabled)│
                                               │ target app instances (real installs)   │
                                               └────────────────────────────────────────┘
```

Key points:
1. **One APK, two installations, two modes.** At startup `RuntimeMode` decides: if `UserManager.isManagedProfile()` and `DevicePolicyManager.isProfileOwnerApp(packageName)` are both true → space-side mode; otherwise personal-side mode. Space-side mode does **not** initialize the engine: it does not start `:core`, does not register the engine logic of `BinderProvider`, does not handle `BOOT_COMPLETED` forwarding, and does not allocate instance process slots. In the implementation the decision is made at the very start of `VesselApplication.attachBaseContext` (`RuntimeMode` lives in `:vessel-core`, so the engine's own entry points do not need to depend on `:vessel-profile`), and the same decision short-circuits the engine entry points the system may start (`:core`'s `HostBroadcastReceiver`), `LibraryActivity`, and `ShortcutActivity`. **[Stage-A finding, Pixel 7 / API 37]** The system starts `:core` inside the space for broadcasts (observed: `MY_PACKAGE_REPLACED`; `BOOT_COMPLETED` goes to the same receiver, not tested with a reboot); the decision keeps the engine from running, but the process still comes up. The space side therefore, after setup completes and after every Vessel update, disables **within that profile** the components this package declares in the `:core`/`:pN` processes (35 observed) (`setComponentEnabledSetting`, selected by process name, independent of engine class names); on re-check only the main process appears in the space. Personal-side components are not affected. **[S08W, emulators API 31/33/34/35/36]** After an update only the main process is in the space; but within about 1 s of setup finishing the system starts `:core` (`HostBroadcastReceiver`) for an already queued broadcast, about 0.7 s before the "disable engine components" step. The engine is short-circuited there by `RuntimeMode` and does not run; the process sometimes lingers on API 31/35/36 (from 20 s to a few minutes, until an update or reclaim) and was not seen on API 33/34; once the components are disabled it is not started again. Dealing with it would need either a new `KILL_BACKGROUND_PROCESSES` permission or the engine process ending itself, a design trade-off — **recorded only, not changed**.
2. **All space-side capabilities come from the profile-owner identity**, using only the public APIs of `DevicePolicyManager`, `PackageManager`, `PackageInstaller`, `AccountManager`, and `UserManager`. Zero hidden APIs, zero reflection; the two existing gates (reflection boundary, provenance) apply as usual.
3. **The personal side holds no privileges.** It can only ask the space side, through the relay, to perform operations, and record the results locally.
4. **The truth about the system space lives in the system.** Which apps are in the space, whether an account exists, and whether the space is paused are all determined by live queries on the space side; the personal side's local records are only a cache plus the names the user gave. They are refreshed through the relay each time the app library opens; on failure the library shows "Last known" status with its time.

## 4. Module `vessel-profile`

New Gradle module `:vessel-profile` (Android library), depending on `:vessel-pm` (reusing `VPackage` and the capability-classification model) and `:vessel-core` (base types for the environment and record tables); it does **not** depend on `:vessel-client/server/hook/native`. `:vessel-app` depends on it.

### 4.1 Components

| Component | Runs on | Responsibility |
| --- | --- | --- |
| `SpaceAdminReceiver : DeviceAdminReceiver` | Space side | `onProfileProvisioningComplete`: `setProfileEnabled`, `setProfileName("Vessel system space")`, enable the Play Store, write the "ready" marker, notify the personal side. `onEnabled/onDisabled` log |
| `GetProvisioningModeActivity` | Personal side (called by the system during provisioning) | Hard requirement on Android 12+: read `EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES`, return `EXTRA_PROVISIONING_MODE = PROVISIONING_MODE_MANAGED_PROFILE` (falling back to `…_ON_PERSONAL_DEVICE` when not in the allowed set), with `EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE` (session id). **[Stage-A finding, Pixel 7 / API 37]** **Not called** in the DPC-initiated flow executed by the role holder; kept for other versions/flows. **[S08W, emulators API 31/33/34/35/36]** Not called there either |
| `AdminPolicyComplianceActivity` | Space side (called by the system in the new profile) | Hard requirement on Android 12+: set no restrictive policies, immediately `setResult(RESULT_OK)`. The finishing step (`SpaceOwner.completeSetup`) is called both here and in `onProfileProvisioningComplete`; whichever arrives first wins, and it runs only once. **[Stage-A finding, Pixel 7 / API 37]** Not called; the whole finishing step ran in the receiver; **[S08W, emulators API 31/33/34/35/36]** not called there either; the whole finishing step ran in the receiver |
| `SpaceSetupActivity` | Personal side | Three-screen introduction → `isProvisioningAllowed` → launch `ACTION_PROVISION_MANAGED_PROFILE` → handle the result → finishing page |
| `SpaceService : Service` (AIDL `ISpaceService`) | Space side | List apps, put in apps, launch, remove, query status, delete the space. The Binder is a per-process singleton; every call checks that the caller is the same app (same app id, same profile group), so other apps cannot call it even if they obtain the Binder |
| `SpaceRelayActivity` (translucent, no UI, disabled by default in the manifest, enabled only on the space side) | Space side | Relay entry point: receive the callback Binder sent by the personal side via a cross-profile intent and hand back the service Binder; or perform "launch an app / add an account / open Play" and then `finish()`. These UI-type operations are not authenticated (they are the same things the user can do from the launcher's "Work" tab; `getLaunchedFromUid` observed as −1, and the referrer can be forged); privileged operations exist only on the service Binder |
| `SpaceClient` | Personal side | Establish and maintain the relay channel; expose suspend functions to the UI; rebuild the channel automatically when it drops; write results into local records |
| `SpaceAccountActivity` | Space side | Call `AccountManager.addAccount("com.google", …)`; and jump to the "Accounts" system settings inside the space |
| `RuntimeMode` (in `:vessel-core`) | Both sides | The decision in §3 point 1; shared by `:vessel-app` and the engine entry points |
| `SpaceUpdateReceiver` | Space side | After `MY_PACKAGE_REPLACED`, re-register the relay filter, enable the relay, and disable the engine components (idempotent) |
| `SpaceLabActivity` (debug builds only) | Personal side | Stage-A experiment entry point, driven by adb; not in release |
| `SpaceSync` / `SpaceStore` (B) | Personal side | Local cache of the system space (`system-space.json` + row table) and all operations: observe, handshake refresh, put in, Play install, hide, rename, delete the space; the UI calls only this |
| `SpaceSetup` (B) | Personal side | Builds the system setup intent (session id + product language) and hands the result to the state machine; the product setup screens live in `vessel-app`'s app library, and `SpaceSetupActivity` is kept only for the debug lab page |
| `SpaceStrings` / `SpaceDiagnostics` (B) | Both sides | All system-space Chinese and English text; the redacted section of the diagnostics report |

### 4.2 Manifest (merged into `:vessel-app`)

```xml
<receiver android:name=".SpaceAdminReceiver"
    android:exported="true"
    android:permission="android.permission.BIND_DEVICE_ADMIN">
    <meta-data android:name="android.app.device_admin" android:resource="@xml/space_device_admin" />
    <intent-filter>
        <action android:name="android.app.action.DEVICE_ADMIN_ENABLED" />
        <action android:name="android.app.action.PROFILE_PROVISIONING_COMPLETE" />
    </intent-filter>
</receiver>

<activity android:name=".GetProvisioningModeActivity" android:exported="true"
    android:permission="android.permission.BIND_DEVICE_ADMIN">
    <intent-filter>
        <action android:name="android.app.action.GET_PROVISIONING_MODE" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<activity android:name=".AdminPolicyComplianceActivity" android:exported="true"
    android:permission="android.permission.BIND_DEVICE_ADMIN">
    <intent-filter>
        <action android:name="android.app.action.ADMIN_POLICY_COMPLIANCE" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<activity android:name=".SpaceRelayActivity" android:exported="true"
    android:theme="@android:style/Theme.Translucent.NoTitleBar" android:excludeFromRecents="true">
    <intent-filter>
        <action android:name="${applicationId}.action.SPACE_RELAY" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
</activity>

<service android:name=".SpaceService" android:exported="false" />
```

`res/xml/space_device_admin.xml` contains only an empty `<uses-policies />`: Vessel requests no device-admin policy items (no camera disabling, no password policy, no device wipe). The profile owner's capabilities come from the identity itself and are unrelated to this file; keeping it empty is a verifiable commitment to the user (§11). **[S08W correction, API 31–33]** Before API 34 a profile owner must declare the `wipe-data` device-admin policy to call `wipeData`, otherwise "Delete space" fails (`No active admin … does not hold MASTER_CLEAR permission`, seen on API 33; API 34/35/36 work with an empty policy). So `res/xml/` declares `<wipe-data />` for API 31–33 and `res/xml-v34/` stays empty; the call is made from inside the work profile and deletes only that profile. The platform reads the policy list when the space is created, so an existing older space must be recreated. `SpaceDeviceAdminPolicyTest` pins both files.

The exported surface of `SpaceRelayActivity`: it accepts only the private action defined in §6, and works only for intents carrying a valid session Binder; any call without a Binder, or with a Binder whose interface does not match, immediately `finish()`es.

No new runtime permissions. `QUERY_ALL_PACKAGES` is not requested; the existing launcher-style `<queries>` is enough for listing apps on the space side (the space side only needs to see apps with `MAIN/LAUNCHER`).

### 4.3 Runtime-mode decision

```kotlin
object RuntimeMode {
    enum class Mode { PERSONAL, SPACE_OWNER, SPACE_FOREIGN }
    fun of(context: Context): Mode {
        val um = context.getSystemService(UserManager::class.java)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        if (!um.isManagedProfile) return Mode.PERSONAL
        return if (dpm.isProfileOwnerApp(context.packageName)) Mode.SPACE_OWNER else Mode.SPACE_FOREIGN
    }
}
```

`SPACE_FOREIGN`: Vessel has been installed into a work profile managed by someone else (a user of a corporate MDM installed Vessel into their work profile). In this case Vessel should run the engine like an ordinary app (it is just a managed app), but the system-space feature is hidden entirely, and the settings page explains "This Vessel runs in a work profile managed by another app". **[to verify]** Engine behavior inside a managed profile (file paths and notification channels may be affected by restriction policies): stage A had no work profile managed by someone else to test, so this is unverified. **Current implementation**: `SPACE_FOREIGN` runs the engine as usual (keeping existing behavior).

## 5. System-space lifecycle and state machine

### 5.1 States

```
NOT_SET_UP ──(user starts setup)──▶ SETTING_UP ──(system wizard done, PROVISIONING_COMPLETE received)──▶ READY
    ▲                                   │                                                                  │
    │                          (cancel / failure)                                                    (user pauses)
    │                                   ▼                                                                  ▼
    └────────────────────────────── NOT_SET_UP                                                           PAUSED
                                                                                                           │
UNAVAILABLE(reason) ◀── isProvisioningAllowed()=false and no profile of our own                        (resume) → READY

READY/PAUSED ──(user deletes the space / system or user removes the work profile in Settings)──▶ NOT_SET_UP
```

`UNAVAILABLE.reason`: `EXISTING_PROFILE` (a work profile already exists, possibly from a corporate MDM / Island / Shelter), `MANAGED_DEVICE` (the device is managed), `USER_LIMIT`, `FEATURE_MISSING` (`FEATURE_MANAGED_USERS` is missing), `UNKNOWN`. `isProvisioningAllowed()` returns only a boolean, so the personal side infers the reason: `UserManager.userProfiles.size`, `PackageManager.hasSystemFeature(FEATURE_MANAGED_USERS)`; **[Stage-A finding]** in SDK 37 neither `isDeviceManaged` nor `deviceOwnerComponentOnAnyUser` is a public API, so the implementation infers `MANAGED_DEVICE` from `isOrganizationOwnedDeviceWithManagedProfile` (public), and `EXISTING_PROFILE` from profiles in `UserManager.userProfiles` other than our own space. `USER_LIMIT` has no public signal (the user count needs a privileged permission), so any refusal that cannot be explained is `UNKNOWN`, without guessing. Our own space is discovered with `CrossProfileApps.targetUserProfiles` (on API 35+ additionally filtered with `isManagedProfile(user)`).

### 5.2 Provisioning sequence

1. Personal side `SpaceSetupActivity`: three-screen introduction → `isProvisioningAllowed(ACTION_PROVISION_MANAGED_PROFILE)`.
2. Build the intent: `ACTION_PROVISION_MANAGED_PROFILE` + `EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME` (`SpaceAdminReceiver`) + `EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE` (`PersistableBundle{sessionId}`). `startActivityForResult`. Write the local state `SETTING_UP{sessionId, startedAt}`.
3. The system (on Android 12+ usually with the Device Policy Management Role Holder taking over the UI) calls the personal side's `GetProvisioningModeActivity` → returns the managed-profile mode.
4. The system creates the profile, copies and installs Vessel, and calls the space side's `AdminPolicyComplianceActivity` (`RESULT_OK`) and `SpaceAdminReceiver.onProfileProvisioningComplete`. Space side: `setProfileName`, `enableSystemApp(admin, "com.android.vending")`, register the relay filter and enable the relay, disable the engine components, hide its own launcher entry, and finally `setProfileEnabled`, writing `space-owner.json` to space-side private storage. **[Stage-A finding, Pixel 7 / API 37]** Every step succeeded; Play services is present by default (26.34.36); the system also gave the new profile the default restrictions `no_debugging_features`, `no_bluetooth_sharing`, `no_install_unknown_sources` (with Vessel's admin recorded as the enforcer).
5. Personal side `onActivityResult`: `RESULT_OK` → set the state to "finishing", and wait for a successful space-side handshake (or receiver completion) before setting `READY` and bringing up the finishing page; `RESULT_CANCELED` → `NOT_SET_UP`, showing "Canceled. Your Vessel space is not affected." **[Stage-A finding, Pixel 7 / API 37]** `RESULT_OK` arrives about 1 s before `onProfileProvisioningComplete` (two measurements: 1.06 s / 0.73 s); during this window `isProvisioningAllowed` is already false and the space is not yet visible to `CrossProfileApps`, so re-inferring directly would wrongly show "unavailable" — the S12 state machine must cover this window. **[Stage-B finding, Pixel 7 / API 37, around isolated build `0be7af48`]** Full product-UI flow: `RESULT_OK` (space not visible) → `FINISHING` → (space visible 1.05 s later) `READY` → v1 handshake 1464 ms (space-side cold start); `UNAVAILABLE` never appeared in `system-space.json`. This time the consent page appeared within 10 s, with no role-holder update retries. The personal side's language is passed in the admin extras at setup, and the space name follows the language as "Vessel 系统空间 / Vessel system space" (verified with one setup each).
   **[Stage-B finding, Pixel 5 / API 34, product UI]** The consent page comes from AOSP `managedprovisioning` ("Let's set up your work profile"), followed by three explanation pages (each needs "Next"). Callback order matches stage A: `RESULT_OK` (space not visible) → +0.35 s `onProfileProvisioningComplete` → +0.66 s `READY` → v1 handshake 670 ms.
6. Finishing page: **Add a Google account (recommended)** (via the relay, the space side's `SpaceAccountActivity` calls `AccountManager.addAccount`) / Add apps now.

**[Stage-A finding, Pixel 7 / API 37]** The system UI is provided by the role holder Android Device Policy (`com.google.android.apps.work.clouddpc`): it first tries to update the role holder via Play (which failed on this device's network, retrying every minute, and fell back to the installed version after 2–4 minutes), then shows the "Let's separate your work apps" consent page, and completes about 3 s after confirmation; neither `GET_PROVISIONING_MODE` nor `ADMIN_POLICY_COMPLIANCE` from step 3 was called. **[S08W, emulators API 31/33/34/35/36]** The consent page always came from AOSP `managedprovisioning` ("Let's set up your work profile", one page, then two status pages with Next) and there was no role-holder flow; neither Activity was called; `RESULT_OK` arrived first and `onProfileProvisioningComplete` 1–4 s later (emulators under concurrent load; 0.3–1 s on real devices); "Finishing…" covered the gap and `UNAVAILABLE` never appeared in the state file. Samsung and Xiaomi are still to be verified (no devices); for adding a Google account see §7 (unverified).

### 5.3 Recovery and consistency

- **Personal side loses its records** (data cleared, reinstall): at startup enumerate `UserManager.userProfiles`; if a managed profile exists and the relay handshake succeeds and replies "I am Vessel's space side", the state is restored to `READY`, the app list is rebuilt from the space side, and app labels are used as names.
- **The profile is removed by the user in system settings**: the relay handshake fails and `userProfiles` no longer contains a managed profile → `NOT_SET_UP`; local `space=SYSTEM` records are marked "space deleted", and are cleaned up after a one-time notice in the app library.
- **The space is paused** (the system quick toggle "Pause work apps"): `UserManager.isQuietModeEnabled(userHandle)` is true → `PAUSED`; that space's instances are greyed out in the app library with the explanation "The system space is paused", and tapping leads to the system toggle (the first version does not call `requestQuietModeEnabled` itself; that API is only allowed for the default launcher or privileged callers). **[Stage-A finding, Pixel 7 / API 37]** While paused the relay action still resolves to the system forwarder, but the request is silently dropped (no prompt, connect timeout), so the pause state must be checked before every use of the relay.
- **[Stage-A finding, Pixel 7 / API 37]** Recovery after clearing the personal side's data works (handshake 61 ms, list rebuilt from the space side); for both `wipeData` and the user deleting the work profile in settings, the profile disappears within about 1 s, and the personal side immediately has no route and receives the Binder death notification.
- **Vessel upgrade**: both sides update together (the system installs the package per user), and the AIDL must stay backward compatible by one version: interface methods are only added, never changed, and the first handshake exchanges `protocolVersion`.

## 6. Relay (cross-profile channel)

### 6.1 Primary design: cross-profile intent carrying a Binder

Android's public APIs only allow Activity intents to resolve across profiles (`DevicePolicyManager.addCrossProfileIntentFilter`, "Only activity intents are supported"), but `Bundle.putBinder` can put an `IBinder` into the intent extras, and the Binder object is passed between users natively over IPC. So:

1. When provisioning completes on the space side: `dpm.addCrossProfileIntentFilter(admin, IntentFilter(ACTION_SPACE_RELAY).apply { addCategory(DEFAULT) }, FLAG_MANAGED_CAN_ACCESS_PARENT)`, so that this action sent from the personal side resolves to the space side's `SpaceRelayActivity`. **[Stage-A finding, correction]** This draft originally said `FLAG_PARENT_CAN_ACCESS_MANAGED`, which is the wrong direction: AOSP `DevicePolicyManagerService.addCrossProfileIntentFilter` registers that flag with the profile as source and the parent as target (so intents sent from the space are handled by the personal side); going from the personal side into the space needs `FLAG_MANAGED_CAN_ACCESS_PARENT` (parent as source). The implementation first clears this package's own filters and then registers, and redoes this after every Vessel update. The action includes the `applicationId`, so verification and release packages never answer each other; `SpaceRelayActivity` stays disabled on the personal side, so the same-named action on the personal side resolves only to the system forwarder.
2. Personal side `SpaceClient.connect()`: create an `ISpaceCallback.Stub`, `Intent(ACTION_SPACE_RELAY).putExtras(Bundle().apply { putBinder(EXTRA_CALLBACK, stub) ; putInt(EXTRA_PROTOCOL, 1) })`, `startActivity` (needs `FLAG_ACTIVITY_NEW_TASK`).
3. Space side `SpaceRelayActivity.onCreate`: take out the callback Binder, `bindService(SpaceService)` to get the `ISpaceService` Binder, call `callback.onConnected(serviceBinder, protocolVersion)`, and immediately `finish()` (translucent, no animation, not in recents).
4. From then on the personal side holds the `ISpaceService` proxy directly, with calls in both directions; `linkToDeath` watches for death of the space-side process, and steps 1–3 are rerun the next time it is needed. The space-side `SpaceService` may be reclaimed by the system when it has no clients; this is expected behavior.

This is the mechanism reflected in Island's public behavior (its source is Apache-2.0; per docs/04 §3.1 it may serve only as a design reference and must not be copied).

**[Stage-A finding, Pixel 7 / API 37]**: (a) `putBinder` is delivered via a cross-profile Activity intent, with handshakes of 61–165 ms; cold start, space-side process re-creation, and `onAppsChanged` push-back all work; (b) it works while the personal side is in the foreground (including when initiated from a foreground Activity after a process cold start). Launching an app in the space: a direct `startActivity` from the space-side Service is blocked by BAL; a `PendingIntent` created on the space side and sent by the foreground personal side with a BAL grant works; personal-side `LauncherApps.startMainActivity(component, spaceUser)` works and needs no relay; launching via the relay Activity works (about 77 ms). Launching from a notification was not tested; (c) a screen recording of a cold start shows only Vessel's own splash screen; the forwarder and the translucent Activity are invisible, with no system prompt — acceptable. **[S08W]** On emulators API 31/33/34/35/36 the handshake, app list, put-in/hide, personal-side `LauncherApps` launch and reconnect after a personal-process cold start all work; launching through the relay Activity and via `PendingIntent` was not repeated per version.

**[Stage-B finding, Pixel 7 / API 37]**
- **The space-side process gets frozen.** An idle space-side process enters the cache and is frozen by the system; a **synchronous** Binder call to a frozen process is not executed — the system simply kills it (logcat: `Sync transaction while frozen`), and the caller gets `DeadObjectException`. `SpaceClient` maps this to `gone`, and for idempotent calls (state, list, put in, hide, retry Play) reconnects once and runs the call again (measured reconnect 164–176 ms). `wipeSpace` is not retried: it first wakes the space side with one retryable `protocolVersion()` call, then calls delete, and counts as successful **only after the profile is observed to disappear** (measured about 0.7 s from the delete request to the profile disappearing). The first implementation treated `gone` during delete as success; in testing the space had not actually been deleted, and this has been fixed.
- **Routing gap after an update.** After `MY_PACKAGE_REPLACED` the space side first did `clearCrossProfileIntentFilters` and then registered; relay intents sent by the personal side during that gap were dropped by the forwarder ("cannot be forwarded"), showing up as an 8 s timeout. Fix: clearing is done only at setup (on update it only registers again, and the platform keeps a single copy of an identical filter); the client retries once after a connect timeout. After the fix, with an update and a connection happening at the same time, the handshake succeeded in 295 ms.
- **[Stage-B finding, Pixel 5 / API 34]** The same frozen-process path (a sync call kills the frozen process; reconnect and retry; wake before the wipe and confirm by observation) occurred and passed; the wipe completed in about 0.8 s.
- Handshake v1: protocol version 1 agreed on both sides; `linkToDeath` is now registered only once per Binder (previously the same Binder was registered repeatedly, and a death notification was recorded twice).

### 6.2 Alternative: `INTERACT_ACROSS_PROFILES` (API 30+)

The profile owner calls `dpm.setCrossProfilePackages(admin, setOf(packageName))`, and the personal side uses `CrossProfileApps.canRequestInteractAcrossProfiles()` / `createRequestInteractAcrossProfilesIntent()` to ask the user for a one-time grant (the system page "Connected work & personal apps"). After the grant, `CrossProfileApps.startActivity(intent, userHandle)` can start any of its own Activities on the other side with extras (no translucent relay needed), and Google's official Connected Apps SDK also builds service-level cross-profile binding on this permission. Cost: one more user grant, one more system page. Switch to it if (b)/(c) of 6.1 are unacceptable. **Decision:** 6.1 is used; verified on Pixel 7 and API 31/33/34/35/36 emulators. The Connected Apps SDK is unnecessary.

### 6.3 Protocol (AIDL, `io.github.jacksonlin_labs.vessel.profile`)

```
interface ISpaceService {
    int protocolVersion();
    SpaceState state();                       // READY / PAUSED, account count, whether Play is enabled, profile name
    List<SpaceApp> listApps();                 // package name, label, version, whether put in by Vessel, install source (installExisting/play)
    SpaceResult addFromDevice(String pkg);     // installExistingPackage; returns OK / NOT_INSTALLED_IN_PARENT / BLOCKED / FAILED(msg)
    SpaceResult launch(String pkg);            // startActivity(getLaunchIntentForPackage) on the space side
    SpaceResult remove(String pkg);            // PackageInstaller.uninstall (silent for a profile owner) or system confirmation
    void requestAddGoogleAccount();            // brings up SpaceAccountActivity
    void openAccountSettings();                // Settings.ACTION_SYNC_SETTINGS inside the space
    void openPlayStore(String pkg);            // market://details?id= inside the space
    void wipeSpace();                          // dpm.wipeData(0); the personal side has completed the double confirmation before calling
}
interface ISpaceCallback {
    void onConnected(IBinder service, int protocolVersion);
    void onAppsChanged();                      // pushed after the space side observes PACKAGE_ADDED/REMOVED
}
```

Every `SpaceResult` carries a machine-readable code and a localizable message key, never system exception text (that goes only into diagnostics). The stage-A prototype returns a `Bundle` (`code` + `detail`), and has an extra experimental `launchIntent(pkg): PendingIntent`; `requestAddGoogleAccount` / `openAccountSettings` / `openPlayStore` are implemented as ops of the relay Activity (they need a foreground UI, which a Service cannot start). S14 finalizes v1.

**[Stage-B implementation, S14] v1 finalized.** Return values stay as `Bundle` (`code` + optional diagnostic `detail`), so new result keys do not need new methods. AIDL assigns transaction codes in declaration order, so v1 keeps the order and signatures of the 9 stage-A methods unchanged (transaction codes unchanged) and only appends at the end:

```
ISpaceService v1: protocolVersion, state, listApps, addFromDevice, launch, launchIntent, remove, wipeSpace, addCallback,
                  minProtocolVersion, removeCallback, retryPlay            ← appended in v1; from here on, add only, never change
ISpaceCallback v1: onConnected(IBinder service, int protocolVersion), onAppsChanged
```

- `launch` keeps its slot and always returns `unsupported` (a Service starting an Activity is blocked by BAL); launching uses personal-side `LauncherApps.startMainActivity` or the relay `launch` op. `remove` = hide (§16 item 6), no longer trying uninstall first. `state()` adds `minProtocol` and `restrictions` (the user-restriction keys currently in effect for the space user, used to list them truthfully in "About the system space"). `retryPlay` corresponds to §7 "Play enabling fails → retry on the management page".
- Result codes: `ok / pending / not_installed / not_preinstalled / unsupported / failed`; `SpaceProtocol.messageKey(code)` → `space_result_<code>`; an unknown code (from a newer side) is displayed as `failed`.
- Version negotiation: `SpaceProtocol.VERSION = 1`, `MIN_VERSION = 1` (at most one version behind). The personal side sends `protocol` / `protocolMin` in the relay intent; the space side replies `onConnected(service, VERSION)`; the personal side then fetches `minProtocolVersion()` and, via `negotiate(ours, theirs)`, takes the highest version both sides support; with no overlap it returns "which side needs updating". The stage-A prototype (version 0) is below v1's minimum and is judged incompatible.
- Authentication unchanged: `callerIsSelf` = same app id (arithmetic of uid modulo 100000; `sameApp` has a JVM test) and the caller's user is within this profile group; no hidden methods are called.
- Tests: `SpaceProtocolTest` (two-way consistency of the handshake for both version numbers, the incompatible direction, uid arithmetic, result-code text keys, **fixed AIDL method order** — changing the order or deleting a method makes the test fail).

## 7. Implementation notes for in-space operations

| Operation | API | Notes |
| --- | --- | --- |
| Enable the Play Store | `dpm.enableSystemApp(admin, "com.android.vending")` | Run when provisioning completes; failure does not block `READY` — the state is marked `playEnabled=false` and the management page offers "Retry" |
| Put in an installed app | ~~`dpm.installExistingPackage(admin, pkg)`~~ → for preinstalled apps, `dpm.enableSystemApp(admin, pkg)` | **[Stage-A finding, Pixel 7 / API 37]** `installExistingPackage` throws `SecurityException`: AOSP requires a device owner or an **affiliated** profile owner, which a work profile on a personal phone never satisfies (the same applies to silent installation, `canSilentlyInstallPackage`). `enableSystemApp` checks only for a profile owner and works for **preinstalled apps** (YouTube observed); for user-installed apps it throws `IllegalArgumentException` → `not_preinstalled`. User-installed apps can only be installed with Play inside the space (§16 item 6). The implementation still tries `installExistingPackage` first (in case an affiliated scenario appears in future). The licensing verdict `appLicensingVerdict` is unverified |
| Install with Play inside the space | `openPlayStore(pkg)` → `market://details?id=` inside the space | Needs a Google account already signed in inside the space; after install, `PACKAGE_ADDED` is pushed back |
| Launch an instance | Space side `startActivity(pm.getLaunchIntentForPackage(pkg))` | Triggered via the relay; the launcher's "Work" tab is an equivalent entry point |
| Remove an instance | Space side `PackageInstaller.uninstall(pkg, statusReceiver)`; when refused, for preinstalled apps `dpm.setApplicationHidden(admin, pkg, true)` | **[Stage-A finding, Pixel 7 / API 37]** A non-affiliated profile owner cannot uninstall silently: `uninstall` throws `SecurityException` (needs `REQUEST_DELETE_PACKAGES` + user confirmation, §16 item 6). Hiding works: the app disappears from the space and `PACKAGE_REMOVED` is pushed back; data stays until the space is deleted; putting it in again un-hides it. Only this copy in the space is affected; the primary user is not (observed) |
| Add a Google account | `AccountManager.addAccount("com.google", null, null, null, activity, cb, null)` | Must be called in a space-side Activity context (brought up via a relay op); failure codes go into diagnostics. **[Stage-A finding, Pixel 7 / API 37, sign-in unverified]** Google's add-account screen opens inside the space, but after about 10 s reports that it cannot connect to Google's servers; the inferred cause is that this phone reaches Google through a per-app VPN on the personal side, and apps in the space are not covered by it. Needs a re-test with a test account and a network that can reach Google |
| Delete the space | Space side `dpm.wipeData(0)` | Irreversible; before calling, the personal side shows the list of apps that will be deleted and requires typed confirmation. **[Stage-A finding, Pixel 7 / API 37]** Completes in about 1 s. **[S08W]** On emulators API 31–36 the in-app delete converges in about 2.4–2.7 s (API 31–33 need the §4.2 `wipe-data` declaration); deleting outside the app takes ≤0.3 s, with the one-time notice and its confirmation working |
| Pause / resume | First version: lead to the system quick toggle | `requestQuietModeEnabled` left for later |

**[Stage-B finding, Pixel 7 / API 37, product UI]** One-tap put-in of a preinstalled app (YouTube: `installExistingPackage` refused → `enableSystemApp` succeeded); a user-installed app (Firefox) goes through "open in the system space's Play Store", Play opens in user 12 in a signed-out state, and the row is recorded as `pendingPlay`; "Open" from the app library / success page launches it in user 12 via personal-side `LauncherApps.startMainActivity`; "System notification settings" in instance details opens that app's notification settings inside the space via the relay `notifications` op (a new op, interface unchanged); "Google account › Add" opens Google's add-account screen inside the space (`PreAddAccountActivity` u12), and per the decision stops there, without signing in; "Remove from the system space" = hide (user 12 `hidden=true`, user 0 unchanged), and putting it in again un-hides it; while paused, the app library and management page show the paused state, tapping gives the system-toggle explanation, and no relay call is made; both deleting the space and "deleting outside the system" (simulated with `pm remove-user`, which follows the same convergence path as deleting in system settings) converge; the latter shows a one-time notice in the app library, marks the rows "Removed with the space", and clears them after confirmation.

## 8. Capability-classification extensions and space recommendation

### 8.1 New static signals (`:vessel-pm`, manifest level, deterministic)

| Signal | Source | Meaning |
| --- | --- | --- |
| `GMS_VERSION_META` | `<meta-data android:name="com.google.android.gms.version">` | Integrates Play services |
| `FIREBASE` | Component `com.google.firebase.provider.FirebaseInitProvider`, a service that extends/is named with `FirebaseMessagingService`, `com.google.firebase.iid.*` | Firebase (including FCM push) |
| `GOOGLE_SIGN_IN` | Activity `com.google.android.gms.auth.api.signin.internal.SignInHubActivity`, or Credential Manager–related `com.google.android.gms.auth.api.identity.*` | Uses Google sign-in |
| `PLAY_BILLING` | Permission `com.android.vending.BILLING` | Play in-app billing |
| `MAPS_KEY` | `<meta-data android:name="com.google.android.geo.API_KEY">` | Maps SDK |
| `GOOGLE_APP` | Package-name prefix `com.google.android.` | Google's own apps |

`Classification` gains `googleDependencies: List<GoogleDependency>` and `recommendedSpace: Space`. Signature/package-name-level signals do not need the resource table, and the existing policy of "load the resource table only when an attribute is a resource reference" is kept.

**[Stage-B implementation, S10]** `:vessel-pm`'s `GoogleDependencies.of(VPackage)` looks only at names declared in the manifest, and is deterministic:
- `GMS_VERSION_META` is decided by **whether the meta-data name exists**. The Play services library declares `android:value="@integer/google_play_services_version"` (a resource reference); the existing `applicationMetaData` keeps only values the platform would type (reference values are not in it, and it is the `ApplicationInfo.metaData` the engine provides to instances, which is not changed); so `VPackage` adds `applicationMetaDataNames` (all `<application>` meta-data names), and engine behavior is unchanged.
- `FIREBASE`: any `com.google.firebase.*` component (including `FirebaseInitProvider`, `iid.*`, `ComponentDiscoveryService`), or a Service name containing `FirebaseMessagingService`, or a Service intent-filter with `com.google.firebase.MESSAGING_EVENT` (the app's own subclass name belongs to the app; the action belongs to Firebase).
- `GOOGLE_SIGN_IN`: `SignInHubActivity`, `com.google.android.gms.auth.api.identity.*`, and Credential Manager's Play services implementation `androidx.credentials.playservices.*`.
- `MAPS_KEY`: `com.google.android.geo.API_KEY`, and the old name `com.google.android.maps.v2.API_KEY`.
- `PLAY_BILLING` and `GOOGLE_APP` as in the table above.
- `Classification.recommendedSpace`: the preselection when the app is treated as "installed on the phone, not yet in the system space"; the add flow refines it with `SpacePlacement` using the source and space state. Neither field changes the Vessel-space verdict (`verdict`).
- Tests: `GoogleDependenciesTest` uses ARSCLib to generate real binary manifests, covering each signal (including `gms.version` with a reference value), similar names not misdetected, stable combined order, and unchanged verdict.

### 8.2 "Known to detect virtual environments" data file

`vessel-app/src/main/assets/known-detectors.json`:

```json
{ "version": 1, "updated": "2026-10-25",
  "packages": [ { "pkg": "com.example.bank", "reason": "RASP", "source": "first-round field test 2026-11", "sinceVersion": null } ] }
```

Produced and maintained from the first round of field testing on target apps; the boolean parameter of `GuestLibrary.classify(..., knownToDetect)` is now looked up from this file. When the file is empty, behavior is the same as today.

**[Stage-B implementation, S11]** `:vessel-pm`'s `KnownDetectors.parse(text)` (using the JSON parser bundled with the existing dependency ARSCLib, no new dependency); an empty `sinceVersion` = all versions, otherwise only version codes ≥ that value count. An unreadable file (malformed, unknown `version`, missing `packages`) is treated as an empty list, with the reason stated in `error` — the same behavior as having no file; entries missing a package name or reason are skipped and counted. `GuestLibrary` reads the asset once on first use, and both `classify` and the app-library list look it up through it (`CapabilityActivity`'s test extra can still force the flag). The file shipped with the APK is **empty**: entries come only from field testing, there is no field-test data in this stage, and nothing is pre-filled. Tests: `KnownDetectorsTest` (shipped file readable and empty, empty list leaves verdicts unchanged, a sample entry gives the hint and the system-space recommendation, `sinceVersion`, bad files).

### 8.3 Recommendation rules (deterministic, outputting a one-line reason key)

| Condition (matched in order) | Available spaces | Preselected | Reason key |
| --- | --- | --- | --- |
| Source is an APK file / `.apks` / `.xapk` (not installed on the phone) | Vessel only | Vessel | `reason_file_source` |
| Declares `REQUIRE_SECURE_ENV` | System only | System | `reason_secure_env` |
| The package already exists in the system space | Vessel only | Vessel | `reason_system_has_one` |
| `GOOGLE_APP` | Both | System | `reason_google_app` |
| Any of `GOOGLE_SIGN_IN` / `PLAY_BILLING` / `MAPS_KEY` / `FIREBASE` / `GMS_VERSION_META` | Both | System | `reason_needs_google` |
| Known to detect | Both | System | `reason_detects` |
| Other | Both | Vessel | `reason_default` |

**[Stage-A finding impact]** Because §7 "put in an installed app" works only for preinstalled apps, "available spaces" needs one more rule: source is installed on the phone, but not a preinstalled app → the system-space option becomes "install from the system space's Play Store" (needs a Google account signed in inside the space). §16 item 6 has settled on this approach, and S10 implements it accordingly.

When the system space is `NOT_SET_UP` / `UNAVAILABLE` / `PAUSED`, the option stays but is greyed out, with a status explanation and an action (go to setup / reason it is unavailable / go to resume). The Vessel space's existing refusals (32-bit, 16 KB, incomplete splits) affect only the Vessel option; the system space is not subject to these limits (it is a real installation).

**[Stage-B implementation, S10]** `:vessel-pm`'s `SpacePlacement.decide(PlacementInput)`, first match in table order, outputs `Placement(options, preselected, reason, systemRoute)`:
- `systemRoute`: already in the space → `ALREADY_IN_SPACE`; the personal side's `ApplicationInfo.flags` contains `FLAG_SYSTEM` or `FLAG_UPDATED_SYSTEM_APP` → `ENABLE_PREINSTALLED` (one-tap put-in); otherwise `PLAY_IN_SPACE` (install from the system space's Play Store, needs Google sign-in inside the space).
- One row is added between "known to detect" and "other": Vessel-space verdict is REFUSED (32-bit, 16 KB, incomplete splits, etc.) → both, preselect system, reason key `reason_vessel_cannot_run`. This is the deterministic realization of the last paragraph of this section, "refusals affect only the Vessel option", and does not change the order of the other rows.
- The `REQUIRE_SECURE_ENV` row comes before the "system space already has it" row (table order); in that case `systemRoute = ALREADY_IN_SPACE`, and the UI says "The system space already has this app".
- Greying out and actions are decided by the UI from `SpaceStatus`, without changing the recommendation result.
- Tests: `SpacePlacementTest` covers every row, the order between rows, the preinstalled check (including updated preinstalled apps), and reason keys.

## 9. Data model

The personal side's existing instance record table (the `:vessel-core` server-side table, line-based text, atomic replacement) gains a column `space` (`VESSEL` | `SYSTEM`); old rows default to `VESSEL`, compatible with the existing 7/9/10-column reading logic. `SYSTEM` rows contain only: `space, packageName, displayName, addedAt, source(installExisting|play|external), lastKnownState, lastSeenAt`; no instance directory, vuid, or process slot.

The system space's own state is stored on the personal side in `files/system-space.json`: `{state, sessionId, profileUserSerial, protocolVersion, playEnabled, accountCount, lastHandshakeAt, unavailableReason}`. `profileUserSerial` is obtained with `UserManager.getSerialNumberForUser` and is used to tell "the profile we created" apart from "other profiles".

The space side stores only `files/space-owner.json`: `{sessionId, readyAt, playEnabledAt}`.

**[Stage-B implementation, S12]**
- **The `space` column and system-space rows.** The engine's record table is rewritten whole by `:core`'s `PackageTable` (`:vessel-server`) from engine records only, so non-engine rows would be dropped; per §14 the engine is not changed, so `SYSTEM` rows are stored in the personal side's own `files/system-space-apps.tsv` (whole-table atomic replacement: temp file + sync + rename), and the engine table is unchanged. The row format starts with the `space` column: `system \t package name \t user-given name \t app label \t addedAt \t source \t lastKnownState \t lastSeenAt`. `RecordSpace.of(line)`: first column `system` → SYSTEM; anything else (7/9/10/16-column rows written by the engine, whose first column is a numeric vuid) → VESSEL. A system-space row is an invalid row to the engine's `GuestRecord.fromLine` (it cannot be misread). Compared with the text above: there is an extra `label` column (so the app library can still show the name when the space is unreachable); `source` takes `preinstalled | play | external` (`installExisting` is unreachable on a personal device, §7); `lastKnownState` takes `present | pendingPlay | spaceRemoved`.
- **Rebuild from the space as the source of truth.** `SystemRecords.reconcile`: shows apps put in by Vessel, apps the user installed in the space themselves, and apps that already have a record; the space's built-in system apps (Play Store, Settings) are not instances; rows that disappear from the list are deleted, while those waiting for a Play install are kept; user-given names and added times are preserved.
- **State machine.** `SpaceStatus` / `SpaceStateMachine.reduce` (pure function): `NOT_SET_UP → SETTING_UP → FINISHING → READY ⇄ PAUSED`, plus `UNAVAILABLE(reason)`. `FINISHING` is "finishing": entered after `RESULT_OK`, and moves to `READY` only when **the space is visible or the handshake succeeds**; within a 2-minute grace period, "unavailable / not set up" signals and `no_route` do not change the state (stage A measured this window at 0.3–1.06 s). During `SETTING_UP` system signals are ignored (the system wizard is in charge), and 10 minutes without a result counts as abandoned (in stage A, the longest including retries was about 4.5 minutes). A visible profile whose relay gives `no_route` (outside the grace period) → `UNAVAILABLE(EXISTING_PROFILE)` (Vessel installed in a work profile managed by someone else), and the same profile stays in this state until a handshake succeeds. If the space disappears while `READY/PAUSED` → `NOT_SET_UP/UNAVAILABLE`, with a one-time "space deleted" notice, and system-space rows are marked `spaceRemoved`; the user deleting the space in Vessel (`Wiped`) sets no notice. Canceling setup sets a one-time "canceled" notice. When the personal side has lost its records, a visible space restores `READY` immediately (`PAUSED` if paused), later confirmed by the handshake.
- **File.** `system-space.json` fields: `state, since, sessionId, profileUserSerial, protocolVersion, playEnabled, accountCount, lastHandshakeAt, unavailableReason, lastRelayError, setupCanceled, removedNotice`; the stage-A `{state, updatedAt, sessionId}` is still understood; an unreadable file is treated as `NOT_SET_UP`, corrected at the next observation of the system. JSON encoding/decoding is a small flat JSON inside the module (the platform `org.json` is a stub in JVM tests), with no new dependency.
- Tests: `SystemRecordsTest` (old rows of every width are still VESSEL and the engine reads them as usual, system-row round trip, bad rows skipped, rebuild rules), `SpaceStateMachineTest` (all transitions, including the "finishing" grace period, each `UNAVAILABLE` reason, pause/resume, external deletion, recovery after record loss, someone else's profile, state-file round trip and the stage-A format).

## 10. UI

The screens and states are as follows.

| Location | Change |
| --- | --- |
| Add flow · check-result page (existing F05) | New "Where to put it" card: two options, preselection, a one-line reason, unavailability explanation and action; when the system-space option is selected, hide Vessel-only fields (instance color badge) |
| Add flow · execution | System-space path: relay `addFromDevice` → wait for `onAppsChanged` or timeout → write the record → success page (including "You'll also find it in your launcher's Work tab.") |
| App library | Badges (V / briefcase), filter option "System space", greyed-out paused state, one-time notice when the space has been deleted |
| Instance details (system space) | Open / Google account / System notification settings / View in Play / Delete; no force stop, clear cache, or reset |
| Manage | New "System space" page: status, accounts, apps, pause (jumps to the system toggle), delete space (double confirmation + list + typed confirmation) |
| New | `SpaceSetupActivity` three screens + finishing page + unavailability explanation page |
| Diagnostics | New section: space state, handshake result, latest relay error, `installExistingPackage` return, account-adding error code; redacted by default |
| Strings | About 40 each in Chinese and English; banned-word check: DPC / profile owner / managed profile / provisioning must not appear in `strings` (add a JVM test that scans for them). **[Stage-B implementation, S21]** `SpaceStrings` (`:vessel-profile`) stores all system-space text by key, 100+ entries each in Chinese and English; `vessel-app` reads them via `L.space(key)` and `vessel-profile` via `SpaceText.t(key)`, with the language following the product setting (`L.init` passes the setting to `SpaceText`; the space-side name uses the language the personal side put into the admin extras at setup). `UserTextTest` scans the literals of all `L.text/L.space/SpaceText.t` calls in `vessel-app`/`vessel-profile`, all prose literals in `vessel-pm` (whose English refusal/limitation text is displayed directly), and `strings.xml`; "工作资料 / work profile" is allowed only in the few entries that explain the system's name. The scan found and fixed one existing string: `InstallPolicy`'s "Device admin / DPC" changed to "Device admin" (the Chinese UI is unaffected) |

Acceptance criteria for accessibility, 200% font size, narrow screens, dark mode, and back/rotation/process reclaim follow R06. **[Stage-B finding, Pixel 7 / API 37]** R06 was run in English 200%/320dp/dark, Chinese 200%/320dp and Chinese 200%/dark over every system-space screen and the existing screens (the new `SystemSpaceUiDeviceTest`, reusing the extracted `LayoutAudit`, with a "word broken in a narrow column" check enabled for this test only): 0 findings after the fixes. Fixes: the "Where to put it" option's action button moved under its text; list rows on narrow screens (width/font scale < 330) show a trailing value as a second line; the library filter is an icon button and, on narrow screens, filter and sort get their own line; version strings may wrap after `.`, `_` and `-`; the diagnostics preview is a horizontally scrolling code block; no-break spaces in app labels become ordinary spaces. Lifecycle (process death, "Don't keep activities") was checked with a new driver for the setup guide page, the add review's space choice and typed name, a system-space instance's details and the manage page; all restored. TalkBack: names, headings and radio semantics of the system-space controls pass; on this phone app-requested focus moves are not honored (the baseline behaves the same), so focus placement is not concluded.

**[Stage-B implementation, S15–S20]** The UI is all implemented in `vessel-app`'s app library (`LibraryActivity`), reusing product UI components:
- The add page gains a "Preinstalled apps" section (the previous list excluded preinstalled apps, so one-tap put-in had nothing to choose from); it is shown only when this phone may have a system space. The "Where to put it" card on the check-result page is a two-option single choice (TalkBack reads it as radio buttons with their state); the preselected option carries a reason; when the system space is unavailable it is greyed out with an action (go to setup / go to resume / reason); selecting the system space hides the Vessel-space verdict card and the 2-instance limit hint, while keeping naming; "go to setup" returns to this page after the introduction completes, with the system space selected. The system-space path does not copy the installation package: the file staged during the check is discarded with the session.
- App library: system-space instances and Vessel instances share one grid; icons use the system badged icon from `LauncherApps` (consistent with the system), falling back to Vessel's briefcase badge when unavailable; "Show: All / Vessel space / System space" filter; greyed-out paused state; waiting-for-Play-install state; "Last known" noted when the space is unreachable; one-time notice after the space is deleted outside the system.
- Settings → "System space" management page, instance details, three-screen introduction + finishing + ready page + unavailable page, delete space (lists instances + the button is enabled only after typing "DELETE" (删除)).
- Diagnostics: the report gains a `systemSpace` section (`SpaceDiagnostics`, containing only state, versions, counts, and fixed machine codes; no package names, names, session or user ids; any error text that is not a machine code is classified as `other`), and the diagnostics page's operation log adds each system-space operation and the text of its result code.

## 11. Security, privacy, and policy

- **The profile owner's power and self-restraint.** As profile owner, Vessel can technically, inside the space: install/uninstall/hide apps, set user restrictions, read the app list, and wipe the profile. Vessel commits to using only the operations listed in §7, with `space_device_admin.xml` as an empty policy; it sets no additional `UserManager` restrictions (the default restrictions the system adds when creating a work profile — observed `no_debugging_features`, `no_bluetooth_sharing`, `no_install_unknown_sources`, and **[Stage-B finding, Pixel 7 / API 37]** the effective restrictions read by the space user itself also include `no_wallpaper`; API 34 (Pixel 5) has no `no_debugging_features` — are left untouched, and listed truthfully in "About the system space" from the list read live on the space side); it does not read or touch the data of apps in the space. This commitment is written into docs/04 §1 and the "About the system space" settings page. **[S08W]** Exception: on API 31–33, so that "Delete space" works, `space_device_admin.xml` declares only `wipe-data` (§4.2); from API 34 it is empty again. A new space on emulators API 31/33/35 also lacks `no_debugging_features`; it is present from API 36.
- **Honest statement of the isolation boundary.** The system space is Android user-level isolation, much stronger than the Vessel space; but as manager, Vessel has administrative rights over apps in the space, and the user must be told. The system space is not marketed as a "safe".
- **Play policy classification.** The system-space part belongs to the work-profile apps that Google explicitly excludes from "on-device containers"; the Vessel-space part is still a container. The `REQUIRE_SECURE_ENV` refusal is enforced only in the Vessel space; the system space does not check that flag (it is not a container, and the user really installs the app in the system). Play's additional review requirements for device-management components: **[Stage-A finding, public sources]** Island was taken down from Play in 2023-08; the maintainer explained that the reason was that `REQUEST_INSTALL_PACKAGES` (required to clone apps not installed from Play) is not allowed; since then the Play version is a feature-limited variant and the GitHub version is the full version, with an Extension Pack released separately to restore the limited features (https://github.com/oasisfeng/island/issues/432 , https://github.com/oasisfeng/island/releases ). No restriction based on the device-management identity itself was found. Vessel currently does not request that permission; whether to request it is covered in §16 item 6.
- **Zero hidden APIs.** No reflection and no hidden APIs outside `vessel-compat` are allowed in the module; the reflection-boundary gate is enabled for `:vessel-profile` and expected to be zero (stage A measured zero hits). Caller authentication uses the public `Binder.getCallingUserHandle()` and arithmetic on the uid layout "user number × 100000 + app id" (the SDK does not expose `UserHandle.getAppId`), without calling hidden methods.
- **Data.** The personal side stores only package names, user-given names, and state; no account information is collected; diagnostics redact account names by default.
- **Clean room.** Island (Apache-2.0), Shelter (GPL-3, its code must **not** be read as a reference), and AOSP TestDPC (Apache-2.0) may serve as behavioral references; all source files carry provenance headers; `PROVENANCE.md` gains an entry for this module, stating that only AOSP documentation and the public behavior of Apache-2.0 projects were consulted.

## 12. Compatibility

| Dimension | Requirement / known |
| --- | --- |
| Android versions | 12–17 (API 31–37), same as the host; the highest API needed is 30 |
| System images | Emulators must use Google APIs (with Play) images; AOSP images have no Play Store or GMS and cannot verify accounts or push. The matrix used `google_apis_playstore` x86_64 images on API 31/33/34/35/36 |
| Pixel | Main stage-A device (the existing Pixel 7, Android 17, with no existing work profile or device admin); all API 37 findings are established on it first |
| Samsung | Knox: coexistence of Secure Folder with a work profile, Knox attribute error during provisioning (Island #672) **[to verify]**: no device in stage A, |
| Xiaomi / OPPO / vivo | Whether the vendors' own "dual apps", which are themselves based on a managed profile, take the single work-profile slot **[to verify]**: no device in stage A,; how the launcher presents work apps |
| Network | **[Stage-A finding, Pixel 7]** A personal-side VPN (especially per-app proxies) does not cover apps in the space; on networks that need a proxy to reach Google, Play and account sign-in in the space do not work unless a proxy is also configured inside the space. The "update the role holder" step of the setup wizard also retries repeatedly for 2–4 minutes because of this. Must go into the FAQ. **[Stage-A finding, Pixel 5 / API 34]** Root cause located: Clash Meta's VPN covers only user 0 (in `dumpsys connectivity` the VPN network has `Uids: <{0-99999}>`), the work profile is a different user, and its traffic goes directly over Wi-Fi; Clash's mixed port `7890` listens on all addresses. After setting the Wi-Fi manual proxy to `127.0.0.1:7890`, the network inside the space worked (no account signed in). An HTTP proxy does not cover FCM's direct connection (5228); the complete solution is to also run a proxy client inside the space (installed from the space's Play) |
| Existing work profile | Corporate MDM, Island, Shelter users: `UNAVAILABLE(EXISTING_PROFILE)`; the Vessel space is not affected |
| Third-party launchers | The Work tab is presented inconsistently; Vessel's relay launch is the uniform entry point |
| Tablets / foldables | Same as the host; included in layout checks in stage B |

## 13. Testing and acceptance

- **JVM (`:vessel-pm`, `:vessel-profile`, `:vessel-app`)**: Google-dependency detection (using ARSCLib to generate binary manifests containing the meta-data / components / permissions above, following the sample-construction approach of `RequireSecureEnvTest`); the full recommendation-rule table; reading/writing the record table's `space` column and old-row compatibility; `system-space.json` state-machine transitions; banned-word scan of strings.
- **Device (manual protocol, script-assisted, with a maintainer-side verification record (not part of this repository))**: full provisioning flow timing and screenshots; Play enabling; `installExistingPackage` of an app that uses Google sign-in; account adding (**account names are not recorded in reports**); successful sign-in and receiving one push; relay launch, `onAppsChanged`; uninstall; pause and resume; `wipeData`; recovery after Vessel's data is cleared; convergence after the profile is deleted in system settings. Each step records Android version, device model, result, duration, and failure logs.
- **Parts not automated**: the system provisioning wizard and the Google sign-in UI cannot be driven by instrumented automation; scripts record redacted output of `adb shell pm list users`, `dumpsys device_policy`, and `dumpsys account` as evidence. **[Stage-A finding]** The platform gives the new space `no_debugging_features` by default, so the shell cannot access the space user (`pm --user` and `am instrument --user` are refused), and space-side instrumented assertions cannot run; `run-as <appId> --user <n>`, `dumpsys package`, and `dumpsys activity processes` are used instead. Whether the space side should lift this restriction in debug builds to make testing possible is covered in §16 item 7. **[Stage-B finding, Pixel 5 / API 34]** A new space on API 34 does **not** get `no_debugging_features` (its effective restrictions are only `no_bluetooth_sharing`, `no_install_unknown_sources` and `no_wallpaper`), so shell can reach the space user: after `pm install-existing --user <n>` installs the test package, `am instrument --user <n>` runs the space-side assertion, and the space-side case of `SystemSpaceModeTest` passes. **[S08W result]** A new space on API 31, 33, 34 and 35 has no `no_debugging_features`, shell can reach the space user, and the space-side `SystemSpaceModeTest` passes on these four versions (`OK (2 tests)`); **the restriction is added by default from API 36** (consistent with the API 37 device), and space-side instrumented tests cannot run on API 36/37.
- **Regression**: all existing Vessel-space suites must keep passing on the personal side; in space-side mode the engine components do not start (add one space-side instrumented assertion: `:core` is not running and no instance process slot is occupied).
- **Acceptance thresholds**: see the S task table in the implementation plan.

## 14. Engineering constraints

- Every source file carries a provenance header; `PROVENANCE.md` gains a module entry.
- Do not change the behavior of `vessel-client/server/hook/native`; the `RuntimeMode` short-circuit is the only change allowed to touch engine entry points, and it must have tests proving personal-side behavior is unchanged.
- No new dependencies; if the 6.2 alternative needs Google's Connected Apps SDK, it must first pass the license audit of docs/04 §3.2.
- Kotlin / Gradle / AGP versions follow the repository's locked versions.

## 15. Questions stage A must answer (list of all [to verify] items)

Conclusions are based on a real Pixel 7 / Android 17 (API 37), 2026-10-25; per-item verification records are kept by the maintainers (not part of this repository).

1. Whether the full provisioning flow can complete on API 31–37 + Pixel 7; the order and timing of `RESULT_OK`, `ADMIN_POLICY_COMPLIANCE`, and `onProfileProvisioningComplete`. → **Pixel 7 (API 37): completes** (twice); `RESULT_OK` arrives first, `onProfileProvisioningComplete` about 1 s later, and `ADMIN_POLICY_COMPLIANCE` and `GET_PROVISIONING_MODE` are not called. **Pixel 5 (API 34): completes**, 23 s end to end (with a proxy, no role-holder retries), same order (0.34 s later), the two Activities likewise not called, and every finishing step succeeded. **Emulators API 31/33/34/35/36 (S08W): all complete**; the consent page comes from AOSP `managedprovisioning`, the order is the same (`RESULT_OK` first, `onProfileProvisioningComplete` 1–4 s later), neither Activity is called and every finishing step succeeds.
2. Whether the Play Store is usable after `enableSystemApp(vending)`; whether GMS is present in the space by default. → **Pixel 7: yes** (Play opens to the sign-in page; Play services is present by default). Usability after sign-in follows item 3.
3. Whether `installExistingPackage` succeeds for an app that uses Google sign-in; whether that instance can complete Google sign-in; whether it can receive a push; what `appLicensingVerdict` actually is. → **`installExistingPackage` is not usable** (non-affiliated profile owner); preinstalled apps can be put in via `enableSystemApp`. Sign-in, push, and the licensing verdict are **unverified**: no test account; the network cause has been located and resolved on the Pixel 5 (§12 network row). Verification with a test account remains outstanding.
4. Whether the relay of a cross-profile intent carrying a Binder works on each version; the two cases of launching from the foreground and cold start from a shortcut; the visual cost of the translucent Activity. → **Pixel 7: works** (after correcting the filter direction), both foreground and cold start work, and the visual cost is acceptable. **Emulators API 31/33/34/35/36 (S08W): works** (handshake, reconnect after cold start and the first connect after an update all succeed; see §6.1 [S08W]).
5. Personal-side convergence after `wipeData(0)`; personal-side convergence after the user deletes the work profile in system settings. → **Pixel 7: both converge in about 1 s**; recovery after clearing the personal side's data also works.
6. One each of Samsung (including with Secure Folder enabled), Xiaomi, or OPPO: `isProvisioningAllowed`, provisioning, adding a Google account. → **Unverified**: no devices.
7. Feature differences between Island's restricted Play version and the full GitHub version, and the reasons (public release notes). → **Checked**: the Play version is restricted because `REQUEST_INSTALL_PACKAGES` is not allowed (it cannot clone apps not installed from Play); see §11.
8. In space-side mode, which engine components are still started by the system, and whether the short-circuit is complete. → **Pixel 7**: `:core`'s broadcast receiver is started by the system; with space-side component disabling added, only the main process remains in the space. `BOOT_COMPLETED` not tested with a reboot. **Emulators API 31–36 (S08W)**: after an update only the main process is in the space; right after setup a `:core` is sometimes left over (see §3 item 1).

## 16. Current decisions and open items

1. User-facing terms are Vessel space, system space and instance.
2. Use the cross-profile intent plus Binder relay in §6.1.
3. Distribution is currently off-Play ([04 §4](04-security-compliance-licensing.md)). A restricted Play version remains an open question.
4. `SPACE_FOREIGN` runs the engine normally, with system-space features hidden.
5. The space side hides its launcher entry. Apps are managed via the personal-side relay and account adding uses the space-side system UI. The system did not add an icon back in testing.
6. Preinstalled apps are enabled with one tap (`enableSystemApp`). Other apps are installed through Play inside the space, and removal uses hiding. Neither `REQUEST_INSTALL_PACKAGES` nor `REQUEST_DELETE_PACKAGES` is requested. User-confirmed installation and uninstallation for the sideload version remain open questions; installation would require lifting the default `no_install_unknown_sources` restriction.
7. Space-side instrumented tests run directly on API 35 and below. API 36 and 37 require lifting the default `no_debugging_features` restriction. Whether to lift it in debug builds remains open.
