/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.net.Uri

internal object InstanceShortcuts {
    fun id(vuid: Int) = "vessel.instance.$vuid"
    fun intent(context: Context, vuid: Int) = Intent(context, ShortcutActivity::class.java)
        .setAction(Intent.ACTION_VIEW).setData(Uri.parse("vessel-instance://open/$vuid"))
    fun vuid(intent: Intent): Int? = intent.data?.takeIf {
        intent.action == Intent.ACTION_VIEW && it.scheme == "vessel-instance" && it.host == "open" &&
            it.pathSegments.size == 1 && it.query == null && it.fragment == null
    }?.lastPathSegment?.toIntOrNull()?.takeIf { it >= 10000 }
    private fun info(context: Context, guest: GuestLibrary.Guest): ShortcutInfo {
        val bitmap = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        guest.icon?.constantState?.newDrawable()?.mutate()?.apply { setBounds(8, 8, 128, 128); draw(canvas) }
        // The instance number in the same blue (1) / orange (2) badge as the library grid, ringed in white.
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawCircle(112f, 112f, 34f, paint)
        paint.color = ProductUi.shortcutBadge(guest.badge)
        canvas.drawCircle(112f, 112f, 30f, paint)
        paint.color = Color.WHITE; paint.textSize = 36f; paint.textAlign = Paint.Align.CENTER
        canvas.drawText(guest.badge.toString(), 112f, 125f, paint)
        val label = guest.displayName.ifBlank { guest.label.toString() } + " · ${guest.badge}"
        return ShortcutInfo.Builder(context, id(guest.vuid.value)).setShortLabel(label).setLongLabel(label)
            .setIcon(Icon.createWithBitmap(bitmap)).setIntent(intent(context, guest.vuid.value)).build()
    }
    fun request(context: Context, guest: GuestLibrary.Guest): String {
        check(!guest.pendingDeletion && guest.maintenance == null) { L.text("请先完成副本的维护操作", "Complete instance maintenance first") }
        val manager = context.getSystemService(ShortcutManager::class.java)
        if (!manager.isRequestPinShortcutSupported) return L.text("当前桌面不支持添加快捷方式。可以从 Vessel 应用库打开。", "This launcher does not support pinned shortcuts. Open the instance from Vessel's library.")
        if (manager.pinnedShortcuts.any { it.id == id(guest.vuid.value) }) {
            manager.updateShortcuts(listOf(info(context, guest)))
            return L.text("桌面已固定过这个副本的快捷方式。", "A shortcut for this instance is already pinned.")
        }
        return if (manager.requestPinShortcut(info(context, guest), null)) L.text("已请求添加，请在桌面的确认窗口中完成。", "Shortcut requested. Complete the launcher confirmation.") else L.text("桌面暂时未接受请求，请稍后重试。", "The launcher did not accept the request. Try again later.")
    }
    fun sync(context: Context, guests: List<GuestLibrary.Guest>) {
        val manager = context.getSystemService(ShortcutManager::class.java)
        val pinned = manager.pinnedShortcuts.map { it.id }.toSet()
        val active = guests.filter { !it.pendingDeletion }
        val stale = pinned.filter { it.startsWith("vessel.instance.") && active.none { g -> id(g.vuid.value) == it } }
        if (stale.isNotEmpty()) manager.disableShortcuts(stale, L.text("这个副本已移除", "This instance was removed"))
        val updates = active.filter { id(it.vuid.value) in pinned }.map { info(context, it) }
        if (updates.isNotEmpty()) manager.updateShortcuts(updates)
    }
}
