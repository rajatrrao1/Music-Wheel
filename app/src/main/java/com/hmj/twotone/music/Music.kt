package com.hmj.twotone.music

import android.content.ContentUris
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.PowerManager
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val trackNo: Int,
    val durationMs: Long,
    /** Folder the file is in, like "Music/Geese/" (used for the "music folder" setting). */
    val folder: String = ""
) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

/**
 * Plays the audio files already on the phone. When the queue ends, it stops:
 * nothing is queued up after the album you chose.
 *
 * Playback runs inside [MusicService], which gives it a media session
 * (Bluetooth / headset buttons, lock screen, notification).
 */
object Music {
    var tracks by mutableStateOf<List<Track>>(emptyList())
        private set
    var queue by mutableStateOf<List<Track>>(emptyList())
        private set
    var index by mutableIntStateOf(-1)
        private set
    var isPlaying by mutableStateOf(false)
        private set

    val current: Track? get() = queue.getOrNull(index)

    /** When the music last stopped playing (0 = not since it was brought back after a restart). */
    var pausedAt by mutableStateOf(0L)
        private set

    /** The home bar shows while playing, and for ten minutes after a pause. */
    val showOnHome: Boolean get() = current != null && (isPlaying || (pausedAt > 0 && System.currentTimeMillis() - pausedAt < 10 * 60_000L))

    /** When the sleep timer stops the music (epoch ms), or 0. */
    var sleepAt by mutableStateOf(0L)
        private set
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val sleepStop = Runnable { sleepAt = 0L; pause() }

    /** Stop the music after [minutes]; 0 cancels. */
    fun setSleepTimer(minutes: Int) {
        handler.removeCallbacks(sleepStop)
        sleepAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        if (minutes > 0) handler.postDelayed(sleepStop, minutes * 60_000L)
    }

    /** Put [t] straight after the song that is playing (or start it if nothing is). */
    fun playNext(context: Context, t: Track) {
        if (current == null) { play(context, listOf(t), 0); return }
        queue = queue.toMutableList().apply { add(index + 1, t) }
        prepareNext(context.applicationContext)
        MusicService.sync(context.applicationContext)
    }

    /** Put all of [list] straight after the song that is playing, in order (or start them if nothing is). */
    fun playNextAll(context: Context, list: List<Track>) {
        if (list.isEmpty()) return
        if (current == null) { play(context, list, 0); return }
        val ctx = context.applicationContext
        queue = queue.toMutableList().apply { addAll(index + 1, list) }
        prepareNext(ctx)
        MusicService.sync(ctx)
        save(ctx)
    }

    /** Put all of [list] at the end of the queue (or start them if nothing is playing). */
    fun addAllToQueue(context: Context, list: List<Track>) {
        if (list.isEmpty()) return
        if (current == null) { play(context, list, 0); return }
        val ctx = context.applicationContext
        queue = queue + list
        if (unshuffled.isNotEmpty()) unshuffled = unshuffled + list
        prepareNext(ctx)
        MusicService.sync(ctx)
        save(ctx)
    }

    private var player: MediaPlayer? = null
    private var appContext: Context? = null
    private var focusRequest: AudioFocusRequest? = null
    private var pausedByFocusLoss = false

    // ---- gapless: the following song is made ready while this one plays, and MediaPlayer
    // ---- itself starts it the moment this one ends, so there is no gap between them.
    private var nextPlayer: MediaPlayer? = null
    private var nextIndex = -1
    private var nextAttached = false

    private fun newPlayer(ctx: Context, t: Track): MediaPlayer {
        val mp = MediaPlayer()
        mp.setAudioAttributes(audioAttributes)
        mp.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK)
        mp.setDataSource(ctx, t.uri)
        return mp
    }

    private fun dropNext() {
        val np = nextPlayer
        val attached = nextAttached
        nextPlayer = null
        nextIndex = -1
        nextAttached = false
        if (np != null) {
            if (attached) try { player?.setNextMediaPlayer(null) } catch (e: Exception) { }
            try { np.release() } catch (e: Exception) { }
        }
    }

    private fun nextIndexFor(): Int = when {
        MusicSettings.repeat == Repeat.ONE -> index
        index < queue.lastIndex -> index + 1
        MusicSettings.repeat == Repeat.ALL && queue.isNotEmpty() -> 0
        else -> -1
    }

    /** Gets the following song ready. Called whenever the song, the queue or repeat changes. */
    fun prepareNext(context: Context) {
        val ctx = context.applicationContext
        dropNext()
        val cur = player ?: return
        if (!MusicSettings.gapless) return
        val t = queue.getOrNull(nextIndexFor()) ?: return
        val ni = nextIndexFor()
        try {
            val np = newPlayer(ctx, t)
            nextPlayer = np
            nextIndex = ni
            np.setOnCompletionListener { onTrackEnded(ctx, np) }
            np.setOnPreparedListener {
                if (nextPlayer === np && player === cur) {
                    try { cur.setNextMediaPlayer(np); nextAttached = true } catch (e: Exception) { }
                }
            }
            np.setOnErrorListener { _, _, _ -> if (nextPlayer === np) dropNext(); true }
            np.prepareAsync()
        } catch (e: Exception) {
            dropNext()
        }
    }

    private fun onTrackEnded(ctx: Context, finished: MediaPlayer) {
        if (finished !== player) return
        val np = nextPlayer
        if (np != null && nextAttached && nextIndex >= 0) {
            // The next song has already started by itself.
            player = np
            nextPlayer = null
            nextAttached = false
            index = nextIndex
            nextIndex = -1
            try { finished.release() } catch (e: Exception) { }
            isPlaying = true
            prepareNext(ctx)
            save(ctx)
            MusicService.sync(ctx)
            return
        }
        when {
            MusicSettings.repeat == Repeat.ONE -> startAt(ctx, index)
            index < queue.lastIndex -> startAt(ctx, index + 1)
            MusicSettings.repeat == Repeat.ALL && queue.isNotEmpty() -> startAt(ctx, 0)
            else -> { dropNext(); isPlaying = false; player?.release(); player = null; MusicService.sync(ctx) }
        }
    }

    // ---- the queue ---------------------------------------------------------

    /** Put [t] at the end of the queue (or start it if nothing is playing). */
    fun addToQueue(context: Context, t: Track) {
        if (current == null) { play(context, listOf(t), 0); return }
        val ctx = context.applicationContext
        queue = queue + t
        if (unshuffled.isNotEmpty()) unshuffled = unshuffled + t
        prepareNext(ctx)
        MusicService.sync(ctx)
        save(ctx)
    }

    /** Jump to a song that is already in the queue. */
    fun jumpTo(context: Context, i: Int) {
        if (i !in queue.indices) return
        pendingSeek = 0L
        startAt(context.applicationContext, i)
    }

    fun removeFromQueue(context: Context, i: Int) {
        if (i !in queue.indices) return
        val ctx = context.applicationContext
        if (i == index) {
            // Taking out the song that is playing carries on with the next one.
            val wasPlaying = isPlaying
            queue = queue.toMutableList().apply { removeAt(i) }
            if (queue.isEmpty()) { stop(ctx); return }
            startAt(ctx, i.coerceAtMost(queue.lastIndex))
            if (!wasPlaying) pause()
        } else {
            queue = queue.toMutableList().apply { removeAt(i) }
            if (i < index) index -= 1
            prepareNext(ctx)
            MusicService.sync(ctx)
        }
        save(ctx)
    }

    /** Clears everything after the song that is playing. */
    fun clearUpcoming(context: Context) {
        if (current == null) return
        val ctx = context.applicationContext
        queue = queue.take(index + 1)
        prepareNext(ctx)
        MusicService.sync(ctx)
        save(ctx)
    }

    // ---- deleting a song's file -----------------------------------------------

    /**
     * Asks Android to delete the song's file. Android shows its own "allow?" box:
     * from Android 11 through [MediaStore.createDeleteRequest], before that through the
     * security exception's action. Returns what to launch for that box, or null when
     * the file was already deleted (or could not be).
     */
    fun deleteRequest(context: Context, t: Track): android.content.IntentSender? = deleteRequest(context, listOf(t))

    /** The same for several songs at once (a whole album): Android asks once for all of them. */
    fun deleteRequest(context: Context, ts: List<Track>): android.content.IntentSender? {
        val cr = context.contentResolver
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                return MediaStore.createDeleteRequest(cr, ts.map { it.uri }).intentSender
            }
            ts.forEach { cr.delete(it.uri, null, null) }
        } catch (e: SecurityException) {
            if (android.os.Build.VERSION.SDK_INT >= 29 && e is android.app.RecoverableSecurityException) {
                return e.userAction.actionIntent.intentSender
            }
        } catch (e: Exception) { }
        return null
    }

    /** Re-reads the library after a delete and takes songs that are gone out of the queue. */
    suspend fun reloadAfterDelete(context: Context) {
        val ctx = context.applicationContext
        tracks = withContext(Dispatchers.IO) { query(ctx) }
        val ids = tracks.mapTo(HashSet()) { it.id }
        if (queue.none { it.id !in ids }) return
        val playingId = current?.id
        val wasPlaying = isPlaying
        val keptBefore = queue.take(index.coerceAtLeast(0)).count { it.id in ids }
        val newQueue = queue.filter { it.id in ids }
        if (newQueue.isEmpty()) { stop(ctx); return }
        val keepIndex = newQueue.indexOfFirst { it.id == playingId }
        queue = newQueue
        unshuffled = emptyList()
        if (keepIndex >= 0) {
            index = keepIndex
            prepareNext(ctx)
            MusicService.sync(ctx)
        } else {
            // The song that was playing is gone: carry on with whatever followed it.
            startAt(ctx, keptBefore.coerceAtMost(queue.lastIndex))
            if (!wasPlaying) pause()
        }
        save(ctx)
    }

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    suspend fun load(context: Context) {
        appContext = context.applicationContext
        tracks = withContext(Dispatchers.IO) { query(context) }
        restore(context.applicationContext)
        watchLibrary(context.applicationContext)
        Listening.start(context.applicationContext)
    }

    // ---- keeping the library up to date --------------------------------------

    private var watching = false

    /**
     * Android keeps a list of the music on the phone; whenever it changes (songs added, removed
     * or retagged), the library here follows, a couple of seconds later.
     */
    private fun watchLibrary(ctx: Context) {
        if (watching) return
        watching = true
        val reload = Runnable {
            Thread {
                val fresh = query(ctx)
                handler.post { tracks = fresh }
            }.start()
        }
        try {
            ctx.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true,
                object : android.database.ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) {
                        handler.removeCallbacks(reload)
                        handler.postDelayed(reload, 2_000L)
                    }
                }
            )
        } catch (e: Exception) { watching = false }
    }

    /** What the last library update found, in words. */
    var lastScan by mutableStateOf("")
        private set
    var scanning by mutableStateOf(false)
        private set

    private val AUDIO = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "wma", "alac", "aiff", "aif", "ape", "mka")

    /**
     * Makes Android look at the music files again. Files copied by some apps (file managers,
     * sync apps), or changed in place, are only noticed by Android after this. Then the
     * library reloads. Call off the main thread.
     */
    fun updateLibrary(context: Context) {
        val ctx = context.applicationContext
        handler.post { scanning = true; lastScan = "looking for music…" }
        val roots = listOfNotNull(
            android.os.Environment.getExternalStorageDirectory(),
        ) + (ctx.getExternalFilesDirs(null).mapNotNull { d ->
            // SD cards: the part of the path before "/Android/data/…"
            d?.absolutePath?.substringBefore("/Android/")?.let { java.io.File(it) }
        })
        val found = mutableListOf<String>()
        fun walk(dir: java.io.File, depth: Int) {
            if (depth > 8 || found.size > 20_000) return
            val kids = try { dir.listFiles() } catch (e: Exception) { null } ?: return
            for (f in kids) {
                if (f.name.startsWith(".") || (depth == 0 && f.name == "Android")) continue
                if (f.isDirectory) walk(f, depth + 1)
                else if (f.extension.lowercase() in AUDIO) found += f.absolutePath
            }
        }
        roots.distinctBy { it.absolutePath }.forEach { walk(it, 0) }
        val before = tracks.size
        if (found.isEmpty()) {
            val fresh = query(ctx)
            handler.post { tracks = fresh; scanning = false; lastScan = "no music files found to check" }
            return
        }
        var left = found.size
        android.media.MediaScannerConnection.scanFile(ctx, found.toTypedArray(), null) { _, _ ->
            synchronized(this) {
                left--
                if (left == 0) {
                    val fresh = query(ctx)
                    handler.post {
                        tracks = fresh
                        scanning = false
                        val diff = fresh.size - before
                        lastScan = "${fresh.size} songs" + when {
                            diff > 0 -> " · $diff new"
                            diff < 0 -> " · ${-diff} gone"
                            else -> " · up to date"
                        }
                    }
                }
            }
        }
    }

    // ---- picking up where you left off -------------------------------------

    /** Position to jump to when the restored song first starts. */
    private var pendingSeek = 0L

    private val saver = object : Runnable {
        override fun run() {
            appContext?.let { save(it) }
            if (isPlaying) handler.postDelayed(this, 15_000L)
        }
    }

    /** Remembers the queue, the song and the position (on every pause, change and every 15 s). */
    private fun save(ctx: Context) {
        val sp = ctx.getSharedPreferences("twotone_music", Context.MODE_PRIVATE)
        if (queue.isEmpty()) {
            sp.edit().remove("resumeQueue").remove("resumeIndex").remove("resumePos").apply()
            return
        }
        sp.edit()
            .putString("resumeQueue", queue.joinToString(",") { it.id.toString() })
            .putInt("resumeIndex", index)
            .putLong("resumePos", if (player != null) positionMs() else pendingSeek)
            .apply()
    }

    /** After a restart: the last queue comes back paused, at the same place. */
    private fun restore(ctx: Context) {
        if (queue.isNotEmpty() || tracks.isEmpty()) return
        val sp = ctx.getSharedPreferences("twotone_music", Context.MODE_PRIVATE)
        val ids = sp.getString("resumeQueue", null)?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return
        val byId = tracks.associateBy { it.id }
        val saved = ids.mapNotNull { byId[it] }
        if (saved.isEmpty()) return
        val savedIndex = sp.getInt("resumeIndex", 0)
        val savedTrackId = ids.getOrNull(savedIndex)
        queue = saved
        index = saved.indexOfFirst { it.id == savedTrackId }.takeIf { it >= 0 } ?: 0
        pendingSeek = if (saved.getOrNull(index)?.id == savedTrackId) sp.getLong("resumePos", 0L) else 0L
        isPlaying = false
    }

    /** The queue in its own order, kept while shuffle is on so it can be put back. */
    private var unshuffled: List<Track> = emptyList()

    fun play(context: Context, list: List<Track>, start: Int) {
        pendingSeek = 0L
        unshuffled = list
        if (MusicSettings.shuffle && list.size > 1) {
            // The song you chose plays first, the rest follow in a random order.
            val chosen = list.getOrNull(start)
            queue = listOfNotNull(chosen) + list.filterIndexed { i, _ -> i != start }.shuffled()
            startAt(context.applicationContext, 0)
            return
        }
        queue = list
        startAt(context.applicationContext, start)
    }

    /** Shuffle on or off, also for what's queued now; the song that's playing carries on. */
    fun setShuffle(context: Context, on: Boolean) {
        MusicSettings.saveShuffle(context, on)
        val cur = current ?: return
        if (on) {
            unshuffled = queue
            queue = listOf(cur) + queue.filterIndexed { i, _ -> i != index }.shuffled()
            index = 0
        } else if (unshuffled.isNotEmpty()) {
            queue = unshuffled
            index = unshuffled.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)
        }
        prepareNext(context.applicationContext)
        save(context.applicationContext)
    }

    /** Off → all → one song → off. */
    fun cycleRepeat(context: Context) {
        val all = Repeat.entries
        MusicSettings.setRepeat(context, all[(all.indexOf(MusicSettings.repeat) + 1) % all.size])
        if (player != null) prepareNext(context)
    }

    fun toggle(context: Context) = if (isPlaying) pause() else resume(context)

    fun resume(context: Context) {
        val ctx = context.applicationContext
        val p = player
        if (p == null) {
            if (current != null) startAt(ctx, index)
            return
        }
        if (!requestFocus(ctx)) return
        p.start()
        isPlaying = true
        handler.removeCallbacks(saver); handler.postDelayed(saver, 15_000L)
        MusicService.sync(ctx)
    }

    fun pause() {
        player?.takeIf { it.isPlaying }?.pause()
        if (isPlaying) pausedAt = System.currentTimeMillis()
        isPlaying = false
        appContext?.let { save(it); MusicService.sync(it) }
    }

    /** Stops and clears the queue: the home bar and the notification go away. */
    fun stop(context: Context) {
        dropNext()
        player?.release()
        player = null
        isPlaying = false
        queue = emptyList()
        index = -1
        pendingSeek = 0L
        save(context.applicationContext)
        abandonFocus(context.applicationContext)
        MusicService.stop(context.applicationContext)
    }

    fun next(context: Context) {
        if (index < queue.lastIndex) startAt(context.applicationContext, index + 1)
    }

    fun previous(context: Context) {
        val p = player
        if (p != null && p.currentPosition > 3_000) { p.seekTo(0); MusicService.sync(context.applicationContext) }
        else if (index > 0) startAt(context.applicationContext, index - 1)
        else p?.seekTo(0)
    }

    fun seekTo(ms: Long) {
        val p = player
        if (p != null) p.seekTo(ms.toInt()) else pendingSeek = ms.coerceAtLeast(0L)
    }

    fun positionMs(): Long = player?.currentPosition?.toLong() ?: pendingSeek

    private fun startAt(ctx: Context, i: Int) {
        appContext = ctx
        dropNext()
        player?.release()
        player = null
        if (queue.getOrNull(i) == null) {
            isPlaying = false
            MusicService.sync(ctx)
            return
        }
        index = i
        if (!requestFocus(ctx)) { isPlaying = false; MusicService.sync(ctx); return }
        try {
            val mp = newPlayer(ctx, queue[i])
            mp.setOnCompletionListener { onTrackEnded(ctx, mp) }
            mp.prepare()
            if (pendingSeek > 0) { mp.seekTo(pendingSeek.toInt()); pendingSeek = 0L }
            mp.start()
            player = mp
            isPlaying = true
            handler.removeCallbacks(saver); handler.postDelayed(saver, 15_000L)
            prepareNext(ctx)
        } catch (e: Exception) {
            isPlaying = false
        }
        save(ctx)
        MusicService.sync(ctx)
    }

    // ---- audio focus: pause for calls and other apps, resume after a short interruption

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> { pausedByFocusLoss = false; pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (isPlaying) { pausedByFocusLoss = true; pause() }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByFocusLoss) { pausedByFocusLoss = false; appContext?.let { resume(it) } }
            }
        }
    }

    private fun requestFocus(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
            .also { focusRequest = it }
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        focusRequest?.let { am.abandonAudioFocusRequest(it) }
    }

    private fun query(context: Context): List<Track> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DURATION,
            if (android.os.Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH else MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_MODIFIED
        )
        val out = mutableListOf<Track>()
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                // Music, plus FLAC/WAV/AIFF files Android didn't mark as music (it often doesn't
                // for WAV), leaving out ringtones, alarms, notifications and voice recordings.
                "(${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.MIME_TYPE} IN " +
                    "('audio/flac','audio/x-flac','audio/wav','audio/x-wav','audio/wave','audio/vnd.wave','audio/aiff','audio/x-aiff'))" +
                    " AND ${MediaStore.Audio.Media.IS_RINGTONE} = 0 AND ${MediaStore.Audio.Media.IS_ALARM} = 0" +
                    " AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0",
                null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val folderPath = c.getString(7)?.let { path ->
                        if (android.os.Build.VERSION.SDK_INT >= 29) path
                        else path.substringBeforeLast('/', "").substringAfter("/emulated/0/", path.substringBeforeLast('/', "")) + "/"
                    }.orEmpty()
                    if (folderPath.startsWith("Recordings", ignoreCase = true)) continue  // voice recorder files
                    val name = c.getString(8).orEmpty()
                    if (Tags.wants(name, c.getString(9))) {
                        out += tagged(context, c.getLong(0), name, folderPath, c.getLong(10),
                            c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getInt(5) % 1000, c.getLong(6))
                        continue
                    }
                    out += Track(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "untitled",
                        artist = c.getString(2)?.takeUnless { it == "<unknown>" } ?: "unknown artist",
                        album = c.getString(3) ?: "unknown album",
                        albumId = c.getLong(4),
                        trackNo = c.getInt(5) % 1000,
                        durationMs = c.getLong(6),
                        folder = c.getString(7)?.let { path ->
                            if (android.os.Build.VERSION.SDK_INT >= 29) path
                            else path.substringBeforeLast('/', "").substringAfter("/emulated/0/", path.substringBeforeLast('/', "")) + "/"
                        }.orEmpty()
                    )
                }
            }
        } catch (e: SecurityException) {
            return emptyList()
        }
        Tags.flush(context)
        return out.sortedBy { it.title.lowercase() }
    }

    /**
     * A FLAC/WAV/AIFF song: the file's own tags win over what Android guessed. With no tags,
     * the title comes from the file name ("03 - Song.wav" → "Song") and the artist and album
     * from the folders (Music/Artist/Album/).
     */
    private fun tagged(
        ctx: Context, id: Long, name: String, folder: String, modified: Long,
        msTitle: String?, msArtist: String?, msAlbum: String?, albumId: Long, msTrack: Int, msDuration: Long
    ): Track {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        val t = Tags.read(ctx, uri, "$id:$modified")
        val base = name.substringBeforeLast('.')
        val dirs = folder.trim('/').split('/').filter { it.isNotBlank() }
        val folderAlbum = dirs.lastOrNull()?.takeIf { dirs.size >= 2 }
        val folderArtist = dirs.getOrNull(dirs.size - 2)?.takeIf { dirs.size >= 3 }
        val fromName = base.replace(Regex("^\\s*\\d{1,3}\\s*[-._ ]\\s*"), "").trim().ifEmpty { base }
        val androidArtist = msArtist?.takeUnless { it.isBlank() || it == "<unknown>" }
        val androidTitle = msTitle?.takeUnless { it.isBlank() || it == base || it == name }
        val androidAlbum = msAlbum?.takeUnless { it.isBlank() || it == dirs.lastOrNull() || it == "<unknown>" }
        return Track(
            id = id,
            title = t?.title ?: androidTitle ?: fromName,
            artist = t?.artist ?: androidArtist ?: t?.albumArtist ?: folderArtist ?: "unknown artist",
            album = t?.album ?: androidAlbum ?: folderAlbum ?: msAlbum?.takeUnless { it.isBlank() } ?: "unknown album",
            albumId = albumId,
            trackNo = t?.trackNo?.takeIf { it > 0 } ?: msTrack.takeIf { it > 0 }
                ?: Regex("^\\s*(\\d{1,3})").find(base)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
            durationMs = msDuration.takeIf { it > 0 } ?: t?.durationMs ?: 0,
            folder = folder
        )
    }
}
