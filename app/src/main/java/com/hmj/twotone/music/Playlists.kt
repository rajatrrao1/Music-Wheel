package com.hmj.twotone.music

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** [folderId] is the folder the playlist sits in, or null for the main list. */
data class Playlist(val id: Long, val name: String, val trackIds: List<Long>, val folderId: Long? = null)

/** A folder of playlists (for example "run" holding all your running playlists). */
data class PlaylistFolder(val id: Long, val name: String)

/**
 * Your playlists, kept in one file inside the app. Songs are remembered by their id
 * (Android's own id for the file, the same in every app on the phone).
 *
 * Music Wheel and the Two Tone launcher share them: each app keeps its own copy and,
 * whenever it changes, hands the whole set to the other (see [PlaylistSync]); on opening,
 * each takes the other's set if that is newer. The first time the two meet, both sets are
 * merged so nothing is lost.
 */
object Playlists {
    var all by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var folders by mutableStateOf<List<PlaylistFolder>>(emptyList())
        private set
    private var file: File? = null
    private var folderFile: File? = null
    private var appContext: Context? = null
    /** When the playlists last changed, in either app (ms). 0 = never. */
    var updatedAt = 0L
        private set

    fun load(ctx: Context) {
        if (file != null) return
        appContext = ctx.applicationContext
        updatedAt = meta(ctx).getLong("updatedAt", 0L)
        val f = File(ctx.filesDir, "playlists.json")
        file = f
        all = try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ids = o.getJSONArray("tracks")
                Playlist(
                    o.getLong("id"), o.getString("name"),
                    (0 until ids.length()).map { ids.getLong(it) },
                    if (o.has("folder")) o.getLong("folder") else null
                )
            }
        } catch (e: Exception) { emptyList() }
        val ff = File(ctx.filesDir, "playlist_folders.json")
        folderFile = ff
        folders = try {
            val arr = JSONArray(ff.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                PlaylistFolder(o.getLong("id"), o.getString("name"))
            }
        } catch (e: Exception) { emptyList() }
    }

    fun folderById(id: Long) = folders.firstOrNull { it.id == id }

    /** The playlists in a folder, or the main list when [folderId] is null. */
    fun inFolder(folderId: Long?) = all.filter { it.folderId == folderId }

    fun createFolder(name: String): PlaylistFolder {
        val f = PlaylistFolder(System.currentTimeMillis(), name.ifBlank { "folder ${folders.size + 1}" })
        folders = folders + f
        persist()
        return f
    }

    fun renameFolder(id: Long, name: String) {
        folders = folders.map { if (it.id == id) it.copy(name = name.ifBlank { it.name }) else it }
        persist()
    }

    /** Deletes the folder only: the playlists in it move back to the main list. */
    fun deleteFolder(id: Long) {
        folders = folders.filter { it.id != id }
        all = all.map { if (it.folderId == id) it.copy(folderId = null) else it }
        persist()
    }

    /** Moves a playlist into a folder (or out to the main list with null). */
    fun moveToFolder(playlistId: Long, folderId: Long?) = update(playlistId) { it.copy(folderId = folderId) }

    fun byId(id: Long) = all.firstOrNull { it.id == id }

    fun create(name: String, first: Track? = null, folderId: Long? = null): Playlist {
        val p = Playlist(System.currentTimeMillis(), name.ifBlank { "playlist ${all.size + 1}" }, listOfNotNull(first?.id), folderId)
        all = all + p
        persist()
        return p
    }

    /** Adds all of [ts] (skipping any already in), in order. */
    fun addAll(id: Long, ts: List<Track>) = update(id) { pl ->
        pl.copy(trackIds = pl.trackIds + ts.map { it.id }.filter { it !in pl.trackIds }.distinct())
    }
    fun add(id: Long, t: Track) = update(id) { if (t.id in it.trackIds) it else it.copy(trackIds = it.trackIds + t.id) }
    fun remove(id: Long, t: Track) = update(id) { it.copy(trackIds = it.trackIds - t.id) }
    fun rename(id: Long, name: String) = update(id) { it.copy(name = name.ifBlank { it.name }) }
    fun delete(id: Long) { all = all.filter { it.id != id }; persist() }

    /** The playlist's songs that are still on the phone, in playlist order. */
    fun tracksOf(p: Playlist, library: List<Track>): List<Track> {
        val byId = library.associateBy { it.id }
        return p.trackIds.mapNotNull { byId[it] }
    }

    private fun update(id: Long, f: (Playlist) -> Playlist) {
        all = all.map { if (it.id == id) f(it) else it }
        persist()
    }

    // ---- sharing with the other app ---------------------------------------------

    private fun meta(ctx: Context) = ctx.getSharedPreferences("twotone_playlist_sync", Context.MODE_PRIVATE)

    /** Everything, as one JSON object, for handing to the other app. */
    fun toJson(): String {
        val o = JSONObject().put("updatedAt", updatedAt)
        o.put("playlists", JSONArray().apply {
            all.forEach { p ->
                val j = JSONObject().put("id", p.id).put("name", p.name).put("tracks", JSONArray(p.trackIds))
                p.folderId?.let { j.put("folder", it) }
                put(j)
            }
        })
        o.put("folders", JSONArray().apply { folders.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } })
        return o.toString()
    }

    private fun parse(json: String): Triple<Long, List<Playlist>, List<PlaylistFolder>> {
        val o = JSONObject(json)
        val pl = o.optJSONArray("playlists") ?: JSONArray()
        val fl = o.optJSONArray("folders") ?: JSONArray()
        return Triple(
            o.optLong("updatedAt", 0L),
            (0 until pl.length()).map { i ->
                val j = pl.getJSONObject(i); val ids = j.optJSONArray("tracks") ?: JSONArray()
                Playlist(j.getLong("id"), j.getString("name"), (0 until ids.length()).map { ids.getLong(it) },
                    if (j.has("folder")) j.getLong("folder") else null)
            },
            (0 until fl.length()).map { i -> fl.getJSONObject(i).let { PlaylistFolder(it.getLong("id"), it.getString("name")) } }
        )
    }

    /**
     * The other app's set has arrived. Newer than ours: it replaces ours. The first time
     * the apps meet ([merge]): both sets are combined, playlist by playlist.
     * Returns true if ours changed.
     */
    fun receive(ctx: Context, json: String, merge: Boolean): Boolean {
        load(ctx)
        val (theirTime, theirs, theirFolders) = try { parse(json) } catch (e: Exception) { return false }
        if (merge) {
            val byId = LinkedHashMap<Long, Playlist>()
            all.forEach { byId[it.id] = it }
            theirs.forEach { t ->
                val mine = byId[t.id]
                byId[t.id] = if (mine == null) t else mine.copy(trackIds = (mine.trackIds + t.trackIds).distinct())
            }
            val fById = LinkedHashMap<Long, PlaylistFolder>()
            (folders + theirFolders).forEach { fById.putIfAbsent(it.id, it) }
            all = byId.values.toList(); folders = fById.values.toList()
            updatedAt = maxOf(updatedAt, theirTime, System.currentTimeMillis())
            write(); return true
        }
        if (theirTime <= updatedAt) return false
        all = theirs; folders = theirFolders; updatedAt = theirTime
        write(); return true
    }

    /** Checks the other app for a newer set (and, the first time, merges). Call off the main thread. */
    fun sync(ctx: Context) {
        load(ctx)
        val first = !meta(ctx).getBoolean("metPartner", false)
        val theirs = PlaylistSync.fetch(ctx) ?: return
        val theirTime = try { parse(theirs).first } catch (e: Exception) { return }
        val changed = receive(ctx, theirs, merge = first)
        if (first) meta(ctx).edit().putBoolean("metPartner", true).apply()
        // After a merge, or if ours is really newer, the other app gets ours. Equal sets: nothing to send.
        if (first || (!changed && updatedAt > theirTime)) PlaylistSync.send(ctx, toJson())
    }

    private fun persist() {
        updatedAt = System.currentTimeMillis()
        write()
        appContext?.let { ctx -> val json = toJson(); Thread { PlaylistSync.send(ctx, json) }.start() }
    }

    private fun write() {
        appContext?.let { meta(it).edit().putLong("updatedAt", updatedAt).apply() }
        val arr = JSONArray()
        all.forEach { p ->
            val o = JSONObject().put("id", p.id).put("name", p.name).put("tracks", JSONArray(p.trackIds))
            p.folderId?.let { o.put("folder", it) }
            arr.put(o)
        }
        try { file?.writeText(arr.toString()) } catch (e: Exception) { }
        val farr = JSONArray()
        folders.forEach { f -> farr.put(JSONObject().put("id", f.id).put("name", f.name)) }
        try { folderFile?.writeText(farr.toString()) } catch (e: Exception) { }
    }
}
