/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Isolated app only: exercise education through the same controls users touch. */
class UsageTipsDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext

    @Test fun contextual_tips_survive_recreation_and_respect_dismissal_and_replay() {
        assumeTrue(context.packageName.endsWith(".validation"))
        // Does not clear installed apps or profile data. This test expects an empty isolated library.
        assumeTrue(GuestLibrary(context).list().isEmpty())
        val prefs = context.getSharedPreferences("usage-tips", 0)
        val history = TipHistory(prefs)
        val previous = prefs.all
        val libraryPrefs = context.getSharedPreferences("library", 0)
        val introduced = libraryPrefs.getBoolean("introduced", false)
        val language = if (L.english) "en" else "zh"
        try {
            history.reset(); libraryPrefs.edit().putBoolean("introduced", true).commit(); L.setLanguage(context, "zh")
            ActivityScenario.launch(LibraryActivity::class.java).use { scenario ->
                await(scenario, "从这里添加一个应用")
                assertFalse("Displaying alone must not consume education", history.seen("add"))
                scenario.onActivity { a ->
                    val overlay = a.window.decorView.findViewWithTag<View>("usage-tip-overlay")
                    assertNotNull(overlay)
                    val anchor = a.window.decorView.findViewWithTag<View>("usage-tip:add")
                    assertNotNull(anchor)
                    assertTrue("Spotlight must have a real visible target", anchor.getGlobalVisibleRect(Rect()))
                }
                shot("01-home")
                scenario.recreate()
                await(scenario, "从这里添加一个应用")
                click(scenario, "下一步")
                await(scenario, "需要帮助，来这里找")
                assertTrue(history.seen("add"))
                scenario.recreate()
                await(scenario, "需要帮助，来这里找")
                click(scenario, "跳过本页")
                assertTrue(history.seen("settings"))
                assertFalse("Future first-instance education remains available", history.seen("manage"))
                scenario.recreate()
                absent(scenario)
                click(scenario, "添加第一个应用")
                await(scenario, "先选手机上已有的应用")
                shot("02-add")
                // Back dismisses only the tip, retaining the user's place in the add flow.
                assertTrue(inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                absent(scenario)
                await(scenario, "从安装包文件添加")
                assertTrue(history.seen("source"))
                assertFalse(history.seen("placement")); assertFalse(history.seen("verdict"))
                history.enabled = false
                click(scenario, "本页操作提示")
                await(scenario, "先选手机上已有的应用")
                click(scenario, "知道了")
                absent(scenario)
                scenario.recreate()
                absent(scenario)
                assertTrue(inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                await(scenario, "添加第一个应用")
                click(scenario, "设置")
                click(scenario, "重新查看浮窗引导")
                await(scenario, "从这里添加一个应用")
                assertTrue(history.enabled)
            }
        } finally {
            prefs.edit().clear().apply { previous.forEach { (k, v) -> if (v is Boolean) putBoolean(k, v) } }.commit()
            libraryPrefs.edit().putBoolean("introduced", introduced).commit(); L.setLanguage(context, language)
        }
    }

    @Test fun long_tips_fit_small_windows_large_text_and_both_themes() {
        assumeTrue(context.packageName.endsWith(".validation"))
        val prefs = context.getSharedPreferences("usage-tips-layout-test", 0)
        val autoHistory = TipHistory(context.getSharedPreferences("usage-tips", 0))
        val enabled = autoHistory.enabled; val language = if (L.english) "en" else "zh"
        autoHistory.enabled = false; L.setLanguage(context, "en")
        try { ActivityScenario.launch(LibraryActivity::class.java).use { scenario ->
            for (night in listOf(false, true)) for (large in listOf(false, true)) {
                var dialog: android.app.Dialog? = null
                var root: android.widget.FrameLayout? = null
                var page: View? = null
                var tips: UsageTips? = null
                try {
                    scenario.onActivity { a ->
                        val themed = android.view.ContextThemeWrapper(a, R.style.Theme_Vessel)
                        themed.applyOverrideConfiguration(android.content.res.Configuration(a.resources.configuration).apply {
                            fontScale = if (large) 2f else 1f
                            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                                if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
                        })
                        val ui = ProductUi(themed)
                        val frame = android.widget.FrameLayout(themed).apply { setBackgroundColor(ui.background) }
                        val content = android.widget.FrameLayout(themed).apply {
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            addView(ui.button("System space", ProductUi.Kind.TONAL) {}.tipTarget("placement"),
                                android.widget.FrameLayout.LayoutParams(-1, -2).apply { setMargins(ui.dp(16), ui.dp(20), ui.dp(16), 0) })
                        }
                        frame.addView(content, android.widget.FrameLayout.LayoutParams(-1, -1))
                        root = frame; page = content
                        val history = TipHistory(prefs); history.reset()
                        tips = UsageTips(themed, ui, history).apply {
                            bind(frame, content, "layout", L.inLanguage(true) { UsageTipContent.forScreen("add").filter { it.id == "placement" } }, true)
                            resume()
                        }
                        dialog = android.app.Dialog(a).apply {
                            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
                            setContentView(frame); show(); window!!.setLayout(ui.dp(320), ui.dp(if (large) 360 else 540))
                        }
                    }
                    inst.waitForIdleSync()
                    scenario.onActivity {
                        val mark = root!!.findViewWithTag<View>("usage-tip-overlay")!!
                        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page!!.importantForAccessibility)
                        val scroll = ProductUiDriver.views(mark).filterIsInstance<android.widget.ScrollView>().single()
                        assertTrue(scroll.left >= 0 && scroll.right <= mark.width)
                        assertTrue("night=$night large=$large card=${scroll.left},${scroll.top},${scroll.right},${scroll.bottom} mark=${mark.width}x${mark.height}", scroll.top >= 0 && scroll.bottom <= mark.height)
                        for (text in ProductUiDriver.views(mark).filterIsInstance<TextView>()) {
                            val layout = text.layout ?: continue
                            val available = text.width - text.compoundPaddingLeft - text.compoundPaddingRight
                            for (line in 0 until layout.lineCount) assertTrue("Text overflows: ${text.text}", layout.getLineWidth(line) <= available + 2)
                        }
                    }
                    shot("layout-${if (night) "dark" else "light"}-${if (large) "200" else "100"}")
                    scenario.onActivity {
                        val mark = root!!.findViewWithTag<View>("usage-tip-overlay")!!
                        ProductUiDriver.views(mark).filterIsInstance<android.widget.ScrollView>().single().apply {
                            isSmoothScrollingEnabled = false
                            fullScroll(View.FOCUS_DOWN)
                        }
                    }
                    inst.waitForIdleSync()
                    scenario.onActivity {
                        val mark = root!!.findViewWithTag<View>("usage-tip-overlay")!!
                        val button = ProductUiDriver.find(mark, "知道了") ?: ProductUiDriver.find(mark, "Got it")!!
                        val rect = Rect(); assertTrue(button.getGlobalVisibleRect(rect)); assertEquals(button.height, rect.height())
                        assertTrue(button.performClick())
                        assertNull(root!!.findViewWithTag<View>("usage-tip-overlay"))
                        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, page!!.importantForAccessibility)
                    }
                } catch (error: Throwable) {
                    shot("failed-layout-${if (night) "dark" else "light"}-${if (large) "200" else "100"}")
                    throw error
                } finally {
                    scenario.onActivity { tips?.detach(); dialog?.dismiss() }
                }
            }
        }
        } finally {
            prefs.edit().clear().commit(); autoHistory.enabled = enabled; L.setLanguage(context, language)
        }
    }

    @Test fun preview_current_configuration_and_check_card_bounds() {
        assumeTrue(context.packageName.endsWith(".validation"))
        // Optional driver configures only this activity's orientation and app night mode externally.
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Opt-in screenshot / layout pass", args.getString("tipsPreview") == "true")
        val history = TipHistory(context.getSharedPreferences("usage-tips", 0))
        history.reset()
        context.getSharedPreferences("library", 0).edit().putBoolean("introduced", true).commit()
        L.setLanguage(context, args.getString("tipsLanguage") ?: "zh")
        val mode = context.getSystemService(android.app.UiModeManager::class.java)
        mode.setApplicationNightMode(if (args.getString("tipsDark") == "true") android.app.UiModeManager.MODE_NIGHT_YES else android.app.UiModeManager.MODE_NIGHT_NO)
        try { ActivityScenario.launch(LibraryActivity::class.java).use { scenario ->
            if (args.getString("tipsLandscape") == "true") scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            await(scenario, if (args.getString("tipsLandscape") == "true") L.text("需要帮助，来这里找", "Help is always here") else L.text("从这里添加一个应用", "Add an app here"))
            scenario.onActivity { a ->
                val root = a.window.decorView.findViewWithTag<View>("usage-tip-overlay")!!
                val rect = Rect(); root.getGlobalVisibleRect(rect)
                for (v in ProductUiDriver.views(root).filterIsInstance<TextView>()) {
                    assertTrue("Text must wrap, not clip: ${v.text}", v.layout == null || v.layout.getEllipsisCount(v.layout.lineCount - 1) == 0)
                }
                val scroll = ProductUiDriver.views(root).filterIsInstance<android.widget.ScrollView>().single()
                val cardRect = Rect(); scroll.getGlobalVisibleRect(cardRect)
                assertTrue("Card fits safe viewport", rect.contains(cardRect))
                assertEquals(scroll.height, cardRect.height())
            }
            shot(args.getString("tipsShot") ?: "preview")
        } } finally { mode.setApplicationNightMode(android.app.UiModeManager.MODE_NIGHT_AUTO) }
    }
    private fun await(scenario: ActivityScenario<LibraryActivity>, text: String) {
        val until = SystemClock.uptimeMillis() + 15_000
        do {
            var found = false
            scenario.onActivity { found = ProductUiDriver.find(it.window.decorView, text) != null }
            if (found) { inst.waitForIdleSync(); return }
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < until)
        fail("Missing visible text: $text")
    }
    private fun click(scenario: ActivityScenario<LibraryActivity>, text: String) {
        await(scenario, text)
        scenario.onActivity { a ->
            val view = ProductUiDriver.find(a.window.decorView, text)!!
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        }
        inst.waitForIdleSync()
        scenario.onActivity { a ->
            val view = ProductUiDriver.find(a.window.decorView, text)!!
            assertTrue("Visible $text", view.getGlobalVisibleRect(Rect()))
            assertTrue("Click $text", ProductUiDriver.target(view)?.performClick() == true)
        }
        inst.waitForIdleSync()
    }
    private fun absent(scenario: ActivityScenario<LibraryActivity>) {
        // System Back dispatches asynchronously, outside the application's main queue.
        val until = SystemClock.uptimeMillis() + 5_000
        do {
            var gone = false
            scenario.onActivity { gone = it.window.decorView.findViewWithTag<View>("usage-tip-overlay") == null }
            if (gone) return
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < until)
        scenario.onActivity { fail("Tip still visible: ${ProductUiDriver.texts(it.window.decorView.findViewWithTag("usage-tip-overlay"))}") }
    }
    private fun shot(name: String) {
        // A view-tree idle can precede the compositor's rotation animation; wait for UI stability.
        inst.uiAutomation.waitForIdle(500, 5_000)
        val bitmap = inst.uiAutomation.takeScreenshot() ?: return
        val dir = File(context.getExternalFilesDir(null), "tips-evidence").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
