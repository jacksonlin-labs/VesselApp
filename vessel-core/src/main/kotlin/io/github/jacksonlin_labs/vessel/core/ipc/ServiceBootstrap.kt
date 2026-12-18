/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc

import android.content.Context
import android.net.Uri
import android.os.IBinder

/**
 * Client-side counterpart to [BinderProvider] (docs/01 §4). Obtains the [IServiceFetcher]
 * bootstrap binder via `ContentProvider.call`, then resolves each V-service by name. A
 * retry/backoff wraps the race where the server provider is not yet up, and binders surviving
 * a server restart are recovered by re-calling the provider.
 */
class ServiceBootstrap(
    private val context: Context,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val backoffMillis: Long = DEFAULT_BACKOFF_MILLIS,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    @Volatile
    private var cached: IServiceFetcher? = null

    /**
     * Held while [cached] is: a provider connection makes the system rank `:core` at least as
     * important as each process using it. A one-off `call` leaves no such link, so after Home
     * `:core` was cached and frozen on its own, and the next synchronous call from the reopened
     * library made the system kill it ("Sync transaction while frozen", seen on the Android 17
     * preview). Unstable, so a `:core` death does not take this process with it.
     */
    private var holder: android.content.ContentProviderClient? = null

    /** The fetcher, connecting (with retry) on first use or after the server died. */
    fun fetcher(): IServiceFetcher {
        cached?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        synchronized(this) {
            cached?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
            return connect().also { cached = it }
        }
    }

    /** Drop the cached fetcher (its server died before the death notice arrived); the next call reconnects. */
    fun reset() {
        synchronized(this) {
            cached = null
            holder?.close()
            holder = null
        }
    }

    /** Resolve one V-service binder by name, or null if not registered yet. */
    fun service(name: String): IBinder? = fetcher().getService(name)

    private fun connect(): IServiceFetcher {
        val uri = Uri.parse("content://" + BinderProvider.authority(context.packageName))
        var lastError: Throwable? = null
        repeat(maxAttempts) { attempt ->
            try {
                val result = context.contentResolver.call(uri, BinderProvider.METHOD_GET_FETCHER, null, null)
                val binder = result?.getBinder(BinderProvider.KEY_FETCHER)
                if (binder != null) {
                    holder?.close()
                    holder = runCatching { context.contentResolver.acquireUnstableContentProviderClient(uri) }.getOrNull()
                    return IServiceFetcher.Stub.asInterface(binder)
                }
            } catch (t: Throwable) {
                lastError = t
            }
            if (attempt < maxAttempts - 1) sleeper(backoffMillis)
        }
        throw IllegalStateException("Vessel server binder unavailable after $maxAttempts attempts", lastError)
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 5
        const val DEFAULT_BACKOFF_MILLIS = 50L
    }
}
