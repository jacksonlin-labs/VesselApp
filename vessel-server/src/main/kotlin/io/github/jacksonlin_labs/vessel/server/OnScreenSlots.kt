/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log

/**
 * The `:pN` slots whose guest activities are on screen, which slot eviction must spare (docs/01 §8):
 * the top and base stub activity of every visible host task. Before API 32 a task's visibility is
 * not public, so every running task counts.
 */
internal class OnScreenSlots(private val context: Context) {

    fun current(): Set<Int> = runCatching {
        val tasks = context.getSystemService(ActivityManager::class.java)?.appTasks.orEmpty()
        tasks.mapNotNull { runCatching { it.taskInfo }.getOrNull() }
            .filter { if (Build.VERSION.SDK_INT >= 32) it.isVisible else it.isRunning }
            .flatMap { listOfNotNull(it.topActivity?.className, it.baseActivity?.className) }
            .mapNotNullTo(HashSet(), ::slotOfStubActivity)
    }.onFailure { Log.w(TAG, "visible tasks unavailable", it) }.getOrDefault(emptySet())

    companion object {
        private const val TAG = "VesselSlots"
        private val STUB = Regex("""^io\.github\.jacksonlin_labs\.vessel\.client\.activity\.stub\.Stub(?:Dialog)?Activity\${'$'}P(\d+)$""")

        /** The slot of a host stub activity class (`…stub.StubActivity$P3` → 3), or null for anything else. */
        fun slotOfStubActivity(className: String): Int? = STUB.matchEntire(className)?.groupValues?.get(1)?.toIntOrNull()
    }
}
