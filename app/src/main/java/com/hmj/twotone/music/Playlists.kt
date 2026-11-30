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

/** Your playlists, kept in one file inside the app. Songs are remembered by their id. */
object Playlists {
    var all by mutableStateOf<List<Playlist>>(emptyList())
        private set
    var folders by mutableStateOf<List<PlaylistFolder>>(emptyList())
        private set
    private var file: File? = null
    private var folderFile: File? = null

    fun load(ctx: Context) {
        if (file != null) return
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

    private fun persist() {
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
