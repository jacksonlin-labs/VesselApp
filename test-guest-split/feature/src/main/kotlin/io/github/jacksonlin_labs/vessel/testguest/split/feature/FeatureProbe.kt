/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest.split.feature

/** Code that exists only in the feature split's dex; the base Activity loads it by name. */
object FeatureProbe {
    @JvmStatic
    fun hello(): String = BuildConfig.FIXTURE_CODE
}
