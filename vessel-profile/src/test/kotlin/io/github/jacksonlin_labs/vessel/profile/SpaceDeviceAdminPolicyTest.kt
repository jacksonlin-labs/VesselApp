/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The profile owner's device-admin policy list is a promise to the user (docs/09 §4.2, §11): empty from
 * API 34, and on API 31-33 nothing but wipe-data, which those platforms demand for "Delete space"
 * (S08W: wipeData() failed with "No active admin ... MASTER_CLEAR" on API 33 without it).
 */
class SpaceDeviceAdminPolicyTest {

    private fun policies(dir: String): List<String> {
        val text = File("src/main/res/$dir/space_device_admin.xml").readText().replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        val body = Regex("""<uses-policies>(.*?)</uses-policies>""", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1).orEmpty()
        return Regex("""<([a-z-]+)\s*/>""").findAll(body).map { it.groupValues[1] }.toList()
    }

    @Test fun from_api_34_the_list_is_empty() = assertEquals(emptyList<String>(), policies("xml-v34"))

    @Test fun before_api_34_only_wipe_data_is_declared() = assertEquals(listOf("wipe-data"), policies("xml"))
}
