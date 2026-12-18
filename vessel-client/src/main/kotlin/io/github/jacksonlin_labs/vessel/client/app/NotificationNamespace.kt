/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

/**
 * Namespaces a guest's notification tag per clone (docs/02 §9). Because all guests post under the
 * host package (identity rewrite), two clones posting the same `(tag, id)` would collide in the
 * host's notification set and overwrite each other. Prefixing the tag with a per-clone key keeps
 * each clone's notifications distinct. Framework-free, so it is unit-tested on the JVM.
 */
object NotificationNamespace {

    private const val PREFIX = "vessel."

    /** The per-clone tag for [cloneKey]; [tag] may be null (the guest posted by id only). */
    fun tag(cloneKey: String, tag: String?): String = "$PREFIX$cloneKey:${tag ?: ""}"
}
