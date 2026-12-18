/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

/**
 * Configuration for the host APK (`vessel-app`): versioning, the release build (P2.7, docs/04 §4),
 * and NOTICE generation.
 *
 * **Release build.** R8 shrinks and optimizes the dependencies but does not obfuscate, and keeps
 * the engine's own classes as written (`proguard-rules.pro`): the mirror/hook surface is found by
 * name — `@MirrorClass` handles discovered from their fields, stub components named by string,
 * framework interface methods matched by name — and an open-source engine gains nothing from
 * renaming. Reproducible: no dependency-metadata blob (it is signed by a key that is not ours), and
 * the version comes from `gradle.properties`, not from the clock or the build machine.
 *
 * **Signing.** Read only from a properties file **outside the repository** — the path in
 * `VESSEL_SIGNING_PROPERTIES`, else `~/.vessel/release-signing.properties` — with `storeFile`,
 * `storePassword`, `keyAlias`, `keyPassword`. Without one the release APK is built unsigned (sign it
 * with `apksigner`); a properties file or keystore inside the project directory fails the build.
 * `-Pvessel.testRelease` signs the release build with the local debug key and makes it the tested
 * build type, to run the instrumented suite against the minified APK.
 */
class VesselAndroidApplicationPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        registerReflectionContainment()

        val testRelease = providers.gradleProperty("vessel.testRelease").isPresent
        val signing = ReleaseSigning.load(this)

        extensions.configure<ApplicationExtension> {
            namespace = baseNamespace
            compileSdk = catalogInt("compileSdk")
            defaultConfig {
                applicationId = baseNamespace
                minSdk = catalogInt("minSdk")
                targetSdk = catalogInt("targetSdk")
                versionCode = requiredProperty("vessel.versionCode").toInt()
                versionName = requiredProperty("vessel.versionName")
            }
            signing?.let { s ->
                signingConfigs.create("release") {
                    storeFile = s.storeFile
                    storePassword = s.storePassword
                    keyAlias = s.keyAlias
                    keyPassword = s.keyPassword
                    // v3 as well as v2: a later key rotation (proof-of-rotation lineage) needs it.
                    enableV2Signing = true
                    enableV3Signing = true
                }
            }
            buildTypes {
                getByName("release") {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                    // The instrumented suite run against the minified build (-Pvessel.testRelease): the
                    // test APK uses the app's copy of the Kotlin stdlib, so the app keeps all of it then.
                    testProguardFiles("proguard-test-rules.pro")
                    if (testRelease) proguardFile("proguard-testrelease-rules.pro")
                    signingConfig = when {
                        testRelease -> signingConfigs.getByName("debug")
                        signing != null -> signingConfigs.getByName("release")
                        else -> null
                    }
                }
            }
            if (testRelease) testBuildType = "release"
            dependenciesInfo {
                // A Google-key-signed dependency blob: not reproducible by anyone else, and not needed off-Play.
                includeInApk = false
                includeInBundle = false
            }
            compileOptions {
                sourceCompatibility = JAVA_VERSION
                targetCompatibility = JAVA_VERSION
            }
            lint {
                // Targeting 36 below the latest API is deliberate: docs/03 §1.
                disable += "OldTargetApi"
            }
        }

        val licensesDir = rootProject.layout.projectDirectory.dir("licenses")
        val projectNotice = rootProject.layout.projectDirectory.file("NOTICE")

        // Every variant ships the third-party NOTICE as an APK asset (docs/04 §3.2, docs/05 §4).
        extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                val taskName = "generate${variant.name.replaceFirstChar(Char::uppercase)}Notice"
                val notice = tasks.register<GenerateNoticeTask>(taskName) {
                    components.set(
                        variant.runtimeConfiguration.incoming.resolutionResult.rootComponent
                            .map(::externalModules),
                    )
                    registry.set(licensesDir.file("dependencies.tsv"))
                    allowedLicenses.set(licensesDir.file("allowed.txt"))
                    this.projectNotice.set(projectNotice)
                }
                variant.sources.assets?.addGeneratedSourceDirectory(notice, GenerateNoticeTask::outputDirectory)
            }
        }
    }

    private fun Project.requiredProperty(name: String): String =
        providers.gradleProperty(name).orNull ?: error("gradle.properties must define $name")
}
