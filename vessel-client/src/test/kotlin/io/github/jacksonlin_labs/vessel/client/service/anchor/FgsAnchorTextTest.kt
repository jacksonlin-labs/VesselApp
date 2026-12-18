/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service.anchor

import org.junit.Assert.assertEquals
import org.junit.Test

class FgsAnchorTextTest {
    @Test fun chinese_notification_text() {
        assertEquals("Vessel 里运行的应用", AnchorText.channel(false))
        assertEquals("Vessel 正在保持应用运行", AnchorText.title(false))
        assertEquals("1 个应用进程正在后台工作", AnchorText.text(false, 1))
        assertEquals("3 个应用进程正在后台工作", AnchorText.text(false, 3))
    }

    @Test fun english_notification_text_and_plural() {
        assertEquals("Apps running in Vessel", AnchorText.channel(true))
        assertEquals("Vessel is keeping apps running", AnchorText.title(true))
        assertEquals("1 app process doing background work", AnchorText.text(true, 1))
        assertEquals("3 app processes doing background work", AnchorText.text(true, 3))
    }
}
