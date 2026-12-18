/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class NotificationIdsTest {
    @Test fun identities_survive_restart_and_do_not_alias_other_instances_or_extreme_ids() {
        val dir = Files.createTempDirectory("notification-ids").toFile()
        try {
            val file = dir.resolve("ids.tsv")
            val ids = NotificationIds(file)
            val inputs = listOf(10000 to 0, 10001 to 0, 10000 to -1, 10000 to Int.MIN_VALUE, 10000 to Int.MAX_VALUE)
            val allocated = inputs.map { ids.global(it.first, it.second) }
            assertEquals(inputs.size, allocated.distinct().size)
            assertTrue(allocated.all { it < -1_000_000 })
            val restarted = NotificationIds(file)
            inputs.zip(allocated).forEach { (key, global) ->
                assertEquals(global, restarted.global(key.first, key.second))
                assertEquals(key.second, restarted.local(key.first, global))
                assertNull(restarted.local(99999, global))
            }
            assertTrue(restarted.global(10002, 0) < allocated.min())
        } finally { dir.deleteRecursively() }
    }
}
