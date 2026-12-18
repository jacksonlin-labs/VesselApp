# Vessel — App-Layer Android Virtualization Engine

**Technical architecture and design**
Status: design baseline · Target platform: Android 12–17 (API 31–37) hosts · Date: 2026-10-15

> "Vessel" is a placeholder clean-room codename, chosen to be distinct from VirtualApp (`com.lody.virtual`) and BlackBox (`top.niunaijun.blackbox`). See [04 — Security, compliance, licensing](04-security-compliance-licensing.md) for why the name and provenance matter.

---

## 1. What this is

Vessel is an **in-process, no-root, app-layer virtualization engine**: a single ordinary APK that a user installs on a stock Android phone. After launch it can install and run other Android APKs *inside itself*, loading each guest's code into host-owned processes under the host's Linux UID, without modifying the Android system, without root, and without any system-signed privilege.

It is the VirtualApp / BlackBox / Parallel Space architecture, rebuilt clean-room under Apache-2.0, with a per-Android-version adapter layer designed to track the latest release (Android 16/17 as of this writing).

This document set is the implementation specification, based on market and feasibility research kept by the maintainers.

## 2. Goals and non-goals

**Goals**
- Install an arbitrary user-supplied APK file, or clone an already-installed app, into a private virtual space.
- Launch and run the guest's Activities, Services, Receivers, Providers, Jobs, and native code.
- Run multiple independent instances of the same package (multi-account).
- Track the newest Android host (API 37 today) on a sustainable per-version adapter cadence.
- Be clean-room Apache-2.0 with a permissively-licensed dependency stack.
- Honor the Google Play on-device-container policy, including the `REQUIRE_SECURE_ENV` opt-out, so the project is defensible and not positioned as an evasion tool.

**Non-goals**
- Universal "any APK works." A large, well-defined class of apps cannot run and will be refused or flagged up front — see §4.
- Isolation between guests. The in-process model shares one UID; guests are *not* sandboxed from each other or from the host. Vessel is a multi-instance/compatibility tool, not a security sandbox. If per-guest isolation is the goal, that is a different architecture (Boxify-style `isolatedProcess` + Broker, documented in [04](04-security-compliance-licensing.md)).
- Google Play distribution. The dynamic-code-loading policy makes Play distribution infeasible; the engine ships off-Play ([04](04-security-compliance-licensing.md)).
- Anti-cheat / DRM / RASP circumvention. Apps that detect or forbid virtual environments are treated as *unsupported*, not as targets to defeat.

## 3. The core feasibility facts (why this is buildable in 2026)

The AOSP hook surface the architecture depends on **survives on Android 17 / AOSP `main`**:

- `ServiceManager.sCache`, `ActivityThread.sPackageManager`, `ActivityThread.mH`, `Handler.mCallback`, and critically `LaunchActivityItem.mIntent` / `mInfo` are all still reachable (`unsupported`, not `blocked`). Google deliberately keeps `mIntent`/`mInfo` **non-final** with the AOSP comment *"We cannot do it now to avoid app compatibility regression"* (`b/170729553`).
- A maintained, permissively-licensed hook/bypass stack exists: AndroidHiddenApiBypass v6.2 (Apache-2.0), ShadowHook v2.0.1 / ByteHook v1.1.2 (MIT, tagged for Android 17 + 16 KB pages), LSPlant from `master` (LGPL-3), ARSCLib (Apache-2.0).
- Manifest parsing no longer needs the hidden `PackageParser` (rewritten to `ParsingPackage` on Android 13, which broke every engine): `AssetManager.openXmlResourceParser(String)` is public.

No *open-source* engine demonstrably runs guests on Android 15/16 today; the only continuously-adapted engines are closed and legally encumbered (VirtualApp 商业版, SpaceCore). That gap is the opportunity and the reason this is a from-scratch build, not a fork.

## 4. What "any APK" cannot cover (must be designed-in, documented, surfaced to the user)

These are **structural**, not bugs to be fixed later:

| Category | Why it fails | Vessel behavior |
|---|---|---|
| Identity-bound Google services: Play Integrity, Play licensing, Google Sign-In, passkeys/Credential Manager, hardware Key Attestation | Verdict/keys bind to the *calling UID* = the host package + cert; guest identity never reaches Google | Mark guest unsupported-for-these-flows; do not fake |
| Server-initiated component bindings: IME, accessibility service, VPN always-on, device admin/DPC, tile service, notification listener, autofill, home-screen widgets, App Links verification | The system binds a component looked up in the *real* PackageManager by (package, class); guest components are not in the real PMS | Not offered for guests; host-level only |
| Apps declaring `REQUIRE_SECURE_ENV` | Google Play container policy; honored by design | Refuse to load, show reason |
| Anti-cheat / banking / RASP apps (Talsec, Appdome, Approov, Promon, etc.) | Detect shared-UID + engine `.so` in `/proc/self/maps` with ~100% reliability | Mark unsupported; do not evade |
| 32-bit-only native apps on 64-bit-only devices (Pixel 7+) | No 32-bit runtime exists on `ro.zygote=zygote64` | Refuse on such devices; otherwise use 32-bit helper APK |
| Apps with only 4 KB-aligned `.so` on 16 KB-page devices | ELF load segments misalign | Refuse/compat-flag per device |

## 5. Architecture choices

1. **Core product: the in-process engine.** Clean-room, Apache-2.0, with a per-version adapter layer.
2. **Ongoing Android version adaptation.** The observed commercial cadence is roughly 30–50 fixes per major-release year.
3. **Optional redroid-derived full-system container fallback (unimplemented).** For the minority of apps the in-process engine cannot host. Shipping full-system products typically lag their host by 4–9 years and collide with the Android 12+ phantom-process cap of 32.
4. **Off-Play distribution.**

## 6. Document map

| Doc | Contents |
|---|---|
| [01 — Architecture](01-architecture.md) | Process model, module decomposition, component diagram, data flows, concurrency model |
| [02 — Subsystem design](02-subsystem-design.md) | Per-subsystem engineering spec with real class/field/method names and version deltas |
| [03 — Android compatibility](03-android-compatibility.md) | Version matrix 12→17, hidden-API status table, hook/bypass stack, the adapter-layer design |
| [04 — Security, compliance, licensing](04-security-compliance-licensing.md) | Threat/security model, the honest-limits contract, Play policy, clean-room + dependency licensing, distribution |
| [05 — Testing & CI](05-testing-ci.md) | Device/emulator matrix, regression corpus, detection self-test, release gates |
| [09 — System space](09-system-space.md) | Work-profile backend, real app installs, platform isolation and Google identity: design and verification |
| [10 — Network isolation](10-network-space.md) | Per-instance network exit design and verification |
| [11 — Status, compatibility and decisions](11-status-and-compatibility.md) | Current features, standing decisions, compatibility matrix, limitations and open engineering items |

## 7. How to read this as an implementer

Start at [01](01-architecture.md) for the shape, then [03](03-android-compatibility.md) to understand the adapter-layer contract (it governs everything), then [02](02-subsystem-design.md) for the per-subsystem detail you will actually code. [04](04-security-compliance-licensing.md) is mandatory before writing a line: the clean-room provenance rules and the `REQUIRE_SECURE_ENV` obligation are not optional.
