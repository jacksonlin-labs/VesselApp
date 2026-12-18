/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import java.io.File

/**
 * A guest static receiver for system broadcasts (BOOT_COMPLETED, TIMEZONE_CHANGED,
 * MY_PACKAGE_REPLACED) for the broadcast-router test. The system never registered it, so it runs
 * only if Vessel routed the broadcast to it — waking the guest when it is not running. Each delivery
 * appends `<action>:<package>:<pid>:<process>` to `broadcasts.log` in the guest's own files dir;
 * it finishes asynchronously, exercising the pending result Vessel passes on.
 */
class GuestSystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                val line = "${intent.action}:${context.packageName}:${Process.myPid()}:${Application.getProcessName()}\n"
                File(context.filesDir, LOG).apply { parentFile?.mkdirs() }.appendText(line)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        const val LOG = "broadcasts.log"
    }
}
