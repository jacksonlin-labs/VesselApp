/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

/** Explain the user's next decision, keeping the two spaces' capabilities distinct. */
internal object UsageTipContent {
    val screens = setOf("library", "add", "detail", "space", "spaceDetail", "notify", "diagnostics")
    fun forScreen(screen: String): List<UsageTip> = when (screen) {
        "library" -> listOf(
            tip("add", "add", "从这里添加一个应用", "Add an app here",
                "选一个手机上已有的应用，为另一个账号建一份副本。副本需要重新登录，不会带入原来的聊天记录。",
                "Choose an app on your phone to make a copy for another account. Sign in again in the copy; existing chats aren't copied."),
            tip("manage", "instance", "点按打开，长按管理", "Tap to open, hold to manage",
                "像手机桌面一样点按图标就能打开。长按可以查看详情；带公文包角标的是系统空间里的应用。",
                "Tap an icon to open it, just like your home screen. Touch and hold for details. A briefcase badge means the app is in the system space."),
            tip("settings", "settings", "需要帮助，来这里找", "Help is always here",
                "设置里可以管理系统空间、检查消息提醒。想再看这些提示，打开「重新查看浮窗引导」。",
                "Settings has system space management and message checks. Choose Replay tips to see these hints again."),
        )
        "add" -> listOf(
            tip("source", "source", "先选手机上已有的应用", "Start with an app on your phone",
                "在下方列表点选应用即可。只有已经下载了安装包文件时，才需要用这个入口；选择后会先检查，不会立即添加。",
                "Pick an app from the list below. Use this option if you already have a downloaded APK file. You can review the checks before adding it."),
            tip("placement", "placement", "不确定放哪里？先看推荐", "Not sure where? Start with the recommendation",
                "Vessel 空间可多开，权限由 Vessel 共用。系统空间由 Android 单独管理，通常更兼容，但要先设置。推荐不代表一定能用。",
                "Vessel space supports multiple copies sharing Vessel's permissions. System space is managed separately by Android and is usually more compatible, but needs setup. A recommendation isn't a guarantee."),
            tip("verdict", "verdict", "先看看哪些功能能用", "Check what will work first",
                "「可以添加」不代表所有功能都能用。若列出了登录、支付或消息限制，先确认能接受，再决定是否添加。",
                "Ready to add doesn't mean every feature works. Review any sign-in, payment or message limitations before deciding."),
            tip("update", "update", "更新会同步到同一应用的副本", "One update applies to every copy",
                "更新前会关闭该应用正在运行的副本，各自的账号和数据会保留。先保存正在编辑的内容，再继续。",
                "Running copies of this app close before updating. Each keeps its accounts and data. Save any work before continuing."),
        )
        "detail" -> listOf(tip("stop", "stop", "卡住时，可以先结束运行", "If it gets stuck, end its run",
            "「结束运行」只关闭这个副本，不会退出账号或清除数据。「重置副本」则会清空账号和数据，请按需要选择。",
            "End run closes this copy without clearing accounts or data. Reset instance clears both, so choose the action you need."))
        "space" -> listOf(tip("system", "page", "系统空间，就是另一份应用环境", "System space is a separate app environment",
            "Android 会把它显示为「工作资料」，不需要公司账号。它与手机原来的应用分开保存数据；暂停工作资料后，这里的应用和通知也会暂停。",
            "Android calls it a work profile; no company account is needed. Its app data is separate from your phone's original apps. Pausing the profile pauses its apps and notifications."))
        "spaceDetail" -> listOf(tip("system-detail", "page", "账号和通知，在这里单独管理", "Manage its accounts and notifications here",
            "这里的 Google 账号属于系统空间，和手机原来的账号分开。收不到消息时可打开「通知设置」；删除这个应用会一并删除它的数据。",
            "Google accounts here belong to system space, separate from your phone’s original accounts. Open notification settings if messages are missing. Removing this app also deletes its data."))
        "notify" -> listOf(tip("notifications", "page", "收不到消息？按顺序检查", "Missing messages? Check these in order",
            "先看通知是否允许，再看后台运行和电池限制。这些检查针对 Vessel 空间；系统空间的通知要到对应应用的系统设置里检查。",
            "Check notifications first, then background activity and battery limits. These checks cover Vessel space. For system space, check that app's Android notification settings."))
        "diagnostics" -> listOf(tip("diagnostics", "page", "把问题说清楚，更容易解决", "A report makes troubleshooting easier",
            "先生成诊断并预览内容，再决定是否保存并附在反馈中。报告不会自动上传，也不包含账号或聊天内容。",
            "Preview a diagnostic report, then decide whether to save and attach it to your feedback. It isn't uploaded automatically and contains no accounts or chats."))
        else -> emptyList()
    }
    private fun tip(id: String, target: String, zhTitle: String, enTitle: String, zh: String, en: String) =
        UsageTip(id, target, L.text(zhTitle, enTitle), L.text(zh, en))
}
