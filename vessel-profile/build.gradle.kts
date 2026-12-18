/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// The system space (docs/09): Vessel as the owner of a work profile it creates, plus the personal
// side's relay client. Public DevicePolicyManager / PackageManager / PackageInstaller /
// AccountManager / UserManager / CrossProfileApps APIs only — no engine, no reflection.

plugins {
    alias(libs.plugins.vessel.android.library)
}

android {
    // ISpaceService / ISpaceCallback: the relay protocol between the two sides (docs/09 §6.3).
    buildFeatures.aidl = true
}

dependencies {
    implementation(project(":vessel-core")) // RuntimeMode

    testImplementation(libs.junit)
    // The text test checks that every placement reason (:vessel-pm) has its text here.
    testImplementation(project(":vessel-pm"))
}
