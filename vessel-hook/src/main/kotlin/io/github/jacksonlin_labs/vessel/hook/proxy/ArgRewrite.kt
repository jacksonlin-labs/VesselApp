/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.hook.proxy

/**
 * Helpers for rewriting a method-call argument array in place (docs/02 §2). Kept small and
 * exact — the engine's identity rewriting is a finite, well-understood set of substitutions,
 * not heuristic string munging.
 */
object ArgRewrite {

    /** Index of the first argument of [type], or -1. */
    fun firstIndexOfType(args: Array<Any?>, type: Class<*>): Int =
        args.indexOfFirst { it != null && type.isInstance(it) }

    /** Replace every string argument found as a key of [replacements] with its mapped value. Returns the count replaced. */
    fun replaceStrings(args: Array<Any?>, replacements: Map<String, String>): Int {
        var count = 0
        for (i in args.indices) {
            val v = args[i]
            if (v is String) {
                replacements[v]?.let { args[i] = it; count++ }
            }
        }
        return count
    }

    /** Set the first string argument (the usual caller-package slot) to [value]; returns true if one existed. */
    fun setFirstString(args: Array<Any?>, value: String): Boolean {
        val i = firstIndexOfType(args, String::class.java)
        if (i < 0) return false
        args[i] = value
        return true
    }
}
