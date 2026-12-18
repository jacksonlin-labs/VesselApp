/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

internal val JAVA_VERSION = JavaVersion.VERSION_17

internal fun Project.catalogVersion(alias: String): String =
    extensions.getByType<VersionCatalogsExtension>()
        .named("libs")
        .findVersion(alias)
        .orElseThrow { IllegalStateException("libs.versions.toml has no version '$alias'") }
        .requiredVersion

internal fun Project.catalogInt(alias: String): Int = catalogVersion(alias).toInt()

internal val Project.baseNamespace: String
    get() = providers.gradleProperty("vessel.namespace").orNull
        ?: error("gradle.properties must define vessel.namespace")

/** `:vessel-server` → `<base>.server`. */
internal val Project.moduleNamespace: String
    get() {
        val suffix = name.removePrefix("vessel-").replace('-', '_')
        // AGP validates immediately, before vessel-native can override the namespace.
        return baseNamespace + "." + if (suffix == "native") "nativebridge" else suffix
    }

/**
 * Register the reflection-containment gate (docs/05 §4) on this module's main sources and make
 * every build depend on it. `vessel-compat` and `vessel-hook` are the sanctioned exceptions.
 */
internal fun Project.registerReflectionContainment() {
    registerProvenanceGate()
    if (name in REFLECTION_ALLOWED) return
    val gate = tasks.register("verifyReflectionContainment", ReflectionContainmentTask::class.java) {
        sources.from(fileTree("src/main") { include("**/*.kt", "**/*.java") })
        report.set(layout.buildDirectory.file("reports/reflection-containment.txt"))
    }
    tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(gate) }
}

private val REFLECTION_ALLOWED = setOf("vessel-compat", "vessel-hook")

/**
 * Register the provenance gate (docs/04 §3.1, docs/05 §4) on all of this module's sources (main,
 * test, androidTest, AIDL, C++). The host module also covers the test guest and build-logic, which
 * do not use the convention plugins.
 */
private fun Project.registerProvenanceGate() {
    val gate = tasks.register("verifyProvenance", ProvenanceTask::class.java) {
        sources.from(fileTree("src") { include(SOURCE_GLOBS) })
        if (this@registerProvenanceGate.name == "vessel-app") {
            sources.from(rootProject.fileTree("test-guest/src") { include(SOURCE_GLOBS) })
            sources.from(rootProject.fileTree("build-logic/src") { include(SOURCE_GLOBS) })
        }
        report.set(layout.buildDirectory.file("reports/provenance.txt"))
    }
    tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(gate) }
}

private val SOURCE_GLOBS = listOf("**/*.kt", "**/*.java", "**/*.aidl", "**/*.cpp", "**/*.h", "**/CMakeLists.txt")
