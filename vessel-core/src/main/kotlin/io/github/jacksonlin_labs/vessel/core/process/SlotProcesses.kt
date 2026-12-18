/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.process

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock

/**
 * The host's `:pN` processes, as the OS sees them (same UID, so Vessel may end them). When the slot
 * table grants a slot afresh, any process still alive there belongs to someone else — an evicted
 * guest, one left from an earlier session — and must die before the new guest is placed in it, or
 * the new guest lands in a process still bound to the old one (docs/01 §8).
 */
object SlotProcesses {

    /** Kill the host's `:p<slot>` process, if any, and wait briefly for it to be gone. Never kills the caller. */
    fun kill(context: Context, slot: Int): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        val name = "${context.packageName}:p$slot"
        val processes = am.runningAppProcesses ?: return false
        if (processes.any { it.processName == name && it.pid == Process.myPid() }) return false
        val deadline = SystemClock.uptimeMillis() + 3_000L
        do {
            val current = am.runningAppProcesses ?: return false
            val targets = current.filter { it.processName == name && it.uid == Process.myUid() }
            if (targets.isEmpty()) return true
            targets.forEach { Process.killProcess(it.pid) }
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        return am.runningAppProcesses?.none { it.processName == name } == true
    }
}
