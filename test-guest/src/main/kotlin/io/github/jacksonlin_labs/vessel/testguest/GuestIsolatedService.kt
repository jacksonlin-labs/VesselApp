/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process

/** An isolated-service instance reporting its identity and reading binder-delivered fds (docs/10 §6). */
class GuestIsolatedService : Service() {
    override fun onBind(intent: Intent?): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                WHO -> {
                    reply?.writeInt(Process.myPid())
                    reply?.writeString(Application.getProcessName())
                    reply?.writeInt(if (Process.isIsolated()) 1 else 0)
                }
                READ_FDS -> {
                    val fds = data.createTypedArray(ParcelFileDescriptor.CREATOR).orEmpty().toMutableList()
                    try {
                        @Suppress("DEPRECATION")
                        val bundled = data.readBundle(ParcelFileDescriptor::class.java.classLoader)
                            ?.getParcelable<ParcelFileDescriptor>("pfd")
                        fds += requireNotNull(bundled) { "missing bundle pfd" }
                        val texts = fds.map { fd ->
                            ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader(Charsets.UTF_8).use { it.readText() }
                        }
                        reply?.writeString(texts.joinToString(","))
                    } finally {
                        fds.forEach { it.close() }
                    }
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
            return true
        }
    }

    companion object {
        const val WHO = IBinder.FIRST_CALL_TRANSACTION
        const val READ_FDS = IBinder.FIRST_CALL_TRANSACTION + 1
    }
}
