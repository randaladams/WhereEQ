package com.adamselite.whereeq

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.adamselite.whereeq.core.CharacterStatus
import com.adamselite.whereeq.core.Merge
import com.adamselite.whereeq.core.Note
import com.adamselite.whereeq.core.SharedPc
import com.adamselite.whereeq.core.SyncFile
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * One sync file the user picked (usually in Google Drive), and what reading it gave.
 * [driveChanged]: when Google Drive says the file last changed (ms), if it says. [stale]: what we got was written
 * clearly before that, i.e. the Drive app handed over its old saved copy.
 */
data class Source(val uri: Uri, val name: String, val pc: SharedPc?, val error: String?,
                  val driveChanged: Long? = null, val stale: Boolean = false)

data class Snapshot(
    val sources: List<Source>,
    val characters: List<CharacterStatus>,
    val notes: Map<String, Note>,
    val loadedAt: Long,
)

/**
 * Keeps the list of picked files and reads them. Files are only ever opened for reading:
 * the app asks Android for read access alone, so it can't change them.
 */
object Repo {
    private const val PREFS = "whereeq"
    private const val KEY_URIS = "uris"
    private val io = Executors.newSingleThreadExecutor()

    @Volatile var snapshot: Snapshot? = null
        private set

    fun uris(context: Context): List<Uri> =
        prefs(context).getString(KEY_URIS, "").orEmpty().lines().filter { it.isNotBlank() }.map(Uri::parse)

    fun add(context: Context, picked: List<Uri>) {
        val cr = context.contentResolver
        for (u in picked) {
            // Keep read access after the phone restarts. Read only: this app never writes the file.
            try { cr.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) { }
        }
        save(context, (uris(context) + picked).distinct())
    }

    fun remove(context: Context, uri: Uri) {
        try { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
        save(context, uris(context).filter { it != uri })
    }

    private fun save(context: Context, list: List<Uri>) =
        prefs(context).edit().putString(KEY_URIS, list.joinToString("\n")).apply()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads every file off the main thread; [done] runs on the main thread. */
    fun load(context: Context, done: (Snapshot) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val sources = uris(app).map { read(app, it) }
            val files = sources.mapNotNull { it.pc }
            val s = Snapshot(sources, Merge.characters(files), Merge.notes(files), System.currentTimeMillis())
            snapshot = s
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(s) }
        }
    }

    /** Copies written this long before Drive's "last changed" count as old (the PC writes the file in one go). */
    private const val STALE_MS = 3 * 60_000L

    /**
     * Reads one file. The Google Drive app may hand over the copy it saved on the phone earlier instead of the newest
     * one, so first ask it to check for a newer one (DocumentsProvider.refresh; Drive may or may not do it), and if
     * what we get is still older than Drive's own "last changed" time, ask again once after a short wait.
     */
    private fun read(context: Context, uri: Uri): Source {
        var s = readOnce(context, uri)
        if (s.stale) {
            Thread.sleep(2500)
            s = readOnce(context, uri)
        }
        return s
    }

    private fun readOnce(context: Context, uri: Uri): Source {
        val cr = context.contentResolver
        try { cr.refresh(uri, null, null) } catch (_: Exception) { /* not every provider supports it */ }
        val (shown, changed) = info(context, uri)
        val name = shown ?: uri.lastPathSegment ?: "file"
        return try {
            val bytes = cr.openInputStream(uri)?.use { it.readBytes() }
                ?: return Source(uri, name, null, "Couldn't open the file.", changed)
            val pc = SyncFile.parse(String(bytes, Charsets.UTF_8))
            val written = pc.written?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
            Source(uri, name, pc, null, changed, stale = written != null && changed != null && changed - written > STALE_MS)
        } catch (e: SecurityException) {
            Source(uri, name, null, "No permission any more. Remove it and pick it again.")
        } catch (e: IllegalArgumentException) {
            // Also what a half-synced file gives; the next refresh usually reads it fine.
            Source(uri, name, null, e.message ?: "Not a WhereEQ sync file.")
        } catch (e: Exception) {
            Source(uri, name, null, "Couldn't read it (${e.javaClass.simpleName}). Check that Google Drive is signed in and online.")
        }
    }

    /** The file's name, and when Google Drive says it last changed (ms), as far as Drive tells. */
    private fun info(context: Context, uri: Uri): Pair<String?, Long?> = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null, null, null)?.use { c ->
            if (!c.moveToFirst()) null to null
            else (if (c.isNull(0)) null else c.getString(0)) to (if (c.columnCount < 2 || c.isNull(1)) null else c.getLong(1).takeIf { it > 0 })
        } ?: (null to null)
    } catch (_: Exception) {
        // Some providers don't know the last-modified column: the name alone then.
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                (if (c.moveToFirst()) c.getString(0) else null) to null
            } ?: (null to null)
        } catch (_: Exception) { null to null }
    }
}
