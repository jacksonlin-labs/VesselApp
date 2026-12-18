/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream

/** Main-thread driver retained across single-top Activity launches for isolated-instance tests. */
object IsolatedDriver {
    private val connections = mutableMapOf<String, ServiceConnection>()

    fun bind(activity: Activity, name: String, marker: String) {
        val conn = object : ServiceConnection {
            override fun onServiceConnected(component: ComponentName?, service: IBinder?) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                val fds = mutableListOf<ParcelFileDescriptor>()
                try {
                    val binder = requireNotNull(service)
                    check(binder.transact(GuestIsolatedService.WHO, data, reply, 0)) { "WHO rejected" }
                    val pid = reply.readInt()
                    val process = reply.readString()
                    val isolated = reply.readInt()
                    data.setDataSize(0)
                    data.setDataPosition(0)
                    reply.setDataSize(0)
                    reply.setDataPosition(0)
                    fds += pipe("fd-$name-0")
                    fds += pipe("fd-$name-1")
                    fds += pipe("bundle-$name")
                    data.writeTypedArray(arrayOf(fds[0], fds[1]), 0)
                    data.writeBundle(Bundle().apply { putParcelable("pfd", fds[2]) })
                    check(binder.transact(GuestIsolatedService.READ_FDS, data, reply, 0)) { "READ_FDS rejected" }
                    append(marker, "connected|$name|$pid|$process|$isolated|${reply.readString()}")
                } catch (e: Exception) {
                    error(marker, name, e)
                } finally {
                    fds.forEach { it.close() }
                    data.recycle()
                    reply.recycle()
                }
            }

            override fun onServiceDisconnected(component: ComponentName?) = append(marker, "disconnected|$name")
            override fun onBindingDied(component: ComponentName?) = append(marker, "died|$name")
        }
        try {
            check(name !in connections) { "already bound: $name" }
            connections[name] = conn
            val bound = activity.bindIsolatedService(
                Intent(activity, GuestIsolatedService::class.java), Context.BIND_AUTO_CREATE,
                name, activity.mainExecutor, conn,
            )
            append(marker, "bindResult|$name|$bound")
        } catch (e: Exception) {
            error(marker, name, e)
        }
    }

    fun unbind(activity: Activity, name: String, marker: String) {
        try {
            connections.remove(name)?.let { activity.unbindService(it) }
            append(marker, "unbound|$name")
        } catch (e: Exception) {
            error(marker, name, e)
        }
    }

    private fun pipe(text: String): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            return read
        } catch (e: Exception) {
            read.close()
            throw e
        }
    }

    private fun error(marker: String, name: String, e: Exception) =
        append(marker, "error|$name|${(e.message ?: e.javaClass.simpleName).replace('|', '/').replace('\n', ' ').replace('\r', ' ')}")

    @Synchronized
    private fun append(marker: String, line: String) {
        FileOutputStream(File(marker), true).bufferedWriter(Charsets.UTF_8).use {
            it.write(line)
            it.newLine()
            it.flush()
        }
    }
}
