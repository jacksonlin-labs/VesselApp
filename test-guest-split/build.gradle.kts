/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

// A split-APK guest built only as a test fixture (P1.5 carry-over, split APK / App Bundle install).
// The base module plus an install-time dynamic feature (:test-guest-split:feature) are built into an
// App Bundle, which bundletool splits into an `.apks` archive (base-master, a language config split,
// the feature split) exactly as a store or `bundletool build-apks` delivers them. That archive is
// bundled into vessel-app's androidTest assets. Like :test-guest, it does not use the vessel
// convention plugins: it is not shipped, and it is a distinct guest package.

import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.jacksonlin_labs.vessel.testguest.split"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "io.github.jacksonlin_labs.vessel.testguest.split"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes { create("updateFixture") { initWith(getByName("debug")); matchingFallbacks += "debug" } }

    dynamicFeatures += setOf(":test-guest-split:feature")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        disable += "OldTargetApi" // target <= 36 is deliberate (docs/03 §1).
    }
}

// bundletool (Apache-2.0) runs at build time only, to turn the bundle into split APKs; it never
// reaches any runtime classpath.
val bundletool = configurations.dependencyScope("bundletool")
val bundletoolClasspath = configurations.resolvable("bundletoolClasspath") { extendsFrom(bundletool.get()) }

dependencies {
    bundletool("com.android.tools.build:bundletool:1.18.3")
}

/** `bundletool build-apks --mode=default`: every split, signed with the local debug key. */
abstract class BuildSplitApks : DefaultTask() {
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.NONE)
    abstract val bundle: RegularFileProperty

    @get:org.gradle.api.tasks.Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    @get:org.gradle.api.tasks.Internal
    abstract val aapt2: RegularFileProperty

    @get:org.gradle.api.tasks.Internal
    abstract val debugKeystore: RegularFileProperty

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:javax.inject.Inject
    abstract val exec: org.gradle.process.ExecOperations

    @org.gradle.api.tasks.TaskAction
    fun build() {
        val out = outputDirectory.get().asFile.apply { deleteRecursively(); mkdirs() }
        // A fresh machine (CI) has no debug key until something signs with it. Create it the way
        // the Android Gradle plugin does, so both split variants share one signer.
        val keystore = debugKeystore.get().asFile
        if (!keystore.exists()) {
            keystore.parentFile.mkdirs()
            val keytool = File(System.getProperty("java.home"), "bin/" + if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool")
            exec.exec {
                commandLine(keytool.path, "-genkeypair", "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "10950", "-dname", "CN=Android Debug,O=Android,C=US", "-keystore", keystore.path,
                    "-storepass", "android", "-keypass", "android", "-storetype", "PKCS12")
            }
        }
        exec.javaexec {
            classpath = toolClasspath
            mainClass.set("com.android.tools.build.bundletool.BundleToolMain")
            args(
                "build-apks",
                "--bundle=${bundle.get().asFile}",
                "--output=${out.resolve(SPLIT_APKS_FILE)}",
                "--mode=default",
                "--aapt2=${aapt2.get().asFile}",
                "--ks=${debugKeystore.get().asFile}",
                "--ks-pass=pass:android",
                "--ks-key-alias=androiddebugkey",
                "--key-pass=pass:android",
            )
        }
    }

    companion object {
        const val SPLIT_APKS_FILE = "test-guest-split.apks"
    }
}

val splitUpdateApksElements = configurations.consumable("splitUpdateApksElements").get()
val splitApksElements = configurations.consumable("splitApksElements").get()

androidComponents {
    onVariants { variant ->
        if (variant.name !in listOf("debug", "updateFixture")) return@onVariants
        if (variant.name == "updateFixture") variant.outputs.forEach { it.versionCode.set(2); it.versionName.set("2.0") }
        val sdk = sdkComponents.sdkDirectory
        val buildTools = android.buildToolsVersion
        val exe = if (System.getProperty("os.name").startsWith("Windows")) "aapt2.exe" else "aapt2"
        val task = tasks.register<BuildSplitApks>("build${variant.name.replaceFirstChar(Char::uppercase)}SplitApks") {
            bundle.set(variant.artifacts.get(SingleArtifact.BUNDLE))
            toolClasspath.from(bundletoolClasspath)
            aapt2.set(sdk.map { it.file("build-tools/$buildTools/$exe") })
            // Where the Android Gradle plugin keeps its debug key (CI runners set ANDROID_USER_HOME).
            val androidUserHome = System.getenv("ANDROID_USER_HOME")?.let(::File)
                ?: System.getenv("ANDROID_PREFS_ROOT")?.let { File(it, ".android") }
                ?: File(System.getProperty("user.home"), ".android")
            debugKeystore.set(File(androidUserHome, "debug.keystore"))
            outputDirectory.set(layout.buildDirectory.dir("outputs/split-apks/${variant.name}"))
        }
        (if (variant.name == "debug") splitApksElements else splitUpdateApksElements).outgoing.artifact(task.flatMap { it.outputDirectory })
    }
}
