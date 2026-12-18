/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.env

import java.security.MessageDigest

/** Stable, unambiguous WebView namespaces for both the instance and its guest process. */
object WebViewNamespace {
    fun prefix(dataDir: String): String = "vessel_i${digest(dataDir)}_"
    fun suffix(dataDir: String, processName: String): String = prefix(dataDir) + digest(processName)

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
