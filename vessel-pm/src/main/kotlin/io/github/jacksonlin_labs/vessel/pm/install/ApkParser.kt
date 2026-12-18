/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import java.io.File

/**
 * Parses an APK's manifest and resources into a [VPackage] (docs/02 §6). The production
 * implementation uses the public `AssetManager.openXmlResourceParser` + ARSCLib (never the
 * hidden `PackageParser`); this interface is the seam that keeps that Android/parsing concern
 * out of the framework-free install orchestration ([PackageInstaller]), which is unit-tested
 * against a fake parser.
 */
fun interface ApkParser {
    /** @throws ApkParseException if [apk] is not a readable, parseable APK. */
    fun parse(apk: File): VPackage
}

class ApkParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Manifest property/attribute names the engine must recognize. */
object ManifestConstants {
    /**
     * Google Play on-device-container opt-out property (docs/04 §4); its presence refuses install.
     * This is the spelling Google's documentation prescribes, verbatim:
     * `<property android:name="REQUIRE_SECURE_ENV" android:value="1" />` under `<application>`
     * (developer.android.com/training/basics/intents/limit-play-loading).
     */
    const val REQUIRE_SECURE_ENV = "REQUIRE_SECURE_ENV"

    /**
     * The namespaced spelling. Vessel builds before 2026-10-25 recognized only this form, so an
     * app following Google's example was not refused; both are honored now, and an app using
     * either must be refused.
     */
    const val REQUIRE_SECURE_ENV_QUALIFIED = "android.content.REQUIRE_SECURE_ENV"

    /** Every property name that declares the opt-out. */
    val REQUIRE_SECURE_ENV_NAMES: Set<String> = setOf(REQUIRE_SECURE_ENV, REQUIRE_SECURE_ENV_QUALIFIED)
}
