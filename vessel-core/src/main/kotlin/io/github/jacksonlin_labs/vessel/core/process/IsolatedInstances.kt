/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.process

/**
 * Process identities for instances of a guest's isolated Services (docs/10 §6, §13).
 *
 * `bindIsolatedService`/`bindServiceInstance` with an instance name gives each instance a process
 * of its own — natively a fresh isolated process, all named as the Service's declared
 * `android:process`. Vessel runs the instance in an ordinary `:pN` slot instead, so the slot table
 * needs one key per instance, while the guest must still see the declared name. The key is
 * `<declared process>#<instance name>`: a declared process name never contains `#` (the manifest
 * allows only Java-name characters and `:`), so the first `#` always splits it.
 *
 * Framework-free; JVM-tested.
 */
object IsolatedInstances {

    private const val SEPARATOR = '#'

    /** The slot-table key of instance [instanceName] of a Service declared in [declaredProcess]. */
    fun key(declaredProcess: String, instanceName: String): String = "$declaredProcess$SEPARATOR$instanceName"

    /** True if [processKey] names an isolated Service instance rather than a declared process. */
    fun isInstance(processKey: String): Boolean = SEPARATOR in processKey

    /** The process name the guest sees for [processKey]: the declared one. */
    fun declaredProcess(processKey: String): String = processKey.substringBefore(SEPARATOR)
}
