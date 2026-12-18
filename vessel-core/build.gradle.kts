/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// IPC bootstrap, vuid/vpid allocation, VEnvironment paths (docs/01 §3).

plugins {
    alias(libs.plugins.vessel.android.library)
}

android {
    // IServiceFetcher.aidl is the private binder's interface (docs/01 §4).
    buildFeatures.aidl = true
}

dependencies {
    implementation(project(":vessel-compat"))

    testImplementation(libs.junit)
}
