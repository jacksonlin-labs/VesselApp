/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service

import android.content.ComponentName
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.compat.mirror.IServiceConnectionMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.IServiceConnectionStubMirror
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap

/**
 * Reports a guest's own component in `onServiceConnected` (docs/02 §5). A guest's bind is made on a
 * host stub Service, so the system calls the connection back with the stub's `ComponentName`. The
 * connection a bind hands the system is a binder (`IServiceConnection`); a reflection proxy cannot
 * stand in for a binder across processes, so the engine passes a **binder-level forwarder**: a
 * `Binder` that receives the system's `connected(name, service, …)` transaction, replaces a stub
 * name with the guest component it stands for, and forwards the call to the guest's own connection.
 *
 * The bind call itself takes an `IServiceConnection` object; a dynamic proxy of that interface whose
 * `asBinder()` is the forwarder carries it. One forwarder per guest connection, so `unbindService`
 * names the same one the bind did.
 */
object ServiceConnections {

    private val forwarders = Collections.synchronizedMap(WeakHashMap<IBinder, Any>())

    /** Replace the `IServiceConnection` argument of a guest bind with its forwarding stand-in. */
    fun wrapBind(args: Array<Any?>) {
        val i = args.indexOfFirst { it != null && IServiceConnectionMirror.type.isInstance(it) }
        if (i < 0) return
        args[i] = standIn(args[i] as IInterface)
    }

    /** `unbindService(conn)`: the stand-in its bind used, if the bind was a guest's. */
    fun mapUnbind(args: Array<Any?>) {
        val i = args.indexOfFirst { it != null && IServiceConnectionMirror.type.isInstance(it) }
        if (i < 0) return
        forwarders[(args[i] as IInterface).asBinder()]?.let { args[i] = it }
    }

    private fun standIn(original: IInterface): Any = forwarders.getOrPut(original.asBinder()) {
        val forwarder = Forwarder(original.asBinder())
        Proxy.newProxyInstance(IServiceConnectionMirror.type.classLoader, arrayOf(IServiceConnectionMirror.type)) { self, method, a ->
            when (method.name) {
                "asBinder" -> forwarder
                "equals" -> a?.getOrNull(0) === self
                "hashCode" -> System.identityHashCode(forwarder)
                "toString" -> "VesselServiceConnection($original)"
                else -> null
            }
        }
    }

    /** Forwards the system's calls to [original], naming the guest component instead of its stub. */
    private class Forwarder(private val original: IBinder) : Binder(IServiceConnectionMirror.DESCRIPTOR) {
        private val connected: Int by lazy { IServiceConnectionStubMirror.transactionConnected.get() }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != connected) {
                val copy = Parcel.obtain()
                return try {
                    copy.appendFrom(data, 0, data.dataSize())
                    original.transact(code, copy, reply, flags)
                } finally {
                    copy.recycle()
                }
            }
            data.enforceInterface(IServiceConnectionMirror.DESCRIPTOR)
            val name = if (data.readInt() != 0) ComponentName.CREATOR.createFromParcel(data) else null
            // Only the leading name is rewritten; the arguments after it are copied as they came
            // (binders included) — API 37 added an `IBinderSession` between the binder and `dead`.
            val rest = data.dataPosition()
            val reported = name?.let(::guestName) ?: name
            val out = Parcel.obtain()
            try {
                out.writeInterfaceToken(IServiceConnectionMirror.DESCRIPTOR)
                if (reported != null) {
                    out.writeInt(1)
                    reported.writeToParcel(out, 0)
                } else {
                    out.writeInt(0)
                }
                out.appendFrom(data, rest, data.dataSize() - rest)
                original.transact(code, out, null, FLAG_ONEWAY)
            } finally {
                out.recycle()
            }
            return true
        }

        private fun guestName(name: ComponentName): ComponentName? =
            if (name.packageName == VesselCore.hostPackageName) VServiceManager.guestComponentForStub(name.className) else null
    }
}
