/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/** Shared configuration for every `vessel-*` Android library module. */
class VesselAndroidLibraryPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        registerReflectionContainment()

        extensions.configure<LibraryExtension> {
            namespace = moduleNamespace
            compileSdk = catalogInt("compileSdk")
            defaultConfig {
                minSdk = catalogInt("minSdk")
            }
            compileOptions {
                sourceCompatibility = JAVA_VERSION
                targetCompatibility = JAVA_VERSION
            }
            lint {
                targetSdk = catalogInt("targetSdk")
            }
        }
    }
}
