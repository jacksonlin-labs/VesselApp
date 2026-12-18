/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// Runs inside each guest process: bootstrap, hooks, component wiring (docs/01 §3).

plugins {
    alias(libs.plugins.vessel.android.library)
}

dependencies {
    implementation(project(":vessel-core"))
    implementation(project(":vessel-hook"))
    implementation(project(":vessel-compat"))
    implementation(project(":vessel-native"))
    // The guest process reads its own package's components (static receivers) by parsing the
    // installed APK (docs/02 §5). Phase 1 later sources this from the server's VPackageManager.
    implementation(project(":vessel-pm"))

    testImplementation(libs.junit)
}
