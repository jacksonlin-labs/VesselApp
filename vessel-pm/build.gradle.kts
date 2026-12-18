/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// APK parsing and installation (docs/02 §6).

plugins {
    alias(libs.plugins.vessel.android.library)
}

dependencies {
    implementation(project(":vessel-core"))
    implementation(project(":vessel-compat"))
    implementation(libs.arsclib)
    implementation(libs.apksig)

    testImplementation(libs.junit)
}
