# 04 — Security, compliance, licensing

Mandatory reading before implementation. This document sets the security model (and its honest limits), the user-facing capability contract, the platform-policy obligations, the clean-room provenance rules, the dependency-license audit, and the distribution plan. The clean-room rules and the `REQUIRE_SECURE_ENV` obligation are not optional.

---

## 1. Security model

**The model is shared-everything, by construction.** All guests, and the host, run under one Linux UID, in one file namespace, with the host holding the union of all guest permissions. Every peer-reviewed study of this architecture (SIGMETRICS 2019, MobiSys 2019, SACMAT 2020, CCS 2020) reaches the same conclusion: a guest with zero declared permissions wields the host's full permission set and can read or tamper with other guests' and the host's data. This is a property of the design, not of implementation quality.

**The consequence, stated plainly:** Vessel provides *multi-instance and compatibility*, not *isolation*. It must never be described, in docs, UI, or marketing, as sandboxing untrusted apps from each other. The only real OS-enforced boundary is between the whole Vessel UID and the rest of the device.

**Threat model.**
- *In scope:* protecting the **device and other apps** from Vessel is the OS's job and is unchanged — Vessel is an ordinary app to the OS. Protecting the **user** means: only load guests the user explicitly chose; never auto-install; surface each guest's requested permissions; keep the engine itself free of ad-SDK / data-exfiltration behavior (a real historical problem in this product category).
- *Explicitly out of scope:* isolating a malicious guest from a benign guest in the same space. A user who installs a hostile APK into Vessel exposes everything else in that Vessel installation. The UI must say so.
- *The alternative, if isolation is ever the actual requirement:* the Boxify design (USENIX Security 2015) runs each guest in an `isolatedProcess` with an ephemeral UID and zero permissions, brokering all IPC and security-critical syscalls through the host. It delivers real per-guest isolation at ~1–12% overhead — but it breaks exactly the features users want from a cloner (status-bar notifications, foreground services, hardware, GMS), which is why no commercial cloner uses it. **Vessel is not that; choosing the in-process model is choosing compatibility over isolation, once, deliberately.** If a future product needs isolation, it is a separate engine, not a Vessel setting.

**The system space is a different boundary** ([09 §11](09-system-space.md)). Its apps run in a separate Android user (a work profile): real per-user isolation, much stronger than the Vessel space. But Vessel is that profile's owner and can install, hide or remove apps there and delete the profile; the UI says so ("About the system space"), and Vessel commits to using only the operations docs/09 §7 lists, setting no restrictions of its own (its device-admin policy file is empty) and never reading the apps' data. It is not marketed as a vault.

Source: limits_detection_security_legal §3; inprocess_engine_internals §10.

## 2. The honest-capability contract (user-facing)

Vessel must tell the user the truth about what will work, up front and per-app, rather than fail mysteriously. The install flow ([01 §6](01-architecture.md)) classifies each APK and shows one of:

- **Supported** — offline and most online apps, social/shopping second accounts, Java/Kotlin apps.
- **Partial** — will install, but named features will not work: push may be unreliable; Google Sign-In / Play Billing / Play Integrity / passkeys will fail; DRM video may not play. Show the specific list.
- **Unsupported — refused** — the app declares `REQUIRE_SECURE_ENV` (§4); or it is 32-bit-only on a 64-bit-only device; or it needs a server-initiated binding Vessel cannot provide (IME, accessibility, VPN, device admin, etc. — [02 §11](02-subsystem-design.md)).
- **Known to detect virtual environments** — banking / anti-cheat / RASP-protected apps. Vessel states that the app is likely to refuse to run or may penalize the account, and **does not attempt to evade** the detection. This is both a correctness stance and a legal one (§4).

Detection of virtual environments by apps is mature and commoditized (Talsec, Appdome, Approov, Promon, Play Integrity, and the intrinsic shared-UID + engine-`.so`-in-`/proc/self/maps` tells). Vessel's posture is to **report honestly, not to defeat** these. The engineering benefit of not fighting detection is that it removes an unwinnable arms race from the maintenance budget; the legal benefit is in §4. Source: limits_detection_security_legal §1/§2.

## 3. Clean-room provenance and dependency licensing

### 3.1 Clean-room rules (hard requirements)

The dominant prior engine (VirtualApp) is GPL-3 for its last open revision and is now claimed as proprietary by its rights holder (山东盒一 / 罗盒), who has sent legal threats that caused the leading open fork (BlackBox) to delete its code and its author to disclaim related repositories. Therefore:

1. **Do not copy** VirtualApp or any GPL-3 / unlicensed derivative of it into Vessel. Not code, not resources, not verbatim structure.
2. **Reference for design only** the Apache-2.0 material (the archived BlackBox 2.1.0 tag and the Apache-2.0 forks), and the maintainers’ unpublished research notes, which describe mechanisms in prose with AOSP citations. Re-implement independently.
3. **Record provenance.** Every non-trivial source file carries a header affirming independent authorship; contributors attest they have not copied from GPL/proprietary engines. Keep a `PROVENANCE.md` noting which research-note sections informed which modules.
4. **Expect contact** from the incumbent rights holder regardless of a clean implementation; §4 and risk R2 cover the response posture. The project's defensibility rests on (a) clean-room provenance, (b) Apache-2.0 dependency hygiene, (c) honoring `REQUIRE_SECURE_ENV`, and (d) not being positioned as an evasion/cheat tool.

### 3.2 Dependency license audit

| Dependency | License | Use in Vessel | Obligation |
|---|---|---|---|
| AndroidHiddenApiBypass | Apache-2.0 | hidden-API bypass | notice only |
| ByteHook, ShadowHook | MIT | native hooks | notice only |
| ARSCLib | Apache-2.0 | APK/resource parsing | notice only |
| Dobby, epic, And64InlineHook, FreeReflection, whale | permissive (Apache-2.0 / MIT) | optional native/reflection helpers | notice only |
| LSPlant | **LGPL-3** | ART method hook (where needed) | **ship as a separately-linked `.so` with relink ability and LGPL notice; do not static-link into a Vessel `.so`** |
| Pine, SandHook | "Anti-996" (not OSI-approved) | — | **avoided**; adds conduct conditions a corporate adopter may reject |
| VirtualApp and GPL-3 derivatives | GPL-3 / unlicensed / proprietary-claimed | — | **avoided entirely** |

Vessel's own license: **Apache-2.0**. The combined distributable is Apache-2.0 + the LGPL-3 `.so` (kept relinkable) + permissive notices. Source: open_source_ecosystem KQ6.

## 4. Platform policy and legal posture

**Google Play on-device-container policy (in force since July 2023).** Google defines exactly this kind of app as an "on-device Android container" and requires that it: check each app's manifest for the `REQUIRE_SECURE_ENV` property and **not load** flagged apps; **not** load an older version to dodge the flag; and **not** proxy/intercept so that apps appear installed to the rest of the system. Vessel honors `REQUIRE_SECURE_ENV` as a first-class install gate ([01 §6](01-architecture.md), [02 §6](02-subsystem-design.md)) — this is both the policy-compliant and the defensible choice, independent of whether Vessel ships on Play. Google's documented declaration is `<property android:name="REQUIRE_SECURE_ENV" android:value="1" />` under `<application>`; the parser matches that literal name and also the namespaced `android.content.REQUIRE_SECURE_ENV` (builds before 2026-10-25 matched only the latter, so an app following Google's own example was not refused — fixed, with `RequireSecureEnvTest` in `:vessel-pm` covering parse → verdict → refusal on literal samples). Only an explicit `0` / `false` value counts as not declared.

**Container clause vs. work profile.** Google's on-device-container rules apply to the Vessel space; Google explicitly excludes work-profile apps from that definition, so the system space is not a container. `REQUIRE_SECURE_ENV` is therefore enforced in the Vessel space only; an app declaring it is offered the system space instead, where it is a real install ([09 §8.3, §11](09-system-space.md)). Whether the system space ships in a Play build is an open decision (docs/09 §16 item 3); Island's Play variant was restricted for `REQUEST_INSTALL_PACKAGES`, which Vessel does not request.

**Why not Play.** The Device-and-Network-Abuse dynamic-code-loading rule forbids an app from loading executable code (dex/JAR/`.so`) from any source other than Play. Loading arbitrary user-supplied APKs is the core function and sits squarely against that rule. Vessel therefore **does not target Play distribution**. This also sidesteps the Play Console's flagging of the hidden-API bypass library.

**Off-Play distribution plan.**
- Ship signed APKs from the project site and established third-party catalogs (F-Droid-style, with the re-signing key registered as an additional key where required).
- **Developer verification:** Google's verification requirement began enforcing (2026-09-30) only for participating stores in Brazil, Indonesia, Singapore, and Thailand on certified devices; direct sideloads and ADB are unaffected for now, with global expansion in 2027. Plan: hold a verified developer account and register the release signing key before the 2027 expansion; forks use their own package names and keys. Guest APKs loaded by the engine never pass through the system installer, so they are not subject to verification — which is a capability and an obvious policy exposure to document, not exploit.
- **Play Protect / Advanced Protection:** a host declaring sensitive permissions may be blocked by sideload-fraud pilots in some regions, and Android 16 Advanced Protection blocks "install unknown apps" entirely. Document these as environments where Vessel cannot be installed, rather than working around them.

**Release artifacts (P2.7, as built).**
- `./gradlew :vessel-app:assembleRelease` builds the release APK: R8 shrinks and optimizes the dependencies but does not obfuscate, and keeps the engine's own classes as written (its mirror/hook surface is reached by name; readable stack traces keep triage possible). The version is `vessel.versionName`/`vessel.versionCode` in `gradle.properties`.
- **Reproducible:** no dependency-metadata blob (it is signed by a key that is not the project's), deterministic zip entries, the version from source not the clock; the native library carries no build paths. A clean rebuild with the build cache off is byte-identical (verified on one machine; a second-machine check belongs in the release CI). `META-INF/version-control-info.textproto` names the source commit.
- **Signing:** the release key (PKCS12, RSA 4096) is password-protected in the maintainers’ private repository and never part of this repository. Its passwords are kept outside every repository. The build reads them from a properties file outside the repo (`VESSEL_SIGNING_PROPERTIES` or `~/.vessel/release-signing.properties`, with keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`). A relative `storeFile` resolves against the project root, and a keystore inside the project is accepted only under `signing/`. Without the file the release APK is built unsigned. Release signing certificate SHA-256 is `95:4A:A7:AD:D5:69:9B:4E:F5:47:31:06:E9:D6:E7:79:D2:A7:87:0D:10:28:DE:3C:73:9E:7F:8E:B9:A0:11:4F`. Releases through v0.3.0 in the development history were debug-signed. The first public release is signed with this key, so an earlier debug-signed installation must be uninstalled first (which deletes the apps and data in its space).
- **What a user can check:** `apksigner verify --print-certs vessel-release.apk` against the certificate SHA-256 published beside each release; the APK's `assets/NOTICE` lists every third-party component and its license.
- **Catalogs:** an F-Droid-style catalog builds from source; since the build is reproducible, it can publish the upstream-signed APK after verifying its own build matches (the reproducible-builds flow), rather than re-signing.
- The instrumented suite also runs against the minified build (`-Pvessel.testRelease`, debug-signed for testing only).

**Legal exposure (risk R2).** Beyond the incumbent's IP claims: app terms of service commonly prohibit cloned/unofficial clients; game publishers ban multi-instance play; the same engine primitive has been weaponized by banking trojans, which is why banks treat any virtual space as hostile; and anti-circumvention law (DMCA §1201 and EU equivalents) is implicated if the engine is used to defeat DRM or technical protection measures. Mitigation is posture: clean-room provenance, honoring `REQUIRE_SECURE_ENV`, refusing to build evasion, and framing the project as a multi-account/compatibility tool for apps that permit it — not as a cheat, DRM, or anti-cheat-bypass tool. Vessel does not ship features whose only purpose is to defeat another app's protections.

Source: limits_detection_security_legal §4; android_platform_changes KQ7.

## 5. Privacy and data handling

- All guest data stays on-device under the host's private storage; Vessel has no server component and collects no guest data.
- The engine itself ships no ad SDK, analytics that read guest data, or telemetry beyond opt-in crash reporting that excludes guest content. (The commercial cloner category's poor reputation comes largely from ad-laden, data-harvesting implementations; a credible open-source project differentiates precisely here.)
- Crash reports are scrubbed of guest package names and paths by default.

## 6. The compliance checklist (gate for every release)

- [ ] `REQUIRE_SECURE_ENV` honored; refusal path tested against a flagged test app.
- [ ] No GPL/proprietary-engine code; provenance headers present; `PROVENANCE.md` current.
- [ ] LGPL `.so` relinkable and notice present; full dependency NOTICE file generated.
- [ ] No feature whose sole purpose is defeating anti-cheat / DRM / RASP.
- [ ] Detection self-test confirms the engine reports honestly (does not fake Play Integrity / signature identity to a guest's backend) — [05 §3](05-testing-ci.md).
- [ ] UI capability contract (§2) shown for each installed app.
- [ ] Release signing key registered for developer verification ahead of regional deadlines.

See [11](11-status-and-compatibility.md) for compatibility results and current status, and [05](05-testing-ci.md) for verification methods.
