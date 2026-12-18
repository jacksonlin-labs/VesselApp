# 11 — Status, compatibility and decisions

Chinese version: [11-status-and-compatibility.zh.md](11-status-and-compatibility.zh.md).

## 1. Current status

v0.3.0 (2026-11-03) supports Android 12–17 (API 31–37) hosts and includes:

- Vessel space — the in-process engine, with APK, split APK and installed-app import, multiple instances, component execution and file routing.
- [System space](09-system-space.md) — real app installations in an Android work profile.
- [Network isolation](10-network-space.md) — per-instance network exit configuration, with an exit app or a custom SOCKS5/HTTP CONNECT address.

Each guest receives a capability verdict before adding it ([04 §2](04-security-compliance-licensing.md)): Supported, Partial (with the affected features named), or Refused (cannot be loaded). Apps known to detect virtual environments carry an honest warning.

## 2. Standing decisions

| # | Decision | Rationale |
|---|---|---|
| D1 | **No `/proc/self/maps` or stack sanitization.** `/proc/self/cmdline` correction (reporting the guest process name) is kept as a functional fix. | Sanitizing maps/stacks exists only to hide the engine from detection, which contradicts the no-evasion rule and compliance checklist in [04 §2/§6](04-security-compliance-licensing.md). |
| D2 | **minSdk 31**; target 36, compile 37 unchanged. | The supported and tested range is API 31–37; the host must not install on versions that are never tested. |
| D3 | **Test hardware:** Run on x86_64 emulators (hence the x86_64 `vessel-native` build). Real arm64 devices are required for native coverage: one Pixel 8+ (64-bit-only, 16 KB-page developer option) and one arm64 device that still runs 32-bit code. | x86_64 emulator images cannot validate arm64 native hooking or the 32-bit/64-bit-only paths. |
| D4 | **Corpus APKs are never committed** to the public repository; they live in a private, legitimately sourced store referenced by the corpus manifest. | Redistribution of third-party APKs. |

## 3. Compatibility matrix

**Test matrix (historical baseline, every emulator level on the same build — commit `5cc4a4c`, 2026-10-21)**

The corpus is the bundled test guest plus 57 FOSS apps from F-Droid (private store, never committed — D4; x86_64 builds where an app ships per-ABI APKs). A real app passes only if it reaches first frame **and** shows a notification it posts, survives a configuration change, and goes to the background and back (docs/05 §3). A correct refusal counts as a pass (on the 16 KB-page image, three apps whose native libraries are only 4 KB-aligned are refused at install).

| Device | Full instrumented suite | App corpus (passed / run) |
|---|---|---|
| API 31 emulator (Android 12) | 49 OK | 47/57 ¹ |
| API 32 emulator (Android 12L) | 49 OK | 48/58 |
| API 33 emulator (Android 13) | 49 OK | 49/58 |
| API 34 emulator (Android 14) | 49 OK | 47/58 |
| API 35 emulator (Android 15) | 49 OK | 48/58 |
| API 36 emulator (Android 16) | 49 OK | 49/58 |
| API 37 emulator (Android 17, 16 KB pages) | 49 OK | 50/58 |
| API 37, linker in `fatal` 16 KB mode | 49 OK | 50/58 (same set) |
| Pixel 7 (arm64, Android 17, 4 KB pages, USB) | 49 OK | 50/59 ² |

¹ One corpus APK failed to copy onto that emulator (an adb hiccup), so 56 of the 57 apps ran.
² The arm64 builds of the same apps plus KOReader (arm-only), 58 apps. Real NFC hardware found one more identity check the emulators cannot: OpenKeychain's security-token screen (`INfcAdapter.setReaderMode`), fixed — it passes every check. The Pixel run is on commit `520cb5e` (the NFC hook); the emulator rows are unaffected (no NFC service there, the hook is a no-op — the mirror and honesty checks were re-run on API 31 and 37).

The suite's assumption skips: the two halves of the opt-in reboot probe (`BootCompletedProbe`) everywhere, and the FGS-timeout test (Android 15+ behaviour) on API 31–34. `BootCompletedProbe` was run through a real reboot separately. The suite also passed (50 OK) against the minified **release** build on API 33 (`-Pvessel.testRelease`).

**What the remaining corpus failures are** (triaged per docs/03 §4; none is masked):

| App | Where | Why |
|---|---|---|
| Termux | 31–36 (refused for 16 KB alignment on 37) | Its `PendingIntent`s are checked for mutability against the **host's** target SDK 36 — a target-gated behaviour a guest cannot opt out of (docs/03 §1). Known limitation. |
| Minetest, AnyMemo | all | `getExternalFilesDir` is null: guest external storage needs the native filesystem-redirection layer (a stub at the time). |
| DuckDuckGo | 34 | No x86_64 build of one of its own native libraries (app/ABI, not engine). |
| Anki | all | No first frame within the timeout and no crash report (large first-run migration; not yet diagnosed). |
| Nextcloud | all | A content-provider query returns a null `Cursor` the app does not check. |
| K-9 Mail | all | No configuration-change callback, and it does not stop on HOME. |
| Dolphin | all | The process dies on a configuration change. |
| Shattered Pixel Dungeon | all | NPE in its own `DeviceCompat.isDebug` on background/foreground. |
| Fossify Messages | 31, 33–36, Pixel 7 | Does not stop on HOME. |
| Fossify Music Player | 31, 32 | No configuration-change callback, and does not stop on HOME (Android 12/12L only). |
| Fennec | 32, 37 | The process dies on background/foreground (on 37 also on the configuration change). |
| Fossify Keyboard | 35 | The process dies on a configuration change (both API 35 runs). |
| NewPipe | 34 | The process dies on a configuration change; passes on every other level. |

Filesystem redirection has since been implemented. Later representative-app checks passed for AnyMemo, AnkiDroid, Dolphin, NewPipe and Shattered Pixel Dungeon. Nextcloud and K-9 Mail were verified only up to sign-in or account setup, and Fossify Messages exited as expected when denied the default SMS role. Fennec passed 4/4 runs in isolated-content-process mode at every emulator level API 31–37, and all seven representative-app steps on API 36/37 (see [10 §13](10-network-space.md)). These checks cover a different scope from the full corpus above.

## 4. Known limitations

- GMS-dependent features are Partial in the Vessel space ([04 §2](04-security-compliance-licensing.md)). Google sign-in, push and the licensing verdict in the system space remain unverified ([09 §15](09-system-space.md)).
- Exit apps resolve names according to their own DNS settings. If they use domestic resolvers, DNS-leak tests may still report leaks; adjust DNS settings in the exit app ([10 §14](10-network-space.md)).
- Through some exit nodes, Google redirects mobile browsers to google.cn. The same behavior was reproduced by requesting directly through the exit ([10 §14](10-network-space.md)).
- VPN-only exit apps are unsupported because mode C is unimplemented ([10 §12.7](10-network-space.md)).
- Non-Pixel OEM power-management layers are unverified. Real-device verification for v0.3.0 used a separate validation package (`.validation`) built from the same source. The formal package was not installed and run on a real device, and a full regression across all Android versions was outside this release's coverage.

## 5. Open engineering items

- Mirrors are hand-written, with no KSP generator or per-API `verifyMirrors` task. `CompatAccessorTest` on each device is the check.
- Release-APK reproducibility has been verified on one machine; cross-machine verification remains open ([04 §4](04-security-compliance-licensing.md)).
- Recheck the historical corpus failures in §3, including Anki's first-frame timeout and the other cases without full corpus retests. Later representative-app checks resolved or narrowed some issues, but an updated matrix covering the full corpus is still outstanding. Use `scripts/corpus-run.sh` to reproduce them. Termux's host-target SDK check remains a known limitation.
- The 32-bit helper APK has yet to be built ([03 §5.1](03-android-compatibility.md)).
- Performance smoke measurements (cold launch, RSS and file-redirection overhead) are tracked and have yet to become gates ([05 §7](05-testing-ci.md)).
