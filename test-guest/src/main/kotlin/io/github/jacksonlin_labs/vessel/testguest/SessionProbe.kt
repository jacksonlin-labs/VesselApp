/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.app.Activity
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File

/** Real browser persistence, database upgrade and system document picker, with synthetic accounts. */
class SessionProbe(private val activity: Activity) {
    private lateinit var marker: File
    private lateinit var web: WebView
    private val prefs = activity.getSharedPreferences("r05-session", 0)
    private val origin = "https://vessel-session.invalid/"
    private val version = activity.assets.open("data-version.txt").bufferedReader().use { it.readText().trim().toInt() }
    private val db = object : SQLiteOpenHelper(activity, "r05-account.db", null, version) {
        override fun onCreate(db: SQLiteDatabase) { db.execSQL(if (version >= 2) "CREATE TABLE account (value TEXT, migrated INTEGER NOT NULL DEFAULT 1)" else "CREATE TABLE account (value TEXT)") }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
            db.execSQL("ALTER TABLE account ADD COLUMN migrated INTEGER NOT NULL DEFAULT 1")
        }
    }
    fun run(intent: Intent) {
        marker = File(intent.getStringExtra("r05.marker")!!)
        try {
            web = WebView(activity)
            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true
            activity.setContentView(web)
            val seed = intent.getStringExtra("r05.seed")
            if (seed != null) {
                check(prefs.edit().putString("account", seed).commit())
                db.writableDatabase.apply { execSQL("DELETE FROM account"); execSQL("INSERT INTO account(value) VALUES (?)", arrayOf(seed)) }
                File(activity.filesDir, "r05-private").writeText(seed)
                File(activity.getExternalFilesDir(null)!!, "r05-external").writeText(seed)
            }
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    val script = if (seed != null) "localStorage.setItem('account', ${JSONObject.quote(seed)});" else ""
                    view.evaluateJavascript(script + "localStorage.getItem('account')") { local ->
                        if (intent.getBooleanExtra("r05.pick", false)) {
                            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain"), 505)
                        } else report(local)
                    }
                }
            }
            fun load() { web.loadDataWithBaseURL(origin, "<html><body>Vessel session fixture</body></html>", "text/html", "UTF-8", null) }
            val cookies = CookieManager.getInstance()
            cookies.setAcceptCookie(true)
            if (seed != null) cookies.setCookie(origin, "account=$seed; Path=/; Secure; Max-Age=86400") { ok ->
                if (!ok) marker.writeText("error: cookie rejected") else { cookies.flush(); load() }
            } else load()
        } catch (error: Throwable) { marker.writeText("error:" + error.stackTraceToString()) }
    }
    fun onResult(request: Int, result: Int, data: Intent?) {
        if (request != 505) return
        try {
            check(result == Activity.RESULT_OK)
            val uri = checkNotNull(data?.data)
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            check(prefs.edit().putString("attachment", uri.toString()).commit())
            web.evaluateJavascript("localStorage.getItem('account')", ::report)
        } catch (error: Throwable) { marker.writeText("error:" + error.stackTraceToString()) }
    }
    private fun report(local: String) {
        try {
            val database = db.readableDatabase
            val account = database.rawQuery("SELECT value FROM account", null).use { if (it.moveToFirst()) it.getString(0) else "" }
            val uri = prefs.getString("attachment", null)
            val attachment = uri?.let { activity.contentResolver.openInputStream(android.net.Uri.parse(it))!!.bufferedReader().use { r -> r.readText() } }.orEmpty()
            if (uri != null) File(activity.filesDir, "r05-attachment-copy").writeText(attachment)
            val output = JSONObject().put("version", version).put("schema", database.version).put("db", account)
                .put("prefs", prefs.getString("account", "")).put("cookie", CookieManager.getInstance().getCookie(origin).orEmpty())
                .put("local", org.json.JSONTokener(local).nextValue()).put("attachment", attachment)
                .put("private", File(activity.filesDir, "r05-private").takeIf { it.exists() }?.readText().orEmpty())
                .put("external", File(activity.getExternalFilesDir(null)!!, "r05-external").takeIf { it.exists() }?.readText().orEmpty())
            if (version == 2) output.put("migrated", database.rawQuery("SELECT migrated FROM account", null).use { if (it.moveToFirst()) it.getInt(0) else 0 })
            marker.writeText(output.toString())
        } catch (error: Throwable) { marker.writeText("error:" + error.stackTraceToString()) }
    }
    fun close() { if (::web.isInitialized) web.destroy(); db.close() }
}
