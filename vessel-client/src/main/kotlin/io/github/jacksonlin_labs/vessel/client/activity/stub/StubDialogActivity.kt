/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity.stub

import android.app.Activity

/**
 * Translucent/dialog stub `Activity` host (docs/02 §3): the dialog-themed flavour used when
 * the guest Activity's theme is translucent, so the stub does not paint an opaque background
 * over whatever is behind it. One subclass per `:pN` slot, declared with a translucent theme
 * in the manifest. Empty until the launch path is wired.
 */
open class StubDialogActivity : Activity() {
    class P0 : StubDialogActivity()
    class P1 : StubDialogActivity()
    class P2 : StubDialogActivity()
    class P3 : StubDialogActivity()
    class P4 : StubDialogActivity()
    class P5 : StubDialogActivity()
    class P6 : StubDialogActivity()
    class P7 : StubDialogActivity()
}
