/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

/**
 * Every user-visible system-space text, Chinese and English (docs/09 §2, §10; design §3–§4). Keyed,
 * so result codes ([SpaceProtocol.messageKey]) and placement reasons resolve to text, and so one
 * JVM test reviews the whole set: both languages present, the forbidden technical terms absent, and
 * the system's "work profile" name only where the user is told that is what Android calls it.
 *
 * Nouns: 「Vessel 空间 / 系统空间 / 副本」, "Vessel space / system space / instance". `{0}`, `{1}` are
 * filled by [format]; app names and user input are passed in, never translated.
 */
object SpaceStrings {

    /** Keys whose text may name the system's own term (工作资料 / work profile). */
    val SYSTEM_TERM_KEYS = setOf("work_profile_note", "setup_2_body", "faq_network", "about_work_profile", "unavailable_existing_profile")

    val TABLE: Map<String, Pair<String, String>> = linkedMapOf(
        // Nouns and definitions (design §3.1).
        "vessel_space" to ("Vessel 空间" to "Vessel space"),
        "system_space" to ("系统空间" to "System space"),
        "vessel_space_definition" to ("由 Vessel 运行的副本。可以放任意应用，同一应用可放两个，不能登录 Google 账号。" to
            "Instances Vessel runs itself. Any app fits, up to two of the same app, but Google sign-in doesn't work here."),
        "system_space_definition" to ("由 Android 系统提供的独立空间。副本和原应用一样完整，Google 登录和通知都正常；每个应用只能放一个，一台手机只能有一个这样的空间。" to
            "A separate space Android provides. Instances there are as complete as the original app, with Google sign-in and notifications; one of each app, and one such space per phone."),
        "work_profile_note" to ("Android 会把它显示为“工作资料”，图标带公文包角标。这是系统的叫法，你不需要有工作单位。" to
            "Android shows it as a \"work profile\" with a briefcase badge. That is the system's name for it; you don't need an employer."),
        "profile_name" to ("Vessel 系统空间" to "Vessel system space"),

        // One-time setup (design §3.3): three screens, then the system's own setup, then the closing page.
        "setup_1_title" to ("这是什么" to "What it is"),
        "setup_1_body" to ("Android 自带的独立空间。放进去的应用和原应用一样完整，可以登录 Google。" to
            "A separate space built into Android. Apps there are complete and can sign in to Google."),
        "setup_2_title" to ("接下来会发生什么" to "What happens next"),
        "setup_2_body" to ("系统会打开“设置工作资料”向导，这是系统对这个空间的叫法。Vessel 只管理这个空间，不会控制手机的其他部分。" to
            "Android opens its \"work profile\" setup; that is the system's name for this space. Vessel manages only this space, nothing else on your phone."),
        "setup_3_title" to ("先知道的限制" to "Good to know first"),
        "setup_3_body" to ("一台手机只能有一个这样的空间。删除空间会清空里面所有应用的数据。" to
            "A phone can have only one such space. Deleting it erases the data of every app inside."),
        "setup_next" to ("下一步" to "Next"),
        "setup_start" to ("开始设置" to "Start setup"),
        "setup_wait_hint" to ("系统的设置可能需要几分钟，请保持联网。" to "Android's setup can take a few minutes. Stay online."),
        "setup_finishing" to ("正在完成设置…" to "Finishing setup…"),
        "setup_canceled" to ("已取消。Vessel 空间不受影响。" to "Canceled. Your Vessel space is not affected."),
        "setup_ready_title" to ("系统空间已就绪" to "The system space is ready"),
        "setup_add_account" to ("添加 Google 账号（推荐）" to "Add a Google account (recommended)"),
        "setup_add_apps" to ("现在添加应用" to "Add apps now"),
        "setup_later" to ("以后再说" to "Not now"),

        // Unavailable page (design §3.3 last paragraph; docs/09 §5.1 reasons).
        "unavailable_title" to ("这台手机不能设置系统空间" to "This phone can't set up a system space"),
        "unavailable_existing_profile" to ("这台手机已有一个工作资料（由单位或其他应用创建），Android 只允许一个。" to
            "This phone already has a work profile, created by an employer or another app, and Android allows only one."),
        "unavailable_managed_device" to ("这台手机由单位管理，不允许另建空间。" to "This phone is managed by an organization that doesn't allow another space."),
        "unavailable_user_limit" to ("这台手机的用户数已达系统上限。" to "This phone has reached its limit of users."),
        "unavailable_feature_missing" to ("这台手机的系统不支持这类空间。" to "This phone's system doesn't support this kind of space."),
        "unavailable_unknown" to ("Android 没有允许设置，也没有说明原因。" to "Android didn't allow the setup and gave no reason."),
        "vessel_unaffected" to ("Vessel 空间不受影响，可以照常使用。" to "Your Vessel space is not affected and works as usual."),

        // The add flow's "where to put it" card (design §3.2, docs/09 §8.3).
        "placement_title" to ("放在哪里" to "Where to put it"),
        "placement_recommended" to ("{0}（推荐）" to "{0} (recommended)"),
        "reason_file_source" to ("文件导入的应用只能放在 Vessel 空间。" to "Apps added from a file can only go in the Vessel space."),
        "reason_secure_env" to ("开发者要求这个应用在系统环境中运行。" to "The developer requires this app to run in a system environment."),
        "reason_system_has_one" to ("系统空间里每个应用只能有一个，这个应用已经在里面了。" to "The system space holds one of each app, and this one is already there."),
        "reason_google_app" to ("这是 Google 的应用；在系统空间里登录、通知都和原应用一样。" to "It's a Google app; in the system space, sign-in and notifications work as in the original."),
        "reason_needs_google" to ("这个应用需要 Google 服务；在系统空间里登录、通知都和原应用一样。" to "This app needs Google services; in the system space, sign-in and notifications work as in the original."),
        "reason_detects" to ("这个应用会拒绝在 Vessel 空间运行。" to "This app refuses to run in the Vessel space."),
        "reason_vessel_cannot_run" to ("这个应用不能在 Vessel 空间运行；系统空间没有这项限制。" to "This app can't run in the Vessel space; the system space doesn't have that limit."),
        "reason_default" to ("不占用系统空间；同一应用还可以再加一个副本。" to "Keeps the system space free; you can add a second instance of the same app."),
        "placement_vessel_no_google" to ("Google 登录在这里不可用。" to "Google sign-in doesn't work here."),
        "route_enable" to ("一键放入系统空间。" to "Put it in the system space in one tap."),
        "route_play" to ("在系统空间的 Play 商店安装；需要先在空间里登录 Google。" to "Install it from the system space's Play Store; sign in to Google there first."),
        "route_already" to ("系统空间里已有这个应用。" to "The system space already has this app."),
        "option_needs_setup" to ("需要先设置系统空间（约 2 分钟）" to "Set up the system space first (about 2 minutes)"),
        "option_go_setup" to ("去设置" to "Set up"),
        "option_paused" to ("系统空间已暂停" to "The system space is paused"),
        "option_go_resume" to ("去恢复" to "Resume"),
        "option_setting_up" to ("系统空间正在设置" to "The system space is being set up"),
        "add_open_play" to ("在 Play 商店打开" to "Open in Play Store"),
        "action_put_in_space" to ("放入系统空间" to "Put in system space"),
        "progress_putting" to ("正在放入系统空间…" to "Putting it in the system space…"),
        "progress_removing" to ("正在从系统空间删除…" to "Removing it from the system space…"),
        "progress_deleting_space" to ("正在删除系统空间…" to "Deleting the system space…"),
        "add_done_play" to ("已在系统空间里打开 {0} 的 Play 页面。在那里安装完成后，它会出现在应用库里。" to "{0}'s Play page is open in the system space. Once you install it there, it appears in your library."),
        "add_preinstalled_section" to ("手机自带的应用 · {0}" to "Preinstalled apps · {0}"),
        "add_preinstalled_note" to ("手机自带的应用可以一键放入系统空间。" to "Preinstalled apps can go into the system space in one tap."),
        "add_done_system" to ("{0} 已放入系统空间。桌面的“工作”一栏也能找到它。" to "{0} is in the system space. You'll also find it in your launcher's Work tab."),

        // Library (design §3.4).
        "filter_label" to ("显示：{0}" to "Show: {0}"),
        "filter_all" to ("全部" to "All"),
        "badge_system" to ("系统空间副本" to "System space instance"),
        "badge_vessel" to ("Vessel 空间副本" to "Vessel space instance"),
        "library_paused" to ("系统空间已暂停 · 点按去恢复" to "System space paused · Tap to resume"),
        "library_last_known" to ("上次已知状态 · {0}" to "Last known · {0}"),
        "library_pending_play" to ("等待在 Play 商店安装" to "Waiting for the Play Store install"),
        "library_removed_row" to ("已随空间删除" to "Removed with the space"),
        "library_space_removed" to ("系统空间已在系统设置中删除，里面的副本和数据也一起删除了。" to
            "The system space was removed in system settings, together with its instances and their data."),
        "work_tab_hint" to ("桌面的“工作”一栏也能找到它。" to "You'll also find it in your launcher's Work tab."),

        // A system-space instance's details (design §3.4).
        "detail_open" to ("打开" to "Open"),
        "detail_google_account" to ("Google 账号" to "Google account"),
        "detail_notifications" to ("系统通知设置" to "System notification settings"),
        "detail_view_in_play" to ("在 Play 中查看" to "View in Play"),
        "detail_pending" to ("还没装好：请在系统空间的 Play 商店里完成安装。" to "Not installed yet: finish installing it from the system space's Play Store."),
        "detail_forget" to ("不再等待安装" to "Stop waiting for it"),
        "detail_remove" to ("从系统空间删除" to "Remove from the system space"),
        "detail_remove_confirm" to ("从系统空间删除 {0}？它会从空间中消失，数据保留到删除整个空间为止。手机上的原应用不受影响。" to
            "Remove {0} from the system space? It disappears from the space; its data stays until the whole space is deleted. The app on your phone is not affected."),

        // Manage → System space (design §3.5).
        "manage_entry" to ("系统空间" to "System space"),
        "manage_setup" to ("设置系统空间" to "Set up the system space"),
        "manage_account_add" to ("添加 Google 账号" to "Add a Google account"),
        "manage_account_settings" to ("管理空间里的账号" to "Manage accounts in the space"),
        "manage_faq" to ("网络与账号常见问题" to "Network and account FAQ"),
        "setup_continue_add" to ("继续添加 {0}" to "Continue adding {0}"),
        "status_ready" to ("正常" to "Active"),
        "status_paused" to ("已暂停" to "Paused"),
        "status_not_set_up" to ("未设置" to "Not set up"),
        "status_setting_up" to ("正在设置" to "Setting up"),
        "status_finishing" to ("正在完成设置" to "Finishing setup"),
        "status_unavailable" to ("不可用" to "Unavailable"),
        "manage_accounts" to ("Google 账号 · {0} 个" to "Google accounts · {0}"),
        "manage_accounts_unknown" to ("Google 账号 · 暂时无法读取" to "Google accounts · Can't read right now"),
        "manage_apps" to ("应用（{0}）" to "Apps ({0})"),
        "manage_no_apps" to ("空间里还没有应用。" to "No apps in the space yet."),
        "manage_add_app" to ("添加应用" to "Add an app"),
        "manage_pause" to ("暂停空间" to "Pause space"),
        "manage_pause_hint" to ("暂停后，空间里的应用停止运行、不再通知。请在系统快捷设置或桌面的“工作”一栏中暂停或恢复。" to
            "While paused, apps in the space stop and send no notifications. Pause or resume it from the system's quick settings or your launcher's Work tab."),
        "manage_play_retry" to ("Play 商店未启用 · 重试" to "Play Store not enabled · Retry"),
        "manage_delete" to ("删除空间" to "Delete space"),
        "delete_done" to ("系统空间已删除。Vessel 空间不受影响。" to "The system space was deleted. Your Vessel space is not affected."),
        "delete_title" to ("删除整个系统空间？" to "Delete the whole system space?"),
        "delete_body" to ("以下 {0} 个应用和它们的全部数据会被删除，无法恢复：" to "The apps below ({0}) and all their data will be erased. This can't be undone:"),
        "delete_type_hint" to ("输入“{0}”以确认" to "Type {0} to confirm"),
        "delete_word" to ("删除" to "DELETE"),

        // About the system space (docs/09 §11).
        "about_title" to ("关于系统空间" to "About the system space"),
        "about_work_profile" to ("系统设置、快捷设置和桌面里显示的“工作资料”就是这个空间。" to
            "The \"work profile\" in system settings, quick settings and your launcher is this space."),
        "about_power" to ("Vessel 管理这个空间：可以放入、隐藏其中的应用，或删除整个空间。Vessel 不读取空间里应用的数据，也不额外设置任何限制。" to
            "Vessel manages this space: it can put apps in, hide them, or delete the whole space. Vessel doesn't read the apps' data there and adds no restrictions."),
        "about_isolation" to ("系统空间由 Android 隔离，比 Vessel 空间更强；但它不是保险箱，作为管理者的 Vessel 仍能管理里面的应用。" to
            "Android isolates the system space more strongly than the Vessel space, but it isn't a vault: Vessel, as its manager, can still manage the apps inside."),
        "about_restrictions" to ("Android 创建空间时自带的限制，Vessel 保持原样：" to "Restrictions Android set when it created the space, which Vessel leaves as they are:"),
        "restriction_no_debugging_features" to ("不允许调试功能" to "Debugging features off"),
        "restriction_no_bluetooth_sharing" to ("不允许通过蓝牙分享" to "No Bluetooth sharing"),
        "restriction_no_wallpaper" to ("不允许更改壁纸" to "Wallpaper changes off"),
        "restriction_no_install_unknown_sources" to ("不允许安装未知来源的应用" to "No installs from unknown sources"),

        // Network and account help (docs/09 §12 network row).
        "faq_network" to ("手机上的 VPN 或代理应用通常只覆盖个人空间，不覆盖系统空间（系统称其为工作资料）。如果你需要代理才能访问 Google，空间里的 Play 商店和账号登录可能连不上：可以在 Wi-Fi 设置里配置代理，或在系统空间里也安装代理应用。" to
            "A VPN or proxy app on your phone usually covers only your personal space, not the system space (which Android calls the work profile). If you need a proxy to reach Google, the space's Play Store and sign-in may not connect: set a proxy in your Wi-Fi settings, or install a proxy app in the system space too."),
        "account_add_failed" to ("没能连接到 Google。系统空间不经过个人空间的 VPN 或代理；请检查网络后重试，或在空间里的系统设置中添加账号。" to
            "Couldn't reach Google. The system space doesn't use your personal VPN or proxy; check the network and retry, or add the account in the space's system settings."),

        // Relay outcomes and result codes (SpaceProtocol.CODES).
        "relay_timeout" to ("系统空间没有响应。如果它已暂停，请先恢复。" to "The system space didn't respond. If it's paused, resume it first."),
        "relay_no_space" to ("系统空间已不存在。" to "The system space no longer exists."),
        "relay_no_route" to ("系统空间还没准备好，请稍后再试。" to "The system space isn't ready yet. Try again shortly."),
        "relay_incompatible" to ("两边的 Vessel 版本不一致。请更新 Vessel 后重试。" to "The two copies of Vessel don't match. Update Vessel and retry."),
        "space_result_ok" to ("完成" to "Done"),
        "space_result_pending" to ("正在处理" to "In progress"),
        "space_result_not_installed" to ("空间里没有这个应用。" to "The space doesn't have this app."),
        "space_result_not_preinstalled" to ("这是你自己安装的应用，只能在系统空间的 Play 商店安装。" to "You installed this app yourself, so it can only come from the system space's Play Store."),
        "space_result_unsupported" to ("这个操作在系统空间里不可用。" to "This action isn't available in the system space."),
        "space_result_failed" to ("操作没有完成。请重试；若一直失败，保存诊断并反馈。" to "That didn't finish. Retry; if it keeps failing, save diagnostics and report it."),
    )

    fun get(key: String, english: Boolean): String {
        val (zh, en) = TABLE[key] ?: error("no system-space text $key")
        return if (english) en else zh
    }

    fun format(key: String, english: Boolean, vararg args: Any): String =
        args.foldIndexed(get(key, english)) { i, text, arg -> text.replace("{$i}", arg.toString()) }

    /** The label for a user-restriction key the space reports; unknown keys stay as the platform names them. */
    fun restriction(key: String, english: Boolean): String = TABLE["restriction_$key"]?.let { if (english) it.second else it.first } ?: key
}
