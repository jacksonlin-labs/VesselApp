/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.env

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File
import java.util.Properties

/**
 * Debug-only switches for prototypes that must not change the product's behaviour by default
 * (network space N0, docs/10 §8). They are read once per process from `files/experiments.properties`
 * in the host's private storage (written with `run-as` on a debug build), and only when the host APK
 * is debuggable: a release build never sees a flag, whatever the file says.
 *
 * Keys (all absent = off): none at present. The last one, `isolated_service_fallback`, became the
 * default in N2 (docs/10 §13.2).
 */
object ExperimentFlags {

    const val FILE_NAME = "experiments.properties"

    @Volatile private var loaded: Properties? = null

    fun get(context: Context, key: String): String? = properties(context).getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }

    fun enabled(context: Context, key: String): Boolean = get(context, key) == "true"

    private fun properties(context: Context): Properties = loaded ?: synchronized(this) {
        loaded ?: Properties().also { props ->
            val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            val file = File(context.filesDir, FILE_NAME)
            if (debuggable && file.isFile) runCatching { file.inputStream().use(props::load) }
            loaded = props
        }
    }
}
