/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle

/**
 * Shown in place of the system VPN consent screen when an app inside Vessel asks to run a VPN
 * (docs/10 §4.4, §12.6): Vessel never lets the system ask the user to grant a VPN to Vessel.
 * The app asked with `startActivityForResult`, so it gets `RESULT_CANCELED`, as when the user
 * declines natively. Copy follows docs/10 §1: no "proxy" wording.
 */
class NetworkNoticeActivity : Activity() {
    private var dialog: AlertDialog? = null

    override fun onDestroy() { dialog?.dismiss(); super.onDestroy() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        dialog = AlertDialog.Builder(this)
            .setTitle(L.text("无法开启 VPN", "VPN not available"))
            .setMessage(L.text(
                "Vessel 里的应用不能开启系统 VPN。\n\n如果要把这个应用用作网络隔离的出口，请在它的设置里关闭 VPN 模式（Clash Meta 中叫“Route System Traffic”），然后在 Vessel 的“网络隔离”设置里选择它。",
                "Apps inside Vessel can't turn on a system VPN.\n\nTo use this app as the network exit for network isolation, turn off its VPN mode in its own settings (in Clash Meta: “Route System Traffic”), then choose it in Vessel's Network isolation settings.",
            ))
            .setPositiveButton(L.text("知道了", "OK")) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
}
