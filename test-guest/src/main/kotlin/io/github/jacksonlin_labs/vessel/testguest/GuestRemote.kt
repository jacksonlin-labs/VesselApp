/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Activity
import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.io.File

/**
 * A guest Service declared in its own process (`android:process=":remote"`), for the multi-process
 * test (docs/01 §2): its binder answers transaction [WHO] with the pid and the process name the
 * guest sees (`Application.getProcessName()`), so the binding side can prove the Service ran in a
 * different process and named as the guest declared it.
 */
class GuestRemoteService : Service() {
    override fun onBind(intent: Intent?): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != WHO) return super.onTransact(code, data, reply, flags)
            reply?.writeInt(Process.myPid())
            reply?.writeString(Application.getProcessName())
            return true
        }
    }

    companion object {
        const val WHO = IBinder.FIRST_CALL_TRANSACTION
    }
}

/** A guest Activity declared in its own process (`:remote2`); writes `remote-activity|<pkg>|<pid>|<process>` to its marker. */
class GuestRemoteActivity : Activity() {
    override fun onResume() {
        super.onResume()
        intent?.getStringExtra(GuestMainActivity.EXTRA_MARKER)?.let { m ->
            runCatching { File(m).writeText("remote-activity|$packageName|${Process.myPid()}|${Application.getProcessName()}") }
        }
    }
}
