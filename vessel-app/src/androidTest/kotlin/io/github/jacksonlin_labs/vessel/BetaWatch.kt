/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

/**
 * Marks the beta-watch subset (docs/05 §6, P2.5): what the scheduled job re-runs on each new Android
 * preview image — every mirror resolves and the bypass reaches blocked members (the porting
 * runbook's early warning, docs/03 §7), a guest reaches first frame, and the corpus subset. Selected
 * with `-e annotation io.github.jacksonlin_labs.vessel.BetaWatch` (an annotation rather than a Suite
 * class, so the normal full run does not execute these twice).
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class BetaWatch
