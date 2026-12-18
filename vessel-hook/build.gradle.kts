/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// Hidden-API bypass gate and binder-proxy base classes (docs/02 §2).

plugins {
    alias(libs.plugins.vessel.android.library)
}

dependencies {
    implementation(project(":vessel-native"))
    // strictly: no transitive or conflict-resolved upgrade can move the tested bypass (risk R1).
    api(libs.hiddenApiBypass) { version { strictly(libs.versions.hiddenApiBypass.get()) } }

    testImplementation(libs.junit)
}
