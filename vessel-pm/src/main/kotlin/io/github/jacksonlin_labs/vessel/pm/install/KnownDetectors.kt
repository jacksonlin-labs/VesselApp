/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import com.reandroid.json.JSONObject

/**
 * One app known to detect virtual environments, as recorded from real testing (docs/09 §8.2).
 * [sinceVersion]: the first version code observed to detect; null = every version.
 */
data class KnownDetector(val pkg: String, val reason: String, val source: String, val sinceVersion: Long?)

/**
 * The maintained "known to detect virtual environments" list (`assets/known-detectors.json`,
 * docs/09 §8.2), which replaces the caller-supplied boolean of [InstallPolicy.classify]. Data only:
 * an entry produces the honest advisory and the system-space recommendation, never an evasion.
 *
 * Parsing never throws. A file Vessel cannot read — malformed, or a format version it does not
 * know — acts as an empty list, which is exactly the behavior before the file existed; [error] says
 * why for diagnostics. Entries without a package name or reason are skipped and counted.
 */
class KnownDetectors private constructor(
    val version: Int,
    val updated: String?,
    private val entries: Map<String, KnownDetector>,
    val skipped: Int,
    val error: String?,
) {
    val size: Int get() = entries.size

    fun lookup(pkg: String, versionCode: Long): KnownDetector? =
        entries[pkg]?.takeIf { it.sinceVersion == null || versionCode >= it.sinceVersion }

    fun knownToDetect(pkg: String, versionCode: Long): Boolean = lookup(pkg, versionCode) != null

    companion object {
        const val FORMAT_VERSION = 1
        const val ASSET = "known-detectors.json"

        val EMPTY = KnownDetectors(FORMAT_VERSION, null, emptyMap(), 0, null)

        private val PACKAGE_NAME = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")

        fun parse(text: String): KnownDetectors {
            val root = runCatching { JSONObject(text) }.getOrElse { return failed("malformed") }
            val version = root.optInt("version", -1)
            if (version != FORMAT_VERSION) return failed("unsupported version $version")
            val list = root.optJSONArray("packages") ?: return failed("no packages array")
            val entries = LinkedHashMap<String, KnownDetector>()
            var skipped = 0
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i)
                val pkg = item?.optString("pkg", "").orEmpty()
                val reason = item?.optString("reason", "").orEmpty()
                if (!PACKAGE_NAME.matches(pkg) || reason.isBlank()) { skipped++; continue }
                val since = item!!.opt("sinceVersion").let { (it as? Number)?.toLong() }
                entries[pkg] = KnownDetector(pkg, reason, item.optString("source", ""), since)
            }
            return KnownDetectors(version, root.optString("updated", "").ifEmpty { null }, entries, skipped, null)
        }

        private fun failed(why: String) = KnownDetectors(FORMAT_VERSION, null, emptyMap(), 0, why)
    }
}
