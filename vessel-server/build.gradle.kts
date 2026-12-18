/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// Virtual system services hosted in the :core process (docs/01 §3).

plugins {
    alias(libs.plugins.vessel.android.library)
}

dependencies {
    implementation(project(":vessel-core"))
    implementation(project(":vessel-pm"))
    implementation(project(":vessel-compat"))

    testImplementation(libs.junit)
}
