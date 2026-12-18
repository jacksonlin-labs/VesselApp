/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import io.github.jacksonlin_labs.vessel.compat.mirror.InstanceFieldHandle
import io.github.jacksonlin_labs.vessel.compat.mirror.SdkLevel
import io.github.jacksonlin_labs.vessel.compat.mirror.SingletonMirror
import io.github.jacksonlin_labs.vessel.compat.mirror.StaticFieldHandle
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * The binder-proxy registry (docs/02 §2): the one place that replaces the framework's process-wide
 * system-service client singletons with Vessel proxies. Each entry is SDK-gated, so a single build
 * installs the right set across API 31–37 and light-up is data-driven — the pattern that keeps the
 * per-version cost localized ([03 §7](03-android-compatibility.md)).
 *
 * [install] is safe to call repeatedly from more than one bootstrap point: each [ServiceHook] is
 * installed once (and re-asserted only if the framework has since replaced the client in its seam),
 * and a hook whose seam is not yet resolvable (its singleton not created) is retried on the next call. The per-service rewrite logic lives in each hook's handler,
 * not here; the registry owns only the roster, the SDK gate, and the install mechanics.
 */
object HookRegistry {

    private val lock = Any()
    private var roster: List<ServiceHook> = emptyList()

    /** Set the roster once (the first non-empty call wins); ignored thereafter. */
    fun configure(hooks: List<ServiceHook>) = synchronized(lock) {
        if (roster.isEmpty()) roster = hooks
    }

    /** Install every SDK-applicable hook not yet installed; retries ones whose seam was not ready. */
    fun install(sdkInt: Int = SdkLevel.current) = synchronized(lock) {
        for (hook in roster) {
            if (sdkInt in hook.sinceSdk..hook.untilSdk) hook.install()
        }
    }

    /** The names of the installed hooks (diagnostics, and the detection-honesty self-test). */
    fun installedNames(): List<String> = synchronized(lock) { roster.filter { it.installed }.map { it.name } }

    /** Whether the named hook is installed (diagnostics/tests). */
    fun isInstalled(name: String): Boolean = synchronized(lock) {
        roster.firstOrNull { it.name == name }?.installed == true
    }
}

/**
 * One system-service client singleton the engine proxies, identified by the name clients resolve
 * it as (`"package"`, `"activity"`, …). [seam] says where the live client is; [handlerFactory]
 * builds the dispatching [InvocationHandler] from the real client (so uncovered methods pass
 * through). Installed once, re-asserted if the seam's client changes; [install] returns false until
 * the seam is resolvable.
 */
class ServiceHook(
    val name: String,
    private val seam: ClientSeam,
    val sinceSdk: Int = 1,
    val untilSdk: Int = Int.MAX_VALUE,
    private val handlerFactory: (real: Any) -> InvocationHandler,
) {
    @Volatile
    var installed: Boolean = false
        private set

    @Volatile
    private var proxy: Any? = null

    /**
     * Install the proxy, or — if already installed — re-assert it when the framework has since put
     * a fresh client back into the seam (e.g. a fast-path cache filled after our install, docs/02
     * §2). The re-assert wraps the *new* real client, so nothing the framework set is lost.
     */
    fun install(): Boolean {
        val real = seam.current() ?: return installed // singleton not created yet; retry later
        if (installed && real === proxy) return true
        val p = Proxy.newProxyInstance(
            real.javaClass.classLoader,
            real.javaClass.interfaces,
            handlerFactory(real),
        )
        seam.replace(p)
        proxy = p
        installed = true
        return true
    }
}

/**
 * Where a system-service client singleton lives and how to read/replace it. The two shapes the
 * framework uses today: a client held directly in a static field, and a client held inside an
 * `android.util.Singleton` static field (reached by forcing `get()` then swapping `mInstance`).
 * Android 12+ adds a third: a `Singleton` with a fast-path cache beside `mInstance` ([CachedSingleton]).
 */
interface ClientSeam {
    fun current(): Any?
    fun replace(proxy: Any)

    /**
     * A client in a static field, e.g. `ActivityThread.sPackageManager`. [create], when given, is the
     * framework's own lazy getter: a field still null is forced through it, so the hook installs
     * before guest code first creates the client (and caches the real one somewhere we can't reach).
     */
    class StaticField(
        private val handle: StaticFieldHandle<Any>,
        private val create: (() -> Any?)? = null,
    ) : ClientSeam {
        override fun current(): Any? = handle.get() ?: create?.invoke()?.let { handle.get() }
        override fun replace(proxy: Any) = handle.set(proxy)
    }

    /** A client inside an `android.util.Singleton` static field, e.g. `IActivityManagerSingleton`. */
    class Singleton(private val holder: StaticFieldHandle<Any>) : ClientSeam {
        override fun current(): Any? = holder.get()?.let(SingletonMirror::get)
        override fun replace(proxy: Any) {
            val singleton = holder.get() ?: return
            SingletonMirror.mInstance.set(singleton, proxy)
        }
    }

    /**
     * A `Singleton` subclass with an extra fast-path cache field (Android 12+, docs/02 §2), e.g.
     * `ActivityClient.INTERFACE_SINGLETON.mKnownInstance`: the framework reads the cache first and
     * falls back to `get()`, so the live client is the cache when set, and both are replaced.
     */
    class CachedSingleton(
        private val holder: StaticFieldHandle<Any>,
        private val cache: InstanceFieldHandle<Any>,
    ) : ClientSeam {
        override fun current(): Any? {
            val singleton = holder.get() ?: return null
            return cache.get(singleton) ?: SingletonMirror.get(singleton)
        }

        override fun replace(proxy: Any) {
            val singleton = holder.get() ?: return
            SingletonMirror.mInstance.set(singleton, proxy)
            cache.set(singleton, proxy)
        }
    }
}
