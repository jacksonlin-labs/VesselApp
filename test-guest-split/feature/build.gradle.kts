/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// The install-time dynamic feature of :test-guest-split (test fixture only): its dex and resources
// end up in a feature split APK the base loads at runtime.

plugins {
    alias(libs.plugins.android.dynamic.feature)
}

android {
    namespace = "io.github.jacksonlin_labs.vessel.testguest.split.feature"
    compileSdk = libs.versions.compileSdk.get().toInt()

    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("String", "FIXTURE_CODE", "\"feature-code\"")
        minSdk = libs.versions.minSdk.get().toInt()
    }

    buildTypes { create("updateFixture") { initWith(getByName("debug")); matchingFallbacks += "debug"; buildConfigField("String", "FIXTURE_CODE", "\"feature-code-v2\"") } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":test-guest-split"))
}
