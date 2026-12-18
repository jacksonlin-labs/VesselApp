# vessel-pm — virtual PackageManager & installer

Parses guest APKs, stores their metadata, installs them (by path or by cloning an installed
app), and serves the guest's PackageManager queries from Vessel's own set (docs/02 §6).

## The module boundary

The module splits into an Android-coupled parser and a **framework-free** policy layer, so
the policy is unit-tested on the JVM without an emulator:

- **Parser (Android).** Builds a [`VPackage`](src/main/kotlin/io/github/jacksonlin_labs/vessel/pm/model/VPackage.kt)
  from the manifest using the **public** `AssetManager.openXmlResourceParser(String)` plus the
  Apache-2.0 ARSCLib — never the hidden `PackageParser`, whose Android 13 rewrite broke every
  engine that reflected it (docs/02 §6). This is the module's single biggest de-risking choice.
  (Implemented in a later P0.6 step; it needs the ARSCLib dependency and the device/emulator.)
- **Policy (framework-free, implemented).** [`InstallPolicy`](src/main/kotlin/io/github/jacksonlin_labs/vessel/pm/install/InstallPolicy.kt)
  turns a `VPackage` + [`DeviceProfile`](src/main/kotlin/io/github/jacksonlin_labs/vessel/pm/install/DeviceProfile.kt)
  into the install-time verdict of docs/01 §6 and the honest-capability contract of docs/04 §2.

## What the policy decides

- **Refused:** `REQUIRE_SECURE_ENV` (honored, docs/04 §4); 32-bit-only native code on a
  64-bit-only device; native libraries not 16 KB-aligned on a 16 KB-page device (docs/03 §5).
- **ABI selection:** prefer a device-supported 64-bit ABI; else a 32-bit ABI via the separate
  helper APK where a 32-bit runtime exists; else refuse.
- **Partial:** server-initiated bindings Vessel cannot virtualize (IME, accessibility, VPN,
  device admin, notification listener, autofill, tiles, home-screen widgets), recognized
  deterministically from each component's guarding permission / intent actions (docs/02 §11).
- **Detection advisory:** an orthogonal "known to detect virtual environments" flag supplied by
  the caller from maintained advisory data. The policy never fabricates a detection result and
  never tries to defeat one — the no-evasion stance of docs/04 §2.

Covered by `InstallPolicyTest` (JVM unit test).
