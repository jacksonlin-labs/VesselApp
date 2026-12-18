/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

/** SDK sentinels for an open-ended SDK range. */
const val SDK_MIN = 1
const val SDK_MAX = Int.MAX_VALUE

/**
 * Marks a [Mirror] subclass as the accessor for one hidden framework class, named by
 * [value] (e.g. `"android.app.ActivityThread"`). The class is never referenced by type;
 * this string is what the `verifyMirrors` build task resolves against the per-API-level
 * framework jars (see this module's README), and what [Mirror] loads at runtime.
 *
 * [sinceSdk]/[untilSdk] are the inclusive API-level range on which the class itself
 * exists; individual members narrow it further via their handle's own range.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class MirrorClass(
    val value: String,
    val sinceSdk: Int = SDK_MIN,
    val untilSdk: Int = SDK_MAX,
)
