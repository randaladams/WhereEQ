package com.adamselite.whereeq

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.adamselite.whereeq.core.CharacterStatus
import com.adamselite.whereeq.core.Merge
import com.adamselite.whereeq.core.Note
import com.adamselite.whereeq.core.SharedPc
import com.adamselite.whereeq.core.SyncFile
import java.util.concurrent.Executors

/** One sync file the user picked (usually in Google Drive), and what reading it gave. */
data class Source(val uri: Uri, val name: String, val pc: SharedPc?, val error: String?)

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

    private fun read(context: Context, uri: Uri): Source {
        val name = displayName(context, uri) ?: uri.lastPathSegment ?: "file"
        return try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return Source(uri, name, null, "Couldn't open the file.")
            Source(uri, name, SyncFile.parse(String(bytes, Charsets.UTF_8)), null)
        } catch (e: SecurityException) {
            Source(uri, name, null, "No permission any more. Remove it and pick it again.")
        } catch (e: IllegalArgumentException) {
            // Also what a half-synced file gives; the next refresh usually reads it fine.
            Source(uri, name, null, e.message ?: "Not a WhereEQ sync file.")
        } catch (e: Exception) {
            Source(uri, name, null, "Couldn't read it (${e.javaClass.simpleName}). Check that Google Drive is signed in and online.")
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null }
}
