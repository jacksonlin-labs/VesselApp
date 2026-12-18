/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// The adapter layer: the only module allowed to reflect on hidden APIs (docs/03 §7).

plugins {
    alias(libs.plugins.vessel.android.library)
}

dependencies {
    implementation(project(":vessel-hook"))

    testImplementation(libs.junit)
}
