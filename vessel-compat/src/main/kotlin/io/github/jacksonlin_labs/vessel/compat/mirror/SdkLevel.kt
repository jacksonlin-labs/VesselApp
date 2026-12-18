/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

/**
 * The API level the handles range-check against. Defaults to the device's
 * `Build.VERSION.SDK_INT`, read lazily so this class initializes on a plain JVM (unit
 * tests) without touching the Android stub. Tests set a fixed level via [override].
 */
object SdkLevel {
    @Volatile
    private var provider: () -> Int = {
        // Reflective read so the reference to android.os.Build is not linked on the JVM.
        Class.forName("android.os.Build\$VERSION").getField("SDK_INT").getInt(null)
    }

    @Volatile
    private var cached: Int = -1

    val current: Int
        get() {
            val c = cached
            if (c >= 0) return c
            return provider().also { cached = it }
        }

    /** Pin the level (host JVM tests). */
    fun override(sdkInt: Int) {
        provider = { sdkInt }
        cached = sdkInt
    }
}
