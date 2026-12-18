# 05 — Testing & CI

The engine's correctness is defined less by unit tests than by "does a large corpus of real apps still launch on every target Android version." The test strategy is built around that, plus the per-version porting runbook from [03 §7](03-android-compatibility.md) and the compliance gate from [04 §6](04-security-compliance-licensing.md).

---

## 1. Test levels

| Level | What | Where it runs |
|---|---|---|
| Unit | `vessel-pm` parser, vuid/path models, `vessel-compat` accessor resolution | JVM / Robolectric |
| Compat-accessor | Every `@Mirror` accessor resolves on every declared API level | Instrumented, emulator per API |
| Subsystem integration | Launch/stop a synthetic guest; exercise Activity/Service/Receiver/Job/Provider paths | Instrumented, emulator |
| App corpus | Install and smoke-launch a fixed corpus of real APKs; assert reach-first-frame and no crash | Device farm + emulators |
| Detection honesty | Confirm the engine reports truthfully, does not fake identity | Instrumented |
| Compliance | The [04 §6](04-security-compliance-licensing.md) checklist | CI gate, manual sign-off |
| System space | JVM: Google-dependency signals and the space recommendation on real binary manifests, the state machine, records, protocol negotiation (AIDL order pinned), user-text scan for forbidden technical terms, redacted diagnostics. Device: script-assisted manual protocol (the system's setup and Google sign-in are not instrumentable; the space user has `no_debugging_features`), with a maintainer-side verification record (not part of this repository) ([09 §13](09-system-space.md)) | JVM in CI; devices manual |

## 2. Device / emulator matrix

- **API levels:** 31, 32, 33, 34, 35, 36, 37 — one AVD each, plus the current Android beta as it appears.
- **ABIs:** arm64-v8a (primary) and a 32-bit configuration for the helper APK.
- **Page size:** at least one 16 KB-page image (emulator or Pixel developer-option boot) in the matrix; run Android 17 with the `fatal` 16 KB mode to catch alignment regressions early.
- **Hidden-API policy:** on CI devices, set the platform hidden-API policy to "warn" so newly-restricted members surface as log warnings during the corpus run rather than as field crashes later — this is the early-warning signal for the next release's port.
- **Representative real devices:** at least one 64-bit-only device (Pixel 7+) to prove the 32-bit-refusal path, and one mainstream mid-range device for performance.

## 3. The app-corpus regression suite

- A fixed, versioned corpus of real APKs spanning the supported categories (offline tools, social, shopping, media, games without anti-cheat, apps with splits, apps with native code, WebView-heavy apps). Model the scale on the research baseline that even a research-grade sandbox crashed ~8.6% of a 1,079-app sweep — the corpus exists to drive that number down and keep it down.
- Each corpus entry asserts: installs, binds Application, reaches first frame, survives a configuration change, backgrounds and foregrounds, posts a notification. Failures are triaged into the breakage categories from [03 §4](03-android-compatibility.md).
- The corpus doubles as the per-version port acceptance gate: a new Android release is "supported" when the corpus pass-rate on it matches the previous release's.
- **Honesty, not evasion:** the corpus deliberately includes apps from the "partial" and "known-to-detect" classes ([04 §2](04-security-compliance-licensing.md)) with *expected* outcomes recorded as "refused" or "detected" — the test asserts Vessel behaves honestly (refuses `REQUIRE_SECURE_ENV`, surfaces the partial-feature list), not that it makes a protected app run.

## 4. Static and policy gates (block merge)

- **Reflection-containment lint:** no reflection / hidden-API access outside `vessel-compat`. A custom lint rule fails the build otherwise — this is what keeps the per-version cost localized ([03 §7](03-android-compatibility.md)).
- **Provenance check:** every source file has a provenance header; CI diffs new files against a denylist of GPL/proprietary-engine identifiers.
- **License/NOTICE generation:** dependency licenses enumerated; LGPL `.so` relinkability verified; build fails on an unapproved license.
- **Native alignment check:** every shipped `.so` verified 16 KB-aligned.
- **Compliance checklist:** the [04 §6](04-security-compliance-licensing.md) list enforced as a release gate.

## 5. Detection-honesty self-test

A dedicated instrumented test that runs the published virtual-environment probes against Vessel and records the result as **documentation of truthfulness**, not as a target to defeat:

- Confirms the engine does **not** forge a guest's signing identity, Play Integrity verdict, or package identity to a guest's backend.
- Confirms `REQUIRE_SECURE_ENV` apps are refused (on the device, the test guest rewritten with Google's literal declaration; on the JVM, `RequireSecureEnvTest` in `:vessel-pm` builds real binary manifests with ARSCLib and covers both property names and every value form).
- Records, for the capability contract ([04 §2](04-security-compliance-licensing.md)), which detection signals are present so the UI's "known to detect" classification stays accurate across releases.

## 6. CI topology

- **Pre-merge:** unit + compat-accessor + lint/provenance/license gates on API 34/36/37 emulators; a fast subset (~20 apps) of the corpus.
- **Nightly:** full corpus across the whole API matrix + 16 KB image; detection-honesty test; performance smoke (cold-launch time, RSS per guest).
- **Pre-release:** full matrix on the device farm including a 64-bit-only device; the full compliance checklist with manual sign-off.
- **Beta-watch:** a scheduled job that re-runs the compat-accessor and corpus-subset suites against each new Android beta image as it is published, feeding the porting runbook. Implemented as `.github/workflows/beta-watch.yml` (weekly + on demand, never gating), running the `@BetaWatch`-annotated tests (compat accessors, engine health, guest launch, corpus) on the latest stable and newest canary 16 KB images.

## 7. Performance budgets (tracked, not gated initially)

- Cold-launch overhead of a guest Activity vs. native install (target: within a small multiple).
- Per-guest-process RSS.
- Filesystem-redirection syscall overhead (the native-hook path, not the seccomp backstop).

These are observed from day one so regressions are visible; they become gates once a baseline stabilizes.

## 8. Local verification environment

- **Toolchain:** JDK 17+; Android SDK with platform 37, build-tools 37.0.0, NDK `28.2.13676358`, CMake, emulator and platform-tools (Gradle 9.8.1 / AGP 9.4.1 / Kotlin 2.4.21 come from the wrapper and version catalog). `local.properties` (`sdk.dir`) is per machine and not committed.
- **Build:** `./gradlew :vessel-app:assembleDebug :vessel-app:assembleDebugAndroidTest` (JVM tests: `./gradlew testDebugUnitTest`). Release: `./gradlew :vessel-app:assembleRelease` (unsigned unless a signing file exists outside the repo, docs/04 §4).
- **Emulators** (one AVD per level): system images `system-images;android-<31…36>;google_apis;x86_64`, `system-images;android-37.0;google_apis_ps16k;x86_64` (16 KB pages) and, optionally, the newest `android-canary-*;google_apis_ps16k` for beta-watch. Boot with `-no-snapshot`. About two emulators at a time fit in 32 GB of RAM: stop the Gradle daemons first, and never hard-kill qemu (it can corrupt `/data`; use `adb emu kill`).
- **Corpus:** `corpus/manifest.tsv` names all 115 APK files (57 x86_64 + 58 arm64) with their SHA-256. `scripts/corpus-fetch.sh <private-dir>` downloads them from F-Droid and verifies them. Keep that directory outside the repository ([D4](11-status-and-compatibility.md#2-standing-decisions); `*.apk` is git-ignored).
- **Running:** `scripts/run-instrumented.sh <serial> [classes]` installs and runs the suite. `scripts/corpus-run.sh <serial> <private-dir>` seeds the device's ABI set through `run-as` and runs the corpus. It reads the per-API results file rather than logcat, because a phone's ring buffer rotates mid-run.
- **Gotchas on Windows/Git Bash:** prefix adb commands that name device paths with `MSYS_NO_PATHCONV=1`, and pass local files through `cygpath -w`. The scripts do both. `am instrument` force-stops the app and drops its queued broadcasts. The opt-in reboot probe is `-e bootProbe 1` (`BootCompletedProbe`).
- **On a real phone:** the corpus toggles night mode and restores it to "no". It also installs and removes only Vessel and its own test packages.
