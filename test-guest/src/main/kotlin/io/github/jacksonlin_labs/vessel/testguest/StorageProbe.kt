/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import java.io.File

/** Real guest I/O, including a separate JNI library loaded AFTER routing is installed. */
object StorageProbe {
    private external fun nativeProbe(root: String, value: String): Int
    fun run(context: Context, value: String): String = try {
        val pkg = context.packageName
        val roots = listOf("/data/data/$pkg", "/data/user/0/$pkg", "/data/user_de/0/$pkg",
            "/sdcard/Android/data/$pkg", "/storage/emulated/0/Android/media/$pkg", "/sdcard/Android/obb/$pkg")
        for ((index, path) in roots.withIndex()) {
            val dir = File(path, "probe").apply { check(mkdirs() || isDirectory) { "mkdir $path" } }
            val original = File(dir, "java-$index")
            original.writeText(value)
            check(original.exists() && original.readText() == value) { "read $path" }
            val moved = File(dir, "moved-$index")
            check(original.renameTo(moved) && moved.readText() == value) { "rename $path" }
            check(dir.list()!!.contains(moved.name)) { "list $path" }
            val fd = Os.open(File(dir, "os-$index").path, OsConstants.O_CREAT or OsConstants.O_WRONLY, 384)
            try { val bytes = value.toByteArray(); check(Os.write(fd, bytes, 0, bytes.size) == bytes.size) } finally { Os.close(fd) }
            check(moved.delete())
        }
        context.getSharedPreferences("probe", 0).edit().putString("account", value).commit().also { check(it) }
        check(context.getSharedPreferences("probe", 0).getString("account", null) == value)
        File(context.filesDir, "context").writeText(value)
        File(checkNotNull(context.getExternalFilesDir(null)) { "external files unavailable" }, "context").writeText(value)
        File(checkNotNull(context.externalCacheDir) { "external cache unavailable" }, "context").writeText(value)
        File(context.createDeviceProtectedStorageContext().filesDir, "context").writeText(value)
        val dbPath = "/data/data/$pkg/probe/database.sqlite"
        SQLiteDatabase.openOrCreateDatabase(dbPath, null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS account(value TEXT)")
            db.execSQL("DELETE FROM account")
            db.execSQL("INSERT INTO account VALUES (?)", arrayOf(value))
            db.rawQuery("SELECT value FROM account", null).use { check(it.moveToFirst() && it.getString(0) == value) }
        }
        System.loadLibrary("storageprobe")
        for (path in roots) check(nativeProbe("$path/probe", value) == 0) { "native $path" }
        "ok:$value"
    } catch (failure: Throwable) { "error:${failure.stackTraceToString()}" }
}
