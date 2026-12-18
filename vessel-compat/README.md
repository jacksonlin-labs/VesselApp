# vessel-compat — the adapter layer

This module is the single place in Vessel allowed to touch hidden framework internals ([docs/03 §7](../docs/03-android-compatibility.md), [docs/01 §3.1](../docs/01-architecture.md)). Every other module reaches a hidden field, method, or class **only** through a named accessor declared here; a CI lint rule fails the build on reflection anywhere else ([docs/05 §4](../docs/05-testing-ci.md)). Concentrating the per-Android-version cost here is what keeps the version treadmill survivable (risk R4).

## The problem this module solves

The members Vessel depends on (`ActivityThread.sPackageManager`, `LaunchActivityItem.mIntent`, …) are **not in the compile SDK** (`android.jar` is a stub with hidden members stripped), so no module can reference them by type and compile. They must be reached reflectively at runtime. Two consequences follow, and this module answers both:

1. **A member can vanish between Android releases**, and naive reflection turns that into a crash in the field on the one device running that release. We want it to be a **build failure** instead.
2. **Some members are "blocked"** by the hidden-API policy and ordinary reflection cannot reach them; they need the bypass in `vessel-hook`.

## The three parts

### 1. Declaration — `@Mirror*` annotations

A hidden member is declared once, as an annotated accessor, with the SDK range it exists on. Example (the load-bearing activity-launch fields, [docs/01 §7](../docs/01-architecture.md)):

```kotlin
@MirrorClass("android.app.servertransaction.LaunchActivityItem")
object LaunchActivityItemMirror {
    // Writable through API 36 by deliberate AOSP decision (b/170729553); docs/03 §1.
    val mIntent = instanceField<Intent>("mIntent", sinceSdk = 28, untilSdk = 36)
    val mInfo = instanceField<ActivityInfo>("mInfo", sinceSdk = 28)
}
```

The member type is a **public** type (`Intent`, `ActivityInfo`, `IBinder`) or `Any` when the real type is itself hidden. The owning class is named by string and never referenced by type.

### 2. Resolution — typed handles over the `vessel-hook` bypass

Each `instanceField` / `staticField` / `method` call returns a typed handle (`InstanceField<T>`, `StaticField<T>`, `MirrorMethod`) that resolves its `java.lang.reflect` member **lazily and once**, through the `HiddenApi` seam provided by `vessel-hook`. In production that seam is backed by AndroidHiddenApiBypass (P0.4) so "blocked" members resolve; until then a plain-reflection default serves "unsupported" members and JVM unit tests. A handle used on a device whose `SDK_INT` is outside the declared range throws a clear, named error rather than a generic `NoSuchFieldException`.

### 3. Verification — build-time member-existence check (`verifyMirrors`)

A Gradle task resolves every `@Mirror*` declaration against a **full framework jar per declared API level** — the Apache-2.0 `org.robolectric:android-all` jars, which (unlike `android.jar`) contain the real hidden members. A member absent on a level it is declared for **fails the build** (part 1 above). Levels with no published `android-all` jar yet (a brand-new release) are not silently skipped: they are asserted instead by the **compat-accessor instrumented test** ([docs/05 §1](../docs/05-testing-ci.md)) on an emulator/beta of that level. Between the two, every declared (member × level) pair is checked somewhere before it can regress in the field.

## Why KSP for code generation

The reference accessors in `src/main/kotlin/.../compat/mirror/` are **hand-written** to lock the contract so other subsystems can code against stable handle signatures immediately. The production generator is **KSP** (Kotlin Symbol Processing): it reads the `@Mirror*` declarations and emits the typed accessors plus the `verifyMirrors` manifest. KSP is chosen over kapt (faster, kapt is in maintenance) and over a runtime-only approach (which cannot give the build-time guarantee). The processor is scheduled as the remainder of P0.3; the annotation surface and handle API it targets are frozen by the hand-written reference accessors already in this module.

## The porting-runbook hook

Porting to a new Android release ([docs/03 §7](../docs/03-android-compatibility.md)) is, for this module: add the new API level to the affected `@Mirror*` ranges, run `verifyMirrors` against the new `android-all` jar (or the beta via the instrumented test), and fix what it flags. That is the entire surface of "what changed in hidden APIs this release," by construction.
