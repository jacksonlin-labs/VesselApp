/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

/**
 * When each instance last asked for a system VPN and was refused (docs/10 §12.6). An exit app in
 * VPN mode gives up on such a refusal without ever starting its engine (Clash Meta's `START_CLASH`
 * only shows a toast), so the "exit not ready" notice names VPN mode as the reason when the exit
 * was refused within [WINDOW_MS]: about one launch and the relay's wait for it. Framework-free.
 */
class ExitVpnRefusals(private val clock: () -> Long) {
    private val refusedAt = HashMap<Int, Long>()

    @Synchronized fun refused(vuid: Int) { refusedAt[vuid] = clock() }

    @Synchronized fun recently(vuid: Int): Boolean = refusedAt[vuid]?.let { clock() - it in 0..WINDOW_MS } == true

    @Synchronized fun forget(vuid: Int) { refusedAt.remove(vuid) }

    companion object {
        const val WINDOW_MS = 60_000L
    }
}
