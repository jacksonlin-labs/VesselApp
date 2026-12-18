/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

plugins {
    `kotlin-dsl`
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("vesselAndroidApplication") {
            id = "vessel.android.application"
            implementationClass = "VesselAndroidApplicationPlugin"
        }
        register("vesselAndroidLibrary") {
            id = "vessel.android.library"
            implementationClass = "VesselAndroidLibraryPlugin"
        }
    }
}
