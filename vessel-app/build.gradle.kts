/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// The host APK: launcher UI, installer UX, settings (docs/01 §3). It also carries
// vessel-server, which runs in the same APK's :core process (docs/01 §2).

plugins {
    alias(libs.plugins.vessel.android.application)
}

android {
    defaultConfig {
        // The host engine is 64-bit; do not advertise dependency-only 32-bit ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Opt-in device validation beside the user's regular installation, with a separate UID/data.
    // Namespace and release applicationId stay stable; tests still load the same implementation.
    if (providers.gradleProperty("vessel.isolatedDebug").isPresent) {
        buildTypes.getByName("debug") { applicationIdSuffix = ".validation" }
        // The minified build under test (-Pvessel.testRelease, debug-signed) is isolated the same way,
        // so the release regression never replaces a real installation. A real release build (no
        // testRelease) keeps its applicationId whatever this property says.
        if (providers.gradleProperty("vessel.testRelease").isPresent) {
            buildTypes.getByName("release") { applicationIdSuffix = ".validation" }
        }
    }
}

// The test-guest debug APK, resolved by name from :test-guest's consumable configuration.
// Resolved as a task input (not via cross-project task access) so it stays config-cache-safe.
// A dependency-scope bucket holds the declaration; the resolvable config extends it.
val testGuestApkDeps = configurations.dependencyScope("testGuestApkDeps")
val testGuestApk = configurations.resolvable("testGuestApk") {
    extendsFrom(testGuestApkDeps.get())
}.get()

// The split test guest's `.apks` archive (base + config + feature splits, built by bundletool).
val splitGuestApksDeps = configurations.dependencyScope("splitGuestApksDeps")
val splitGuestApks = configurations.resolvable("splitGuestApks") {
    extendsFrom(splitGuestApksDeps.get())
}.get()

val splitUpdateDeps = configurations.dependencyScope("splitUpdateDeps")
val splitUpdateApks = configurations.resolvable("splitUpdateApks") { extendsFrom(splitUpdateDeps.get()) }.get()
val requiredApkDeps = configurations.dependencyScope("requiredApkDeps")
val requiredApk = configurations.resolvable("requiredApk") { extendsFrom(requiredApkDeps.get()) }.get()
val updateApkDeps = configurations.dependencyScope("updateApkDeps")
val updateApk = configurations.resolvable("updateApk") { extendsFrom(updateApkDeps.get()) }.get()
val wrongSignerApkDeps = configurations.dependencyScope("wrongSignerApkDeps")
val wrongSignerApk = configurations.resolvable("wrongSignerApk") { extendsFrom(wrongSignerApkDeps.get()) }.get()

dependencies {
    testImplementation(libs.junit)
    implementation(project(":vessel-client"))
    implementation(project(":vessel-core")) // the launcher's space (VEnvironment, vuid persistence)
    implementation(project(":vessel-server"))
    implementation(project(":vessel-pm")) // the capability classifier for the install UI (P1.6)
    implementation(project(":vessel-profile")) // the system space: work-profile manager side + relay client (docs/09)
    implementation(project(":vessel-native")) // network isolation's relay registry in the :net process (docs/10 §12.2)

    // The smoke test touches these directly (vessel-core/-hook are otherwise transitive).
    androidTestImplementation(project(":vessel-core"))
    androidTestImplementation(project(":vessel-hook"))
    androidTestImplementation(project(":vessel-server"))
    androidTestImplementation(project(":vessel-pm"))
    androidTestImplementation(project(":vessel-compat"))
    androidTestImplementation(libs.arsclib) // the detection-honesty test builds a REQUIRE_SECURE_ENV-flagged APK
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)

    splitUpdateDeps(project(mapOf("path" to ":test-guest-split", "configuration" to "splitUpdateApksElements")))
    requiredApkDeps(project(mapOf("path" to ":test-guest", "configuration" to "requiredApkElements")))
    updateApkDeps(project(mapOf("path" to ":test-guest", "configuration" to "updateApkElements")))
    wrongSignerApkDeps(project(mapOf("path" to ":test-guest", "configuration" to "wrongSignerApkElements")))
    testGuestApkDeps(project(mapOf("path" to ":test-guest", "configuration" to "guestApkElements")))
    splitGuestApksDeps(project(mapOf("path" to ":test-guest-split", "configuration" to "splitApksElements")))
}

/**
 * Copies the bundled test-guest APK into the androidTest APK's assets as [GUEST_APK_ASSET],
 * and the split test guest's `.apks` archive as [SPLIT_GUEST_APKS_ASSET].
 * SingleArtifact.APK is a directory; we take the single `.apk` inside it.
 */
abstract class BundleTestGuestApk : DefaultTask() {
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val apkDirectory: org.gradle.api.file.ConfigurableFileCollection

    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val splitUpdateDirectory: org.gradle.api.file.ConfigurableFileCollection
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val requiredDirectory: org.gradle.api.file.ConfigurableFileCollection
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val updateDirectory: org.gradle.api.file.ConfigurableFileCollection
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val wrongSignerDirectory: org.gradle.api.file.ConfigurableFileCollection

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDirectory: org.gradle.api.file.DirectoryProperty

    /** The split guest's `.apks` artifact directory. */
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    abstract val splitApksDirectory: org.gradle.api.file.ConfigurableFileCollection

    @org.gradle.api.tasks.TaskAction
    fun bundle() {
        val apk = apkDirectory.asFileTree.files.firstOrNull { it.name.endsWith(".apk") }
            ?: error("no .apk found in the :test-guest APK artifact")
        val apks = splitApksDirectory.asFileTree.files.firstOrNull { it.name.endsWith(".apks") }
            ?: error("no .apks found in the :test-guest-split artifact")
        val out = outputDirectory.get().asFile
        out.mkdirs()
        splitUpdateDirectory.asFileTree.files.single { it.name.endsWith(".apks") }.copyTo(out.resolve("test-guest-split-update.apks"), overwrite = true)
        requiredDirectory.asFileTree.files.single { it.name.endsWith(".apk") }.copyTo(out.resolve("test-guest-required.apk"), overwrite = true)
        updateDirectory.asFileTree.files.single { it.name.endsWith(".apk") }.copyTo(out.resolve("test-guest-update.apk"), overwrite = true)
        wrongSignerDirectory.asFileTree.files.single { it.name.endsWith(".apk") }.copyTo(out.resolve("test-guest-wrong-signer.apk"), overwrite = true)
        apk.copyTo(out.resolve(GUEST_APK_ASSET), overwrite = true)
        apks.copyTo(out.resolve(SPLIT_GUEST_APKS_ASSET), overwrite = true)
    }

    companion object {
        const val GUEST_APK_ASSET = "test-guest.apk"
        const val SPLIT_GUEST_APKS_ASSET = "test-guest-split.apks"
    }
}

androidComponents {
    onVariants { variant ->
        val bundle = tasks.register<BundleTestGuestApk>(
            "bundle${variant.name.replaceFirstChar(Char::uppercase)}TestGuestApk",
        ) {
            splitUpdateDirectory.from(splitUpdateApks)
            requiredDirectory.from(requiredApk)
            updateDirectory.from(updateApk)
            wrongSignerDirectory.from(wrongSignerApk)
            apkDirectory.from(testGuestApk)
            splitApksDirectory.from(splitGuestApks)
            outputDirectory.set(layout.buildDirectory.dir("generated/testGuestApk/${variant.name}"))
        }
        // Lands in the androidTest APK's assets, read via the instrumentation context.
        variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(
            bundle,
            BundleTestGuestApk::outputDirectory,
        )
    }
}
