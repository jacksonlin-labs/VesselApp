/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client

import io.github.jacksonlin_labs.vessel.client.activity.RedispatchGuard.InSpace
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The in-space rules a stashed intent must pass before re-dispatch (docs/02 §3, P2.2). */
class RedispatchGuardTest {

    @get:Rule val tmp = TemporaryFolder()

    private val host = "io.example.host"
    private val guest = "io.example.guest"

    private fun hostDir(): File = tmp.newFolder("host")

    private fun activity(
        componentPackage: String? = guest,
        componentClass: String? = "$guest.Main",
        infoPackage: String? = guest,
        infoName: String? = "$guest.Main",
        sourceDir: String?,
        hostDataDir: String,
    ) = InSpace.activity(componentPackage, componentClass, infoPackage, infoName, sourceDir, host, hostDataDir)

    @Test fun a_guest_component_whose_code_lives_in_the_space_is_admitted() {
        val root = hostDir()
        val apk = File(root, "files/vessel/app/$guest/base.apk")
        assertTrue(activity(sourceDir = apk.path, hostDataDir = root.path))
    }

    @Test fun code_outside_the_host_private_storage_is_refused() {
        val root = hostDir()
        assertFalse(activity(sourceDir = "/system/app/Other/Other.apk", hostDataDir = root.path))
        // `..` cannot climb out of the host dir.
        assertFalse(activity(sourceDir = File(root, "../elsewhere/base.apk").path, hostDataDir = root.path))
    }

    @Test fun an_intent_that_disagrees_with_the_restored_info_is_refused() {
        val root = hostDir()
        val apk = File(root, "app/base.apk").path
        assertFalse(activity(componentClass = "$guest.Other", sourceDir = apk, hostDataDir = root.path))
        assertFalse(activity(componentPackage = "io.example.victim", sourceDir = apk, hostDataDir = root.path))
        assertFalse(activity(componentPackage = null, componentClass = null, sourceDir = apk, hostDataDir = root.path))
    }

    @Test fun the_host_itself_is_never_a_redispatch_target() {
        val root = hostDir()
        val apk = File(root, "app/base.apk").path
        assertFalse(
            activity(componentPackage = host, componentClass = "$host.Secret", infoPackage = host, infoName = "$host.Secret", sourceDir = apk, hostDataDir = root.path),
        )
        assertFalse(InSpace.service(host, host))
        assertFalse(InSpace.service(null, host))
        assertTrue(InSpace.service(guest, host))
    }
}
