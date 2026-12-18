/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// JNI layer: libc/Java filesystem redirection, dlopen re-hook, seccomp backstop (docs/02 §7).

plugins {
    alias(libs.plugins.vessel.android.library)
}

android {
    // "native" is a Java keyword, so this module's package is ...vessel.nativebridge.
    namespace = providers.gradleProperty("vessel.namespace").get() + ".nativebridge"
    buildFeatures { prefab = true }
    packaging { jniLibs.excludes += "**/libbytehook.so" }
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        ndk {
            // arm64 is the product ABI; x86_64 runs the emulator tests (docs/11 §2 D3).
            // The 32-bit build belongs to the helper APK (P2.4).
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
}

dependencies {
    // ByteHook loads ShadowHook at runtime on ARM only. Keeping it off the native compile
    // classpath avoids Prefab demanding nonexistent x86 libraries; no Gradle cache mutation.
    implementation(libs.bytehook) { exclude(group = "com.bytedance.android", module = "shadowhook") }
    runtimeOnly(libs.shadowhook)
}
