/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// A trivial standalone guest app built only as a test fixture: one Activity
// that reaches onResume. Its debug APK is bundled into vessel-app's androidTest assets and
// installed + launched inside Vessel by the gate-G0 instrumented test. It deliberately does NOT
// use the vessel convention plugins: it is not a shipped module, needs no NOTICE generation, and
// must carry its own package name/applicationId distinct from the host's (it is the "guest").

import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.jacksonlin_labs.vessel.testguest"
    ndkVersion = libs.versions.ndk.get()
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = libs.versions.cmake.get() } }
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "io.github.jacksonlin_labs.vessel.testguest"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs.create("wrongSignerFixture") {
        storeFile = layout.buildDirectory.file("fixtures/test-only.jks").get().asFile
        storePassword = "android"; keyAlias = "test-only"; keyPassword = "android"
    }
    buildTypes {
        create("requiredFixture") { initWith(getByName("debug")); matchingFallbacks += "debug" }
        create("updateFixture") { initWith(getByName("debug")); matchingFallbacks += "debug" }
        create("wrongSignerFixture") {
            initWith(getByName("debug")); matchingFallbacks += "debug"
            signingConfig = signingConfigs.getByName("wrongSignerFixture")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        disable += "OldTargetApi" // target <= 36 is deliberate (docs/03 §1).
    }
}

// Expose the debug APK to vessel-app so it can be copied into androidTest assets. A named,
// attribute-free consumable configuration keeps consumption config-cache-safe: the consumer
// resolves it by name without cross-project task access (which configuration caching forbids).
val guestApkElements = configurations.consumable("guestApkElements").get()

androidComponents {
    onVariants(selector().withName("debug")) { variant ->
        guestApkElements.outgoing.artifact(variant.artifacts.get(SingleArtifact.APK))
    }
}

val updateApkElements = configurations.consumable("updateApkElements").get()
val wrongSignerApkElements = configurations.consumable("wrongSignerApkElements").get()
androidComponents {
    onVariants(selector().withBuildType("updateFixture")) { variant ->
        variant.outputs.forEach { it.versionCode.set(2); it.versionName.set("2.0") }
        updateApkElements.outgoing.artifact(variant.artifacts.get(SingleArtifact.APK))
    }
    onVariants(selector().withBuildType("wrongSignerFixture")) { variant ->
        variant.outputs.forEach { it.versionCode.set(3); it.versionName.set("3.0") }
        wrongSignerApkElements.outgoing.artifact(variant.artifacts.get(SingleArtifact.APK))
    }
}

val generateWrongSignerKey = tasks.register<Exec>("generateWrongSignerKey") {
    val key = layout.buildDirectory.file("fixtures/test-only.jks")
    outputs.file(key)
    onlyIf { !key.get().asFile.exists() }
    doFirst { key.get().asFile.parentFile.mkdirs() }
    commandLine("${System.getProperty("java.home")}/bin/keytool", "-genkeypair", "-alias", "test-only",
        "-keyalg", "RSA", "-keysize", "2048", "-validity", "36500", "-dname", "CN=Vessel Test Fixture Only",
        "-keystore", key.get().asFile.path, "-storepass", "android", "-keypass", "android", "-storetype", "JKS")
}
tasks.matching { it.name == "preWrongSignerFixtureBuild" }.configureEach { dependsOn(generateWrongSignerKey) }

val requiredApkElements = configurations.consumable("requiredApkElements").get()
androidComponents { onVariants(selector().withBuildType("requiredFixture")) { variant ->
    requiredApkElements.outgoing.artifact(variant.artifacts.get(SingleArtifact.APK))
} }
