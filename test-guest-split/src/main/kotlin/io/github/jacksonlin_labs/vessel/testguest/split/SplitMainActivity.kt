/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest.split

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import java.io.File

/**
 * The split guest's launcher Activity. At `onResume` it reaches into its feature split twice — a
 * class that exists only in the feature's dex, and a string that exists only in the feature's
 * resources — and writes what it found to the marker file the launcher names:
 * `split:<pkg>:class=<value|missing>:res=<value|missing>:splits=<n>`. Both resolve only when the
 * engine gave the guest a class loader and resources over the base **and** its splits.
 */
class SplitMainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = getString(R.string.split_label) })
    }

    override fun onResume() {
        super.onResume()
        val marker = intent?.getStringExtra(EXTRA_MARKER) ?: return
        val fromClass = runCatching {
            Class.forName(FEATURE_PROBE, true, classLoader).getMethod("hello").invoke(null) as String
        }.getOrElse { "missing" }
        val fromRes = runCatching {
            // A feature module's resources sit in their own package (its namespace, id 0x80+) in the table.
            val id = resources.getIdentifier("feature_greeting", "string", FEATURE_NAMESPACE)
            if (id == 0) "missing" else getString(id)
        }.getOrElse { "missing" }
        val version = assets.open("data-version.txt").bufferedReader().use { it.readText().trim() }
        val account = File(filesDir, "split-account")
        if (!account.exists()) account.writeText(intent.getStringExtra("r05.seed") ?: "account-${java.util.UUID.randomUUID()}")
        val splits = applicationInfo.splitSourceDirs?.size ?: 0
        runCatching { File(marker).writeText("split:$packageName:class=$fromClass:res=$fromRes:splits=$splits:version=$version:account=${account.readText()}") }
            .onFailure { android.util.Log.e("VesselSplitGuest", "marker write failed", it) }
    }

    companion object {
        const val EXTRA_MARKER = "vessel.test.marker"
        const val FEATURE_NAMESPACE = "io.github.jacksonlin_labs.vessel.testguest.split.feature"
        const val FEATURE_PROBE = "$FEATURE_NAMESPACE.FeatureProbe"
    }
}
