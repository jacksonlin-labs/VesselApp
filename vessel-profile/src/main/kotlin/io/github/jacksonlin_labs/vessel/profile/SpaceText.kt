/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import java.util.Locale

/**
 * The system-space text in the product's language (docs/09 §2). The personal side's app sets
 * [english] to follow its own language setting; until then — and on the space side, which has no
 * settings of its own — the system locale decides. Texts come from [SpaceStrings].
 */
object SpaceText {
    @Volatile var english: () -> Boolean = { Locale.getDefault().language != "zh" }

    fun t(key: String): String = SpaceStrings.get(key, english())
    fun t(key: String, vararg args: Any): String = SpaceStrings.format(key, english(), *args)

    /** The space's name in system settings, in the language the personal side set it up in. */
    fun profileName(english: Boolean = english()): String = SpaceStrings.get("profile_name", english)
}
