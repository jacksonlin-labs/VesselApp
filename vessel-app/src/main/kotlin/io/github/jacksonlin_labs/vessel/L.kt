/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

import android.content.Context

/** Authored bilingual text only. App names, aliases and user input never pass through a translator. */
internal object L {
    @Volatile var english = false; private set
    private val override = ThreadLocal<Boolean?>()
    fun init(context: Context) {
        english = context.getSharedPreferences("product", Context.MODE_PRIVATE).getString("language", "zh") == "en"
        // The system-space module's text follows the same setting (docs/09 §2).
        io.github.jacksonlin_labs.vessel.profile.SpaceText.english = ::isEnglish
    }
    fun setLanguage(context: Context, language: String) {
        require(language in setOf("zh", "en"))
        context.getSharedPreferences("product", Context.MODE_PRIVATE).edit().putString("language", language).apply()
        init(context)
    }
    fun isEnglish(): Boolean = override.get() ?: english
    fun text(zh: String, en: String): String = if (isEnglish()) en else zh
    /** System-space text by key ([io.github.jacksonlin_labs.vessel.profile.SpaceStrings]), in the current language. */
    fun space(key: String, vararg args: Any): String = io.github.jacksonlin_labs.vessel.profile.SpaceStrings.format(key, isEnglish(), *args)
    fun <T> inLanguage(en: Boolean, block: () -> T): T {
        val old = override.get(); override.set(en)
        return try { block() } finally { override.set(old) }
    }
    fun error(message: String): String {
        val value = message.lowercase()
        return when {
            "permission" in value || "denied" in value || "授权" in value -> text("文件访问或系统授权不足。请重新选择来源，或检查系统设置后重试。", "File access or system permission is missing. Select the source again or check system settings, then retry.")
            "sign" in value || "签名" in value -> text("签名校验未通过。请从可信来源选择与当前版本签名一致的完整安装包。", "Signature verification failed. Choose a trusted, complete APK set with the same signer as the installed version.")
            "downgrade" in value || "降级" in value -> text("不支持降级。请选择不低于当前版本的完整安装包。", "Downgrades are unsupported. Choose a complete APK set no older than the installed version.")
            "space" in value || "enospc" in value -> text("存储空间不足。请释放手机空间后重试；不要删除副本的数据目录。", "Storage is full. Free space on your phone and retry. Do not delete instance data directories.")
            "split" in value || "apk" in value -> text("安装包不完整或无法读取。请重新选择主包和全部拆分包，或从手机应用添加。", "The APK set is incomplete or unreadable. Select the base and all splits again, or add from your phone.")
            "slot" in value -> text("运行位置暂不可用。结束其他副本的运行，稍后重试。", "Process slots are unavailable. End another instance's run and retry shortly.")
            "legacy" in value || "webview" in value -> text("旧 WebView 数据归属无法确定，数据已保留。请保存诊断并反馈，不要手动删除目录。", "Legacy WebView ownership could not be verified. Data was retained. Save diagnostics and report this; do not delete directories manually.")
            else -> text("操作未完成。请回到对应任务重试；若持续失败，保存诊断并反馈操作步骤。", "Operation incomplete. Retry from the original task. If it keeps failing, save diagnostics and report the steps.")
        }
    }
}
