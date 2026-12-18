# Vessel

**English** · [简体中文](README.zh.md)

[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
![Android 12–17](https://img.shields.io/badge/Android-12%E2%80%9317%20(API%2031%E2%80%9337)-3ddc84.svg)
![ABIs](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20x86__64-lightgrey.svg)

Vessel is a clean-room, no-root Android app-virtualization engine and the app built on it. One ordinary APK installs other APKs into a private space and runs them inside its own processes: a second copy of an app, an app you do not want installed on the phone itself, or an app that should use a different network exit from the rest of the phone. It does not modify the system, needs no root and no system signature, and is licensed under Apache-2.0.

Vessel is written from scratch. It contains no code from VirtualApp or its GPL derivatives; every source file carries a provenance header and the build rejects files without one. See [PROVENANCE.md](PROVENANCE.md).

> **Status:** v0.3.0 (versionCode 300). Supported hosts are Android 12–17 (API 31–37) on 64-bit devices. The per-API test matrix, known limitations and open engineering items are in [docs/11](docs/11-status-and-compatibility.md).

## Contents

- [What it does](#what-it-does)
- [What it is not](#what-it-is-not)
- [Install](#install)
- [Using Vessel](#using-vessel)
- [Compatibility](#compatibility)
- [Build from source](#build-from-source)
- [Tests](#tests)
- [Project layout](#project-layout)
- [Documentation](#documentation)
- [Contributing](#contributing)
- [License](#license)

## What it does

Vessel offers two kinds of space, listed together in one app library, and an optional per-instance network setting.

**Vessel space (the in-process engine).** Apps run inside Vessel's own processes and Linux UID. Vessel stands in for the system services an app talks to (activities, services, broadcast receivers, content providers, jobs, notifications, native file access) so that the app behaves as if it were installed.
- Install from an `.apk` file, a base APK with its split APKs, or an App Bundle archive (bundletool `.apks`, `.xapk`), or **clone** an app that is already installed, including store-installed split APKs.
- Run up to two independent instances of the same app (for example, two accounts), each with its own data, WebView storage and notifications. Each instance runs in its own task and appears separately in Recents.
- Update an instance from a newer APK. Only an APK with exactly the same verified signers is accepted.
- Use launcher shortcuts per instance, and save a redacted diagnostics file (no app data) for bug reports.

**System space (work profile).** For apps that need what the in-process engine cannot give them, such as Google sign-in, FCM push, Play billing, Play Integrity or `REQUIRE_SECURE_ENV`, Vessel can set up an Android work profile and act as its profile owner. Apps there are genuinely installed in that profile, with their own UID and their own Google Play services, and the system badges them with the work-profile briefcase. Vessel recommends a space for each app from its manifest and explains why. Design: [docs/09](docs/09-system-space.md).

**Network isolation (optional).** For apps in the Vessel space, each instance can use its own network exit: an exit app running inside Vessel (for example Clash Meta) or a SOCKS5/HTTP exit address you enter. The rest of the phone is unchanged: there is no VPN, no tun interface and no system-wide setting. If the exit is unavailable, connections fail instead of silently going direct. **Test exit** shows the exit's public IP address and region. Vessel provides no servers, subscriptions or rules; the exit is always your own. Design and limits: [docs/10](docs/10-network-space.md).

**Honest capability verdicts.** Before anything is installed, Vessel shows a verdict for the app:
- *Supported*;
- *Partial*, listing the specific features that will not work (widgets, input methods, some foreground-service types, Google sign-in or Integrity, …);
- *Refused*, with the reason, for example `REQUIRE_SECURE_ENV`, 32-bit-only native code on a 64-bit-only device, or 4 KB-aligned native code on a 16 KB-page device. Refused apps cannot be installed in the Vessel space.

The app UI is available in English and Simplified Chinese, follows the system light/dark theme, and has optional contextual usage tips.

## What it is not

- **Not a security sandbox.** Apps in the Vessel space share one Linux UID with Vessel and with each other. Use it for multiple accounts and compatibility, not to contain untrusted apps. See [docs/04 §1](docs/04-security-compliance-licensing.md).
- **Not a way to hide.** Vessel does not try to hide from apps that detect virtual environments (banking apps, anti-cheat, RASP), does not sanitize `/proc` or stack traces, and honours `REQUIRE_SECURE_ENV`. A built-in self-test checks that it stays detectable.
- **Permissions are shared.** Vessel holds a moderate set of common runtime permissions (camera, microphone, location, contacts, calendar, media, Bluetooth, …) on behalf of the apps inside it, so a permission you grant to Vessel is granted to every app in its space. It does not request SMS, call log, background location, all-files access, overlay or install-packages permissions; the verdict names them when an app asks.
- **Not for Google Play.** Loading user-supplied code conflicts with Play's dynamic-code-loading policy, so Vessel is distributed as a signed APK. See [docs/04 §4](docs/04-security-compliance-licensing.md).

## Install

1. Download `vessel-app-<version>.apk` from [Releases](https://github.com/jacksonlin-labs/VesselApp/releases).
2. Optionally, check the signing certificate:

   ```bash
   apksigner verify --print-certs vessel-app-0.3.0.apk
   ```

   The certificate SHA-256 digest must be:

   ```
   95:4A:A7:AD:D5:69:9B:4E:F5:47:31:06:E9:D6:E7:79:D2:A7:87:0D:10:28:DE:3C:73:9E:7F:8E:B9:A0:11:4F
   ```

3. Install it, for example with `adb install vessel-app-0.3.0.apk` or by opening the file on the phone.

Requirements: a 64-bit device on Android 12 or newer (arm64-v8a or x86_64). The system space also needs a device that allows a work profile; some company-managed phones and some ROMs do not.

> Builds that were not signed with the release key above, such as your own debug builds, cannot be updated in place. Uninstall them first. Uninstalling Vessel deletes every app and its data in the Vessel space.

## Using Vessel

1. Open **Vessel**. The library shows your instances in both spaces. On first start, a short onboarding explains the two spaces.
2. Tap **Add app**. Pick an app that is already on the phone, or choose **Add from an APK file** and select an `.apk`, a set of split APKs, or an `.apks`/`.xapk` archive with the system file picker.
3. Read the verdict, choose the space (Vessel recommends one and says why), and confirm. **Create another instance** adds a second, independent copy in the Vessel space.
4. Tap an instance to open it. **Instance details** shows the verdict again, lets you add it to the home screen, and has **Delete instance**, which removes its code and data.
5. To use the system space, choose **Set up the system space** (about two minutes). Android shows its own work-profile setup screens. Apps you **Put in system space** are installed there for real and carry the briefcase badge.
6. To use network isolation, add a network exit under **Settings → Network isolation**: an exit app in the Vessel space or a SOCKS5/HTTP exit address. **Test exit** checks it. Then turn on **Network** in an instance's details. The change takes effect the next time the instance opens.
7. If something goes wrong, **Settings → Diagnostics** saves a redacted report (no app data) that you can attach to an issue.

A good first app to try is a small open-source one, such as Fossify Calculator, Notes or Clock from F-Droid. They run on every supported API level.

## Compatibility

| | |
|---|---|
| Host Android versions | 12, 12L, 13, 14, 15, 16, 17 (API 31–37) |
| ABIs | arm64-v8a, x86_64 (64-bit only) |
| Page size | 4 KB and 16 KB (also tested with the linker in `fatal` 16 KB mode) |
| Instrumented suite | Passes on every level, API 31–37, on emulators, and on a Pixel 7 (Android 17, arm64) |
| App corpus | 57 FOSS apps from F-Droid; 47–50 pass per level on emulators and 50 of 59 on the Pixel 7 (first frame, notification, configuration change, background/foreground) |

Every remaining corpus failure is triaged by cause in [docs/11 §3](docs/11-status-and-compatibility.md); none is masked. Real-device coverage is Pixel phones; vendor power-management layers on other brands are not yet verified.

## Build from source

Requirements: JDK 17+ (Android Studio's bundled JBR works), and the Android SDK with platform 37, build-tools 37.0.0, NDK `28.2.13676358` and CMake. Gradle, AGP and Kotlin come from the wrapper and the version catalog. Put `sdk.dir` in `local.properties`, or set `ANDROID_HOME`.

```bash
./gradlew :vessel-app:assembleDebug        # debug build
./gradlew :vessel-app:installDebug         # build and install on the connected device
./gradlew :vessel-app:assembleRelease      # R8-shrunk (not obfuscated), reproducible release build
```

The release build is signed only if a signing properties file exists **outside** the repository: the path in `VESSEL_SIGNING_PROPERTIES`, or `~/.vessel/release-signing.properties`:

```properties
storeFile=/path/to/your-release.p12
storePassword=…
keyAlias=…
keyPassword=…
```

Without it the release APK is unsigned, so you can sign it elsewhere with `apksigner`. Forks should use their own package name (`vessel.namespace` in `gradle.properties`) and their own key. The version is `vessel.versionName` / `vessel.versionCode` in `gradle.properties`. Release builds carry the third-party `NOTICE` in `assets/`. See [docs/04 §4](docs/04-security-compliance-licensing.md).

## Tests

```bash
./gradlew test                                   # JVM unit tests and the build gates
./gradlew :vessel-app:connectedDebugAndroidTest  # instrumented suite on the connected device(s)
./gradlew :vessel-app:connectedDebugAndroidTest -Pvessel.testRelease   # the same suite against the minified release build
```

Every build enforces two gates:
- **Reflection containment:** no hidden-API reflection outside `vessel-compat`.
- **Provenance:** every source file carries the header, and no VirtualApp or BlackBox identifiers appear anywhere.

The instrumented suite covers:
- the compat-accessor check (every hidden-API mirror resolves on that device's framework);
- the activity, service, receiver, job and provider paths;
- multi-process and multi-instance runs;
- network isolation;
- the detection-honesty self-test;
- the app-corpus smoke test.

**App corpus.** Third-party APKs are never committed. `corpus/manifest.tsv` lists each corpus APK with its SHA-256, and the scripts download and verify them from F-Droid into a private directory:

```bash
scripts/corpus-fetch.sh ~/vessel-corpus x86_64 arm64-v8a
scripts/run-instrumented.sh <serial> "" -e notClass io.github.jacksonlin_labs.vessel.CorpusSmokeTest
scripts/corpus-run.sh <serial> ~/vessel-corpus
```

For each app the corpus checks first frame, a notification posted from inside the app, a configuration change, and background/foreground. It writes the per-API pass rate to `vessel-corpus-results-API<n>.txt`. Emulator images and known gotchas are in [docs/05 §8](docs/05-testing-ci.md).

## Project layout

| Module | Role |
|---|---|
| `vessel-app` | The host app: library UI, import and capability verdicts, system-space and network-isolation screens, and the instrumented suite |
| `vessel-client` | The engine inside guest processes: activity, service, receiver and job paths, binder hook registry, identity proxies, network shim |
| `vessel-server` | Server state in the `:core` process: installed set, process slots, job IDs, broadcast namespacing, network policy |
| `vessel-core` | IPC bootstrap, virtual UIDs, environment layout, stub pool, runtime mode |
| `vessel-pm` | Package parsing and install policy: capability verdict, `REQUIRE_SECURE_ENV`, foreground-service types, 16 KB ELF checks, space recommendation |
| `vessel-profile` | System space: work-profile setup, the cross-profile relay, and in-space operations |
| `vessel-compat` | `@Mirror` adapters for framework internals, per API level; the only module allowed to reflect on hidden APIs |
| `vessel-hook` | Hidden-API access gate and binder-proxy base |
| `vessel-native` | libc-level file-path routing and network redirection, through ByteHook (16 KB-aligned) |
| `test-guest`, `test-guest-split` | Vessel's own test guest apps, including split-APK and update fixtures |
| `build-logic` | Convention plugins: NOTICE generation from the license registry, reflection-containment and provenance gates, release signing |

## Documentation

| | |
|---|---|
| [00 — Overview](docs/00-overview.md) | Goals, non-goals and how the documents fit together |
| [01 — Architecture](docs/01-architecture.md) | Processes, the binder layer and the stub model |
| [02 — Subsystem design](docs/02-subsystem-design.md) | Hooks, components, package manager, native layer |
| [03 — Android compatibility](docs/03-android-compatibility.md) | Per-version changes and the adapter strategy |
| [04 — Security, compliance and licensing](docs/04-security-compliance-licensing.md) | Security model, capability contract, provenance, policy, release signing |
| [05 — Testing and CI](docs/05-testing-ci.md) | Test levels, corpus, gates, local environment |
| [09 — System space](docs/09-system-space.md) | The work-profile backend |
| [10 — Network isolation](docs/10-network-space.md) | Per-instance network exits |
| [11 — Status and compatibility](docs/11-status-and-compatibility.md) | Test matrix, known limitations, standing decisions, open items |

Every document also has a Chinese version (`*.zh.md`).

## Contributing

Issues and pull requests are welcome, especially app-compatibility reports. Use the issue template, and attach the diagnostics file from **Settings → Diagnostics** after checking it.

Vessel is a clean-room project. Before contributing code, read [CONTRIBUTING.md](CONTRIBUTING.md), [PROVENANCE.md](PROVENANCE.md) and [docs/04](docs/04-security-compliance-licensing.md). In particular, do not open or copy VirtualApp or any GPL, unlicensed or proprietary derivative of it. Pull requests that add evasion of app or platform protections will not be accepted.

## License

Copyright 2026 The Vessel Authors. Licensed under the [Apache License, Version 2.0](LICENSE).

Vessel uses ByteHook and ShadowHook (MIT, ByteDance), ARSCLib, AndroidHiddenApiBypass, apksig and the Kotlin standard library (Apache-2.0), consumed as published artifacts. Their notices are in [NOTICE](NOTICE) and [licenses/](licenses/). Apps you run inside Vessel keep their own licenses and terms of service.
