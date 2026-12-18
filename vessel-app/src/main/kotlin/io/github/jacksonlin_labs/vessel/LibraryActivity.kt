/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import io.github.jacksonlin_labs.vessel.core.ipc.IVNetService
import io.github.jacksonlin_labs.vessel.server.net.EgressConnector
import io.github.jacksonlin_labs.vessel.server.net.ExitInfo
import io.github.jacksonlin_labs.vessel.server.net.Scheme
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.text.TextWatcher
import android.text.Editable
import android.text.InputFilter
import android.os.Build
import android.provider.Settings
import io.github.jacksonlin_labs.vessel.ProductUi.Kind
import io.github.jacksonlin_labs.vessel.ProductUi.Tone
import io.github.jacksonlin_labs.vessel.client.bootstrap.EngineHealth
import io.github.jacksonlin_labs.vessel.client.app.PhoneAppVisibility
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.SpacePlacement
import io.github.jacksonlin_labs.vessel.profile.SpaceAvailability
import io.github.jacksonlin_labs.vessel.profile.SpaceOwner
import io.github.jacksonlin_labs.vessel.profile.SpaceStrings
import io.github.jacksonlin_labs.vessel.profile.SpaceClient
import io.github.jacksonlin_labs.vessel.profile.SpacePhase
import io.github.jacksonlin_labs.vessel.profile.SpaceProtocol
import io.github.jacksonlin_labs.vessel.profile.SpaceSetup
import io.github.jacksonlin_labs.vessel.profile.SpaceStatus
import io.github.jacksonlin_labs.vessel.profile.SpaceStore
import io.github.jacksonlin_labs.vessel.profile.SpaceSync
import io.github.jacksonlin_labs.vessel.profile.SystemRecord
import io.github.jacksonlin_labs.vessel.profile.SystemRecordState
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

private typealias Guest = GuestLibrary.Guest

/**
 * Product library (design v2): a launcher-style grid of instances (tap opens, long-press shows the
 * instance's actions), the add and update flows, settings and help — with truthful states.
 */
class LibraryActivity : Activity() {
    private lateinit var library: GuestLibrary
    private var grid: LinearLayout? = null
    private var appRows: LinearLayout? = null
    private lateinit var tips: UsageTips
    private lateinit var ui: ProductUi
    private lateinit var content: LinearLayout
    private var bottomBar: LinearLayout? = null
    private val main = Handler(Looper.getMainLooper())
    private var guests = emptyList<Guest>()
    private var loaded = false
    private var loadFailed = false
    private var scroller: ScrollView? = null
    private var drawnKey: String? = null
    private var pendingScroll = 0
    private var unappliedScroll = 0
    private var headingView: TextView? = null
    private var progress: String? = null
    private var dialog: Dialog? = null
    private var dialogKey: String? = null
    private var dialogText: () -> String? = { null }
    private var pendingDialog: Pair<String, String?>? = null
    /** The control TalkBack was on when a dialog opened; focus returns there when it closes. */
    private var returnFocus: String? = null
    private var screen = "library"
    private var selected = -1
    private var updateTarget: String? = null
    private var reportPreview: String? = null
    private var query = ""
    private var searching = false
    private var appQuery = ""
    private var busy = false
    private var sortByName = false
    private var runtime = emptyMap<Int, Bundle>()
    private val launches = mutableMapOf<Int, Long>()
    private val launchErrors = mutableMapOf<Int, String>()
    private var checkingRuntime = false
    private var runtimeTick = 0
    private var phoneApps: List<PhoneApp>? = null
    private var phoneAppsError: String? = null
    private var loadingApps = false
    private val importIcons = mutableMapOf<String, Drawable?>()
    private var reloadedFor = -1
    private var networkPolicies: Map<Int, Int>? = null
    private var networkExit: NetworkSettings.Exit? = null
    private var networkWorking = false
    private var networkFailed = false
    private var networkTesting = false
    private var networkStarting = false
    private var networkResult: Boolean? = null
    private var networkExitInfo: ExitInfo.Info? = null
    private var networkExitLookupAttempted = false
    private var networkVpnRefused = false
    private var networkTestButton: android.widget.Button? = null
    private var networkSaveFootnote: View? = null
    private var networkResultView: View? = null
    private var networkDraftReady = false
    private var exitKind = "none"
    private var exitVuid = -1
    private var exitScheme = "socks5"
    private var exitHost = ""
    private var exitPort = ""
    private var exitAutoStart = true

    /** An app installed on the phone, as the add screen lists it. [preinstalled]: it came with the phone (docs/09 §8.3). */
    private class PhoneApp(val info: ApplicationInfo, val label: String, val icon: Drawable?, val preinstalled: Boolean = false)

    // System space (docs/09 §10). The system is the truth; [space] is the last picture of it.
    private var space: SpaceSync.Snapshot? = null
    /** Each instance's icon, and whether the system already badged it. */
    private val spaceIcons = mutableMapOf<String, Pair<Drawable?, Boolean>>()
    private var spacePkg: String? = null
    private var spaceBack = "library"
    private var setupPage = 0
    /** Where the setup guide returns when it was started from the add flow ("add"), else null. */
    private var setupReturn: String? = null
    /** The space chosen on the add page's "where to put it" card; null = the recommendation. */
    private var placementChoice: String? = null
    private var libraryFilter = "all"
    private var spaceDone: String? = null
    private var spaceRefreshedAt = 0L
    private val appsChanged: () -> Unit = { refreshSpace(force = true) }
    private val pollSpace = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            val before = spaceStatus().phase
            val now = SpaceSync.observe(this@LibraryActivity)
            space = (space ?: SpaceSync.Snapshot(now, emptyList(), live = false)).copy(status = now)
            if (now.phase == SpacePhase.SETTING_UP || now.phase == SpacePhase.FINISHING) main.postDelayed(this, 500) else refreshSpace(force = true)
            if (now.phase != before && screen in SPACE_SCREENS) draw()
        }
    }

    private lateinit var imports: ImportSession
    private var importRevision = -1
    private val sizes = mutableMapOf<Int, Bundle>()
    private val pollImports = object : Runnable {
        override fun run() {
            if (screen in listOf("add", "library") && importRevision != imports.revision) { importRevision = imports.revision; draw() }
            if (++runtimeTick % 5 == 0 && screen in listOf("library", "detail")) refreshRuntime()
            main.postDelayed(this, 400)
        }
    }
    private var engineDetails = ""
    private var engineReady = false
    private var engineChecked = false
    private val prefs get() = getSharedPreferences("library", MODE_PRIVATE)
    /** Results land on the newest library instance, so work started before a rotation still reports. */
    private fun post(action: LibraryActivity.() -> Unit) { main.post { owner?.get()?.takeIf { !it.isDestroyed && !it.isFinishing }?.action() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The system space's manager side has no library (docs/09 §3); its launcher entry is disabled there.
        if (!RuntimeMode.runsEngine(this)) return finish()
        owner = java.lang.ref.WeakReference(this)
        library = GuestLibrary(applicationContext)
        imports = ImportSession.get(applicationContext)
        ui = ProductUi(this)
        tips = UsageTips(this, ui, TipHistory(getSharedPreferences("usage-tips", MODE_PRIVATE)))
        tips.restore(savedInstanceState)
        cachedGuests?.let { guests = it; loaded = true }
        runtime = cachedRuntime
        mutation?.let { busy = true; progress = it }
        pendingScroll = savedInstanceState?.getInt("scroll") ?: 0
        savedInstanceState?.getString("dialog")?.let { pendingDialog = it to savedInstanceState.getString("dialogText") }
        screen = savedInstanceState?.getString("screen") ?: if (introduced()) "library" else "welcome"
        reportPreview = savedInstanceState?.getString("reportPreview")
        updateTarget = savedInstanceState?.getString("updateTarget")
        selected = savedInstanceState?.getInt("selected") ?: -1
        savedInstanceState?.getBundle("networkDraft")?.let {
            networkDraftReady = true
            exitKind = it.getString("kind") ?: "none"; exitVuid = it.getInt("vuid", -1)
            exitScheme = it.getString("scheme") ?: "socks5"; exitHost = it.getString("host").orEmpty()
            exitPort = it.getString("port").orEmpty(); exitAutoStart = it.getBoolean("autoStart", true)
        }
        savedInstanceState?.getBundle("launches")?.let { b -> b.keySet().forEach { launches[it.toInt()] = b.getLong(it) } }
        savedInstanceState?.getBundle("launchErrors")?.let { b -> b.keySet().forEach { launchErrors[it.toInt()] = b.getString(it).orEmpty() } }
        query = savedInstanceState?.getString("query").orEmpty()
        searching = savedInstanceState?.getBoolean("searching") ?: false
        appQuery = savedInstanceState?.getString("appQuery").orEmpty()
        sortByName = prefs.getBoolean("sortName", false)
        spacePkg = savedInstanceState?.getString("spacePkg"); spaceBack = savedInstanceState?.getString("spaceBack") ?: "library"
        setupPage = savedInstanceState?.getInt("setupPage") ?: 0; setupReturn = savedInstanceState?.getString("setupReturn")
        placementChoice = savedInstanceState?.getString("placementChoice"); spaceDone = savedInstanceState?.getString("spaceDone")
        libraryFilter = prefs.getString("libraryFilter", "all") ?: "all"
        space = SpaceSync.last ?: SpaceStore(this).let { SpaceSync.Snapshot(it.status(), it.rows(), live = false) }
        SpaceClient.addAppsListener(appsChanged)
        draw()
        restoreDialog()
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        ) { goBack() }
        io.execute {
            val health = runCatching { EngineHealth.check() }
            post {
                engineChecked = true
                engineReady = health.getOrNull()?.healthy == true
                engineDetails = health.fold({ if (it.healthy) "Android ${Build.VERSION.RELEASE} · API ${it.sdk}" else
                    (if (!it.bypassOk) L.text("系统限制了所需的运行接口。", "Required runtime interfaces are restricted by the system.") else L.text("系统接口发生变化，当前引擎尚不兼容。", "System interfaces have changed; this engine is not compatible yet.")) +
                        L.text("请记录系统版本并提交诊断，等待兼容更新。\n技术详情：\n", "Include your system version and diagnostics in a report, then wait for a compatibility update.\nTechnical details:\n") + it.describe() }, { L.error(it.message.orEmpty()) })
                draw()
            }
        }
    }

    override fun onResume() {
        super.onResume(); if (::tips.isInitialized) tips.resume(); owner = java.lang.ref.WeakReference(this); refresh(); main.post(pollImports)
        if (spaceStatus().phase in listOf(SpacePhase.SETTING_UP, SpacePhase.FINISHING)) main.post(pollSpace) else refreshSpace()
    }
    override fun onPause() { if (::tips.isInitialized) tips.pause(); main.removeCallbacks(pollImports); main.removeCallbacks(pollSpace); super.onPause() }
    /** TalkBack ignores focus requests before the window is focused; place it then (title, or where a dialog left off). */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::tips.isInitialized && tips.focusIfShowing()) { returnFocus = null; return }
        val talkBack = (getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        if (hasFocus && talkBack && descendants(window.decorView).none { it.createAccessibilityNodeInfo().isAccessibilityFocused })
            (returnFocus?.let { k -> descendants(window.decorView).firstOrNull { it.isShown && identity(it) == k } } ?: headingView)
                ?.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        if (hasFocus) returnFocus = null
    }
    override fun onSaveInstanceState(out: Bundle) {
        if (::tips.isInitialized) tips.save(out)
        out.putInt("scroll", unappliedScroll.takeIf { it > 0 } ?: pendingScroll.takeIf { it > 0 } ?: scroller?.scrollY ?: 0)
        out.putString("dialog", dialogKey); out.putString("dialogText", dialogText())
        out.putBundle("launches", Bundle().apply { launches.forEach { (id, time) -> putLong(id.toString(), time) } })
        out.putBundle("launchErrors", Bundle().apply { launchErrors.forEach { (id, error) -> putString(id.toString(), error) } })
        out.putString("screen", screen); out.putInt("selected", selected)
        if (networkDraftReady) out.putBundle("networkDraft", Bundle().apply {
            putString("kind", exitKind); putInt("vuid", exitVuid); putString("scheme", exitScheme)
            putString("host", exitHost); putString("port", exitPort); putBoolean("autoStart", exitAutoStart)
        })
        out.putString("reportPreview", reportPreview)
        out.putString("updateTarget", updateTarget)
        out.putString("query", query); out.putBoolean("searching", searching); out.putString("appQuery", appQuery)
        out.putString("spacePkg", spacePkg); out.putString("spaceBack", spaceBack); out.putInt("setupPage", setupPage)
        out.putString("setupReturn", setupReturn); out.putString("placementChoice", placementChoice); out.putString("spaceDone", spaceDone)
        super.onSaveInstanceState(out)
    }
    override fun onDestroy() {
        if (::tips.isInitialized) tips.detach()
        dialog?.let { it.setOnDismissListener(null); it.dismiss() }
        if (owner?.get() === this) owner = null
        SpaceClient.removeAppsListener(appsChanged)
        super.onDestroy()
    }
    // API 33+ uses onBackInvokedDispatcher registered in onCreate; API 31–32 needs this fallback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Platform compatibility") override fun onBackPressed() = goBack()
    private fun goBack() = when {
        ::tips.isInitialized && tips.dismiss() -> Unit
        screen == "library" && searching -> { searching = false; query = ""; draw() }
        screen in listOf("notify", "diagnostics", "network", "space") -> navigate("settings")
        screen == "spaceDetail" -> navigate(spaceBack)
        screen == "spaceSetup" && setupPage > 0 && spaceStatus().phase == SpacePhase.NOT_SET_UP -> { setupPage--; draw() }
        screen == "spaceSetup" -> navigate(setupReturn ?: "library")
        screen == "spaceDone" -> { spaceDone = null; navigate("library") }
        screen == "welcome" && introduced() -> navigate("settings")
        screen == "add" && updateTarget != null && imports.snapshot().length() == 0 && guests.any { it.vuid.value == selected } -> { updateTarget = null; navigate("detail") }
        screen != "library" -> { if (screen == "add" && imports.snapshot().length() == 0) updateTarget = null; navigate("library") }
        else -> finish()
    }
    private fun navigate(to: String) {
        screen = to
        if (to in listOf("network", "detail")) refreshNetwork()
        draw()
    }
    private fun introduced() = prefs.getBoolean("introduced", false)

    private fun refresh() {
        io.execute {
            val result = runCatching { library.list().also { runCatching { InstanceShortcuts.sync(applicationContext, it) } } }
            post { result.onSuccess { guests = it; cachedGuests = it; loaded = true; loadFailed = false; refreshRuntime(); draw(); restoreDialog(); if (screen in listOf("detail", "network")) refreshNetwork(); if (screen == "detail") loadStorage(selected) }.onFailure { loadFailed = !loaded; draw(); toastDialog(L.text("暂时无法读取应用库，请稍后重试。\n${L.error(it.message.orEmpty())}", "Cannot load the library. Please retry later.\n${L.error(it.message.orEmpty())}")) } }
        }
    }

    /**
     * Redraws the whole screen. A redraw of the same screen keeps its scroll position and the
     * keyboard / TalkBack focus; a new screen (or import phase) moves TalkBack to its title.
     */
    private fun draw() {
        val key = "$screen:$selected:$searching:" + if (screen == "add") imports.snapshot().optString("phase") + (updateTarget ?: "") else ""
        val keepScroll = if (key == drawnKey) unappliedScroll.takeIf { it > 0 } ?: scroller?.scrollY ?: 0 else 0
        val old = window.peekDecorView()?.let(::descendants).orEmpty()
        val focusKey = currentFocus?.let(::identity)
        val talkBack = (getSystemService(ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled
        val a11yKey = if (talkBack && key == drawnKey) old.firstOrNull { v -> v.isShown && v.createAccessibilityNodeInfo().isAccessibilityFocused }?.let(::identity) else null
        val progressChanged = progress != null && old.none { it.accessibilityPaneTitle == progress }
        headingView = null; grid = null; appRows = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(if (screen == "welcome") ui.surface else ui.background)
            // Holds keyboard focus so no field opens the keyboard by itself, but is not a TalkBack
            // stop: a focusable root would be read as one block covering the whole screen.
            isFocusableInTouchMode = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        toolbar()?.let { root.addView(it) }
        // A pane title is announced when it appears, so progress is spoken once without moving focus.
        if (busy) root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), 0, dp(20), dp(8))
            addView(ui.spinner(16), LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(10) })
            addView(ui.label(progress.orEmpty(), 14f, ui.muted).apply { if (progressChanged) accessibilityPaneTitle = progress })
        })
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24)) }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        scroller = scroll
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        // Landscape phones keep page actions in the scrolling content: a fixed bar would leave too little list.
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(12)) }
        bottomBar = if (shortWindow()) null else bar
        when (screen) {
            "detail" -> detail()
            "add" -> addScreen()
            "settings" -> settingsScreen()
            "notify" -> notifyScreen()
            "network" -> networkScreen()
            "diagnostics" -> diagnosticsScreen()
            "welcome" -> welcomeScreen()
            "space" -> spaceScreen()
            "spaceDetail" -> spaceDetailScreen()
            "spaceSetup" -> spaceSetupScreen()
            "spaceDone" -> spaceDoneScreen()
            else -> libraryScreen()
        }
        if (bar.childCount > 0 && bottomBar != null) root.addView(bar)
        val frame = FrameLayout(this).apply { setBackgroundColor(if (screen == "welcome") ui.surface else ui.background); addView(root, FrameLayout.LayoutParams(-1, -1)) }
        Ui.applySystemBarInsets(frame, 0)
        setContentView(frame); Ui.matchSystemBarIcons(this)
        val tipKey = "$screen:" + if (screen == "add") imports.snapshot().optString("phase") + (updateTarget ?: "") else ""
        tips.bind(frame, root, tipKey, pageTips(),
            introduced() && loaded && !busy && !searching && dialog == null && pendingDialog == null &&
                currentFocus !is EditText && (screen != "library" || imports.snapshot().length() == 0))
        headingView?.let { title = it.text }
        // The target stays wanted until a frame applies it: two redraws in one frame (library and
        // storage arriving together) replace the first tree before it ever draws.
        val target = if (pendingScroll > 0 && loaded) pendingScroll.also { pendingScroll = 0 } else keepScroll
        unappliedScroll = target
        if (target > 0) scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                scroll.viewTreeObserver.removeOnPreDrawListener(this); scroll.scrollTo(0, target)
                if (scroller === scroll) unappliedScroll = 0
                return true
            }
        })
        val fresh = descendants(root)
        focusKey?.let { k -> fresh.firstOrNull { it.isFocusable && identity(it) == k }?.let { v -> v.requestFocus(); (v as? EditText)?.setSelection(v.text.length) } }
        if (talkBack) {
            val focus = if (key != drawnKey) headingView else a11yKey?.let { k -> fresh.firstOrNull { identity(it) == k } }
            focus?.let { v -> v.post { v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) } }
        }
        drawnKey = key
    }

    /** Each import phase is its own context; skipping source help must not skip placement help. */
    private fun pageTips(): List<UsageTip> {
        val all = UsageTipContent.forScreen(screen)
        if (screen != "add") return all
        val job = imports.snapshot()
        return all.filter { tip -> when {
            updateTarget != null || job.optString("updatePackage").isNotEmpty() -> tip.id == "update"
            job.length() == 0 -> tip.id == "source"
            job.optString("phase") == "review" -> tip.id in listOf("placement", "verdict")
            else -> false
        } }
    }

    private fun descendants(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()
    /** Matches the same control across redraws: its label, or a text field's hint. */
    private fun identity(v: View): String? = when {
        v is EditText -> "edit:${v.hint}"
        !v.contentDescription.isNullOrEmpty() -> "desc:${v.contentDescription}"
        v is TextView && v.text.isNotEmpty() -> "text:${v.text}"
        else -> null
    }

    // --- layout helpers ------------------------------------------------------------------------

    private fun dp(value: Int) = ui.dp(value)
    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    /** Full width with the page's side margins. */
    private fun inset(top: Int = 0, bottom: Int = 16, side: Int = 16) = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(side), dp(top), dp(side), dp(bottom)) }
    /** Landscape phones: a fixed action bar would leave the content about one row at large font sizes. */
    private fun shortWindow() = resources.configuration.screenHeightDp < 480
    /** Narrow or very large text: side-by-side buttons stack instead. */
    private fun narrow() = resources.configuration.let { it.screenWidthDp / maxOf(1f, it.fontScale) < 330 }
    private fun bottom(): LinearLayout = bottomBar ?: content
    private fun bottomAction(title: String, kind: Kind = Kind.FILLED, icon: Int? = null, enabled: Boolean = true, block: () -> Unit) =
        bottom().addView(ui.button(title, kind, icon, block).apply { isEnabled = enabled && !busy },
            if (bottomBar == null) inset(top = 4, bottom = 4) else LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    private fun contentHeading(view: TextView) { view.isAccessibilityHeading = true; headingView = view }
    private fun note(text: String, top: Int = 4) = content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(dp(24), dp(top), dp(24), dp(8))
        addView(ui.icon(R.drawable.ic_info, ui.muted, 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12); topMargin = dp(1) })
        addView(ui.label(text, 14f, ui.muted), weighted())
    })
    private fun footnote(text: String) = content.addView(ui.label(text, 13f, ui.muted).apply { setPadding(dp(32), dp(4), dp(32), dp(8)) })
    private fun centerMessage(title: String, body: String? = null) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(48), dp(32), dp(24))
        addView(ui.label(title, 18f, ui.ink, 700).apply { gravity = Gravity.CENTER })
        body?.let { addView(ui.label(it, 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }) }
    }
    /** A grouped card of rows separated by inset dividers. */
    private fun group(vararg rows: View?, top: Int = 0) = ui.card().apply {
        rows.filterNotNull().forEachIndexed { index, row -> if (index > 0) addView(ui.divider()); addView(row) }
    }.also { content.addView(it, inset(top = top, bottom = 20)) }
    private fun section(title: String) = content.addView(ui.sectionLabel(title))
    private fun name(guest: Guest) = guest.displayName.ifBlank { guest.label.toString() }
    private fun instanceLine(guest: Guest) = L.text("${guest.label} · 副本 ${guest.badge}", "${guest.label} · Instance ${guest.badge}")
    private fun running(guest: Guest) = runtime[guest.vuid.value]?.getBoolean("running") == true

    // --- toolbar -------------------------------------------------------------------------------

    private fun toolbar(): View? {
        if (screen == "welcome" && !introduced()) return null
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPadding(dp(8), dp(8), dp(8), 0) }
        val title: TextView
        if (screen == "library" && searching) {
            bar.addView(ui.iconButton(R.drawable.ic_back, L.text("退出搜索", "Close search")) { searching = false; query = ""; draw() })
            val field = ui.input(L.text("搜索副本名称或应用", "Search instances or apps"), query, filled = true).apply {
                addTextChangedListener(watcher { query = it; renderList() })
            }
            bar.addView(field, weighted().apply { marginEnd = dp(8) })
            if (query.isEmpty()) field.post { if (field.requestFocus()) getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(field, 0) }
            return bar
        }
        if (screen == "library") {
            bar.addView(logo(), LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(12) })
            title = ui.label("Vessel", 22f, ui.ink, 700)
            bar.addView(title, weighted().apply { marginStart = dp(10) })
            if (guests.isNotEmpty()) bar.addView(ui.iconButton(R.drawable.ic_search, L.text("搜索副本", "Search instances")) { searching = true; draw() })
            bar.addView(ui.iconButton(R.drawable.ic_settings, L.text("设置", "Settings")) { navigate("settings") }.tipTarget("settings"))
        } else {
            bar.addView(ui.iconButton(R.drawable.ic_back, L.text("返回", "Back")) { goBack() })
            title = ui.label(screenTitle(), 18f, ui.ink, 500)
            bar.addView(title, weighted().apply { marginStart = dp(4) })
        }
        if (screen in UsageTipContent.screens && !busy && (screen != "add" || imports.snapshot().optString("phase") in listOf("", "review"))) bar.addView(ui.iconButton(R.drawable.ic_help, L.text("本页操作提示", "Tips for this page")) {
            currentFocus?.clearFocus()
            (content.parent?.parent as? View)?.requestFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(window.decorView.windowToken, 0)
            tips.replay()
        })
        title.tipTarget("page")
        title.isAccessibilityHeading = true; headingView = title
        return bar
    }
    private fun screenTitle() = when (screen) {
        "detail" -> L.text("副本详情", "Instance details")
        "add" -> if (updateTarget != null || imports.snapshot().optString("updatePackage").isNotEmpty()) L.text("更新应用", "Update app") else L.text("添加应用", "Add app")
        "settings" -> L.text("设置", "Settings")
        "notify" -> L.text("消息提醒检查", "Message alerts check")
        "network" -> L.text("网络隔离", "Network isolation")
        "diagnostics" -> L.text("故障诊断", "Diagnostics")
        "welcome" -> L.text("使用引导", "Getting started")
        "space", "spaceSetup" -> L.space("manage_entry")
        "spaceDetail" -> L.text("副本详情", "Instance details")
        "spaceDone" -> L.text("添加应用", "Add app")
        else -> "Vessel"
    }
    /** The launcher icon's mark (two overlapping app tiles), in its own colors. */
    private fun logo() = ImageView(this).apply { setImageResource(R.drawable.ic_brand_mark); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private fun watcher(changed: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed(s.toString()) }
        override fun afterTextChanged(s: Editable?) {}
    }

    // --- home ----------------------------------------------------------------------------------

    private fun libraryScreen() {
        if (!searching) {
            if (engineChecked && !engineReady) content.addView(ui.banner(Tone.DANGER, R.drawable.ic_alert, L.text("运行环境需要检查", "Runtime needs attention"),
                L.text("这台手机的系统接口有变化，副本可能无法打开。", "System interfaces on this phone have changed; instances may not open."),
                listOf(ui.button(L.text("查看详情", "View details"), Kind.TEXT) { deviceHelp() })), inset(top = 4, bottom = 10))
            imports.snapshot().takeIf { it.length() != 0 }?.let { content.addView(importCard(it), inset(top = 4, bottom = 10)) }
            if (spaceStatus().removedNotice) content.addView(ui.banner(Tone.WARNING, R.drawable.ic_alert, L.space("library_space_removed"), null, listOf(
                ui.button(L.text("知道了", "OK"), Kind.TEXT) { space = space?.copy(status = SpaceSync.noticesShown(this), rows = emptyList()); draw() }.apply { setTextColor(ui.warningStrong) })), inset(top = 4, bottom = 10))
            if (needsNotificationPrompt()) content.addView(ui.banner(Tone.ACCENT, R.drawable.ic_bell, L.text("开启通知，才能收到副本里的新消息", "Turn on notifications to get messages from instances"),
                L.text("副本的消息提醒都由 Vessel 发出。", "Vessel posts the alerts for every instance."), listOf(
                    ui.button(L.text("暂不", "Not now"), Kind.TEXT) { prefs.edit().putBoolean("notifyCardDismissed", true).apply(); draw() },
                    ui.button(L.text("开启通知", "Turn on"), Kind.FILLED) { enableNotifications() }.apply { minHeight = dp(48); minimumHeight = dp(48) })), inset(top = 4, bottom = 10))
        }
        if (!loaded) { content.addView(centerMessage(loadingText())); return }
        val spaceRows = spaceRows()
        if (guests.isEmpty() && spaceRows.isEmpty() && !searching) { emptyState(); return }
        if (!searching) {
            val heading = ui.label(L.text("我的副本", "My instances") + " · ${guests.size + spaceRows.size}", 15f, ui.ink, 500).apply { isAccessibilityHeading = true }
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL or Gravity.END
                // The space filter appears once there is a system-space instance to tell apart (docs/09 §10).
                // An icon; its spoken label names the filter.
                if (spaceRows.isNotEmpty() || libraryFilter != "all") addView(ui.iconButton(R.drawable.ic_filter, L.space("filter_label", filterName(libraryFilter)),
                    if (libraryFilter == "all") ui.muted else ui.accent) {}.apply { setOnClickListener { filterMenu(it) } })
                addView(ui.button(if (sortByName) L.text("按名称", "By name") else L.text("最近使用", "Recently used"), Kind.TEXT) {}.apply {
                    setOnClickListener { sortMenu(it) }
                    setTextColor(ui.muted); textSize = 14f; setPadding(dp(12), 0, dp(10), 0)
                    setCompoundDrawablesRelative(null, null, getDrawable(R.drawable.ic_chevron_down)!!.mutate().apply { setBounds(0, 0, dp(18), dp(18)); setTint(ui.muted) }, null)
                    compoundDrawablePadding = dp(2)
                    contentDescription = L.text("排序：", "Sort: ") + text
                })
            }
            // Narrow for its text size: the controls take their own line rather than squeeze the count.
            content.addView(LinearLayout(this).apply {
                orientation = if (narrow()) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(4), dp(8), 0)
                if (narrow()) { addView(heading); addView(controls, LinearLayout.LayoutParams(-1, -2)) }
                else { addView(heading, weighted()); addView(controls) }
            })
        }
        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(4), dp(10), 0) }
        content.addView(grid)
        renderList()
        space?.takeIf { !it.live && spaceRows.isNotEmpty() && it.status.lastHandshakeAt > 0 && it.status.phase != SpacePhase.NOT_SET_UP }?.let {
            footnote(L.space("system_space") + " · " + L.space("library_last_known", whenText(it.status.lastHandshakeAt)))
        }
        if (!searching && !prefs.getBoolean("hintLongPress", false)) content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = ui.shape(ui.surface, 16, ui.line)
            setPadding(dp(16), dp(4), dp(4), dp(4))
            addView(ui.icon(R.drawable.ic_info, ui.accent, 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
            addView(ui.label(L.text("长按图标，可以重命名、添加到桌面或删除", "Touch and hold an icon to rename, add to home screen or delete"), 14f, ui.muted), weighted())
            addView(ui.iconButton(R.drawable.ic_close, L.text("不再提示", "Don't show again"), ui.muted) { prefs.edit().putBoolean("hintLongPress", true).apply(); draw() })
        }, inset(top = 16))
    }
    private fun sortMenu(anchor: View) = PopupMenu(this, anchor).apply {
        menu.add(0, 1, 0, L.text("最近使用", "Recently used")).isChecked = !sortByName
        menu.add(0, 2, 1, L.text("按名称", "By name")).isChecked = sortByName
        menu.setGroupCheckable(0, true, true)
        setOnMenuItemClickListener { item -> sortByName = item.itemId == 2; prefs.edit().putBoolean("sortName", sortByName).apply(); draw(); true }
        show()
    }

    /**
     * Fills the grid: pinned instances first, then the chosen order; the search filter applies while
     * searching. System-space instances follow the Vessel ones (they have no use history here), or
     * interleave by name when sorted by name.
     */
    private fun renderList() {
        val grid = grid ?: return
        if (screen != "library") return
        grid.removeAllViews()
        val text = query.trim()
        val order: Comparator<Guest> = if (sortByName) compareBy({ name(it).lowercase() }, { it.vuid.value })
            else compareByDescending<Guest> { runtime[it.vuid.value]?.getLong("lastUsed") ?: 0L }.thenBy { it.vuid.value }
        val shown = guests.filter { libraryFilter != "system" && (!searching || text.isEmpty() || listOf(it.label.toString(), it.displayName, it.pkg.packageName).any { v -> v.contains(text, ignoreCase = true) }) }
            .sortedWith(compareByDescending<Guest> { it.favorite } then order)
        val rows = spaceRows().filter { libraryFilter != "vessel" && (!searching || text.isEmpty() || listOf(it.label, it.displayName, it.packageName).any { v -> v.contains(text, ignoreCase = true) }) }
            .sortedBy { spaceName(it).lowercase() }
        if (shown.isEmpty() && rows.isEmpty()) { grid.addView(centerMessage(L.text("没有找到匹配的副本", "No matching instances"), L.text("试试应用名、副本名称或包名。", "Try an app name, instance name or package name."))); return }
        // Pinned instances lead in either order; by name, the rest of both spaces interleave.
        val items = if (sortByName) shown.filter { it.favorite }.map(::cell) +
            (shown.filter { !it.favorite }.map { name(it) to cell(it) } + rows.map { spaceName(it) to spaceCell(it) }).sortedBy { it.first.lowercase() }.map { it.second }
            else shown.map(::cell) + rows.map(::spaceCell)
        val cells = items + if (searching) emptyList() else listOf(addCell())
        val columns = resources.configuration.let { ((it.screenWidthDp - 20) / (84 * maxOf(1f, it.fontScale))).toInt().coerceIn(2, 6) }
        cells.chunked(columns).forEach { cellsInRow ->
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                cellsInRow.forEach { addView(it, weighted()) }
                repeat(columns - cellsInRow.size) { addView(Space(this@LibraryActivity), LinearLayout.LayoutParams(0, 1, 1f)) }
            })
        }
    }

    private fun cell(guest: Guest): View {
        val id = guest.vuid.value
        val launching = launches.containsKey(id)
        val failed = launchErrors.containsKey(id) && !launching
        val blocked = guest.pendingDeletion || guest.maintenance != null
        val active = !blocked && !launching && running(guest)
        val state = when {
            launching -> L.text("正在打开", "Opening")
            failed -> L.text("打开失败", "Couldn't open")
            guest.pendingDeletion -> L.text("删除未完成", "Removal unfinished")
            guest.maintenance == "update" -> L.text("更新未完成", "Update unfinished")
            guest.maintenance != null -> L.text("操作未完成", "Unfinished")
            else -> null
        }
        val tone = when { launching -> Tone.ACCENT; failed -> Tone.DANGER; else -> Tone.WARNING }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(8), dp(2), dp(10))
            isClickable = true; isFocusable = true; ui.pressable(this, null, 18)
            ui.asButton(this, click = if (blocked) L.text("查看详情", "view details") else L.text("打开", "open"), longClick = L.text("更多操作", "more actions"))
            addView(ui.appIcon(guest.icon, name(guest), 58, guest.badge, ui.background, mark = if (failed) Tone.DANGER else if (blocked) Tone.WARNING else null, dim = blocked || launching, spinner = launching))
            addView(ui.label(name(guest), 13f).apply {
                gravity = Gravity.CENTER
                if (active) { setCompoundDrawablesRelative(ui.dot(ui.running), null, null, null); compoundDrawablePadding = dp(4) }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
            state?.let { addView(ui.label(it, 12f, ui.tint(tone)).apply { gravity = Gravity.CENTER }) }
            contentDescription = listOfNotNull(name(guest), instanceLine(guest), if (active) L.text("正在运行", "Running") else state).joinToString(L.text("，", ", "))
            setOnClickListener { when { blocked -> showDetails(guest); failed -> launchFail(guest); launching -> Unit; else -> launch(guest) } }
            tipTarget("instance")
            setOnLongClickListener { sheet(guest); true }
        }
    }
    private fun addCell() = LinearLayout(this).tipTarget("add").apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(8), dp(2), dp(10))
        isClickable = true; isFocusable = true; ui.pressable(this, null, 18); ui.asButton(this)
        contentDescription = L.text("添加应用", "Add app")
        addView(FrameLayout(this@LibraryActivity).apply {
            addView(FrameLayout(this@LibraryActivity).apply {
                background = ui.shape(ui.surface, 17, ui.dashed, dash = true)
                addView(ui.icon(R.drawable.ic_add, ui.accent, 26), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            }, FrameLayout.LayoutParams(dp(58), dp(58)).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
        })
        addView(ui.label(L.text("添加", "Add"), 13f, ui.onAccentSoft, 500).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
        setOnClickListener { startAdd() }
    }
    private fun emptyState() {
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(72), dp(32), dp(24))
            addView(FrameLayout(this@LibraryActivity).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                fun at(view: View, size: Int, left: Int, top: Int) = addView(view, FrameLayout.LayoutParams(dp(size), dp(size)).apply { leftMargin = dp(left); topMargin = dp(top) })
                at(View(this@LibraryActivity).apply { background = ui.shape(ui.surface, 21, ui.line) }, 72, 12, 22)
                at(FrameLayout(this@LibraryActivity).apply {
                    background = ui.shape(ui.surface, 21, ui.dashed, dash = true)
                    addView(ui.icon(R.drawable.ic_add, ui.accent, 30), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
                }, 72, 84, 22)
                for ((badge, left) in listOf(1 to 70, 2 to 142)) at(ui.label("$badge", 12f, Color.WHITE, 700).apply {
                    gravity = Gravity.CENTER; setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f); background = ui.oval(ui.badgeColor(badge), ui.background)
                }, 26, left, 80)
            }, LinearLayout.LayoutParams(dp(168), dp(112)))
            addView(ui.label(L.text("还没有副本", "No instances yet"), 22f, ui.ink, 700).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true; setPadding(0, dp(28), 0, 0) })
            addView(ui.label(L.text("从手机上已经装好的应用里选一个，为另一个账号单独建一份。", "Pick an app already on your phone and make a separate copy for another account."), 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(28)) })
            addView(ui.button(L.text("添加第一个应用", "Add your first app"), Kind.FILLED, R.drawable.ic_add) { startAdd() }.apply { isEnabled = !busy }.tipTarget("add"), LinearLayout.LayoutParams(-2, -2))
        })
    }
    /** The running or unfinished import, shown on the home screen until it is done or cancelled. */
    private fun importCard(job: JSONObject): View {
        val phase = job.optString("phase")
        val updating = job.optString("updatePackage").isNotEmpty()
        val label = job.optString("label").ifBlank { L.text("应用", "app") }
        val running = imports.running
        val (title, body) = when {
            phase == "review" -> (if (updating) L.text("$label 的更新等待确认", "$label update waiting for you") else L.text("$label 等待确认添加", "$label is ready to add")) to L.text("点按查看兼容情况并确认", "Tap to review and confirm")
            phase == "success" -> (if (updating) L.text("$label 已更新", "$label updated") else L.text("$label 已添加", "$label added")) to L.text("点按查看", "Tap to view")
            phase in listOf("failed", "commit_failed") -> (if (updating) L.text("更新没有完成", "Update didn't finish") else L.text("添加没有完成", "Import didn't finish")) to L.text("点按查看原因并重试", "Tap to see why and retry")
            phase == "cancelling" -> L.text("正在取消", "Cancelling") to null
            !running -> (if (updating) L.text("更新被中断了", "Update interrupted") else L.text("添加被中断了", "Import interrupted")) to L.text("点按继续", "Tap to continue")
            else -> (if (updating) L.text("正在更新 $label", "Updating $label") else L.text("正在添加 $label", "Adding $label")) to phaseText(phase)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(12), dp(12), dp(12))
            isClickable = true; isFocusable = true; ui.pressable(this, ui.surface, 18); ui.asButton(this)
            contentDescription = listOfNotNull(title, body).joinToString(L.text("，", ", "))
            addView(ui.appIcon(importIcon(job), label, 40), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.label(title, 15f, if (phase in listOf("failed", "commit_failed")) ui.danger else ui.ink, 500))
                body?.let { addView(ui.label(it, 13f, ui.muted)) }
                if (running) addView(ui.progress(), LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(8) })
            }, weighted())
            addView(ui.icon(R.drawable.ic_chevron_right, ui.faint, 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
            setOnClickListener { navigate("add") }
        }
    }
    private fun phaseText(phase: String) = when (phase) {
        "reading" -> L.text("读取安装包…", "Reading APKs…")
        "checking" -> L.text("检查兼容性…", "Checking compatibility…")
        "installing" -> L.text("正在创建…", "Creating…")
        else -> null
    }
    /** The imported app's icon: from the phone app or the copied APKs, loaded once per import. */
    private fun importIcon(job: JSONObject): Drawable? {
        val id = job.optString("id").ifEmpty { return null }
        if (importIcons.containsKey(id)) return importIcons[id]
        val path = job.optJSONArray("apks")?.optString(0)?.takeIf { it.isNotEmpty() }
            ?: job.optJSONArray("sources")?.optString(0)?.takeIf { !job.optBoolean("uris") && it.isNotEmpty() } ?: return null
        importIcons[id] = null
        io.execute {
            val icon = runCatching {
                @Suppress("DEPRECATION") val info = checkNotNull(packageManager.getPackageArchiveInfo(path, 0)?.applicationInfo)
                info.sourceDir = path; info.publicSourceDir = path
                packageManager.getApplicationIcon(info)
            }.getOrNull()
            if (icon != null) post { importIcons[id] = icon; draw() }
        }
        return null
    }
    private fun needsNotificationPrompt() = Build.VERSION.SDK_INT >= 33 && loaded && guests.isNotEmpty() && !prefs.getBoolean("notifyCardDismissed", false) &&
        checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    /** Asks once in the app; after a refusal the system only allows it from its own settings page. */
    private fun enableNotifications() {
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED &&
            (!prefs.getBoolean("notifyAsked", false) || shouldShowRequestPermissionRationale(permission))) {
            prefs.edit().putBoolean("notifyAsked", true).apply(); requestPermissions(arrayOf(permission), 12)
        } else openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }
    private fun openSettings(intent: Intent) {
        runCatching { startActivity(intent) }.recoverCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            .onFailure { toastDialog(L.text("无法打开系统设置，请在系统设置的应用列表中找到 Vessel。", "Cannot open system settings. Find Vessel in the system's app list.")) }
    }

    // --- sheets --------------------------------------------------------------------------------

    /** A bottom sheet: rounded panel at the screen's bottom edge, scrolling at large font sizes. */
    private fun bottomSheet(build: (LinearLayout, () -> Unit) -> Unit): Dialog {
        val sheet = Dialog(this)
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(16)) }
        body.addView(View(this).apply { background = ui.shape(ui.outline, 2); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6); bottomMargin = dp(14) })
        build(body) { sheet.dismiss() }
        val radius = dp(28).toFloat()
        val panel = ScrollView(this).apply {
            addView(body); clipToOutline = true
            background = GradientDrawable().apply { setColor(ui.surface); cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f) }
            setOnApplyWindowInsetsListener { v, insets -> v.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.navigationBars()).bottom); insets }
        }
        sheet.setContentView(panel)
        sheet.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)); setGravity(Gravity.BOTTOM); setDimAmount(0.48f)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        sheet.setOnShowListener { sheet.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        return sheet
    }
    private fun sheetRow(body: LinearLayout, icon: Int, title: String, subtitle: String? = null, danger: Boolean = false, action: () -> Unit) =
        body.addView(ui.row(icon, title, subtitle, if (danger) ui.danger else ui.iconInk, if (danger) ui.danger else ui.ink, action = action).apply { setPaddingRelative(dp(24), paddingTop, dp(24), paddingBottom) })

    /** The long-press menu of one instance. */
    private fun sheet(guest: Guest) {
        val blocked = guest.pendingDeletion || guest.maintenance != null
        val active = !blocked && running(guest)
        show("sheet:${guest.vuid.value}", bottomSheet { body, close ->
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(18), 0, dp(20), dp(16))
                addView(ui.appIcon(guest.icon, name(guest), 48, guest.badge, ui.surface), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
                addView(LinearLayout(this@LibraryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(ui.label(name(guest), 18f, ui.ink, 700).apply { isAccessibilityHeading = true })
                    addView(ui.label(instanceLine(guest), 14f, ui.muted))
                }, weighted())
                if (active) addView(ui.statusChip(L.text("运行中", "Running"), Tone.SUCCESS, withDot = true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
            })
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), dp(12))
                fun quick(icon: Int, title: String, action: () -> Unit) = addView(quickAction(icon, title) { close(); action() }, weighted())
                if (!blocked) {
                    quick(R.drawable.ic_home_add, L.text("添加到桌面", "Add to home screen")) { addShortcut(guest) }
                    quick(R.drawable.ic_edit, L.text("重命名", "Rename")) { rename(guest) }
                    quick(R.drawable.ic_pin, if (guest.favorite) L.text("取消置顶", "Unpin") else L.text("置顶", "Pin")) { mutate(L.text("正在保存…", "Saving…")) { library.updateProfile(guest, favorite = !guest.favorite) } }
                }
                quick(R.drawable.ic_info, L.text("副本详情", "Details")) { showDetails(guest) }
                if (blocked) repeat(3) { addView(Space(this@LibraryActivity), LinearLayout.LayoutParams(0, 1, 1f)) }
            })
            body.addView(ui.divider(24).apply { (layoutParams as LinearLayout.LayoutParams).apply { marginEnd = dp(24); bottomMargin = dp(8) } })
            if (!blocked && guests.count { it.pkg.packageName == guest.pkg.packageName } < 2)
                sheetRow(body, R.drawable.ic_copy_add, L.text("再创建一个副本", "Create another instance"), L.text("用另一个账号登录 ${guest.label}", "Sign in to ${guest.label} with another account")) { close(); createSecond(guest) }
            if (active) sheetRow(body, R.drawable.ic_stop, L.text("结束运行", "End run"), L.text("保留账号和数据，随时可以再打开", "Keeps accounts and data; open it again any time")) { close(); confirmMaintenance(guest, "stop") }
            sheetRow(body, R.drawable.ic_delete, if (guest.pendingDeletion) L.text("重试删除", "Retry removal") else L.text("删除副本", "Delete instance"), danger = true) { close(); confirmRemove(guest) }
        })
    }
    private fun quickAction(icon: Int, title: String, action: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(6), dp(2), dp(6))
        isClickable = true; isFocusable = true; ui.pressable(this, null, 16); ui.asButton(this); contentDescription = title
        addView(FrameLayout(this@LibraryActivity).apply {
            background = ui.oval(ui.tonal)
            addView(ui.icon(icon, ui.iconInk), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        addView(ui.label(title, 13f).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        setOnClickListener { action() }
    }

    /** What went wrong opening an instance, with the next steps that can fix it. */
    private fun launchFail(guest: Guest) {
        val error = launchErrors[guest.vuid.value] ?: return
        show("fail:${guest.vuid.value}", bottomSheet { body, close ->
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(4), dp(32), dp(20))
                addView(ui.appIcon(guest.icon, name(guest), 64, guest.badge, ui.surface, mark = Tone.DANGER))
                addView(ui.label(L.text("${name(guest)} 没能打开", "${name(guest)} didn't open"), 20f, ui.ink, 700).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true; setPadding(0, dp(14), 0, 0) })
                addView(ui.label(launchMessage(error), 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
            })
            fun action(title: String, kind: Kind, block: () -> Unit) = body.addView(ui.button(title, kind) { close(); block() }, inset(top = 0, bottom = 8))
            action(L.text("再试一次", "Try again"), Kind.FILLED) { launch(guest) }
            if (error != "capacity") action(L.text("结束运行后重试", "End run and retry"), Kind.TONAL) {
                mutate(L.text("正在结束运行…", "Ending run…"), operation = "stop", then = { guests.firstOrNull { it.vuid == guest.vuid }?.let(::launch) }) { library.maintain(guest, "stop") }
            }
            action(L.text("还是不行？查看帮助", "Still stuck? Get help"), Kind.TEXT) { navigate("diagnostics") }
        })
    }

    // --- add, import and update ----------------------------------------------------------------

    private fun startAdd() { updateTarget = null; phoneApps = null; phoneAppsError = null; appQuery = ""; navigate("add") }

    private fun addScreen() {
        val job = imports.snapshot()
        if (job.length() != 0) { importScreen(job); return }
        if (updateTarget != null) { updateSource(); return }
        content.addView(ui.input(L.text("搜索手机上的应用", "Search apps on this phone"), appQuery, filled = true).apply {
            setCompoundDrawablesRelative(getDrawable(R.drawable.ic_search)!!.mutate().apply { setBounds(0, 0, dp(20), dp(20)); setTint(ui.muted) }, null, null, null)
            compoundDrawablePadding = dp(12)
            addTextChangedListener(watcher { appQuery = it; renderPhoneApps() })
        }, inset(top = 4, bottom = 12))
        group(ui.row(R.drawable.ic_file, L.text("从安装包文件添加", "Add from an APK file"), L.text("APK、APKS、XAPK 或拆分安装包", "APK, APKS, XAPK or split APKs"), chevron = true) { pickApk() }.tipTarget("source"))
        appRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(appRows)
        renderPhoneApps()
        if (phoneApps == null && !loadingApps) loadPhoneApps()
    }
    private fun loadPhoneApps() {
        loadingApps = true; phoneAppsError = null
        io.execute {
            val result = runCatching {
                packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .map { it.activityInfo.applicationInfo }.filter { it.packageName != packageName && it.packageName != SpaceOwner.PLAY_STORE }
                    .distinctBy { it.packageName }
                    // A no-break space in a label (some apps ship one) would force a mid-word break at large text sizes.
                    .map { PhoneApp(it, packageManager.getApplicationLabel(it).toString().replace('\u00a0', ' '), runCatching { packageManager.getApplicationIcon(it) }.getOrNull(),
                        preinstalled = SpacePlacement.isPreinstalled(it.flags)) }
                    .sortedBy { it.label.lowercase() }
            }
            post {
                loadingApps = false
                result.onSuccess { phoneApps = it }.onFailure { phoneAppsError = L.text("无法读取手机上的应用：", "Cannot read the phone's apps: ") + L.error(it.message.orEmpty()) }
                if (screen == "add") renderPhoneApps()
            }
        }
    }
    private fun renderPhoneApps() {
        val rows = appRows ?: return
        if (screen != "add") return
        rows.removeAllViews()
        val apps = phoneApps
        when {
            apps == null && phoneAppsError != null -> rows.addView(centerMessage(phoneAppsError!!, L.text("也可以从安装包文件添加。", "You can also add from an APK file.")))
            apps == null -> rows.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(32), dp(24), dp(24))
                addView(ui.spinner(20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
                addView(ui.label(L.text("正在读取手机上的应用…", "Reading apps on this phone…"), 15f, ui.muted))
            })
            else -> {
                val text = appQuery.trim()
                val matching = apps.filter { text.isEmpty() || it.label.contains(text, true) || it.info.packageName.contains(text, true) }
                val shown = matching.filter { !it.preinstalled }
                // Preinstalled apps only go into the system space in one tap (docs/09 §7); listed when the phone can have one.
                val preinstalled = matching.filter { it.preinstalled }.takeIf { spaceStatus().phase != SpacePhase.UNAVAILABLE }.orEmpty()
                rows.addView(ui.sectionLabel(L.text("手机上的应用 · ${shown.size}", "Apps on this phone · ${shown.size}")))
                if (shown.isEmpty()) rows.addView(centerMessage(if (apps.isEmpty()) L.text("没有找到可添加的手机应用", "No phone apps to add") else L.text("没有匹配的应用", "No matching apps"),
                    if (apps.isEmpty()) L.text("也可以从安装包文件添加。", "You can also add from an APK file.") else null))
                else rows.addView(ui.card().apply { shown.forEachIndexed { i, app -> if (i > 0) addView(ui.divider(72)); addView(phoneAppRow(app)) } }, inset())
                if (preinstalled.isNotEmpty()) {
                    rows.addView(ui.sectionLabel(L.space("add_preinstalled_section", preinstalled.size)))
                    rows.addView(ui.card().apply { preinstalled.forEachIndexed { i, app -> if (i > 0) addView(ui.divider(72)); addView(phoneAppRow(app)) } }, inset(bottom = 8))
                    rows.addView(ui.label(L.space("add_preinstalled_note"), 13f, ui.muted).apply { setPadding(dp(32), 0, dp(32), dp(8)) })
                }
            }
        }
    }
    private fun phoneAppRow(app: PhoneApp): View {
        val existing = guests.filter { it.pkg.packageName == app.info.packageName }
        val full = existing.size >= 2
        val note = if (existing.isEmpty()) null else if (full) L.text("已有 2 个副本，已达上限", "Has 2 instances, the limit") else L.text("已有 1 个副本", "Has 1 instance")
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPaddingRelative(dp(10), dp(8), dp(20), dp(8))
            contentDescription = listOfNotNull(app.label, note).joinToString(L.text("，", ", "))
            addView(ui.appIcon(app.icon, app.label, 40).apply { alpha = if (full) 0.5f else 1f }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.label(app.label, 16f, if (full) ui.muted else ui.ink))
                note?.let { addView(ui.label(it, 13f, ui.muted)) }
            }, weighted())
            if (!full) {
                addView(ui.icon(R.drawable.ic_add, ui.accent, 22), LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(8) })
                isClickable = true; isFocusable = true; ui.pressable(this, null, 0); ui.asButton(this, click = L.text("添加", "add"))
                // A second instance shares the installed version, so it needs no APK copy.
                setOnClickListener { placementChoice = null; existing.firstOrNull()?.takeIf { !app.preinstalled }?.let(::createSecond) ?: beginImport(GuestLibrary.installedApks(app.info).map { it.path }, false) }
            } else isFocusable = true
        }
    }
    /** Where the new version comes from: the same app updated on the phone, or an APK file. */
    private fun updateSource() {
        val target = updateTarget ?: return
        val guest = guests.firstOrNull { it.pkg.packageName == target }
        val count = guests.count { it.pkg.packageName == target }
        headingView?.tipTarget("update")
        appHeader(guest?.icon, guest?.label ?: target, L.text("当前版本 ${guest?.pkg?.versionName ?: guest?.pkg?.versionCode ?: ""} · $count 个副本会一起更新", "Current ${guest?.pkg?.versionName ?: guest?.pkg?.versionCode ?: ""} · $count ${if (count == 1) "instance updates" else "instances update"} together"))
        val phone = runCatching { packageManager.getPackageInfo(target, 0) }.getOrNull()
        group(
            phone?.applicationInfo?.let { info -> ui.row(R.drawable.ic_update, L.text("使用手机上的版本", "Use the version on this phone"), L.text("版本 ${phone.versionName ?: phone.longVersionCode}", "Version ${phone.versionName ?: phone.longVersionCode}"), chevron = true) {
                beginImport(GuestLibrary.installedApks(info).map { it.path }, false)
            } },
            ui.row(R.drawable.ic_file, L.text("从安装包文件更新", "Update from an APK file"), L.text("APK、APKS、XAPK 或拆分安装包", "APK, APKS, XAPK or split APKs"), chevron = true) { pickApk() },
        )
        note(L.text("更新前会检查开发者签名和版本，确认后才会开始。各个副本的账号和数据都会保留。", "The developer signature and version are checked first, and nothing changes until you confirm. Each instance keeps its accounts and data."))
    }
    private fun appHeader(icon: Drawable?, label: CharSequence, subtitle: String, badge: Int? = null) = content.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(4), dp(20), dp(20))
        addView(ui.appIcon(icon, label, 60, badge), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
        addView(LinearLayout(this@LibraryActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.label(label, 22f, ui.ink, 700).also(::contentHeading))
            addView(ui.label(subtitle, 14f, ui.muted))
        }, weighted())
    })

    private fun importScreen(job: JSONObject) {
        val phase = job.optString("phase")
        when {
            phase == "review" -> reviewPage(job)
            phase == "success" -> donePage(job)
            phase in listOf("failed", "commit_failed") -> failedPage(job, phase)
            else -> progressPage(job, phase)
        }
    }
    private fun progressPage(job: JSONObject, phase: String) {
        val updating = job.optString("updatePackage").isNotEmpty()
        val running = imports.running
        val interrupted = !running && phase != "cancelling"
        val label = job.optString("label")
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(32), dp(24), dp(24))
            addView(FrameLayout(this@LibraryActivity).apply {
                if (!interrupted) addView(android.widget.ProgressBar(this@LibraryActivity).apply { isIndeterminate = true; indeterminateTintList = android.content.res.ColorStateList.valueOf(ui.accent) }, FrameLayout.LayoutParams(-1, -1))
                addView(ui.appIcon(importIcon(job), label.ifBlank { "?" }, 64), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(112), dp(112)))
            addView(ui.label(when {
                phase == "cancelling" -> L.text("正在取消", "Cancelling")
                interrupted -> if (updating) L.text("更新被中断了", "Update interrupted") else L.text("添加被中断了", "Import interrupted")
                phase == "installing" -> if (updating) L.text("正在更新副本", "Updating instances") else L.text("正在创建副本", "Creating instance")
                else -> L.text("正在检查安装包", "Checking APKs")
            }, 22f, ui.ink, 700).apply { gravity = Gravity.CENTER; setPadding(0, dp(20), 0, 0) }.also(::contentHeading))
            listOf(label, job.optString("name")).filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                addView(ui.label(it, 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
            }
        })
        val stage = when (phase) { "reading" -> 0; "installing" -> 2; else -> 1 }
        val steps = listOf(L.text("读取安装包", "Read APKs"), L.text("检查兼容性", "Check compatibility"), if (updating) L.text("更新副本", "Update instances") else L.text("创建副本", "Create instance"))
        content.addView(ui.card().apply {
            setPadding(dp(20), dp(8), dp(20), dp(8))
            steps.forEachIndexed { index, step -> addView(stepRow(index, step, when { index < stage -> 0; index == stage -> 1; else -> 2 }, running && phase != "cancelling")) }
        }, inset())
        if (interrupted) {
            note(L.text("上次操作被中断。继续时会检查已保存的任务，避免重复创建副本。", "The previous operation was interrupted. Continuing checks the saved task to avoid creating a duplicate instance."))
            bottomAction(if (updating) L.text("继续更新", "Continue update") else L.text("继续添加", "Continue import")) { if (phase == "installing") imports.commit() else imports.prepare(); draw() }
        } else if (phase != "cancelling") {
            note(if (phase == "installing") L.text("正在提交应用和数据目录，这一步不能取消。回到首页也会继续。", "Committing the app and its data directories; this step can't be cancelled. It continues if you go back.")
                else L.text("可以先回到首页，添加会在后台继续。", "You can go back; this continues in the background."))
            bottomAction(L.text("回到首页", "Back to home"), Kind.TONAL) { navigate("library") }
        }
        if (phase != "installing" && phase != "cancelling") bottomAction(if (updating) L.text("取消更新", "Cancel update") else L.text("取消添加", "Cancel import"), Kind.TEXT) { cancelImport() }
    }
    /** One step of an import: done (check), current (spinner) or still to come (number). */
    private fun stepRow(index: Int, title: String, state: Int, active: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52)
        val marker = FrameLayout(this@LibraryActivity).apply {
            background = ui.oval(when (state) { 0 -> ui.successSoft; 1 -> ui.accentSoft; else -> ui.tonal })
            when {
                state == 0 -> addView(ui.icon(R.drawable.ic_check, ui.success, 16), FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
                state == 1 && active -> addView(ui.spinner(18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                else -> addView(TextView(this@LibraryActivity).apply { text = "${index + 1}"; setTextColor(ui.muted); setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f); gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            }
        }
        addView(marker, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
        addView(ui.label(title, 16f, if (state == 2) ui.muted else ui.ink, if (state == 1) 500 else 400), weighted())
        contentDescription = title + L.text("，", ", ") + when (state) { 0 -> L.text("已完成", "done"); 1 -> L.text("进行中", "in progress"); else -> L.text("未开始", "not started") }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private fun reviewPage(job: JSONObject) {
        val updating = job.optString("updatePackage").isNotEmpty()
        val allowed = job.optBoolean("allowed")
        val source = if (job.optBoolean("uris")) L.text("来自安装包文件", "From an APK file") else L.text("来自手机上的应用", "From an app on this phone")
        val splits = job.optInt("splits")
        // A zero-width space after each separator lets a long version ("messages.android_20261007_04_RC00…") wrap there.
        val version = job.optString("version").replace(Regex("([._-])"), "$1\u200B")
        appHeader(importIcon(job), job.optString("label", job.optString("package")), listOfNotNull(L.text("版本 $version", "Version $version"), source,
            if (splits > 0) L.text("含 $splits 个拆分包", "$splits split APKs") else null).joinToString(" · "))
        val status = runCatching { CapabilityStatus.valueOf(job.optString("status")) }.getOrNull()
        val details = job.optJSONArray("details")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        if (status == null || (updating && !job.has("oldVersion"))) {
            // A review saved by an earlier version carries only its text.
            content.addView(ui.label(job.optString(if (L.english) "reviewEn" else "reviewZh", job.optString("review")), 15f, ui.muted).apply { setPadding(dp(24), 0, dp(24), dp(16)) })
        } else if (updating) updateReview(job, status, details)
        // The verdict is the Vessel space's; a system-space add shows the system's path instead (docs/09 §8.3).
        else if (chosenSpace(job) == "SYSTEM") { placementCard(job); return systemReview(job) }
        else { verdictCard(job, status, details); placementCard(job) }
        val count = job.optInt("count")
        if (!updating && count >= 2) content.addView(ui.banner(Tone.DANGER, R.drawable.ic_ban, L.text("这个应用已有 2 个副本", "This app already has 2 instances"),
            L.text("每个应用最多 2 个副本。请先删除一个再添加。", "Each app can have up to 2 instances. Delete one first.")), inset())
        else if (!updating && count == 1 && allowed) note(L.text("将为它创建第二个副本。两个副本共用同一个版本，安装包必须与已有版本一致。", "This creates a second instance. Both share one version, so the APKs must match the installed one."), top = 0)
        if (!updating && allowed) nameField(job.optString("name")) { imports.setName(it); importRevision = imports.revision }
        if (!updating) note(L.text("新副本是全新的，需要重新登录。手机原应用里的账号和数据不会被复制。", "A new instance starts empty and needs a new sign-in. Accounts and data in the phone's app are not copied."))
        if (allowed) bottomAction(if (updating) L.text("更新 ${job.optJSONArray("names")?.length() ?: count} 个副本", "Update ${job.optJSONArray("names")?.length() ?: count} instances") else L.text("添加副本", "Add instance")) {
            runCatching { imports.commit() }.onFailure { toastDialog(L.error(it.message.orEmpty()) + "\n" + L.text("无法添加", "Cannot add")) }; draw()
        } else if (!updating) bottomAction(L.text("选择其他应用", "Choose another app")) { cancelImport(); if (imports.snapshot().length() == 0) startAdd() }
        bottomAction(if (updating) L.text("暂不更新", "Not now") else L.text("取消", "Cancel"), Kind.TEXT) { cancelImport() }
    }
    private fun verdictCard(job: JSONObject, status: CapabilityStatus, details: List<String>) {
        val tone = when (status) { CapabilityStatus.SUPPORTED -> Tone.SUCCESS; CapabilityStatus.REFUSED -> Tone.DANGER; else -> Tone.WARNING }
        val title = when (status) {
            CapabilityStatus.SUPPORTED -> L.text("可以添加", "Ready to add")
            CapabilityStatus.PARTIAL -> L.text("可以添加，${details.size} 项功能用不了", "Can be added; ${details.size} ${if (details.size == 1) "feature doesn't" else "features don't"} work")
            CapabilityStatus.KNOWN_TO_DETECT -> L.text("可以添加，但应用可能识别出副本环境", "Can be added, but the app may detect the instance environment")
            CapabilityStatus.REFUSED -> L.text("这个应用无法添加", "This app can't be added")
        }
        val body = if (status == CapabilityStatus.SUPPORTED) L.text("安装包检查通过。实际能否正常使用，以打开后为准。", "The APK checks passed. Whether everything works is only known once you use it.") else CapabilityText.details(details)
        val apks = job.optJSONArray("apks")?.let { a -> ArrayList((0 until a.length()).map(a::getString)) }
        content.addView(ui.banner(tone, if (tone == Tone.SUCCESS) R.drawable.ic_shield_check else if (tone == Tone.DANGER) R.drawable.ic_ban else R.drawable.ic_shield_alert, title, body,
            listOfNotNull(apks?.let { paths -> ui.button(L.text("查看完整检查结果", "See all checks"), Kind.TEXT) { openCompatibility(paths) }.apply { setTextColor(ui.strong(tone)) } })).tipTarget("verdict"), inset())
    }
    private fun updateReview(job: JSONObject, status: CapabilityStatus, details: List<String>) {
        headingView?.tipTarget("update")
        if (status == CapabilityStatus.REFUSED || !job.optBoolean("allowed")) verdictCard(job, status, details)
        content.addView(ui.card().apply {
            setPadding(dp(20), dp(18), dp(20), dp(16))
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                fun version(caption: String, value: String, color: Int) = addView(LinearLayout(this@LibraryActivity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    addView(ui.label(caption, 13f, ui.muted).apply { gravity = Gravity.CENTER })
                    addView(ui.label(value, 22f, color, 700).apply { gravity = Gravity.CENTER })
                }, weighted())
                version(L.text("当前版本", "Current"), job.optString("oldVersion"), ui.muted)
                addView(ui.icon(R.drawable.ic_chevron_right, ui.faint, 22), LinearLayout.LayoutParams(dp(22), dp(22)))
                version(L.text("新版本", "New"), job.optString("newVersion"), ui.onAccentSoft)
            })
            addView(ui.divider(0), LinearLayout.LayoutParams(-1, maxOf(1, dp(1))).apply { topMargin = dp(16); bottomMargin = dp(12) })
            addView(ui.label(L.text("开发者签名一致，安装包完整", "Same developer signature; APK set complete"), 14f, ui.success).apply {
                setCompoundDrawablesRelative(getDrawable(R.drawable.ic_check_circle)!!.mutate().apply { setBounds(0, 0, dp(18), dp(18)); setTint(ui.success) }, null, null, null)
                compoundDrawablePadding = dp(10); gravity = Gravity.CENTER_VERTICAL
            })
        }, inset())
        val names = job.optJSONArray("names"); val badges = job.optJSONArray("badges")
        val count = names?.length() ?: 0
        if (count > 0) {
            section(L.text("会一起更新的副本 · $count", "Instances updated together · $count"))
            val pkg = job.optString("updatePackage")
            content.addView(ui.card().apply {
                for (i in 0 until count) {
                    val badge = badges?.optInt(i) ?: (i + 1)
                    val guest = guests.firstOrNull { it.pkg.packageName == pkg && it.badge == badge }
                    if (i > 0) addView(ui.divider(72))
                    addView(LinearLayout(this@LibraryActivity).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPaddingRelative(dp(10), dp(6), dp(20), dp(6))
                        addView(ui.appIcon(guest?.icon, names.optString(i), 40, badge, ui.surface), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
                        addView(ui.label(names.optString(i).ifBlank { guest?.label ?: L.text("副本 $badge", "Instance $badge") }, 16f), weighted())
                        if (guest != null && running(guest)) addView(ui.label(L.text("运行中", "Running"), 13f, ui.success))
                    })
                }
            }, inset())
        }
        note(L.text("同一个应用的副本共用一个版本。更新前会先关闭正在运行的副本，各自的账号和数据都会保留。新版本运行后不能退回旧版本的数据。", "Instances of one app share one version. Running instances are closed first; each keeps its accounts and data. After the new version runs, data can't go back to the old one."), top = 0)
    }
    /** The instance name, with one-tap names for the common cases. */
    private fun nameField(value: String, changed: (String) -> Unit) {
        content.addView(ui.label(L.text("给副本起个名字（可选）", "Name this instance (optional)"), 14f, ui.muted, 500).apply { setPadding(dp(24), dp(4), dp(24), dp(8)) })
        val input = ui.input(L.text("例如：工作", "For example: Work"), value).apply {
            filters = arrayOf(InputFilter.LengthFilter(64)); addTextChangedListener(watcher(changed))
        }
        content.addView(input, inset(bottom = 8, side = 20))
        content.addView(nameChips(input), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }
    private fun nameChips(input: EditText) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(this@LibraryActivity).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), 0, dp(16), 0)
            for (name in listOf(L.text("工作", "Work"), L.text("生活", "Personal"), L.text("小号", "Alt"), L.text("备用", "Backup")))
                addView(ui.button(name, Kind.OUTLINED) { input.setText(name); input.setSelection(input.text.length) }.apply {
                    textSize = 14f; minHeight = dp(48); minimumHeight = dp(48); setPadding(dp(18), 0, dp(18), 0)
                    contentDescription = L.text("使用名称：$name", "Use the name $name")
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4); marginEnd = dp(4) })
        })
    }
    private fun donePage(job: JSONObject) {
        val updating = job.optString("updatePackage").isNotEmpty()
        val vuid = job.optInt("vuid", -1)
        val guest = guests.firstOrNull { it.vuid.value == vuid }
        // The import finished in the background: read the library once so the new instance can open.
        if (guest == null && reloadedFor != vuid) { reloadedFor = vuid; refresh() }
        val label = job.optString("label")
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(if (shortWindow()) 16 else 96), dp(32), dp(24))
            addView(FrameLayout(this@LibraryActivity).apply {
                addView(ui.appIcon(guest?.icon ?: importIcon(job), label, 96, guest?.badge), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                addView(FrameLayout(this@LibraryActivity).apply {
                    background = ui.oval(ui.running, ui.background)
                    addView(ui.icon(R.drawable.ic_check, Color.WHITE, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                }, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP or Gravity.START).apply { setMargins(dp(4), dp(4), 0, 0) })
            })
            val title = if (updating) L.text("已更新到 ${job.optString("newVersion", job.optString("version"))}", "Updated to ${job.optString("newVersion", job.optString("version"))}")
                else L.text("「${job.optString("name").ifBlank { label }}」已添加", "“${job.optString("name").ifBlank { label }}” added")
            addView(ui.label(title, 26f, ui.ink, 700).apply { gravity = Gravity.CENTER; setPadding(0, dp(28), 0, 0) }.also(::contentHeading))
            addView(ui.label(if (updating) L.text("所有副本都已使用新版本，各自的账号和数据都保留了。", "Every instance now runs the new version and kept its own accounts and data.")
                else L.text("$label · 副本 ${guest?.badge ?: 1} 已经准备好。\n第一次打开需要登录你的账号。", "$label · instance ${guest?.badge ?: 1} is ready.\nSign in when you first open it."), 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        })
        if (!updating) {
            bottomAction(L.text("立即打开", "Open now"), Kind.FILLED, R.drawable.ic_play, enabled = guest != null) { guest?.let { finishImport(); launch(it) } }
            bottomAction(L.text("添加到桌面", "Add to home screen"), Kind.TONAL, R.drawable.ic_home_add, enabled = guest != null) { guest?.let(::addShortcut) }
            bottomAction(L.text("完成", "Done"), Kind.TEXT) { finishImport() }
        } else {
            bottomAction(L.text("完成", "Done")) { finishImport() }
            if (guest != null) bottomAction(L.text("查看副本", "View instance"), Kind.TEXT) { imports.cancel(); showDetails(guest) }
        }
    }
    private fun finishImport() { imports.cancel(); updateTarget = null; screen = "library"; refresh(); draw() }
    private fun failedPage(job: JSONObject, phase: String) {
        val updating = job.optString("updatePackage").isNotEmpty()
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(if (shortWindow()) 16 else 72), dp(32), dp(24))
            addView(FrameLayout(this@LibraryActivity).apply {
                background = ui.oval(ui.dangerSoft)
                addView(ui.icon(R.drawable.ic_alert, ui.danger, 36), FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dp(80), dp(80)))
            addView(ui.label(if (updating) L.text("更新没有完成", "Update didn't finish") else L.text("添加没有完成", "Import didn't finish"), 22f, ui.ink, 700).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0) }.also(::contentHeading))
            addView(ui.label(L.error(job.optString("error")), 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        })
        bottomAction(L.text("重试", "Retry"), enabled = !imports.running) { if (phase == "commit_failed") imports.commit() else imports.prepare(); draw() }
        if (phase == "failed" && !imports.running) bottomAction(L.text("重新选择文件", "Select files again"), Kind.TONAL) {
            updateTarget = job.optString("updatePackage").takeIf { it.isNotEmpty() }
            imports.cancel(); draw(); pickApk()
        }
        bottomAction(if (updating) L.text("取消更新", "Cancel update") else L.text("取消添加", "Cancel import"), Kind.TEXT) { cancelImport() }
    }
    private fun cancelImport() {
        runCatching { imports.cancel() }.onFailure { toastDialog(L.error(it.message.orEmpty())); return }
        if (!imports.running) { screen = "library"; updateTarget = null; refresh() }
        draw()
    }
    private fun openCompatibility(paths: ArrayList<String>) = startActivity(Intent(this, CapabilityActivity::class.java)
        .putExtra(CapabilityActivity.EXTRA_APK_PATH, paths.first()).putStringArrayListExtra(CapabilityActivity.EXTRA_APK_PATHS, paths))

    // --- instance details ----------------------------------------------------------------------

    private fun detail() {
        val guest = guests.firstOrNull { it.vuid.value == selected }
        if (guest == null && !loaded) { content.addView(centerMessage(loadingText())); return }
        if (guest == null) {
            content.addView(centerMessage(L.text("副本已移除", "Instance removed"), L.text("返回首页查看现在的副本。", "Go back to see your instances.")))
            bottomAction(L.text("回到首页", "Back to home")) { navigate("library") }
            return
        }
        val id = guest.vuid.value
        val blocked = guest.pendingDeletion || guest.maintenance != null
        val active = !blocked && running(guest)
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(4), dp(8), dp(20))
            addView(ui.appIcon(guest.icon, name(guest), 72, guest.badge), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) })
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@LibraryActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(ui.label(name(guest), 24f, ui.ink, 700).also(::contentHeading), weighted())
                    if (!guest.pendingDeletion) addView(ui.iconButton(R.drawable.ic_edit, L.text("重命名", "Rename"), ui.muted) { rename(guest) })
                })
                addView(ui.label(instanceLine(guest) + if (guest.pendingDeletion) "" else L.text(" · 版本 ", " · Version ") + (guest.pkg.versionName ?: guest.pkg.versionCode), 14f, ui.muted))
                addView(ui.statusChip(runtimeLabel(id), if (active) Tone.SUCCESS else if (blocked) Tone.WARNING else Tone.NEUTRAL, withDot = active), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
            }, weighted())
        })
        launchErrors[id]?.takeIf { !launches.containsKey(id) }?.let { error ->
            content.addView(ui.banner(Tone.DANGER, R.drawable.ic_alert, L.text("上次没能打开", "Didn't open last time"), launchMessage(error),
                listOf(ui.button(L.text("再试一次", "Try again"), Kind.TEXT) { launch(guest) }.apply { setTextColor(ui.dangerStrong) })), inset())
        }
        if (guest.pendingDeletion) content.addView(ui.banner(Tone.WARNING, R.drawable.ic_alert, L.text("上次删除没有完成", "Removal didn't finish"),
            L.text("数据清理完成前，这个副本不能打开。", "This instance can't open until its data is cleaned up."),
            listOf(ui.button(L.text("重试删除", "Retry removal"), Kind.TEXT) { confirmRemove(guest) }.apply { setTextColor(ui.warningStrong); isEnabled = !busy })), inset())
        else if (guest.maintenance != null) content.addView(ui.banner(Tone.WARNING, R.drawable.ic_alert, L.text("上次操作还没完成", "The last operation didn't finish"),
            L.text("完成前不能打开这个副本。已有数据会按原来的操作范围处理。", "Finish it before opening. Data is handled within that operation's original scope."),
            listOf(ui.button(if (guest.maintenance == "update") L.text("查看更新任务", "View update task") else L.text("继续", "Continue: ") + operationName(guest.maintenance), Kind.TEXT) {
                if (guest.maintenance == "update") navigate("add") else maintain(guest, guest.maintenance)
            }.apply { setTextColor(ui.warningStrong); isEnabled = !busy })), inset())
        if (!blocked) {
            content.addView(LinearLayout(this).apply {
                orientation = if (narrow()) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                val open = ui.button(L.text("打开", "Open"), Kind.FILLED, R.drawable.ic_play) { launch(guest) }.apply { isEnabled = !busy && !launches.containsKey(id) }
                val stop = ui.button(L.text("结束运行", "End run"), Kind.TONAL, R.drawable.ic_stop) { confirmMaintenance(guest, "stop") }.apply { isEnabled = !busy }.tipTarget("stop")
                if (narrow()) { addView(open, LinearLayout.LayoutParams(-1, -2)); addView(stop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) }
                else { addView(open, weighted()); addView(stop, weighted().apply { marginStart = dp(12) }) }
            }, inset(bottom = 24))
            group(
                ui.row(R.drawable.ic_home_add, L.text("添加到桌面", "Add to home screen"), L.text("在手机桌面直接打开这个副本", "Open this instance straight from the home screen"), chevron = true) { addShortcut(guest) },
                ui.toggle(R.drawable.ic_pin, L.text("在首页置顶", "Pin to the top"), guest.favorite) { value -> mutate(L.text("正在保存…", "Saving…")) { library.updateProfile(guest, favorite = value) } }.apply { isEnabled = !busy },
                if (guests.count { it.pkg.packageName == guest.pkg.packageName } < 2) ui.row(R.drawable.ic_copy_add, L.text("再创建一个副本", "Create another instance"),
                    L.text("同一个应用最多 2 个副本", "Up to 2 instances per app"), chevron = true) { createSecond(guest) } else null,
            )
            instanceNetworkRow(guest)
            section(L.text("兼容性", "Compatibility"))
            val tone = when (guest.display.status) { CapabilityStatus.SUPPORTED -> Tone.SUCCESS; CapabilityStatus.REFUSED -> Tone.DANGER; else -> Tone.WARNING }
            group(ui.row(if (tone == Tone.SUCCESS) R.drawable.ic_shield_check else if (tone == Tone.DANGER) R.drawable.ic_ban else R.drawable.ic_shield_alert,
                CapabilityText.title(guest.display.status, guest.display.details.size),
                CapabilityText.summary(guest.display.details) ?: L.text("静态检查通过，实际以使用为准", "Static checks passed; real use decides"), ui.tint(tone), chevron = true) {
                openCompatibility(ArrayList((listOf(guest.apk) + guest.splits).map { it.path }))
            })
            section(L.text("存储", "Storage"))
            storageCard(guest)
            section(L.text("版本", "Version"))
            group(ui.row(R.drawable.ic_update, L.text("更新应用", "Update app"), L.text("当前 ${guest.pkg.versionName ?: guest.pkg.versionCode} · 同一应用的副本一起更新", "Current ${guest.pkg.versionName ?: guest.pkg.versionCode} · instances of one app update together"), chevron = true) {
                if (imports.snapshot().length() != 0) { toastDialog(L.text("请先完成或取消当前添加／更新任务。", "Complete or cancel the current import / update first.")); navigate("add") }
                else { updateTarget = guest.pkg.packageName; navigate("add") }
            })
        }
        group(
            if (!blocked) ui.row(R.drawable.ic_reset, L.text("重置副本", "Reset instance"), L.text("清除账号和全部数据，回到刚添加时", "Clears accounts and all data, as when first added"), ui.danger, ui.danger) { confirmMaintenance(guest, "reset") } else null,
            ui.row(R.drawable.ic_delete, if (guest.pendingDeletion) L.text("重试删除", "Retry removal") else L.text("删除副本", "Delete instance"), null, ui.danger, ui.danger) { confirmRemove(guest) },
            top = 4,
        )
        footnote(L.text("以上操作只影响这个副本。手机里的原应用和其他副本不受影响。", "These actions affect only this instance. The phone's own app and other instances are unaffected."))
    }
    private fun storageCard(guest: Guest) {
        val size = sizes[guest.vuid.value]
        val card = ui.card()
        when {
            size == null -> card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(18))
                addView(ui.spinner(18), LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(12) })
                addView(ui.label(L.text("正在计算用量…", "Calculating storage…"), 15f, ui.muted))
            })
            size.containsKey("error") -> {
                card.addView(ui.label(L.text("暂时无法读取用量：${size.getString("error")}", "Cannot read storage usage: ${size.getString("error")}"), 15f, ui.muted).apply { setPadding(dp(20), dp(16), dp(20), dp(4)) })
                card.addView(ui.button(L.text("重新计算", "Recalculate"), Kind.TEXT) { loadStorage(guest.vuid.value) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8); bottomMargin = dp(8) })
            }
            else -> {
                val data = size.getLong("data"); val cache = size.getLong("cache").coerceAtMost(data); val web = size.getLong("webview")
                card.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(16))
                    addView(LinearLayout(this@LibraryActivity).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM
                        addView(ui.label(formatBytes(data + web), 26f, ui.ink, 700))
                        addView(ui.label(L.text(" 已使用", " used"), 15f, ui.muted).apply { setPadding(dp(4), 0, 0, dp(4)) })
                    })
                    val parts = listOf(data - cache to ui.badgeColor(1), cache to android.graphics.Color.parseColor("#f0a23a"), web to ui.faint)
                    val total = parts.sumOf { it.first }.coerceAtLeast(1L)
                    addView(LinearLayout(this@LibraryActivity).apply {
                        orientation = LinearLayout.HORIZONTAL; background = ui.shape(ui.tonal, 4); clipToOutline = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        parts.filter { it.first > 0 }.forEach { (bytes, color) -> addView(View(this@LibraryActivity).apply { setBackgroundColor(color) }, LinearLayout.LayoutParams(0, -1, maxOf(0.02f, bytes.toFloat() / total))) }
                        if (parts.all { it.first == 0L }) addView(Space(this@LibraryActivity), LinearLayout.LayoutParams(0, -1, 1f))
                    }, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(12); bottomMargin = dp(12) })
                    for ((label, value, color) in listOf(Triple(L.text("账号与数据", "Accounts and data"), data - cache, ui.badgeColor(1)), Triple(L.text("缓存", "Cache"), cache, android.graphics.Color.parseColor("#f0a23a")), Triple(L.text("网页数据", "Web data"), web, ui.faint)))
                        addView(ui.label("$label  ${formatBytes(value)}", 13f, ui.muted).apply {
                            setCompoundDrawablesRelative(ui.shape(color, 2).apply { setBounds(0, 0, dp(8), dp(8)) }, null, null, null); compoundDrawablePadding = dp(8); gravity = Gravity.CENTER_VERTICAL
                        })
                    addView(ui.label(L.text("安装包由同一应用的副本共用，不计入。", "APKs are shared by an app's instances and not counted."), 13f, ui.muted).apply { setPadding(0, dp(8), 0, 0) })
                })
            }
        }
        card.addView(ui.divider(20))
        card.addView(ui.row(R.drawable.ic_eraser, L.text("清理缓存", "Clear cache"), L.text("不会退出登录，也不删除数据", "Keeps sign-ins and data"),
            trailing = ui.label(L.text("清理", "Clear"), 14f, ui.onAccentSoft, 500).apply { background = ui.shape(ui.accentSoft, 20); setPadding(dp(16), dp(8), dp(16), dp(8)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) { confirmMaintenance(guest, "cache") })
        content.addView(card, inset(bottom = 20))
    }

    private fun addShortcut(guest: Guest) {
        runCatching { InstanceShortcuts.request(this, guest) }
            .onSuccess { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show() }
            .onFailure { toastDialog(L.error(it.message.orEmpty()) + "\n" + L.text("暂时无法添加快捷方式", "Cannot add shortcut right now")) }
    }
    private fun createSecond(guest: Guest) {
        show("second:${guest.vuid.value}", AlertDialog.Builder(this).setTitle(L.text("再创建一个副本？", "Create another instance?"))
            .setMessage(L.text("新副本从空白开始，需要重新登录。两个副本共用 ${guest.label} 的版本，各自保存数据。", "The new instance starts empty and needs a new sign-in. Both share ${guest.label}'s version and keep separate data."))
            .setPositiveButton(L.text("创建", "Create")) { _, _ -> mutate(L.text("正在创建副本…", "Creating instance…"), operation = "add") { library.createInstance(guest) } }
            .setNegativeButton(L.text("取消", "Cancel"), null))
    }

    private fun rename(guest: Guest, draft: String = guest.displayName) {
        val input = ui.input(L.text("例如：工作", "For example: Work"), draft).apply { filters = arrayOf(InputFilter.LengthFilter(64)) }
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0)
            addView(input, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(24), 0, dp(24), dp(8)) })
            addView(nameChips(input).apply { setPadding(dp(4), 0, dp(4), 0) })
        }
        show("rename:${guest.vuid.value}", AlertDialog.Builder(this).setTitle(L.text("重命名副本", "Rename instance")).setMessage(L.text("留空时使用应用原名。", "Leave blank to use the app's original name.")).setView(frame)
            .setPositiveButton(L.text("保存", "Save")) { _, _ -> val name = input.text.toString(); mutate(L.text("正在保存…", "Saving…")) { library.updateProfile(guest, name = name) } }
            .setNegativeButton(L.text("取消", "Cancel"), null)) { input.text.toString() }
    }

    // --- settings and help ---------------------------------------------------------------------

    private fun welcomeScreen() {
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(if (introduced()) 8 else 56), dp(28), dp(8))
            addView(logo(), LinearLayout.LayoutParams(dp(68), dp(68)))
            addView(ui.label(L.text("欢迎使用 Vessel", "Welcome to Vessel"), 14f, ui.onAccentSoft, 500).apply { setPadding(0, dp(24), 0, dp(4)) })
            addView(ui.label(L.text("一个应用，\n多开一份", "One app,\none more copy"), 30f, ui.ink, 700).also(::contentHeading))
            addView(ui.label(L.text("为常用的应用再建独立的副本，分别登录不同的账号。", "Make a separate copy of an app you use, and sign in with another account."), 16f, ui.muted).apply { setPadding(0, dp(12), 0, dp(28)) })
            for ((icon, title, body) in listOf(
                Triple(R.drawable.ic_login, L.text("从空白开始", "Starts empty"), L.text("不会复制原应用的账号和聊天记录，副本里需要重新登录。", "Accounts and chats are not copied from the original app; sign in again in the copy.")),
                Triple(R.drawable.ic_shield_check, L.text("添加前先告诉你能不能用", "Know before you add"), L.text("银行、支付和部分游戏通常无法在副本中运行。", "Banking, payment and some games usually can't run in a copy.")),
                Triple(R.drawable.ic_code, L.text("免费开源，没有广告", "Free, open source, no ads"), L.text("不收集数据。诊断信息只有你手动导出时才会离开手机。", "No data collection. Diagnostics leave the phone only when you export them.")),
            )) addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(22))
                addView(FrameLayout(this@LibraryActivity).apply {
                    background = ui.oval(ui.accentSoft)
                    addView(ui.icon(icon, ui.onAccentSoft, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(16) })
                addView(LinearLayout(this@LibraryActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(ui.label(title, 16f, ui.ink, 500))
                    addView(ui.label(body, 14f, ui.muted).apply { setPadding(0, dp(2), 0, 0) })
                }, weighted())
            })
        })
        bottom().addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(ui.label(L.text("副本共用 Vessel 的系统权限，不是安全隔离环境。", "Copies share Vessel's system permissions; this is not a security sandbox."), 13f, ui.muted).apply { gravity = Gravity.CENTER })
            addView(ui.button(L.text("了解使用边界", "Learn the limits"), Kind.TEXT) { limitations() })
        }, if (bottomBar == null) inset(top = 8, bottom = 0) else LinearLayout.LayoutParams(-1, -2))
        bottomAction(L.text("开始使用", "Get started")) { prefs.edit().putBoolean("introduced", true).apply(); navigate("library") }
    }

    private fun settingsScreen() {
        content.addView(when {
            !engineChecked -> ui.banner(Tone.NEUTRAL, R.drawable.ic_shield_check, L.text("正在检查运行环境…", "Checking the runtime…"))
            engineReady -> ui.banner(Tone.SUCCESS, R.drawable.ic_shield_check, L.text("运行环境正常", "Runtime is ready"), engineDetails,
                listOf(ui.button(L.text("重新检查", "Check again"), Kind.TEXT) { recreate() }.apply { setTextColor(ui.successStrong) }))
            else -> ui.banner(Tone.DANGER, R.drawable.ic_alert, L.text("运行环境需要检查", "Runtime needs attention"), L.text("副本可能无法打开。", "Instances may not open."),
                listOf(ui.button(L.text("查看详情", "View details"), Kind.TEXT) { deviceHelp() }.apply { setTextColor(ui.dangerStrong) }))
        }, inset(top = 4, bottom = 24))
        section(L.space("manage_entry"))
        group(ui.row(R.drawable.ic_briefcase, L.space("manage_entry"), statusText(spaceStatus()), chevron = true) { navigate("space") })
        val issues = notificationIssues()
        section(L.text("消息与后台", "Messages and background"))
        group(ui.row(R.drawable.ic_bell, L.text("消息提醒检查", "Message alerts check"), if (issues == 0) L.text("一切正常", "All good") else L.text("有 $issues 项需要处理", "$issues ${if (issues == 1) "item needs" else "items need"} attention"),
            subtitleColor = if (issues == 0) ui.muted else ui.warning, chevron = true) { navigate("notify") })
        section(L.text("隐私", "Privacy"))
        val showPhoneApps = getSharedPreferences("product", MODE_PRIVATE).getBoolean(PhoneAppVisibility.PREF_KEY, false)
        group(ui.toggle(R.drawable.ic_shield_check, L.text("让副本看到手机上的应用", "Let instances see your phone's apps"), showPhoneApps) {
            getSharedPreferences("product", MODE_PRIVATE).edit().putBoolean(PhoneAppVisibility.PREF_KEY, it).commit()
        })
        note(L.text("关闭时（默认），Vessel 里的应用看不到你手机上安装的其他应用（系统应用除外），也不会提示\"在应用中打开\"。改动对之后打开的副本生效，正在运行的副本结束运行后重新打开即可。",
            "Off (default): apps in Vessel can't see other apps installed on your phone (system apps excepted) and won't offer to open links in them. Applies to instances opened afterwards; end and reopen a running instance to apply it."))
        section(L.text("网络", "Network"))
        group(ui.row(R.drawable.ic_globe, L.text("网络隔离", "Network isolation"), chevron = true) { navigate("network") })
        section(L.text("帮助", "Help"))
        group(
            ui.row(R.drawable.ic_book, L.text("使用引导", "Getting started"), chevron = true) { navigate("welcome") },
            ui.toggle(R.drawable.ic_info, L.text("自动显示操作提示", "Show contextual tips"), tips.history.enabled) { tips.history.enabled = it },
            ui.row(R.drawable.ic_sparkle, L.text("重新查看浮窗引导", "Replay tips"), L.text("回到首页，从关键操作开始", "Start again from the home screen"), chevron = true) {
                tips.history.reset(); navigate("library")
            },
            ui.row(R.drawable.ic_help, L.text("常见问题", "Troubleshooting"), chevron = true) { troubleshooting() },
            ui.row(R.drawable.ic_alert, L.text("已知限制", "Known limitations"), chevron = true) { limitations() },
            ui.row(R.drawable.ic_activity, L.text("故障诊断", "Diagnostics"), chevron = true) { navigate("diagnostics") },
            ui.row(R.drawable.ic_message, L.text("反馈问题", "Report a problem"), L.text("在 GitHub 上提交", "On GitHub"), external = true) { feedback() },
        )
        section(L.text("通用", "General"))
        group(
            ui.row(R.drawable.ic_globe, L.text("语言 / Language", "语言 / Language"), trailing = ui.label(if (L.english) "English" else "简体中文", 14f, ui.muted), chevron = true) { language() },
            ui.row(R.drawable.ic_contrast, L.text("外观", "Appearance"), trailing = ui.label(L.text("跟随系统", "Follows system"), 14f, ui.muted)),
        )
        section(L.text("关于", "About"))
        group(
            ui.row(R.drawable.ic_info, L.text("版本", "Version"), trailing = ui.label(packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(), 14f, ui.muted)),
            ui.row(R.drawable.ic_sparkle, L.text("更新说明", "What's new"), chevron = true) { whatsNew() },
            ui.row(R.drawable.ic_file_text, L.text("开源许可", "Open source licenses"), chevron = true) { licenses() },
        )
        content.addView(ui.label(L.text("Vessel · 免费开源 · 无广告 · Apache-2.0", "Vessel · Free and open source · No ads · Apache-2.0"), 13f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(dp(24), 0, dp(24), dp(8)) })
    }
    // --- network isolation (all service calls and exit probes run on io) ------------------------

    // Every instance in this list runs inside Vessel (userId is the instance's own virtual user, not the system space).
    private fun networkGuests() = guests.filter { !it.pendingDeletion && it.maintenance == null }
    private fun exitApps() = networkGuests().filter { ExitProfiles.of(it.pkg.packageName) != null }

    private fun refreshNetwork(change: ((IVNetService) -> Unit)? = null) {
        if (networkWorking) return
        networkWorking = true; networkFailed = false
        val ids = networkGuests().map { it.vuid.value }
        io.execute {
            val result = runCatching {
                VesselServer.net { service ->
                    change?.invoke(service)
                    NetworkSettings.fromBundle(service.egress()) to ids.associateWith { service.policyOf(it) }
                }
            }
            post {
                networkWorking = false
                result.onSuccess { (exit, policies) ->
                    networkExit = exit; networkPolicies = policies
                    if (!networkDraftReady || change != null) setNetworkDraft(exit)
                    restoreDialog()
                }.onFailure {
                    networkFailed = true
                    if (change != null) toastDialog(L.text("网络设置未能保存，请重试。", "Couldn't save network settings. Please retry."))
                }
                if (screen in listOf("detail", "network")) draw()
            }
        }
    }

    private fun instanceNetworkRow(guest: Guest) {
        val policy = networkPolicies?.get(guest.vuid.value)
        val value = when (policy) {
            0 -> L.text("直连", "Direct")
            1 -> L.text("网络隔离", "Network isolation")
            2 -> L.text("网络出口", "Network exit")
            else -> if (networkFailed) L.text("暂时无法读取", "Couldn't load settings") else L.text("正在读取…", "Loading…")
        }
        group(ui.row(R.drawable.ic_globe, L.text("网络", "Network"), subtitle = value,
            chevron = policy in 0..1, action = when {
                networkWorking || policy == 2 -> null
                policy in 0..1 -> ({ chooseNetworkPolicy(guest) })
                networkFailed -> ({ refreshNetwork(); draw() })
                else -> null
            }))
        if (policy in 0..1) footnote(L.text("下次打开时生效", "Takes effect the next time it opens"))
    }

    private fun chooseNetworkPolicy(guest: Guest) {
        if (networkWorking) return
        val policy = networkPolicies?.get(guest.vuid.value) ?: return
        if (policy !in 0..1) return
        show("networkPolicy:${guest.vuid.value}", AlertDialog.Builder(this).setTitle(L.text("网络", "Network"))
            .setSingleChoiceItems(arrayOf(L.text("直连", "Direct"), L.text("网络隔离", "Network isolation")), policy) { d, choice ->
                d.dismiss()
                if (choice != policy) { refreshNetwork { it.setPolicy(guest.vuid.value, choice) }; draw() }
            }.setNegativeButton(L.text("取消", "Cancel"), null))
    }

    private fun setNetworkDraft(exit: NetworkSettings.Exit?) {
        networkDraftReady = true
        exitKind = when (exit) { is NetworkSettings.Exit.App -> "app"; is NetworkSettings.Exit.Address -> "address"; null -> "none" }
        exitVuid = (exit as? NetworkSettings.Exit.App)?.vuid ?: -1
        exitAutoStart = (exit as? NetworkSettings.Exit.App)?.autoStart ?: true
        exitScheme = (exit as? NetworkSettings.Exit.Address)?.scheme ?: "socks5"
        exitHost = (exit as? NetworkSettings.Exit.Address)?.host.orEmpty()
        exitPort = exit?.port?.toString().orEmpty()
        networkResult = null
        networkExitInfo = null; networkExitLookupAttempted = false
    }

    private fun networkDraft(): NetworkSettings.Exit? = when (exitKind) {
        "app" -> exitApps().firstOrNull { it.vuid.value == exitVuid }?.let { NetworkSettings.app(exitVuid, exitPort, exitAutoStart) }
        "address" -> NetworkSettings.address(exitScheme, exitHost, exitPort)
        else -> null
    }

    private fun networkScreen() {
        note(L.text("为 Vessel 里的副本选择自己的网络出口，手机上的其他应用不受影响。开启网络隔离的副本需要可用的出口才能联网。",
            "Choose your own network exit for instances in Vessel; other apps on your phone are unaffected. Instances with network isolation need a reachable exit to connect."))
        if (networkFailed) {
            content.addView(ui.banner(Tone.WARNING, R.drawable.ic_alert, L.text("暂时无法读取网络设置", "Couldn't load network settings"),
                actions = listOf(ui.button(L.text("重试", "Retry"), Kind.TEXT) { refreshNetwork(); draw() })), inset())
        }
        if (networkPolicies == null) {
            if (!networkWorking && !networkFailed) refreshNetwork()
            if (!networkFailed) content.addView(centerMessage(L.text("正在读取…", "Loading…")))
            return
        }
        val editable = !networkWorking && !networkTesting
        val exitApp = exitApps().firstOrNull { it.vuid.value == exitVuid }
        val exitLabel = when (exitKind) {
            "app" -> exitApp?.let { name(it) + " · " + instanceLine(it) } ?: L.text("出口应用不可用，请重新选择", "Exit app unavailable; choose again")
            "address" -> L.text("自定义出口地址", "Custom exit address")
            else -> L.text("无", "None")
        }
        group(ui.row(R.drawable.ic_globe, L.text("网络出口", "Network exit"), exitLabel, chevron = true) { chooseNetworkExit() }.apply { isEnabled = editable })
        if (exitKind == "address") {
            group(ui.row(null, L.text("出口地址类型", "Exit address type"), if (exitScheme == "http") L.text("HTTP", "HTTP") else L.text("SOCKS5", "SOCKS5"),
                chevron = true) { chooseNetworkType() }.apply { isEnabled = editable })
            networkField(L.text("主机", "Host"), exitHost, editable) { exitHost = it }
        }
        if (exitKind != "none") networkField(L.text("端口（1–65535）", "Port (1–65535)"), exitPort, editable, numeric = true) { exitPort = it }
        if (exitKind == "app") {
            group(ui.toggle(R.drawable.ic_play, L.text("自动启动出口应用", "Start the exit app automatically"), exitAutoStart) {
                exitAutoStart = it; networkResult = null
                networkExitInfo = null; networkExitLookupAttempted = false; draw()
            }.apply { isEnabled = editable })
            note(L.text("请在出口应用里关闭 VPN 模式（Clash Meta 中叫\"Route System Traffic\"）；建议关闭\"允许局域网\"。",
                "Turn off VPN mode in the exit app (called \"Route System Traffic\" in Clash Meta); we recommend turning off \"Allow LAN\"."))
        }
        content.addView(ui.button(L.text("保存", "Save"), Kind.FILLED) {
            val exit = networkDraft()
            if (exitKind != "none" && exit == null) {
                toastDialog(L.text("请选择可用的出口应用，或填写非空主机和 1–65535 的端口。", "Choose an available exit app, or enter a non-blank host and a port from 1 to 65535."))
            } else { refreshNetwork { it.setEgress(NetworkSettings.toBundle(exit)) }; draw() }
        }.apply { isEnabled = editable }, inset())
        val testLabel = when {
            networkStarting -> L.text("正在启动出口应用…", "Starting the exit app…")
            networkTesting -> L.text("正在测试…", "Testing…")
            else -> L.text("测试出口", "Test exit")
        }
        content.addView(ui.button(testLabel, Kind.OUTLINED) {
            testNetworkExit()
        }.apply { isEnabled = editable && networkExit != null && networkDraft() == networkExit; networkTestButton = this }, inset())
        content.addView(ui.label(L.text("请先保存，再测试出口。", "Save before testing the exit."), 13f, ui.muted).apply {
            setPadding(dp(32), dp(4), dp(32), dp(8))
            visibility = if (exitKind != "none" && networkDraft() != networkExit) View.VISIBLE else View.GONE
            networkSaveFootnote = this
        })
        networkResult?.let { reachable ->
            content.addView(ui.banner(if (reachable) Tone.SUCCESS else Tone.WARNING, if (reachable) R.drawable.ic_check_circle else R.drawable.ic_alert,
                when {
                    reachable -> L.text("出口可用", "Exit is reachable")
                    networkVpnRefused -> ExitLauncher.vpnModeText()
                    else -> L.text("出口无法连接", "Exit can't be reached")
                }, body = if (reachable) {
                    networkExitInfo?.let { ExitInfo.describe(it, if (L.isEnglish()) Locale.ENGLISH else Locale.CHINA) }
                        ?: if (networkExitLookupAttempted) L.text("已连上出口，但没有取到出口 IP", "Connected to the exit, but its public IP could not be fetched") else null
                } else null).also { networkResultView = it }, inset())
        }
        section(L.text("已开启网络隔离的副本", "Instances with network isolation"))
        val isolated = networkGuests().filter { networkPolicies?.get(it.vuid.value) == 1 }
        if (isolated.isEmpty()) footnote(L.text("暂无副本", "No instances"))
        else group(*isolated.map { ui.row(null, name(it), instanceLine(it)) }.toTypedArray())
    }

    private fun networkField(label: String, value: String, enabled: Boolean, numeric: Boolean = false, changed: (String) -> Unit) {
        content.addView(ui.label(label, 14f, ui.muted).apply { setPadding(dp(32), 0, dp(32), dp(6)) })
        content.addView(ui.input(label, value).apply {
            isEnabled = enabled
            if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER
            addTextChangedListener(watcher {
                changed(it); networkResult = null; networkResultView?.visibility = View.GONE
                networkExitInfo = null; networkExitLookupAttempted = false
                networkTestButton?.isEnabled = !networkWorking && !networkTesting && networkExit != null && networkDraft() == networkExit
                networkSaveFootnote?.visibility = if (exitKind != "none" && networkDraft() != networkExit) View.VISIBLE else View.GONE
            })
        }, inset())
    }

    private fun chooseNetworkExit() {
        val apps = exitApps()
        val labels = listOf(L.text("无", "None"), L.text("自定义出口地址", "Custom exit address")) + apps.map { name(it) + " · " + instanceLine(it) }
        val checked = when (exitKind) { "address" -> 1; "app" -> apps.indexOfFirst { it.vuid.value == exitVuid }.let { if (it < 0) -1 else it + 2 }; else -> 0 }
        show("networkExit", AlertDialog.Builder(this).setTitle(L.text("网络出口", "Network exit"))
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, choice ->
                when (choice) {
                    0 -> exitKind = "none"
                    1 -> if (exitKind != "address") { exitKind = "address"; exitHost = ""; exitScheme = "socks5"; exitPort = "1080" }
                    else -> {
                        val app = apps[choice - 2]
                        if (exitKind != "app" || exitVuid != app.vuid.value) {
                            exitKind = "app"; exitVuid = app.vuid.value; exitAutoStart = true
                            exitPort = ExitProfiles.of(app.pkg.packageName)!!.defaultPort.toString()
                        }
                    }
                }
                networkResult = null; networkExitInfo = null; networkExitLookupAttempted = false; d.dismiss(); draw()
            }.setNegativeButton(L.text("取消", "Cancel"), null))
    }

    private fun chooseNetworkType() {
        show("networkType", AlertDialog.Builder(this).setTitle(L.text("出口地址类型", "Exit address type"))
            .setSingleChoiceItems(arrayOf(L.text("SOCKS5", "SOCKS5"), L.text("HTTP", "HTTP")), if (exitScheme == "http") 1 else 0) { d, choice ->
                exitScheme = if (choice == 1) "http" else "socks5"; networkResult = null
                networkExitInfo = null; networkExitLookupAttempted = false; d.dismiss(); draw()
            }.setNegativeButton(L.text("取消", "Cancel"), null))
    }

    private fun testNetworkExit() {
        val exit = networkExit ?: return
        if (networkWorking || networkTesting || networkDraft() != exit) return
        networkTesting = true; networkStarting = false; networkResult = null; networkVpnRefused = false
        networkExitInfo = null; networkExitLookupAttempted = false; draw()
        io.execute {
            val (scheme, host, port) = when (exit) {
                is NetworkSettings.Exit.App -> Triple(Scheme.SOCKS5, "127.0.0.1", exit.port)
                is NetworkSettings.Exit.Address -> Triple(if (exit.scheme == "http") Scheme.HTTP else Scheme.SOCKS5, exit.host, exit.port)
            }
            var reachable = runCatching { EgressConnector.probe(scheme, host, port, 3000) }.getOrDefault(false)
            if (!reachable && exit is NetworkSettings.Exit.App && exit.autoStart) {
                post { networkStarting = true; if (screen == "network") draw() }
                if (runCatching { ExitLauncher.launch(applicationContext, exit.vuid) }.getOrDefault(false)) {
                    reachable = pollUntil(10_000, 500) { EgressConnector.probe(scheme, host, port, 1000) }
                }
            }
            val info = if (reachable) {
                post { networkStarting = false; if (screen == "network") draw() }
                ExitInfo.fetch(scheme, host, port, 8000)
            } else null
            val vpnRefused = !reachable && runCatching { VesselServer.net { it.egress() }?.getBoolean("vpnRefused") }.getOrNull() == true
            post {
                networkTesting = false; networkStarting = false; networkResult = reachable; networkVpnRefused = vpnRefused
                networkExitInfo = info; networkExitLookupAttempted = reachable
                if (screen == "network") draw()
            }
        }
    }

    private fun notificationIssues(): Int = Diagnostics.notificationState(this).let { s ->
        listOf(!s.getBoolean("permission") || !s.getBoolean("enabled"), s.getInt("blockedChannels") > 0, s.getBoolean("backgroundRestricted")).count { it }
    }

    private fun notifyScreen() {
        val state = Diagnostics.notificationState(this)
        content.addView(ui.label(L.text("副本里的新消息由 Vessel 发出通知。下面几项都正常，才能及时收到提醒。", "Vessel posts the alerts for messages in every instance. These need to be in order for alerts to arrive on time."), 15f, ui.muted).apply { setPadding(dp(24), dp(4), dp(24), dp(20)) })
        val allowed = state.getBoolean("permission") && state.getBoolean("enabled")
        val blocked = state.getInt("blockedChannels")
        val restricted = state.getBoolean("backgroundRestricted")
        val exempt = state.getBoolean("batteryExempt")
        val appSettings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        val channelSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        group(
            checkRow(if (allowed) Tone.SUCCESS else Tone.WARNING, L.text("允许通知", "Notifications"), if (allowed) L.text("已开启", "On") else L.text("未开启，副本的新消息不会提醒你", "Off; you won't be alerted to messages"),
                if (allowed) null else L.text("开启", "Turn on")) { enableNotifications() },
            checkRow(if (blocked == 0) Tone.SUCCESS else Tone.WARNING, L.text("通知类别", "Notification categories"), if (blocked == 0) L.text("没有被关闭的类别", "None turned off") else L.text("有 $blocked 个类别被关闭", "$blocked turned off"),
                if (blocked == 0) null else L.text("去设置", "Settings")) { openSettings(channelSettings) },
            checkRow(if (!restricted) Tone.SUCCESS else Tone.WARNING, L.text("后台运行", "Background activity"), if (!restricted) L.text("系统没有限制 Vessel", "Not restricted by the system") else L.text("系统限制了 Vessel 在后台运行", "The system restricts Vessel in the background"),
                if (!restricted) null else L.text("去设置", "Settings")) { openSettings(appSettings) },
            checkRow(if (exempt) Tone.SUCCESS else Tone.NEUTRAL, L.text("电池优化", "Battery optimization"), if (exempt) L.text("不受电池优化限制", "Not optimized") else L.text("由系统管理，后台消息可能延迟", "Managed by the system; background messages may be delayed"),
                if (exempt) null else L.text("去设置", "Settings")) { openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
        )
        content.addView(ui.button(L.text("发一条测试通知", "Send a test notification"), Kind.OUTLINED, R.drawable.ic_bell) {
            val result = runCatching { Diagnostics.sendTest(this) }
            Diagnostics.record(this, "notification", result.exceptionOrNull())
            toastDialog(result.fold({ L.text("已发出测试通知。请查看通知栏；勿扰模式和系统的显示设置仍可能影响提醒。", "Test notification sent. Check the notification shade; Do Not Disturb and display settings may still affect alerts.") }, { it.message ?: L.text("通知没有发出", "Notification not sent") }))
            draw()
        }, inset(top = 4))
        note(L.text("这里的设置对所有副本生效。即使都正常，能否及时收到消息还取决于应用自己的推送服务。", "These settings apply to every instance. Even when all is in order, timely messages also depend on each app's own push service."))
    }
    private fun checkRow(tone: Tone, title: String, subtitle: String, action: String?, run: () -> Unit) = ui.row(
        when (tone) { Tone.SUCCESS -> R.drawable.ic_check_circle; Tone.NEUTRAL -> R.drawable.ic_info; else -> R.drawable.ic_alert }, title, subtitle,
        ui.tint(tone), subtitleColor = if (tone == Tone.WARNING) ui.warning else ui.muted,
        trailing = action?.let { ui.button(it, Kind.TONAL) { run() }.apply { textSize = 14f; minHeight = dp(48); minimumHeight = dp(48); setPadding(dp(16), 0, dp(16), 0) } })

    private fun diagnosticsScreen() {
        group(ui.row(R.drawable.ic_help, L.text("常见问题", "Troubleshooting"), L.text("打不开、收不到消息、添加或更新失败", "Won't open, no messages, import or update fails"), chevron = true) { troubleshooting() }, top = 4)
        content.addView(ui.card().apply {
            setPadding(dp(20), dp(18), dp(20), dp(20))
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(FrameLayout(this@LibraryActivity).apply {
                    background = ui.shape(ui.accentSoft, 12)
                    addView(ui.icon(R.drawable.ic_file_text, ui.onAccentSoft, 22), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
                addView(ui.label(L.text("诊断报告", "Diagnostic report"), 17f, ui.ink, 700).apply { isAccessibilityHeading = true })
            })
            addView(ui.label(L.text("包含系统版本、运行环境和最近的操作结果，不含账号、应用名、包名或文件内容。生成后先给你看，再由你决定是否保存，不会自动上传。", "Includes the system version, runtime checks and recent operation outcomes; no accounts, app names, package names or file contents. You see it first and decide whether to save it. Nothing is uploaded."), 14f, ui.muted).apply { setPadding(0, dp(10), 0, dp(16)) })
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = if (narrow()) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                val make = ui.button(L.text("生成并预览", "Preview"), Kind.FILLED) {
                    busy = true; draw()
                    io.execute {
                        val result = runCatching { Diagnostics.report(this@LibraryActivity) }
                        // Qualified: inside this layout's apply block a bare post would be the (soon detached) view's.
                        this@LibraryActivity.post { busy = false; result.onSuccess { reportPreview = it }.onFailure { toastDialog(L.text("暂时无法生成诊断，请重试。", "Cannot generate diagnostics. Please retry.")) }; draw() }
                    }
                }.apply { isEnabled = !busy }
                val report = ui.button(L.text("反馈问题", "Report a problem"), Kind.TONAL) { feedback() }
                if (narrow()) { addView(make, LinearLayout.LayoutParams(-1, -2)); addView(report, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) }
                else { addView(make, weighted()); addView(report, weighted().apply { marginStart = dp(10) }) }
            })
        }, inset(bottom = 20))
        reportPreview?.let { report ->
            section(L.text("报告预览", "Report preview"))
            content.addView(ui.card().apply {
                setPadding(dp(20), dp(16), dp(20), dp(16))
                addView(ui.label(L.text("以下内容会原样保存。不含应用名、包名、副本名称或错误原文。", "This is saved exactly as shown. It has no app names, package names, instance names or raw errors."), 14f, ui.muted))
                // JSON reads as code: lines keep their shape and scroll sideways, so no key is split at large text sizes.
                addView(HorizontalScrollView(this@LibraryActivity).apply {
                    background = ui.shape(ui.tonal, 12)
                    addView(ui.label(report, 12f, ui.ink).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setHorizontallyScrolling(true); setPadding(dp(12), dp(12), dp(12), dp(12)) })
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(12) })
                addView(ui.button(L.text("保存为文件", "Save as file"), Kind.FILLED, R.drawable.ic_save) {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/json").putExtra(Intent.EXTRA_TITLE, "vessel-diagnostics.json"), 13)
                })
            }, inset(bottom = 20))
        }
        // The operation log is long (up to 50 entries); it follows the actions instead of hiding them.
        section(L.text("最近操作", "Recent operations"))
        val entries = Diagnostics.entries(this)
        if (entries.isEmpty()) content.addView(ui.label(L.text("暂无操作记录", "No recent operations"), 15f, ui.muted).apply { setPadding(dp(32), dp(4), dp(32), dp(8)) })
        else group(*entries.map { entry ->
            ui.row(if (entry.ok) R.drawable.ic_check_circle else R.drawable.ic_alert, entry.operation, if (entry.ok) null else entry.result, if (entry.ok) ui.success else ui.warning,
                subtitleColor = ui.warning, trailing = ui.label(whenText(entry.time), 13f, ui.muted))
        }.toTypedArray())
    }
    private fun whenText(time: Long): String = if (DateUtils.isToday(time)) L.text("今天 ", "Today ") + DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_TIME)
        else DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 12) draw()
    }

    private fun deviceHelp() {
        show("help", AlertDialog.Builder(this).setTitle(if (engineReady) L.text("运行环境正常", "Runtime is ready") else L.text("运行环境需要检查", "Runtime needs attention"))
            .setMessage((if (engineReady) L.text("设备检查已通过，实际兼容性仍需逐个应用验证。", "Device checks passed. Each app still needs real use testing.") else L.text("运行环境未就绪。请先重新检查；若仍失败，请保存诊断并反馈系统版本。不要反复添加同一个应用。", "The runtime is not ready. Recheck first. If it still fails, save diagnostics and report your system version. Avoid adding the same app repeatedly.")) + "\n\n" + engineDetails)
            .setPositiveButton(L.text("故障诊断", "Diagnostics")) { _, _ -> navigate("diagnostics") }
            .setNeutralButton(L.text("重新检查", "Recheck")) { _, _ -> recreate() }.setNegativeButton(L.text("返回", "Back"), null))
    }

    private fun feedback() {
        show("feedback", AlertDialog.Builder(this).setTitle(L.text("反馈问题", "Report a problem"))
            .setMessage(L.text("将打开 GitHub 问题页面。请描述操作步骤、预期与实际结果、系统版本；可自行附上已预览的诊断文件。不会自动上传数据。", "Opens GitHub issues. Describe steps, expected and actual results, and system version. You may attach the diagnostic file you previewed. Nothing is uploaded automatically."))
            .setPositiveButton(L.text("打开反馈页面", "Open issue page")) { _, _ -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/jacksonlin-labs/VesselApp/issues"))) }.onFailure { toastDialog(L.text("没有可用浏览器。请访问 github.com/jacksonlin-labs/VesselApp/issues 提交问题。", "No browser is available. Visit github.com/jacksonlin-labs/VesselApp/issues to report a problem.")) } }
            .setNegativeButton(L.text("取消", "Cancel"), null))
    }
    private fun troubleshooting() = toastDialog(L.text("打不开：先查看兼容性说明，结束运行后再试。\n收不到消息：在「消息提醒检查」里逐项检查。\n添加失败：重新选择完整、可信的安装包，并检查手机剩余空间。\n更新失败：选择相同开发者签名、版本不低于当前的完整安装包；未完成的更新请回到原任务重试。\n还是不行：先预览诊断报告，确认不含私人信息，再手动反馈。", "Won't open: check compatibility, end the run, then retry.\nNo message alerts: go through the Message alerts check.\nImport fails: select a complete, trusted APK set and check free storage.\nUpdate fails: use a complete APK set with the same signer and a version no older than installed. Retry unfinished updates from the original task.\nStill stuck: preview the diagnostic report, check it for private information, then report the problem."))
    private fun limitations() = toastDialog(L.text("副本在 Vessel 的应用空间中运行，共用 Vessel 的系统权限，不是安全隔离环境，请只添加信任的应用。\n\n部分系统服务、桌面小组件、32 位应用和完整性校验无法使用；需要所有文件访问、短信或默认短信应用、隔离进程（部分浏览器内核）的应用无法完整运行。银行、支付和部分游戏通常无法使用。\n\n通知依赖原应用的推送服务。清理缓存会保留账号；重置和删除会永久清除对应副本的数据。目前不支持备份恢复、签名轮换或版本降级。", "Instances run inside Vessel and share its system permissions. This is not a security sandbox; add only apps you trust.\n\nSome system services, widgets, 32-bit apps and integrity checks are unavailable. Apps that need all-files access, SMS or the default SMS role, or isolated processes (some browser engines) cannot run fully. Banking, payment and some games usually don't work.\n\nNotifications depend on each app's push service. Clearing cache keeps accounts; reset and deletion permanently erase that instance's data. Backup/restore, signing-key rotation and downgrades are not supported."))
    private fun whatsNew() = toastDialog(L.text("本次更新\n• 全新界面：首页图标网格，长按图标查看操作\n• 添加更快：直接从手机应用列表选择，添加后可立即打开\n• 消息提醒检查：逐项查看通知和后台设置\n• 完整添加、两个副本与版本更新、结束运行、清理缓存、重置与快捷方式", "This update\n• New design: a home grid; touch and hold an icon for its actions\n• Faster adding: pick from the phone's apps and open right away\n• Message alerts check: notification and background settings one by one\n• Full import, two instances and shared updates, end run, clear cache, reset and shortcuts"))

    private fun language() {
        show("language", AlertDialog.Builder(this).setTitle(L.text("语言 / Language", "语言 / Language")).setSingleChoiceItems(arrayOf(L.text("简体中文", "简体中文"), "English"), if (L.english) 1 else 0) { dialog, which ->
            L.setLanguage(this, if (which == 1) "en" else "zh"); dialog.dismiss(); recreate()
        }.setNegativeButton(L.text("返回", "Back"), null))
    }

    private fun licenses() { io.execute { val notice = assets.open("NOTICE").bufferedReader().use { it.readText() }; post { toastDialog(notice, "licenses") } } }

    private fun mutate(line: String, success: String? = null, operation: String = "profile", then: (() -> Unit)? = null, action: () -> Unit) {
        if (busy) return
        busy = true; progress = line; mutation = line; draw()
        io.execute {
            val result = runCatching(action)
            Diagnostics.record(this, operation, result.exceptionOrNull())
            post {
                mutation = null; busy = false; progress = null; sizes.clear()
                if (result.isSuccess && success != null) android.widget.Toast.makeText(this, success, android.widget.Toast.LENGTH_SHORT).show()
                result.onFailure { toastDialog(L.text("操作未完成，请重试。\n${L.error(it.message.orEmpty())}", "Operation incomplete. Please retry.\n${L.error(it.message.orEmpty())}")) }
                refresh()
                if (result.isSuccess) then?.invoke()
            }
        }
    }

    // --- install -------------------------------------------------------------------------------

    /**
     * Pick what to install: one APK, a base APK together with its split APKs (multi-select), or an
     * archive of them — a bundletool `.apks` or an `.xapk` (docs/02 §6).
     */
    private fun pickApk() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, REQUEST_APK)
    }

    @Deprecated("Activity result API without AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 13 && resultCode == RESULT_OK && data?.data != null) {
            exportDiagnostic(data.data!!)
            return
        }
        if (requestCode == REQUEST_SPACE_SETUP) {
            val status = SpaceSetup.returned(this, resultCode == RESULT_OK)
            Diagnostics.record(this, "spaceSetup", if (resultCode == RESULT_OK) null else IllegalStateException("setup canceled"))
            space = (space ?: SpaceSync.Snapshot(status, emptyList(), live = false)).copy(status = status)
            setupPage = 0; draw(); main.post(pollSpace)
            return
        }
        if (requestCode != REQUEST_APK || resultCode != RESULT_OK || data == null) return
        val uris = data.clipData?.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it).uri } }
            ?: listOfNotNull(data.data)
        if (uris.isEmpty()) return
        uris.forEach { uri -> runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        beginImport(uris.map { it.toString() }, true)
    }

    internal fun exportDiagnostic(uri: Uri) {
        val report = reportPreview ?: return
        io.execute {
            val result = runCatching { checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(report.toByteArray()) } }
            post { toastDialog(if (result.isSuccess) L.text("诊断文件已保存。", "Diagnostic file saved.") else L.text("保存未完成，请重新选择位置。", "Save failed. Please choose a location again.")) }
        }
    }

    private fun beginImport(sources: List<String>, uris: Boolean) {
        runCatching { imports.start(sources, uris, updateTarget) }.onFailure { toastDialog(L.error(it.message.orEmpty()) + "\n" + L.text("无法开始添加", "Cannot start import")) }
        navigate("add")
    }

    // --- per-guest actions ---------------------------------------------------------------------

    private fun launchMessage(error: String) = when (error) {
        "timeout" -> L.text("等了 20 秒仍没有响应。副本里的账号和数据都还在，可以再试一次；还是不行就先结束运行。", "No response after 20 seconds. The instance's accounts and data are safe. Try again, or end its run first.")
        "capacity" -> L.text("同时打开的副本太多了。先在首页长按另一个正在运行的副本，选择「结束运行」，再试一次。", "Too many instances are open. Touch and hold another running instance on the home screen, choose End run, then try again.")
        else -> L.error(error)
    }

    private fun runtimeLabel(vuid: Int): String = when {
        guests.firstOrNull { it.vuid.value == vuid }?.pendingDeletion == true -> L.text("删除未完成", "Removal unfinished")
        guests.firstOrNull { it.vuid.value == vuid }?.maintenance != null -> L.text("操作未完成", "Unfinished operation")
        launches.containsKey(vuid) -> L.text("正在打开…", "Opening…")
        runtime[vuid]?.getBoolean("running") == true -> L.text("正在运行", "Running")
        launchErrors.containsKey(vuid) -> L.text("上次没能打开", "Didn't open last time")
        runtime[vuid] == null -> L.text("正在检查状态…", "Checking state…")
        else -> L.text("未运行", "Not running")
    }

    private fun refreshRuntime() {
        if (checkingRuntime || isDestroyed) return
        checkingRuntime = true
        val ids = guests.map { it.vuid.value }
        io.execute {
            val result = runCatching { ids.associateWith { id -> VesselServer.activities { it.runtimeState(id) } } }
            post {
                checkingRuntime = false
                result.onSuccess { current ->
                    val changed = current.any { (id, value) -> runtime[id]?.getBoolean("running") != value.getBoolean("running") || runtime[id]?.getLong("lastUsed") != value.getLong("lastUsed") }
                    runtime = current; cachedRuntime = current
                    var ended = false
                    for ((id, time) in launches.toMap()) {
                        when {
                            (current[id]?.getLong("lastUsed") ?: 0) >= time -> { launches.remove(id); ended = true; Diagnostics.record(this, "launch", null) }
                            System.currentTimeMillis() - time > 20_000 -> {
                                launches.remove(id); ended = true
                                launchErrors[id] = "timeout"
                                Diagnostics.record(this, "launch", IllegalStateException("launch timeout"))
                            }
                        }
                    }
                    if ((changed || ended) && screen in listOf("library", "detail")) draw()
                }
            }
        }
    }

    private fun launch(guest: Guest) {
        val id = guest.vuid.value
        if (launches.containsKey(id)) return
        launchErrors.remove(id); launches[id] = System.currentTimeMillis(); draw()
        io.execute {
            val error = runCatching { library.launch(guest) }.getOrElse { it.message ?: it.javaClass.simpleName }
            if (error != null) post {
                launches.remove(id)
                launchErrors[id] = if (error.contains("slot", true)) "capacity" else error
                Diagnostics.record(this, "launch", IllegalStateException(error)); draw()
                guests.firstOrNull { it.vuid.value == id }?.let(::launchFail) ?: toastDialog(launchMessage(launchErrors.getValue(id)))
            }
        }
    }

    private fun showDetails(guest: Guest) { selected = guest.vuid.value; navigate("detail"); loadStorage(selected) }
    private fun loadStorage(vuid: Int) {
        io.execute {
            val guest = guests.firstOrNull { it.vuid.value == vuid } ?: return@execute
            val result = runCatching { library.storage(guest) }
            post { sizes[vuid] = result.getOrElse { Bundle().apply { putString("error", it.message ?: L.text("请稍后重试", "Please retry later")) } }; if (screen == "detail" && selected == vuid) draw() }
        }
    }
    private fun formatBytes(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(this, bytes)
    private fun operationName(op: String) = when (op) { "stop" -> L.text("结束运行", "End run"); "cache" -> L.text("清理缓存", "Clear cache"); else -> L.text("重置副本", "Reset instance") }
    private fun maintain(guest: Guest, op: String) = mutate(L.text("正在${operationName(op)}…", "Working: ${operationName(op)}…"), success = operationName(op) + " · " + L.text("已完成", "Completed"), operation = op) { library.maintain(guest, op) }
    private fun confirmMaintenance(guest: Guest, op: String) {
        val message = when (op) {
            "stop" -> L.text("结束这个副本的进程、任务和通知，账号和数据都会保留。这不是冻结：之后仍可再次打开，也可能被系统事件唤起。", "Ends this instance's processes, tasks and notifications, keeping accounts and data. This does not freeze it: you or system events may start it again.")
            "cache" -> L.text("会先结束运行，只清理这个副本的缓存。账号、数据库和网页登录信息都会保留。", "Ends the current run, then clears only this instance's cache. Accounts, databases and web sign-in data are kept.")
            else -> L.text("会先结束运行，然后永久清除这个副本的账号、应用数据和网页会话，需要重新登录。名称、置顶设置和共用的安装包会保留。", "Ends the current run, then permanently clears this instance's accounts, app data and web sessions. Sign-in is required again. Name, pin and shared APKs are kept.")
        }
        show("maintain:$op:${guest.vuid.value}", AlertDialog.Builder(this).setTitle(operationName(op) + L.text("？", "?")).setMessage(message + L.text("\n手机里的原应用和其他副本不受影响。", "\nThe phone's own app and other instances are unaffected."))
            .setPositiveButton(operationName(op)) { _, _ -> maintain(guest, op) }.setNegativeButton(L.text("取消", "Cancel"), null))
    }

    private fun confirmRemove(guest: Guest) {
        show("remove:${guest.vuid.value}", AlertDialog.Builder(this).setTitle(L.text("删除「${name(guest)}」？", "Delete “${name(guest)}”?"))
            .setMessage(L.text("会永久删除这个副本在 Vessel 里的账号和数据。手机里的原应用和其他副本不受影响。", "Permanently deletes this instance's accounts and data inside Vessel. The phone's own app and other instances are unaffected."))
            .setPositiveButton(L.text("删除副本", "Delete instance")) { _, _ -> mutate(L.text("正在删除副本…", "Deleting instance…"), operation = "remove") { library.uninstall(guest) } }
            .setNegativeButton(L.text("取消", "Cancel"), null))
    }

    // --- system space (docs/09 §10) --------------------------------------------------------------

    private fun spaceStatus(): SpaceStatus = space?.status ?: SpaceStatus()
    private fun spaceRows(): List<SystemRecord> = space?.rows.orEmpty()
    private fun spaceName(row: SystemRecord) = row.displayName.ifBlank { row.label.ifBlank { row.packageName } }
    private fun statusText(status: SpaceStatus) = L.space(when (status.phase) {
        SpacePhase.READY -> "status_ready"; SpacePhase.PAUSED -> "status_paused"; SpacePhase.NOT_SET_UP -> "status_not_set_up"
        SpacePhase.SETTING_UP -> "status_setting_up"; SpacePhase.FINISHING -> "status_finishing"; SpacePhase.UNAVAILABLE -> "status_unavailable"
    })
    private fun filterName(filter: String) = when (filter) { "vessel" -> L.space("vessel_space"); "system" -> L.space("system_space"); else -> L.space("filter_all") }
    private fun filterMenu(anchor: View) = PopupMenu(this, anchor).apply {
        listOf("all", "vessel", "system").forEachIndexed { i, f -> menu.add(0, i, i, filterName(f)).isChecked = libraryFilter == f }
        menu.setGroupCheckable(0, true, true)
        setOnMenuItemClickListener { item -> libraryFilter = listOf("all", "vessel", "system")[item.itemId]; prefs.edit().putString("libraryFilter", libraryFilter).apply(); draw(); true }
        show()
    }

    /** Asks the system (and, when it is running, the space) again; at most every 5 s unless [force]. */
    private fun refreshSpace(force: Boolean = false) {
        if (isDestroyed || (!force && android.os.SystemClock.elapsedRealtime() - spaceRefreshedAt < 5_000)) return
        spaceRefreshedAt = android.os.SystemClock.elapsedRealtime()
        SpaceSync.refresh(this) { snapshot ->
            val owner = owner?.get()?.takeIf { !it.isDestroyed } ?: return@refresh
            val shown = owner.space?.let(::shownState)
            owner.space = snapshot
            owner.loadSpaceIcons(snapshot.rows)
            // A redraw moves TalkBack's focus; redraw only when something on screen changes.
            if (owner.screen in SPACE_SCREENS && shown != shownState(snapshot)) owner.draw()
        }
    }

    /** What the screens show of a snapshot (its timestamps change on every look and show nowhere but as "last known"). */
    private fun shownState(s: SpaceSync.Snapshot) = listOf(s.status.copy(since = 0, lastHandshakeAt = 0, lastRelayError = null), s.rows.map { it.copy(lastSeenAt = 0) }, s.live, s.failure, s.restrictions)

    /** The system's own badged icon when the launcher API gives it, else the phone's icon and Vessel's briefcase. */
    private fun loadSpaceIcons(rows: List<SystemRecord>) {
        val missing = rows.map { it.packageName }.filter { it !in spaceIcons }
        if (missing.isEmpty()) return
        io.execute {
            val user = SpaceAvailability.spaceUser(this)
            val apps = getSystemService(android.content.pm.LauncherApps::class.java)
            val icons = missing.associateWith { pkg ->
                val badged = user?.let { runCatching { apps.getActivityList(pkg, it).firstOrNull()?.getBadgedIcon(0) }.getOrNull() }
                (badged ?: runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()) to (badged != null)
            }
            post { spaceIcons.putAll(icons); if (screen in SPACE_SCREENS) draw() }
        }
    }
    private fun spaceIcon(row: SystemRecord, size: Int, dim: Boolean = false): View {
        val (icon, badged) = spaceIcons[row.packageName] ?: (null to false)
        return ui.appIcon(icon, spaceName(row), size, dim = dim, badgeIcon = if (badged) null else R.drawable.ic_briefcase)
    }

    private fun spaceCell(row: SystemRecord): View {
        val paused = spaceStatus().phase == SpacePhase.PAUSED
        val pending = row.state == SystemRecordState.PENDING_PLAY
        val removed = row.state == SystemRecordState.SPACE_REMOVED
        val state = when { removed -> L.space("library_removed_row"); paused -> L.space("status_paused"); pending -> L.space("library_pending_play"); else -> null }
        return LinearLayout(this).tipTarget("instance").apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(2), dp(8), dp(2), dp(10))
            isClickable = true; isFocusable = true; ui.pressable(this, null, 18)
            ui.asButton(this, click = if (paused || pending || removed) L.text("查看详情", "view details") else L.text("打开", "open"), longClick = L.text("更多操作", "more actions"))
            addView(spaceIcon(row, 58, dim = paused || pending || removed))
            addView(ui.label(spaceName(row), 13f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
            state?.let { addView(ui.label(it, 12f, ui.tint(Tone.WARNING)).apply { gravity = Gravity.CENTER }) }
            contentDescription = listOfNotNull(spaceName(row), L.space("badge_system"), state).joinToString(L.text("，", ", "))
            setOnClickListener {
                when {
                    removed -> Unit
                    paused -> pauseHint()
                    pending -> showSpaceDetails(row)
                    else -> launchSpace(row)
                }
            }
            setOnLongClickListener { if (!removed) showSpaceDetails(row); true }
        }
    }
    private fun showSpaceDetails(row: SystemRecord, from: String = "library") { spacePkg = row.packageName; spaceBack = from; navigate("spaceDetail") }

    /** Opens it in the space: the launcher API directly, the relay as fallback (docs/09 §6.1 b). */
    private fun launchSpace(row: SystemRecord) {
        val failure = SpaceClient.launch(this, row.packageName)
        Diagnostics.recordSpace(this, "spaceLaunch", failure?.wire)
        failure?.let { toastDialog(L.space(it.key)) }
    }
    /** A UI op inside the space through the relay; explains why when the space can't take it. */
    private fun relayOp(op: String, pkg: String? = null) {
        val failure = SpaceClient.relay(this, op, pkg)
        Diagnostics.recordSpace(this, "spaceRelay", failure?.wire)
        failure?.let { toastDialog(L.space(it.key)) }
    }
    private fun pauseHint() = toastDialog(L.space("manage_pause_hint"))

    // The add flow's "where to put it" card (docs/09 §8.3, design §3.2).

    private fun placementOf(job: JSONObject): JSONObject? = job.optJSONObject("placement")
    private fun placementOptions(p: JSONObject) = p.optJSONArray("options")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
    /** The space the add goes to: the user's pick if still offered, else the recommendation. */
    private fun chosenSpace(job: JSONObject): String? {
        val p = placementOf(job) ?: return null
        return placementChoice?.takeIf { it in placementOptions(p) } ?: p.optString("preselected")
    }
    /** Whether the system space can take an add right now; else the text and action explaining why. */
    private fun systemBlocked(): Pair<String, Pair<String, () -> Unit>?>? = when (spaceStatus().phase) {
        SpacePhase.READY -> null
        SpacePhase.NOT_SET_UP -> L.space("option_needs_setup") to (L.space("option_go_setup") to { startSpaceSetup("add") })
        SpacePhase.PAUSED -> L.space("option_paused") to (L.space("option_go_resume") to ::pauseHint)
        SpacePhase.SETTING_UP, SpacePhase.FINISHING -> L.space("option_setting_up") to null
        SpacePhase.UNAVAILABLE -> L.space(SpaceAvailability.textKey(spaceStatus().unavailableReason)) to null
    }
    private fun placementCard(job: JSONObject) {
        val p = placementOf(job) ?: return
        val options = placementOptions(p)
        val reason = p.optString("reason")
        // A file import with no system space set up has nothing to choose; the card would only add noise.
        if ("SYSTEM" !in options && reason != "reason_system_has_one" && spaceStatus().phase !in listOf(SpacePhase.READY, SpacePhase.PAUSED)) return
        val preselected = p.optString("preselected")
        val chosen = chosenSpace(job)
        val needsGoogle = p.optJSONArray("google")?.length()?.let { it > 0 } == true
        section(L.space("placement_title"))
        content.addView(ui.card().tipTarget("placement").apply {
            listOf("SYSTEM", "VESSEL").filter { it in options }.sortedBy { if (it == preselected) 0 else 1 }.forEachIndexed { i, option ->
                if (i > 0) addView(ui.divider(56))
                val name = L.space(if (option == "SYSTEM") "system_space" else "vessel_space")
                val title = if (option == preselected && options.size > 1) L.space("placement_recommended", name) else name
                val blocked = if (option == "SYSTEM") systemBlocked() else null
                val subtitle = listOfNotNull(
                    if (option == preselected) L.space(reason) else if (option == "VESSEL" && needsGoogle) L.space("placement_vessel_no_google") else null,
                    if (option == "SYSTEM") blocked?.first ?: routeText(p.optString("route")) else null,
                ).joinToString("\n")
                addView(placementOption(title, subtitle, option == chosen, blocked?.second) { placementChoice = option; draw() })
            }
        }, inset())
    }
    private fun routeText(route: String) = when (route) {
        "ENABLE_PREINSTALLED" -> L.space("route_enable"); "ALREADY_IN_SPACE" -> L.space("route_already"); else -> L.space("route_play")
    }
    /**
     * One choice of the card: a radio row whose state TalkBack reads, with an optional fix-it action
     * under its text — beside it, the button squeezed the text into a sliver at large text sizes.
     */
    private fun placementOption(title: String, subtitle: String, checked: Boolean, action: Pair<String, () -> Unit>?, pick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP; minimumHeight = dp(64); setPaddingRelative(dp(16), dp(14), dp(16), dp(12))
        addView(if (checked) ui.icon(R.drawable.ic_check_circle, ui.accent, 22) else View(this@LibraryActivity).apply { background = ui.oval(android.graphics.Color.TRANSPARENT, ui.outline) },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(16); topMargin = dp(2) })
        addView(LinearLayout(this@LibraryActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.label(title, 16f, ui.ink, if (checked) 500 else 400))
            if (subtitle.isNotEmpty()) addView(ui.label(subtitle, 14f, ui.muted))
            action?.let { (label, run) -> addView(ui.button(label, Kind.TONAL) { run() }.apply { textSize = 14f; minHeight = dp(48); minimumHeight = dp(48); setPadding(dp(16), 0, dp(16), 0) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) }) }
        }, weighted())
        isClickable = true; isFocusable = true; ui.pressable(this, null, 0)
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.RadioButton::class.java.name; info.isCheckable = true; info.isChecked = checked
            }
        }
        contentDescription = listOf(title, subtitle).filter { it.isNotEmpty() }.joinToString(L.text("，", ", "))
        setOnClickListener { pick() }
    }

    /** The rest of the add page when the system space is chosen: name, the route's note and its action. */
    private fun systemReview(job: JSONObject) {
        val route = placementOf(job)?.optString("route").orEmpty()
        val blocked = systemBlocked()
        if (route != "ALREADY_IN_SPACE") nameField(job.optString("name")) { imports.setName(it); importRevision = imports.revision }
        note(L.space("work_tab_hint"), top = 0)
        when {
            route == "ALREADY_IN_SPACE" -> spaceRows().firstOrNull { it.packageName == job.optString("package") }?.let { row ->
                bottomAction(L.text("查看副本", "View instance")) { showSpaceDetails(row, "add") } }
            blocked != null -> blocked.second?.let { (label, run) -> bottomAction(label) { run() } }
            route == "ENABLE_PREINSTALLED" -> bottomAction(L.space("action_put_in_space"), Kind.FILLED, R.drawable.ic_briefcase, enabled = !busy) { putInSpace(job, route) }
            else -> bottomAction(L.space("add_open_play"), Kind.FILLED, R.drawable.ic_external, enabled = !busy) { putInSpace(job, route) }
        }
        bottomAction(L.text("取消", "Cancel"), Kind.TEXT) { placementChoice = null; cancelImport() }
    }
    /**
     * The system-space add (docs/09 §7): a preinstalled app is switched on in the space; any other
     * opens its Play page there. Nothing is copied: the staged APKs of the check are discarded.
     */
    private fun putInSpace(job: JSONObject, route: String) {
        if (busy) return
        // The name field writes to the session as the user types; [job] is the page's earlier snapshot.
        val pkg = job.optString("package"); val label = job.optString("label"); val name = imports.snapshot().optString("name").trim()
        fun finished(kind: String) {
            spaceDone = "$kind:$pkg"; placementChoice = null
            space = space?.copy(rows = SpaceStore(this).rows())
            runCatching { imports.cancel() }
            navigate("spaceDone"); refreshSpace(force = true)
        }
        if (route == "ENABLE_PREINSTALLED") {
            busy = true; progress = L.space("progress_putting"); draw()
            SpaceSync.add(this, pkg, name, label) { result ->
                busy = false; progress = null
                Diagnostics.recordSpace(this, "spaceAdd", result.failure?.wire ?: result.code.takeIf { it != SpaceProtocol.OK })
                when {
                    result.ok -> finished("enable")
                    // Not preinstalled after all: SpaceSync opened its Play page instead and recorded it as pending.
                    result.code == SpaceProtocol.NOT_PREINSTALLED && SpaceStore(this).rows().any { it.packageName == pkg && it.state == SystemRecordState.PENDING_PLAY } -> finished("play")
                    else -> { draw(); toastDialog(L.space(result.textKey)) }
                }
            }
        } else {
            val failure = SpaceSync.installFromPlay(this, pkg, name, label)
            Diagnostics.recordSpace(this, "spaceAdd", failure?.wire)
            if (failure == null) finished("play") else toastDialog(L.space(failure.key))
        }
    }
    private fun spaceDoneScreen() {
        val (kind, pkg) = spaceDone?.split(":", limit = 2)?.let { it[0] to it.getOrElse(1) { "" } } ?: ("" to "")
        val row = spaceRows().firstOrNull { it.packageName == pkg }
        val label = row?.let(::spaceName) ?: runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(if (shortWindow()) 16 else 96), dp(32), dp(24))
            addView(row?.let { spaceIcon(it, 96) } ?: ui.appIcon(runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull(), label, 96, badgeIcon = R.drawable.ic_briefcase))
            addView(ui.label(if (kind == "enable") L.space("add_done_system", label) else L.space("add_done_play", label), 18f, ui.ink, 500).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(28), 0, 0) }.also(::contentHeading))
        })
        if (kind == "enable" && row != null) bottomAction(L.text("立即打开", "Open now"), Kind.FILLED, R.drawable.ic_play) { launchSpace(row) }
        bottomAction(L.text("完成", "Done"), if (kind == "enable") Kind.TEXT else Kind.FILLED) { spaceDone = null; navigate("library") }
    }

    // Manage → System space (design §3.5).

    private fun spaceScreen() {
        val snapshot = space
        val status = spaceStatus()
        when (status.phase) {
            SpacePhase.NOT_SET_UP -> {
                content.addView(ui.label(L.space("system_space_definition"), 15f, ui.muted).apply { setPadding(dp(24), dp(4), dp(24), dp(12)) })
                note(L.space("work_profile_note"), top = 0)
                bottomAction(L.space("manage_setup"), Kind.FILLED, R.drawable.ic_briefcase) { startSpaceSetup(null) }
            }
            SpacePhase.UNAVAILABLE -> {
                content.addView(ui.banner(Tone.NEUTRAL, R.drawable.ic_info, L.space("unavailable_title"), L.space(SpaceAvailability.textKey(status.unavailableReason))), inset(top = 4))
                note(L.space("vessel_unaffected"))
            }
            SpacePhase.SETTING_UP, SpacePhase.FINISHING -> content.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(24))
                addView(ui.spinner(20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
                addView(ui.label(L.space("setup_finishing"), 15f, ui.muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
            })
            SpacePhase.READY, SpacePhase.PAUSED -> {
                val paused = status.phase == SpacePhase.PAUSED
                content.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(4), dp(24), dp(16))
                    addView(ui.label(L.space("system_space"), 22f, ui.ink, 700).also(::contentHeading), weighted())
                    addView(ui.statusChip(statusText(status), if (paused) Tone.WARNING else Tone.SUCCESS, withDot = !paused))
                })
                if (paused) content.addView(ui.banner(Tone.WARNING, R.drawable.ic_alert, L.space("option_paused"), L.space("manage_pause_hint")), inset())
                else snapshot?.failure?.let { content.addView(ui.banner(Tone.NEUTRAL, R.drawable.ic_info, L.space(it.key),
                    snapshot.status.lastHandshakeAt.takeIf { t -> t > 0 }?.let { t -> L.space("library_last_known", whenText(t)) }), inset()) }
                section(L.space("detail_google_account"))
                group(
                    ui.row(R.drawable.ic_login, if (status.accountCount >= 0) L.space("manage_accounts", status.accountCount) else L.space("manage_accounts_unknown"),
                        L.space("manage_account_settings"), chevron = true) { relayOp(SpaceProtocol.OP_ACCOUNT_SETTINGS) },
                    ui.row(R.drawable.ic_add, L.space("manage_account_add"), chevron = true) { relayOp(SpaceProtocol.OP_ACCOUNT) },
                    if (status.playEnabled == false) ui.row(R.drawable.ic_alert, L.space("manage_play_retry"), null, ui.warning) {
                        SpaceSync.retryPlay(this) { r -> Diagnostics.recordSpace(this, "spacePlay", r.failure?.wire ?: r.code.takeIf { it != SpaceProtocol.OK }); toastDialog(L.space(r.textKey)); refreshSpace(force = true) }
                    } else null,
                )
                val rows = spaceRows()
                section(L.space("manage_apps", rows.size))
                if (rows.isEmpty()) content.addView(ui.card().apply {
                    addView(ui.label(L.space("manage_no_apps"), 15f, ui.muted).apply { setPadding(dp(20), dp(16), dp(20), dp(4)) })
                    addView(ui.button(L.space("manage_add_app"), Kind.TEXT) { startAdd() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8); bottomMargin = dp(8) })
                }, inset())
                else content.addView(ui.card().apply { rows.forEachIndexed { i, row -> if (i > 0) addView(ui.divider(72)); addView(spaceAppRow(row)) } }, inset())
                section(L.space("manage_pause"))
                group(ui.row(R.drawable.ic_stop, L.space("manage_pause"), L.space("manage_pause_hint"), chevron = true) { pauseHint() })
                section(L.space("about_title"))
                content.addView(ui.card().apply {
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                    for (key in listOf("about_work_profile", "about_power", "about_isolation")) addView(ui.label(L.space(key), 14f, ui.muted).apply { setPadding(0, 0, 0, dp(10)) })
                    snapshot?.restrictions?.takeIf { it.isNotEmpty() }?.let { list ->
                        addView(ui.label(L.space("about_restrictions"), 14f, ui.ink, 500))
                        list.forEach { addView(ui.label("• " + SpaceStrings.restriction(it, L.isEnglish()), 14f, ui.muted)) }
                    }
                }, inset())
                group(ui.row(R.drawable.ic_help, L.space("manage_faq"), chevron = true) { toastDialog(L.space("faq_network")) })
                group(ui.row(R.drawable.ic_delete, L.space("manage_delete"), null, ui.danger, ui.danger) { confirmWipe() }, top = 4)
            }
        }
    }
    private fun spaceAppRow(row: SystemRecord) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPaddingRelative(dp(10), dp(8), dp(16), dp(8))
        addView(spaceIcon(row, 40, dim = row.state != SystemRecordState.PRESENT), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        addView(LinearLayout(this@LibraryActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.label(spaceName(row), 16f))
            if (row.state == SystemRecordState.PENDING_PLAY) addView(ui.label(L.space("library_pending_play"), 13f, ui.muted))
        }, weighted())
        addView(ui.icon(R.drawable.ic_chevron_right, ui.faint, 20), LinearLayout.LayoutParams(dp(20), dp(20)))
        isClickable = true; isFocusable = true; ui.pressable(this, null, 0); ui.asButton(this)
        contentDescription = listOfNotNull(spaceName(row), if (row.state == SystemRecordState.PENDING_PLAY) L.space("library_pending_play") else null).joinToString(L.text("，", ", "))
        setOnClickListener { showSpaceDetails(row, "space") }
    }

    // A system-space instance's details (design §3.4): open, account, notifications, Play, remove.

    private fun spaceDetailScreen() {
        val row = spaceRows().firstOrNull { it.packageName == spacePkg }
        if (row == null) {
            content.addView(centerMessage(L.text("副本已移除", "Instance removed"), L.text("返回首页查看现在的副本。", "Go back to see your instances.")))
            bottomAction(L.text("回到首页", "Back to home")) { navigate("library") }
            return
        }
        val paused = spaceStatus().phase == SpacePhase.PAUSED
        val pending = row.state == SystemRecordState.PENDING_PLAY
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(4), dp(8), dp(20))
            addView(spaceIcon(row, 72), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) })
            addView(LinearLayout(this@LibraryActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@LibraryActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(ui.label(spaceName(row), 24f, ui.ink, 700).also(::contentHeading), weighted())
                    addView(ui.iconButton(R.drawable.ic_edit, L.text("重命名", "Rename"), ui.muted) { renameSpace(row) })
                })
                addView(ui.label(L.space("badge_system"), 14f, ui.muted))
                addView(ui.statusChip(when { pending -> L.space("library_pending_play"); paused -> L.space("status_paused"); else -> L.space("status_ready") },
                    if (pending || paused) Tone.WARNING else Tone.SUCCESS), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
            }, weighted())
        })
        if (pending) {
            content.addView(ui.banner(Tone.NEUTRAL, R.drawable.ic_info, L.space("detail_pending"), null,
                listOf(ui.button(L.space("detail_view_in_play"), Kind.TEXT) { relayOp(SpaceProtocol.OP_PLAY, row.packageName) })), inset())
            group(ui.row(R.drawable.ic_close, L.space("detail_forget"), null, ui.danger, ui.danger) { SpaceSync.forget(this, row.packageName); space = space?.copy(rows = spaceRows() - row); navigate(spaceBack) })
            return
        }
        if (paused) content.addView(ui.banner(Tone.WARNING, R.drawable.ic_alert, L.space("option_paused"), L.space("manage_pause_hint")), inset())
        content.addView(ui.button(L.space("detail_open"), Kind.FILLED, R.drawable.ic_play) { if (paused) pauseHint() else launchSpace(row) }, inset(bottom = 24))
        group(
            ui.row(R.drawable.ic_login, L.space("detail_google_account"), L.space("manage_account_settings"), chevron = true) { relayOp(SpaceProtocol.OP_ACCOUNT_SETTINGS) },
            ui.row(R.drawable.ic_bell, L.space("detail_notifications"), chevron = true) { relayOp(SpaceProtocol.OP_NOTIFICATIONS, row.packageName) },
            ui.row(R.drawable.ic_external, L.space("detail_view_in_play"), external = true) { relayOp(SpaceProtocol.OP_PLAY, row.packageName) },
        )
        group(ui.row(R.drawable.ic_delete, L.space("detail_remove"), null, ui.danger, ui.danger) { confirmSpaceRemove(row) }, top = 4)
        footnote(L.space("work_tab_hint"))
    }
    private fun renameSpace(row: SystemRecord, draft: String = row.displayName) {
        val input = ui.input(L.text("例如：工作", "For example: Work"), draft).apply { filters = arrayOf(InputFilter.LengthFilter(64)) }
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0)
            addView(input, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(24), 0, dp(24), dp(8)) })
            addView(nameChips(input).apply { setPadding(dp(4), 0, dp(4), 0) })
        }
        show("spaceRename:${row.packageName}", AlertDialog.Builder(this).setTitle(L.text("重命名副本", "Rename instance")).setMessage(L.text("留空时使用应用原名。", "Leave blank to use the app's original name.")).setView(frame)
            .setPositiveButton(L.text("保存", "Save")) { _, _ ->
                val name = input.text.toString().trim().filterNot { it.isISOControl() }
                SpaceSync.rename(this, row.packageName, name)
                space = space?.copy(rows = spaceRows().map { if (it.packageName == row.packageName) it.copy(displayName = name) else it }); draw()
            }
            .setNegativeButton(L.text("取消", "Cancel"), null)) { input.text.toString() }
    }
    private fun confirmSpaceRemove(row: SystemRecord) {
        show("spaceRemove:${row.packageName}", AlertDialog.Builder(this).setTitle(L.space("detail_remove") + L.text("？", "?"))
            .setMessage(L.space("detail_remove_confirm", spaceName(row)))
            .setPositiveButton(L.space("detail_remove")) { _, _ ->
                busy = true; progress = L.space("progress_removing"); draw()
                SpaceSync.remove(this, row.packageName) { result ->
                    busy = false; progress = null
                    Diagnostics.recordSpace(this, "spaceRemove", result.failure?.wire ?: result.code.takeIf { it != SpaceProtocol.OK })
                    if (result.ok) { space = space?.copy(rows = spaceRows().filter { it.packageName != row.packageName }); navigate(spaceBack) }
                    else { draw(); toastDialog(L.space(result.textKey)) }
                }
            }
            .setNegativeButton(L.text("取消", "Cancel"), null))
    }
    /** Deleting the whole space: the apps it holds, then the typed word (design §4, docs/09 §7). */
    private fun confirmWipe(draft: String = "") {
        val rows = spaceRows()
        val word = L.space("delete_word")
        val input = ui.input(L.space("delete_type_hint", word), draft).apply { filters = arrayOf(InputFilter.LengthFilter(16)) }
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(4), dp(24), 0)
            addView(ui.label(L.space("delete_body", rows.size), 15f, ui.ink))
            rows.forEach { addView(ui.label("• " + spaceName(it), 15f, ui.muted)) }
            addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        }
        val dialog = AlertDialog.Builder(this).setTitle(L.space("delete_title")).setView(ScrollView(this).apply { addView(frame) })
            .setPositiveButton(L.space("manage_delete")) { _, _ ->
                busy = true; progress = L.space("progress_deleting_space"); draw()
                SpaceSync.wipe(this) { result ->
                    busy = false; progress = null
                    Diagnostics.recordSpace(this, "spaceWipe", result.failure?.wire ?: result.code.takeIf { it != SpaceProtocol.OK })
                    if (result.ok) { space = SpaceSync.Snapshot(SpaceStore(this).status(), emptyList(), live = false); spaceIcons.clear(); navigate("settings"); toastDialog(L.space("delete_done")) }
                    else { draw(); toastDialog(L.space(result.textKey)) }
                }
            }
            .setNegativeButton(L.text("取消", "Cancel"), null).create()
        show("wipe", dialog) { input.text.toString() }
        val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun check() { confirm.isEnabled = input.text.toString().trim().equals(word, ignoreCase = true) }
        input.addTextChangedListener(watcher { check() }); check()
        confirm.setTextColor(ui.danger)
    }

    // One-time setup (design §3.3): three screens, the system's own setup, then the closing page.

    private fun startSpaceSetup(returnTo: String?) { setupReturn = returnTo; setupPage = 0; navigate("spaceSetup") }
    private fun beginSpaceSetup() {
        val started = runCatching { startActivityForResult(SpaceSetup.intent(this), REQUEST_SPACE_SETUP) }
        started.exceptionOrNull()?.let {
            Diagnostics.record(this, "spaceSetup", it)
            space = space?.copy(status = SpaceSetup.returned(this, false)); draw()
        } ?: run { space = space?.copy(status = SpaceStore(this).status()); draw() }
    }
    private fun spaceSetupScreen() {
        val status = spaceStatus()
        when (status.phase) {
            SpacePhase.UNAVAILABLE -> {
                setupIllustration(R.drawable.ic_info, ui.tonal, ui.iconInk)
                setupText(L.space("unavailable_title"), L.space(SpaceAvailability.textKey(status.unavailableReason)))
                note(L.space("vessel_unaffected"))
                bottomAction(L.text("返回", "Back")) { navigate(setupReturn ?: "library") }
            }
            SpacePhase.SETTING_UP, SpacePhase.FINISHING -> {
                content.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(32), dp(if (shortWindow()) 16 else 96), dp(32), dp(24))
                    addView(ui.spinner(36), LinearLayout.LayoutParams(dp(36), dp(36)))
                    addView(ui.label(L.space("setup_finishing"), 20f, ui.ink, 500).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }.also(::contentHeading))
                    addView(ui.label(L.space("setup_wait_hint"), 15f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
                })
            }
            SpacePhase.READY, SpacePhase.PAUSED -> {
                setupIllustration(R.drawable.ic_check, ui.successSoft, ui.success)
                setupText(L.space("setup_ready_title"), L.space("system_space_definition"))
                val job = imports.snapshot()
                bottomAction(L.space("setup_add_account"), Kind.FILLED, R.drawable.ic_login) { relayOp(SpaceProtocol.OP_ACCOUNT) }
                if (setupReturn == "add" && job.optString("phase") == "review") bottomAction(L.space("setup_continue_add", job.optString("label", job.optString("package"))), Kind.TONAL) {
                    placementChoice = "SYSTEM"; setupReturn = null; navigate("add") }
                else bottomAction(L.space("setup_add_apps"), Kind.TONAL, R.drawable.ic_add) { setupReturn = null; startAdd() }
                bottomAction(L.space("setup_later"), Kind.TEXT) { setupReturn = null; navigate("library") }
            }
            SpacePhase.NOT_SET_UP -> {
                if (status.setupCanceled && setupPage == 0) content.addView(ui.banner(Tone.NEUTRAL, R.drawable.ic_info, L.space("setup_canceled"), null,
                    listOf(ui.button(L.text("知道了", "OK"), Kind.TEXT) { space = space?.copy(status = SpaceSync.noticesShown(this)); draw() })), inset(top = 4))
                val page = setupPage.coerceIn(0, 2)
                setupIllustration(listOf(R.drawable.ic_briefcase, R.drawable.ic_shield_check, R.drawable.ic_alert)[page], ui.accentSoft, ui.onAccentSoft)
                content.addView(ui.label("${page + 1} / 3", 13f, ui.muted, 500).apply { gravity = Gravity.CENTER; contentDescription = L.text("第 ${page + 1} 步，共 3 步", "Step ${page + 1} of 3") }, LinearLayout.LayoutParams(-1, -2))
                setupText(L.space(listOf("setup_1_title", "setup_2_title", "setup_3_title")[page]), L.space(listOf("setup_1_body", "setup_2_body", "setup_3_body")[page]))
                if (page == 0) note(L.space("work_profile_note"), top = 0)
                if (page == 2) note(L.space("setup_wait_hint"), top = 0)
                if (page < 2) bottomAction(L.space("setup_next")) { setupPage = page + 1; draw() }
                else bottomAction(L.space("setup_start"), Kind.FILLED, R.drawable.ic_briefcase, enabled = !busy) { beginSpaceSetup() }
                bottomAction(L.text("取消", "Cancel"), Kind.TEXT) { navigate(setupReturn ?: "library") }
            }
        }
    }
    private fun setupIllustration(icon: Int, fill: Int, tint: Int) = content.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER; setPadding(0, dp(if (shortWindow()) 8 else 48), 0, dp(16)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(FrameLayout(this@LibraryActivity).apply {
            background = ui.oval(fill)
            addView(ui.icon(icon, tint, 40), FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(88), dp(88)))
    }, LinearLayout.LayoutParams(-1, -2))
    private fun setupText(title: String, body: String) {
        content.addView(ui.label(title, 24f, ui.ink, 700).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(8), dp(32), 0) }.also(::contentHeading), LinearLayout.LayoutParams(-1, -2))
        content.addView(ui.label(body, 16f, ui.muted).apply { gravity = Gravity.CENTER; setPadding(dp(32), dp(12), dp(32), dp(16)) }, LinearLayout.LayoutParams(-1, -2))
    }

    // --- dialogs -------------------------------------------------------------------------------

    private fun loadingText() = if (loadFailed) L.text("暂时无法读取应用库。稍后返回此页面会重新读取。", "Cannot load the library. It reloads when you return to this screen.") else L.text("正在读取…", "Loading…")

    private fun toastDialog(message: String, key: String = "message") {
        show(key, AlertDialog.Builder(this).setMessage(message).setPositiveButton(L.text("知道了", "OK"), null)) { message.takeIf { key == "message" } }
    }

    private fun show(key: String, builder: AlertDialog.Builder, text: () -> String? = { null }) = show(key, builder.create(), text)
    /** Tracks the open dialog so a rotation or process restart shows it again instead of dropping it. */
    private fun show(key: String, created: Dialog, text: () -> String? = { null }) {
        tips.detach()
        dialog?.let { it.setOnDismissListener(null); it.dismiss() }
        returnFocus = window.peekDecorView()?.let(::descendants)?.firstOrNull { it.isShown && it.createAccessibilityNodeInfo().isAccessibilityFocused }?.let(::identity)
        created.setOnDismissListener { if (dialog === created) { dialog = null; dialogKey = null; dialogText = { null }; draw() } }
        dialog = created; dialogKey = key; dialogText = text
        created.show()
    }

    private fun restoreDialog() {
        val (key, text) = pendingDialog ?: return
        val parts = key.split(":")
        if (parts[0] == "networkPolicy" && networkPolicies == null) return
        if (parts[0] in listOf("spaceRemove", "spaceRename", "wipe")) {
            pendingDialog = null
            val row = spaceRows().firstOrNull { it.packageName == parts.getOrNull(1) }
            when (parts[0]) {
                "wipe" -> confirmWipe(text.orEmpty())
                "spaceRemove" -> row?.let(::confirmSpaceRemove)
                "spaceRename" -> row?.let { renameSpace(it, text ?: it.displayName) }
            }
            return
        }
        val guest = parts.lastOrNull()?.toIntOrNull()?.let { id -> guests.firstOrNull { it.vuid.value == id } }
        if (parts.size > 1 && guest == null) { if (loaded) pendingDialog = null; return }
        pendingDialog = null
        when (parts[0]) {
            "message" -> text?.let { toastDialog(it) }
            "licenses" -> licenses()
            "help" -> deviceHelp()
            "feedback" -> feedback()
            "language" -> language()
            "networkExit" -> chooseNetworkExit()
            "networkType" -> chooseNetworkType()
            "networkPolicy" -> chooseNetworkPolicy(guest!!)
            "second" -> createSecond(guest!!)
            "rename" -> rename(guest!!, text ?: guest.displayName)
            "maintain" -> confirmMaintenance(guest!!, parts[1])
            "remove" -> confirmRemove(guest!!)
            "sheet" -> sheet(guest!!)
            "fail" -> launchFail(guest!!)
        }
    }

    private companion object {
        const val REQUEST_APK = 1
        const val REQUEST_SPACE_SETUP = 42
        val SPACE_SCREENS = setOf("library", "add", "settings", "space", "spaceDetail", "spaceSetup", "spaceDone")
        /** Shared across instances so background work outlives a rotation; it reports through [owner]. */
        val io: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor()
        var owner: java.lang.ref.WeakReference<LibraryActivity>? = null
        var cachedGuests: List<Guest>? = null
        var cachedRuntime = emptyMap<Int, Bundle>()
        var mutation: String? = null
    }
}
