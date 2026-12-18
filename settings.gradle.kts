/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "vessel"

// Module map: docs/01-architecture.md §3. The optional vessel-gms (Phase 3) and
// vessel-container (Phase 4) modules are added when their phase starts.
include(
    ":vessel-app",
    ":vessel-client",
    ":vessel-server",
    ":vessel-pm",
    ":vessel-core",
    ":vessel-profile",
    ":vessel-compat",
    ":vessel-hook",
    ":vessel-native",
)

// Test fixture: a trivial guest APK bundled into vessel-app's androidTest assets.
include(":test-guest")
// Test fixture: a split-APK guest (base + install-time dynamic feature, split by bundletool).
include(":test-guest-split", ":test-guest-split:feature")
