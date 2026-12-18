/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** AOSP Libcore's supported internal Os replacement seam; reflection stays in compat. */
@MirrorClass("libcore.io.Libcore")
object LibcoreMirror : Mirror() {
    private val os = staticField<Any>("os")
    private val cas = staticMethod("compareAndSetOs", cls("libcore.io.Os"), cls("libcore.io.Os"))

    fun redirectPaths(redirect: (String) -> String) {
        val original = checkNotNull(os.get())
        val iface = cls("libcore.io.Os")
        val paths = mapOf(
            "access" to intArrayOf(0), "chmod" to intArrayOf(0), "chown" to intArrayOf(0),
            "lchown" to intArrayOf(0), "mkdir" to intArrayOf(0), "mkfifo" to intArrayOf(0),
            "open" to intArrayOf(0), "remove" to intArrayOf(0), "unlink" to intArrayOf(0),
            "stat" to intArrayOf(0), "lstat" to intArrayOf(0), "statvfs" to intArrayOf(0),
            "readlink" to intArrayOf(0), "realpath" to intArrayOf(0),
            "rename" to intArrayOf(0, 1), "link" to intArrayOf(0, 1), "symlink" to intArrayOf(0, 1),
            "getxattr" to intArrayOf(0), "setxattr" to intArrayOf(0), "removexattr" to intArrayOf(0),
            "listxattr" to intArrayOf(0),
        )
        val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
            val routed = args?.copyOf()
            paths[method.name]?.forEach { index ->
                (routed?.getOrNull(index) as? String)?.let { path ->
                    // In symlink(), a relative target belongs to the link's parent directory.
                    if (path.startsWith('/')) routed[index] = redirect(path)
                }
            }
            try { method.invoke(original, *(routed ?: emptyArray())) }
            catch (failure: InvocationTargetException) { throw failure.targetException }
        }
        check(cas.invoke(null, original, proxy) == true) { "Os changed while installing file routing" }
    }
}
