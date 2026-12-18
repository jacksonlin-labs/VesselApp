/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import io.github.jacksonlin_labs.vessel.pm.install.ElfAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ELF load-segment alignment, the fact the 16 KB-page gate decides on (docs/03 §5, P2.4). */
class ElfAlignmentTest {

    @Test fun reads_the_smallest_pt_load_alignment_of_an_elf64() {
        val elf = TestElf.build(is64 = true, loadAligns = listOf(0x4000, 0x1000))
        assertEquals(0x1000L, ElfAlignment.minLoadAlignment(elf))
        assertFalse(ElfAlignment.is16kAligned(elf))
    }

    @Test fun a_16k_aligned_elf64_passes() {
        assertTrue(ElfAlignment.is16kAligned(TestElf.build(is64 = true, loadAligns = listOf(0x4000, 0x4000))))
        assertTrue(ElfAlignment.is16kAligned(TestElf.build(is64 = true, loadAligns = listOf(0x10000))))
    }

    @Test fun elf32_and_big_endian_are_read_too() {
        assertEquals(0x1000L, ElfAlignment.minLoadAlignment(TestElf.build(is64 = false, loadAligns = listOf(0x1000))))
        assertEquals(0x4000L, ElfAlignment.minLoadAlignment(TestElf.build(is64 = true, loadAligns = listOf(0x4000), bigEndian = true)))
    }

    @Test fun non_load_segments_are_ignored() {
        val elf = TestElf.build(is64 = true, loadAligns = listOf(0x4000), extraNonLoad = 1)
        assertEquals(0x4000L, ElfAlignment.minLoadAlignment(elf))
    }

    @Test fun garbage_is_not_an_elf() {
        assertNull(ElfAlignment.minLoadAlignment(ByteArray(128)))
        assertFalse(ElfAlignment.is16kAligned("not an elf".toByteArray()))
    }
}
