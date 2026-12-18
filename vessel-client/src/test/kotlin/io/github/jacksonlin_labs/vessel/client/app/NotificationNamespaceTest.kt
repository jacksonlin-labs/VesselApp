/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Per-clone notification tag namespacing (docs/02 §9), on the JVM. */
class NotificationNamespaceTest {

    @Test fun two_clones_get_distinct_tags_even_for_the_same_or_null_tag() {
        // Same guest tag, different clones → distinct namespaced tags (no collision under the host).
        assertNotEquals(
            NotificationNamespace.tag("u0", "progress"),
            NotificationNamespace.tag("u1", "progress"),
        )
        // Null guest tag (posted by id only) still becomes a distinct per-clone tag.
        assertNotEquals(NotificationNamespace.tag("u0", null), NotificationNamespace.tag("u1", null))
    }

    @Test fun the_same_clone_and_tag_is_stable() {
        assertEquals(NotificationNamespace.tag("u0", "x"), NotificationNamespace.tag("u0", "x"))
    }
}
