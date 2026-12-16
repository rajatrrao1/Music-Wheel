package com.hmj.twotone.music

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Hands playlists (and what each app has counted of your listening) between Music Wheel (com.hmj.musicwheel) and the Two Tone launcher
 * (com.hmj.twotone). Each app has a [PlaylistProvider]; only apps signed with the same
 * key may use it (the SHARE_MUSIC permission is "signature" level), so nothing else on
 * the phone can read or change your playlists.
 */
object PlaylistSync {
    private const val MUSIC_WHEEL = "com.hmj.musicwheel"
    private const val TWO_TONE = "com.hmj.twotone"

    private fun partner(ctx: Context) = if (ctx.packageName == MUSIC_WHEEL) TWO_TONE else MUSIC_WHEEL
    private fun authority(pkg: String) = "$pkg.playlists"

    /** The other app's playlists, or null if it isn't installed (or is too old to share). */
    fun fetch(ctx: Context): String? = try {
        ctx.contentResolver.call(Uri.parse("content://" + authority(partner(ctx))), "get", null, null)?.getString("json")
    } catch (e: Exception) { null }

    /** Gives the other app our playlists; it keeps them if they are newer than its own. */
    fun send(ctx: Context, json: String) {
        try {
            ctx.contentResolver.call(Uri.parse("content://" + authority(partner(ctx))), "put", null, Bundle().apply { putString("json", json) })
        } catch (e: Exception) { }
    }

    /** The other app's own listening counts (see [Listening]), or null if it isn't installed or is too old. */
    fun fetchListening(ctx: Context): String? = try {
        ctx.contentResolver.call(Uri.parse("content://" + authority(partner(ctx))), "listening", null, null)?.getString("json")
    } catch (e: Exception) { null }

    /** Whether the other app is installed and shares playlists. */
    fun partnerPresent(ctx: Context): Boolean = fetch(ctx) != null

    fun partnerName(ctx: Context) = if (partner(ctx) == MUSIC_WHEEL) "Music Wheel" else "Two Tone"
}

/** The other app asks for, or hands over, the playlists here. */
class PlaylistProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        Playlists.load(ctx)
        return when (method) {
            "get" -> Bundle().apply { putString("json", Playlists.toJson()) }
            "listening" -> Bundle().apply { putString("json", Listening.exportOwn(ctx)) }
            "put" -> {
                val json = extras?.getString("json") ?: return null
                val changed = Playlists.receive(ctx, json, merge = false)
                // Hearing from the other app counts as having met it: no merge needed later.
                ctx.getSharedPreferences("twotone_playlist_sync", Context.MODE_PRIVATE).edit().putBoolean("metPartner", true).apply()
                Bundle().apply { putBoolean("changed", changed) }
            }
            else -> null
        }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
