/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * The system space's event trace (docs/09 §13, stage-A evidence): one line per callback or
 * operation, to logcat (tag [TAG], both users) and to the side's own `files/space-trace.log`.
 * Wall-clock and elapsed-realtime times let the two sides' sequences be merged. Never carries
 * account names or app data — only codes, package names Vessel itself handled, and exception classes.
 */
object SpaceTrace {
    const val TAG = "VesselSpace"
    private const val FILE = "space-trace.log"
    private const val MAX_BYTES = 256 * 1024

    fun event(context: Context?, name: String, detail: String = "") {
        val line = "${System.currentTimeMillis()} ${SystemClock.elapsedRealtime()} ${Process.myUserHandle()} $name $detail".trimEnd()
        Log.i(TAG, line)
        val dir = context?.filesDir ?: return
        runCatching {
            val file = File(dir, FILE)
            if (file.length() > MAX_BYTES) file.delete()
            file.appendText(line + "\n")
        }
    }

    /** A failure as its class name only: system messages can carry paths or account details. */
    fun failure(error: Throwable): String = "error:${error.javaClass.simpleName}"
}
