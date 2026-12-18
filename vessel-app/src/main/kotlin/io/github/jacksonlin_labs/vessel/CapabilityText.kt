/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus

internal object CapabilityText {
    fun headline(status: CapabilityStatus) = when (status) {
        CapabilityStatus.SUPPORTED -> L.text("静态检查通过 · 可以尝试运行", "Static checks passed · Try running")
        CapabilityStatus.PARTIAL -> L.text("部分功能受限", "Some features limited")
        CapabilityStatus.REFUSED -> L.text("当前无法运行", "Cannot run here")
        CapabilityStatus.KNOWN_TO_DETECT -> L.text("可能检测到虚拟环境", "May detect the virtual environment")
    }
    /** The page title for a verdict, in the words of the add and detail screens. */
    fun title(status: CapabilityStatus, count: Int) = when (status) {
        CapabilityStatus.SUPPORTED -> L.text("可以使用", "Ready to use")
        CapabilityStatus.PARTIAL -> L.text("可以使用，$count 项功能受限", "Usable, $count ${if (count == 1) "feature" else "features"} limited")
        CapabilityStatus.REFUSED -> L.text("当前无法运行", "Can't run here")
        CapabilityStatus.KNOWN_TO_DETECT -> L.text("可能识别出副本环境", "May detect the instance environment")
    }
    /** The system feature a "will not work" limitation names, or null for any other line. */
    fun feature(line: String): String? = if ("will not work" !in line) null else when {
        "Input method" in line -> L.text("输入法", "Input method")
        "Accessibility" in line -> L.text("无障碍服务", "Accessibility service")
        "VPN" in line -> L.text("常驻 VPN", "Always-on VPN")
        "admin" in line -> L.text("设备管理", "Device admin")
        "Notification listener" in line -> L.text("通知读取服务", "Notification listener")
        "Autofill" in line -> L.text("自动填充", "Autofill")
        "Quick-settings" in line -> L.text("快捷设置磁贴", "Quick-settings tile")
        else -> L.text("桌面小组件", "Home-screen widgets")
    }
    /** One line for a list row: the unavailable features, else the first reason. */
    fun summary(lines: List<String>): String? = lines.mapNotNull(::feature).takeIf { it.isNotEmpty() }
        ?.let { L.text(it.joinToString("、") + "不可用", it.joinToString(", ") + " unavailable") } ?: lines.firstOrNull()?.let { details(listOf(it)) }
    fun details(lines: List<String>): String = lines.joinToString("\n") { line ->
        val zh = when {
            "REQUIRE_SECURE_ENV" in line -> "应用要求安全运行环境，Vessel 尊重该要求，无法加载。"
            "32-bit" in line -> "此应用只有 32 位代码，当前没有可用的 32 位运行支持。"
            "ABI" in line -> "安装包缺少适合此设备架构的代码。"
            "16 KB" in line -> "应用的原生库不满足此设备的 16 KB 页面对齐要求。"
            "App requires Android" in line -> "应用要求更高系统版本。" + line.filter { it.isDigit() || it == ' ' }
            "split APK" in line || "split APKs" in line -> "拆分安装包不完整。请选择完整的主包和拆分包，或从手机应用添加。"
            "will not work" in line -> "虚拟空间不支持此系统集成功能：" + when {
                "Input method" in line -> "输入法"
                "Accessibility" in line -> "无障碍服务"
                "VPN" in line -> "常驻 VPN"
                "admin" in line -> "设备管理"
                "Notification listener" in line -> "通知读取服务"
                "Autofill" in line -> "自动填充"
                "Quick-settings" in line -> "快捷设置磁贴"
                else -> "桌面组件"
            }
            "detect a virtual" in line -> "应用可能识别虚拟环境并拒绝运行或限制账号。Vessel 不隐藏自身。"
            "parse" in line -> "无法解析完整安装包。请重新选择来源。"
            else -> "运行环境或应用存在限制。请在故障诊断中查看技术检查结果。"
        }
        L.text(zh, line)
    }
}
