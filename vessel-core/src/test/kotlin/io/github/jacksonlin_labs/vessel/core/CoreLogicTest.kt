/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core

import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.core.identity.getOrAllocate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Framework-free foundations (docs/01 §2, §5), verifiable on the JVM without an emulator. */
class CoreLogicTest {

    @Test fun vuids_start_at_first_vuid_and_are_stable() {
        val alloc = VuidAllocator()
        val one = alloc.getOrAllocate("pkg:com.app.one")
        assertEquals(Vuid.FIRST_VUID, one.value)
        assertEquals(one, alloc.getOrAllocate("pkg:com.app.one"))
        assertEquals(Vuid.FIRST_VUID + 1, alloc.getOrAllocate("pkg:com.app.two").value)
    }

    @Test fun each_clone_of_a_package_gets_a_distinct_vuid() {
        val alloc = VuidAllocator()
        // Clone 0 keeps the base key, so a single-instance guest's vuid is unchanged.
        assertEquals(alloc.getOrAllocate("com.app", null), alloc.getOrAllocate("com.app", null, 0))
        val clone0 = alloc.getOrAllocate("com.app", null, 0)
        val clone1 = alloc.getOrAllocate("com.app", null, 1)
        assertNotEquals(clone0, clone1)
        // Each clone's vuid is stable.
        assertEquals(clone1, alloc.getOrAllocate("com.app", null, 1))
    }

    @Test fun shared_user_id_keys_one_vuid_for_the_group() {
        assertEquals("shared:grp", Vuid.key("com.app.one", "grp"))
        assertEquals("pkg:com.app.one", Vuid.key("com.app.one", null))
        assertEquals("pkg:com.app.one", Vuid.key("com.app.one", ""))
    }

    @Test fun allocator_restores_a_snapshot_and_continues_above_the_max() {
        val original = VuidAllocator().apply {
            getOrAllocate("pkg:a"); getOrAllocate("pkg:b")
        }
        val restored = VuidAllocator(original.snapshot())
        assertEquals(original.peek("pkg:a"), restored.peek("pkg:a"))
        assertEquals(Vuid.FIRST_VUID + 2, restored.getOrAllocate("pkg:c").value)
    }

    @Test fun venvironment_redirects_private_data_and_external_paths() {
        val env = VEnvironment(File("/host/vessel"))
        assertEquals(
            File("/host/vessel/data/user/0/com.x/files/a.db"),
            env.redirect("/data/data/com.x/files/a.db", userId = 0, pkg = "com.x"),
        )
        assertEquals(
            File("/host/vessel/external/3/com.x/cache"),
            env.redirect("/sdcard/Android/data/com.x/cache", userId = 3, pkg = "com.x"),
        )
        assertEquals(env.dataDir(0, "com.x"), env.redirect("/data/user/0/com.x", 0, "com.x"))
    }

    @Test fun venvironment_leaves_unrelated_paths_untouched() {
        val env = VEnvironment(File("/host/vessel"))
        assertNull(env.redirect("/system/lib/x.so", 0, "com.x"))
    }
}
