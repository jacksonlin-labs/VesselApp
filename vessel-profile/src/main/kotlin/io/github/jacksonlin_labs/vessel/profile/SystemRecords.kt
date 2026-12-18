/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

/**
 * The `space` column of the instance records (docs/09 §9). Engine rows — every line the `:core`
 * package table has ever written, in its 7-, 9-, 10- or 16-column forms — begin with a numeric vuid
 * and carry no such column: they are [VESSEL]. A system-space row begins with `system`.
 */
enum class RecordSpace(val column: String) {
    VESSEL("vessel"),
    SYSTEM("system");

    companion object {
        fun of(line: String): RecordSpace = if (line.substringBefore('\t') == SYSTEM.column) SYSTEM else VESSEL
    }
}

/** How a system-space instance got there (docs/09 §7). */
enum class SystemSource(val column: String) {
    /** A preinstalled app Vessel switched on (`enableSystemApp`, or un-hidden). */
    PREINSTALLED("preinstalled"),

    /** Vessel opened its Play page inside the space; the user installs it there. */
    PLAY("play"),

    /** Found in the space without Vessel (installed from the launcher's work tab). */
    EXTERNAL("external"),
}

/** What Vessel last knew of one system-space instance. */
enum class SystemRecordState(val column: String) {
    PRESENT("present"),

    /** Its Play page was opened in the space; not installed yet. */
    PENDING_PLAY("pendingPlay"),

    /** The whole space was removed outside Vessel: shown once, then cleared. */
    SPACE_REMOVED("spaceRemoved"),
}

/**
 * One system-space instance on the personal side (docs/09 §9): no instance directory, vuid or
 * process slot — only what the library shows while the space cannot be asked. [label] is the app's
 * own label as the space last reported it; [displayName] is the user's name for it (empty = none).
 *
 * `system \t package \t displayName \t label \t addedAt \t source \t lastKnownState \t lastSeenAt`
 *
 * These rows live in the personal side's own table ([SystemSpaceTable]), not in the engine's
 * `:core` package table: that table is rewritten from the engine's records alone, and the engine
 * is not changed for the system space (docs/09 §14).
 */
data class SystemRecord(
    val packageName: String,
    val displayName: String = "",
    val label: String = "",
    val addedAt: Long,
    val source: SystemSource,
    val state: SystemRecordState,
    val lastSeenAt: Long,
) {
    init {
        require(PACKAGE_NAME.matches(packageName)) { "invalid package name" }
        require(displayName.length <= 64 && displayName.none { it.isISOControl() }) { "invalid instance label" }
        require(label.length <= 256 && label.none { it.isISOControl() }) { "invalid app label" }
    }

    fun toLine(): String = listOf(
        RecordSpace.SYSTEM.column, packageName, displayName, label, addedAt.toString(), source.column, state.column, lastSeenAt.toString(),
    ).joinToString("\t")

    companion object {
        private val PACKAGE_NAME = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")

        /** A [toLine] line; null for an engine row or anything malformed. */
        fun fromLine(line: String): SystemRecord? = runCatching {
            val f = line.split('\t')
            require(f.size >= 8 && f[0] == RecordSpace.SYSTEM.column)
            SystemRecord(
                packageName = f[1], displayName = f[2], label = f[3], addedAt = f[4].toLong(),
                source = SystemSource.entries.first { it.column == f[5] },
                state = SystemRecordState.entries.first { it.column == f[6] },
                lastSeenAt = f[7].toLong(),
            )
        }.getOrNull()
    }
}

/** One launchable app as the space side lists it (docs/09 §6.3 `listApps`). */
data class SpaceApp(val packageName: String, val label: String, val system: Boolean, val addedByVessel: Boolean)

/** Pure table operations, JVM-tested; [SystemSpaceTable] persists their results. */
object SystemRecords {

    /**
     * Rebuilds the rows from a fresh listing of the space (docs/09 §3 point 4, §5.3): the space is
     * the truth. Shown are apps Vessel put there, apps the user installed there, and anything
     * already recorded; the space's own system apps (Play Store, Settings) are not instances.
     * A recorded app missing from the listing is dropped — except one still waiting for its Play
     * install. User names and the original add time survive.
     */
    fun reconcile(rows: List<SystemRecord>, listing: List<SpaceApp>, now: Long): List<SystemRecord> {
        val known = rows.associateBy { it.packageName }
        val listed = listing.associateBy { it.packageName }
        val present = listing.filter { it.addedByVessel || !it.system || it.packageName in known }.map { app ->
            val row = known[app.packageName]
            row?.copy(label = clip(app.label), state = SystemRecordState.PRESENT, lastSeenAt = now) ?: SystemRecord(
                packageName = app.packageName, label = clip(app.label), addedAt = now,
                source = if (app.addedByVessel && app.system) SystemSource.PREINSTALLED else SystemSource.EXTERNAL,
                state = SystemRecordState.PRESENT, lastSeenAt = now,
            )
        }
        val waiting = rows.filter { it.packageName !in listed && it.state == SystemRecordState.PENDING_PLAY }
        return (present + waiting).sortedBy { it.packageName }
    }

    /** The space is gone (removed in system settings): every row is shown once as removed. */
    fun spaceRemoved(rows: List<SystemRecord>): List<SystemRecord> = rows.map { it.copy(state = SystemRecordState.SPACE_REMOVED) }

    /** One instance per package in the system space (docs/09 §2). */
    fun upsert(rows: List<SystemRecord>, record: SystemRecord): List<SystemRecord> =
        (rows.filter { it.packageName != record.packageName } + record).sortedBy { it.packageName }

    fun remove(rows: List<SystemRecord>, packageName: String): List<SystemRecord> = rows.filter { it.packageName != packageName }

    /** Rows from a table file, skipping engine rows and malformed lines; the last row for a package wins. */
    fun parse(lines: List<String>): List<SystemRecord> =
        lines.filter { RecordSpace.of(it) == RecordSpace.SYSTEM }.mapNotNull(SystemRecord::fromLine)
            .associateBy { it.packageName }.values.sortedBy { it.packageName }

    private fun clip(label: String) = label.filterNot { it.isISOControl() }.take(256)
}
