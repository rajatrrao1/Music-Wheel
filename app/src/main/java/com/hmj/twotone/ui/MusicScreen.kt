package com.hmj.twotone.ui

import android.Manifest
import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import kotlin.math.ceil
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.hmj.twotone.music.Music
import com.hmj.twotone.music.MusicSettings
import com.hmj.twotone.music.Playlists
import com.hmj.twotone.music.ScrollMode
import com.hmj.twotone.music.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

private class MEntry(
    val label: String,
    val trailing: String = "▸",
    /** What holding the wheel's middle (or the row) does: usually the song's options. */
    val hold: (() -> Unit)? = null,
    /** True for a row that opens a page: it ends in "▸" (after its count, if any). */
    val opens: Boolean = false,
    val action: () -> Unit
) {
    /** What the row shows on its right. */
    val shown: String get() = if (opens && !trailing.endsWith("▸")) "$trailing ▸".trim() else trailing
}

/** One row of the box that opens when you hold the wheel's middle (or hold a row). */
private class PopupItem(val label: String, val action: () -> Unit)
private class Popup(val title: String, val items: List<PopupItem>)

/** The letter a row sorts under, for the jump-by-letter index ("#" for anything else). */
private fun letterOf(label: String): String {
    val c = label.trim().firstOrNull()?.uppercaseChar() ?: return "#"
    return if (c.isLetter()) c.toString() else "#"
}

/** The first row of the next (or previous) letter, so fast turning skips whole letters. */
private fun jumpLetter(entries: List<MEntry>, from: Int, dir: Int): Int {
    if (entries.isEmpty()) return 0
    val start = from.coerceIn(0, entries.lastIndex)
    val here = letterOf(entries[start].label)
    var i = start + dir
    while (i in entries.indices && letterOf(entries[i].label) == here) i += dir
    if (i !in entries.indices) return if (dir > 0) entries.lastIndex else 0
    if (dir < 0) {
        val l = letterOf(entries[i].label)
        while (i - 1 >= 0 && letterOf(entries[i - 1].label) == l) i--
    }
    return i
}

/** One level of the menu. Its rows are rebuilt each time, so playlist changes show at once. */
private class MLevel(val title: String, val cover: Track? = null, val build: () -> List<MEntry>)

/**
 * The row that was selected on the first page when settings was opened. The player screen
 * is rebuilt when you come back from settings, so this puts the selection back on "settings".
 */
private var resumeSelected = -1

fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

/** The music player: a list above, a click wheel below. Menu goes back. */
@Composable
fun MusicScreen(onBack: () -> Unit, onSettings: () -> Unit, onStats: () -> Unit = {}) {
    val ctx = LocalContext.current
    val gate = rememberPermissionGate(listOf(audioPermission()))
    if (!gate.granted) {
        PageColumn {
            PageHeader("music", onBack)
            AskPermission("Music plays the audio files stored on this phone, so it needs permission to read them.", gate)
        }
        return
    }

    LaunchedEffect(Unit) {
        MusicSettings.load(ctx)
        Playlists.load(ctx)
        Music.load(ctx)
        // Once every few hours, quietly have Android look for new or changed music files.
        val sp = ctx.getSharedPreferences("twotone_music", android.content.Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - sp.getLong("lastLibraryScan", 0L) > 4 * 3_600_000L && !Music.scanning) {
            sp.edit().putLong("lastLibraryScan", System.currentTimeMillis()).apply()
            Thread { Music.updateLibrary(ctx) }.start()
        }
    }
    AskForNotificationsOnce()

    val levels = remember { mutableStateListOf<MLevel>() }
    var nowPlaying by remember { mutableStateOf(Music.current != null) }
    var selected by remember { mutableIntStateOf(resumeSelected.also { resumeSelected = -1 }.coerceAtLeast(0)) }
    val mode = MusicSettings.scrollMode
    /** The selected row of each page above this one; the selected row also decides which page is shown. */
    val savedSel = remember { mutableStateListOf<Int>() }
    // The row's name goes with its place, so coming back finds the same row even if rows were added or
    // removed meanwhile (for example "now playing" and "queue" appear once a song starts).
    val savedLabel = remember { mutableStateListOf<String>() }
    val shownLabels = remember { object { var labels: List<String> = emptyList() } }
    var pendingLabel by remember { mutableStateOf<String?>(null) }
    /** When set, a page for typing a playlist name is shown; the lambda gets the name. */
    var naming by remember { mutableStateOf<((String) -> Unit)?>(null) }
    /** The find page (search songs, artists and albums by typing). */
    var finding by remember { mutableStateOf(false) }
    /** The box with actions for a song (add to queue, add to playlist, delete, go to artist...). */
    var popup by remember { mutableStateOf<Popup?>(null) }
    var popupSel by remember { mutableIntStateOf(0) }
    /** Fast turning of the wheel jumps by letter and shows the letter in a box. */
    var letterHint by remember { mutableStateOf<String?>(null) }
    var hintTick by remember { mutableIntStateOf(0) }
    var lastStepAt by remember { mutableLongStateOf(0L) }
    var fastRun by remember { mutableIntStateOf(0) }
    var letterSteps by remember { mutableIntStateOf(0) }
    var lastLetterAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(hintTick) { if (letterHint != null) { delay(1_400); letterHint = null } }
    val scope = rememberCoroutineScope()
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) scope.launch { Music.reloadAfterDelete(ctx) }
    }
    /** Scrubbing: on now playing, hold the middle, then turn to move through the song. */
    var scrubbing by remember { mutableStateOf(false) }
    var scrubPos by remember { mutableLongStateOf(0L) }
    LaunchedEffect(scrubbing, scrubPos) {
        if (scrubbing) { delay(4_000); scrubbing = false }
    }
    val tracks = MusicSettings.visible(Music.tracks)

    /** Going in remembers where you were; coming back puts you on the same row, not the top. */
    fun push(level: MLevel) {
        savedSel.add(selected)
        savedLabel.add(shownLabels.labels.getOrNull(selected) ?: "")
        levels.add(level)
        selected = 0
    }
    fun pop(n: Int = 1) {
        var sel = 0
        var label = ""
        repeat(n) {
            if (levels.isNotEmpty()) {
                levels.removeAt(levels.lastIndex)
                sel = savedSel.removeLastOrNull() ?: 0
                label = savedLabel.removeLastOrNull() ?: ""
            }
        }
        selected = sel
        pendingLabel = label.ifEmpty { null }
    }

    fun openPopup(p: Popup) { popup = p; popupSel = 0 }
    fun choosePopup(i: Int) {
        val item = popup?.items?.getOrNull(i) ?: return
        popup = null
        item.action()
    }
    // Filled in below, once the pages it can open exist.
    var showSongPopup: (Track, List<Track>, Int, Long?) -> Unit = { _, _, _, _ -> }
    var showCollectionPopup: (String, List<Track>, String?) -> Unit = { _, _, _ -> }

    /**
     * The page for choosing a playlist to put [t] in. Folders open to their own playlists;
     * [depth] is how many pages to go back once it is done.
     */
    fun addToLevel(t: Track, folderId: Long? = null, depth: Int = 1): MLevel =
        MLevel(folderId?.let { Playlists.folderById(it)?.name } ?: "add to") {
            buildList {
                add(MEntry("+ new playlist", "") {
                    naming = { name -> Playlists.create(name, t, folderId); pop(depth) }
                })
                if (folderId == null) {
                    Playlists.folders.sortedBy { it.name.lowercase() }.forEach { f ->
                        add(MEntry(f.name, "${Playlists.inFolder(f.id).size} lists", opens = true) { push(addToLevel(t, f.id, depth + 1)) })
                    }
                }
                Playlists.inFolder(folderId).forEach { pl ->
                    add(MEntry(pl.name, if (t.id in pl.trackIds) "already in" else "") { Playlists.add(pl.id, t); pop(depth) })
                }
            }
        }

    fun requestDelete(ts: List<Track>) {
        val sender = Music.deleteRequest(ctx, ts)
        if (sender != null) deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
        else scope.launch { Music.reloadAfterDelete(ctx) }
    }

    fun deleteLevel(t: Track) = MLevel("delete ${t.title.lowercase()}?") {
        listOf(
            // "keep it" comes first so it is the highlighted row; deleting takes a deliberate move.
            MEntry("keep it", "") { pop() },
            MEntry("yes, delete the file", "") { pop(); requestDelete(listOf(t)) }
        )
    }

    /** The page for choosing a playlist to put a whole album (or artist) in; folders open like above. */
    fun addAllToLevel(ts: List<Track>, folderId: Long? = null, depth: Int = 1): MLevel =
        MLevel(folderId?.let { Playlists.folderById(it)?.name } ?: "add all to") {
            buildList {
                add(MEntry("+ new playlist", "") {
                    naming = { name -> val np = Playlists.create(name, null, folderId); Playlists.addAll(np.id, ts); pop(depth) }
                })
                if (folderId == null) {
                    Playlists.folders.sortedBy { it.name.lowercase() }.forEach { f ->
                        add(MEntry(f.name, "${Playlists.inFolder(f.id).size} lists", opens = true) { push(addAllToLevel(ts, f.id, depth + 1)) })
                    }
                }
                Playlists.inFolder(folderId).forEach { pl ->
                    add(MEntry(pl.name, if (ts.all { it.id in pl.trackIds }) "already in" else "") { Playlists.addAll(pl.id, ts); pop(depth) })
                }
            }
        }

    fun deleteAllLevel(title: String, ts: List<Track>) = MLevel("delete ${title.lowercase()}?") {
        listOf(
            MEntry("keep them", "") { pop() },
            MEntry("yes, delete ${ts.size} files", "") { pop(); requestDelete(ts) }
        )
    }

    fun songs(title: String, list: () -> List<Track>, playlistId: Long? = null, cover: Track? = null) = MLevel(title, cover) {
        val l = list()
        l.mapIndexed { i, t ->
            MEntry(t.title, "", hold = { showSongPopup(t, l, i, playlistId) }) { Music.play(ctx, l, i); nowPlaying = true }
        }
    }

    /** An artist's page lists their albums; an album opens its songs. Hold an album for options. */
    fun artistLevel(artist: String) = MLevel(artist) {
        MusicSettings.visible(Music.tracks).filter { it.artist == artist }
            .groupBy { it.album }.toList().sortedBy { it.first.lowercase() }
            .map { (album, ts) ->
                val sorted = ts.sortedBy { it.trackNo }
                MEntry(album, "${sorted.size}", hold = { showCollectionPopup(album, sorted, artist) }, opens = true) {
                    push(songs(album, { sorted }, cover = sorted.first()))
                }
            }
    }

    fun albumLevel(album: String): MLevel {
        val ts = MusicSettings.visible(Music.tracks).filter { it.album == album }.sortedBy { it.trackNo }
        return songs(album, { ts }, cover = ts.firstOrNull())
    }

    /** What holding a song offers. Going to another page leaves the now-playing view first. */
    fun songPopup(t: Track, playlistId: Long?): Popup = Popup(t.title, buildList {
        add(PopupItem("add to queue") { Music.addToQueue(ctx, t) })
        add(PopupItem("play next") { Music.playNext(ctx, t) })
        add(PopupItem("add to playlist") { nowPlaying = false; push(addToLevel(t)) })
        if (playlistId != null) add(PopupItem("remove from playlist") { Playlists.remove(playlistId, t) })
        add(PopupItem("go to artist") { nowPlaying = false; push(artistLevel(t.artist)) })
        add(PopupItem("go to album") { nowPlaying = false; push(albumLevel(t.album)) })
        add(PopupItem("delete song") { nowPlaying = false; push(deleteLevel(t)) })
    })
    showSongPopup = { t, _, _, pid -> openPopup(songPopup(t, pid)) }

    /** What holding an album or an artist offers: the song actions, for all of its songs at once. */
    fun collectionPopup(title: String, ts: List<Track>, artist: String?): Popup = Popup(title, buildList {
        add(PopupItem("play") { Music.play(ctx, ts, 0); nowPlaying = true })
        add(PopupItem("shuffle") { Music.play(ctx, ts.shuffled(), 0); nowPlaying = true })
        add(PopupItem("play next") { Music.playNextAll(ctx, ts) })
        add(PopupItem("add to queue") { Music.addAllToQueue(ctx, ts) })
        add(PopupItem("add to playlist") { nowPlaying = false; push(addAllToLevel(ts)) })
        if (artist != null) add(PopupItem("go to artist") { nowPlaying = false; push(artistLevel(artist)) })
        add(PopupItem("delete") { nowPlaying = false; push(deleteAllLevel(title, ts)) })
    })
    showCollectionPopup = { title, ts, artist -> openPopup(collectionPopup(title, ts, artist)) }

    fun queuePopup(i: Int): Popup = Popup(Music.queue.getOrNull(i)?.title ?: "queue", listOf(
        PopupItem("play now") { Music.jumpTo(ctx, i); nowPlaying = true },
        PopupItem("remove from queue") { Music.removeFromQueue(ctx, i) },
        PopupItem("clear upcoming") { Music.clearUpcoming(ctx) }
    ))

    fun queueLevel() = MLevel("queue") {
        if (Music.queue.isEmpty()) listOf(MEntry("the queue is empty", "") { })
        else Music.queue.mapIndexed { i, t ->
            MEntry(t.title, if (i == Music.index) "now" else "", hold = { openPopup(queuePopup(i)) }) {
                Music.jumpTo(ctx, i); nowPlaying = true
            }
        }
    }

    /** Move a playlist to a folder, or back to the main list. */
    fun moveLevel(playlistId: Long): MLevel = MLevel("move to") {
        val here = Playlists.byId(playlistId)?.folderId
        buildList {
            add(MEntry("main list", if (here == null) "here" else "") { Playlists.moveToFolder(playlistId, null); pop() })
            Playlists.folders.sortedBy { it.name.lowercase() }.forEach { f ->
                add(MEntry(f.name, if (here == f.id) "here" else "") { Playlists.moveToFolder(playlistId, f.id); pop() })
            }
            add(MEntry("+ new folder", "") {
                naming = { name -> val nf = Playlists.createFolder(name); Playlists.moveToFolder(playlistId, nf.id); pop() }
            })
        }
    }

    fun playlistLevel(id: Long): MLevel = MLevel(Playlists.byId(id)?.name ?: "playlist") {
        val pl = Playlists.byId(id) ?: return@MLevel emptyList()
        val l = Playlists.tracksOf(pl, Music.tracks)
        buildList {
            if (l.isNotEmpty()) {
                add(MEntry("play", "${l.size}") { Music.play(ctx, l, 0); nowPlaying = true })
                add(MEntry("shuffle", "") { Music.play(ctx, l.shuffled(), 0); nowPlaying = true })
            } else {
                add(MEntry("empty: hold a song to add it", "") { })
            }
            l.forEachIndexed { i, t ->
                add(MEntry(t.title, "", hold = { showSongPopup(t, l, i, id) }) { Music.play(ctx, l, i); nowPlaying = true })
            }
            add(MEntry("rename", "") { naming = { name -> Playlists.rename(id, name) } })
            add(MEntry("move to folder", pl.folderId?.let { Playlists.folderById(it)?.name } ?: "", opens = true) { push(moveLevel(id)) })
            add(MEntry("delete playlist") {
                push(MLevel("delete ${pl.name}?") {
                    listOf(
                        MEntry("keep it", "") { pop() },
                        MEntry("yes, delete it", "") { Playlists.delete(id); pop(2) }
                    )
                })
            })
        }
    }

    /**
     * The playlists page: the main list (folders first, then playlists), or the inside of one folder.
     * New playlists made inside a folder are put in it.
     */
    fun playlistsLevel(folderId: Long? = null): MLevel =
        MLevel(folderId?.let { Playlists.folderById(it)?.name } ?: "playlists") {
            buildList {
                add(MEntry("+ new playlist", "") {
                    naming = { name -> val np = Playlists.create(name, null, folderId); push(playlistLevel(np.id)) }
                })
                if (folderId == null) {
                    add(MEntry("+ new folder", "") {
                        naming = { name -> val nf = Playlists.createFolder(name); push(playlistsLevel(nf.id)) }
                    })
                    Playlists.folders.sortedBy { it.name.lowercase() }.forEach { f ->
                        add(MEntry(f.name, "${Playlists.inFolder(f.id).size} lists", opens = true) { push(playlistsLevel(f.id)) })
                    }
                }
                Playlists.inFolder(folderId).forEach { pl ->
                    add(MEntry(pl.name, "${pl.trackIds.size}", opens = true) { push(playlistLevel(pl.id)) })
                }
                if (folderId != null) {
                    add(MEntry("rename folder", "") { naming = { name -> Playlists.renameFolder(folderId, name) } })
                    add(MEntry("delete folder") {
                        push(MLevel("delete folder?") {
                            listOf(
                                MEntry("keep it", "") { pop() },
                                MEntry("yes, delete the folder", "") { Playlists.deleteFolder(folderId); pop(2) },
                                MEntry("its playlists move to the main list", "") { }
                            )
                        })
                    })
                }
            }
        }

    fun menu() {
        when {
            popup != null -> popup = null
            scrubbing -> scrubbing = false
            nowPlaying -> nowPlaying = false
            levels.isNotEmpty() -> pop()
            else -> onBack()
        }
    }

    // Songs, artists, albums, playlists, settings. "now playing" sits on top while something is queued.
    val root = MLevel("music") {
        buildList {
            // Nothing to play yet: say why and what to do, on the first row.
            if (tracks.isEmpty()) {
                add(MEntry(if (Music.scanning) "looking for music…" else "no music yet", if (Music.scanning) "" else "settings ▸") {
                    if (!Music.scanning) { resumeSelected = selected; onSettings() }
                })
            }
            Music.current?.let { cur ->
                add(MEntry("now playing", hold = { showSongPopup(cur, Music.queue, Music.index, null) }) { nowPlaying = true })
            }
            if (Music.queue.isNotEmpty()) {
                add(MEntry("queue", "${Music.queue.size}", opens = true) { push(queueLevel()) })
            }
            add(MEntry("songs", "${tracks.size}", opens = true) {
                // Shuffle sits at the top of the song list.
                push(MLevel("songs") {
                    listOf(MEntry("find", "") { finding = true }, MEntry("shuffle all", "") {
                        if (tracks.isNotEmpty()) { Music.play(ctx, tracks.shuffled(), 0); nowPlaying = true }
                    }) + songs("songs", { tracks }).build()
                })
            })
            add(MEntry("artists", "${tracks.map { it.artist }.distinct().size}", opens = true) {
                push(MLevel("artists") {
                    tracks.groupBy { it.artist }.toList().sortedBy { it.first.lowercase() }.map { (artist, ts) ->
                        val inOrder = ts.sortedWith(compareBy({ it.album.lowercase() }, { it.trackNo }))
                        MEntry(artist, "${ts.map { it.album }.distinct().size}", hold = { showCollectionPopup(artist, inOrder, null) }, opens = true) {
                            push(artistLevel(artist))
                        }
                    }
                })
            })
            add(MEntry("albums", "${tracks.map { it.album }.distinct().size}", opens = true) {
                push(MLevel("albums") {
                    tracks.groupBy { it.album }.toList().sortedBy { it.first.lowercase() }.map { (album, ts) ->
                        val sorted = ts.sortedBy { it.trackNo }
                        MEntry(album, "${ts.size}", hold = { showCollectionPopup(album, sorted, sorted.first().artist) }, opens = true) {
                            push(songs(album, { sorted }, cover = sorted.first()))
                        }
                    }
                })
            })
            add(MEntry("playlists", "${Playlists.all.size}", opens = true) { push(playlistsLevel()) })
            add(MEntry("shuffle", if (MusicSettings.shuffle) "[x]" else "[ ]") { Music.setShuffle(ctx, !MusicSettings.shuffle) })
            add(MEntry("repeat", "[${MusicSettings.repeat.label}]") { Music.cycleRepeat(ctx) })
            add(MEntry("listening") { resumeSelected = selected; onStats() })
            add(MEntry("settings") { resumeSelected = selected; onSettings() })
        }
    }
    val level = levels.lastOrNull() ?: root
    val entries = level.build()
    val count = entries.size
    shownLabels.labels = entries.map { it.label }
    // After going back: land on the row with the same name (the nearest one, if several share it).
    LaunchedEffect(pendingLabel) {
        val want = pendingLabel ?: return@LaunchedEffect
        pendingLabel = null
        val hit = shownLabels.labels.withIndex().filter { it.value == want }.minByOrNull { kotlin.math.abs(it.index - selected) }
        if (hit != null) selected = hit.index
    }

    // Finding a song
    if (finding) {
        MusicFindPage(
            tracks = tracks,
            onPlay = { list, i -> finding = false; Music.play(ctx, list, i); nowPlaying = true },
            onOptions = { list, i -> finding = false; showSongPopup(list[i], list, i, null) },
            onClose = { finding = false }
        )
        return
    }

    // Typing a playlist name
    val nameFor = naming
    if (nameFor != null) {
        PlaylistNamePage(onSave = { name -> naming = null; nameFor(name) }, onCancel = { naming = null })
        return
    }

    BackHandler { menu() }

    // Opening or closing a page counts as a page turn for the clean refresh.
    LaunchedEffect(levels.size, nowPlaying, popup != null) { com.hmj.twotone.Ghosting.pageTurned() }
    val openPopupNow = popup
    // Swiping turns one whole page (no scrolling animation), like a Kindle. Turning pages
    // quickly shows the letter you have reached.
    val turnPage: (Int) -> Unit = { to ->
        val now = android.os.SystemClock.uptimeMillis()
        if (count >= 30 && now - lastStepAt < 700L) {
            letterHint = letterOf(entries.getOrNull(to)?.label ?: "")
            hintTick++
        }
        lastStepAt = now
        selected = to
    }
    // Touch mode has no wheel on the lists; it comes back on the now-playing page.
    val showWheel = mode != ScrollMode.TOUCH || nowPlaying
    val touchy = mode != ScrollMode.WHEEL

    PageColumn {
        PageHeader(if (openPopupNow != null) "options" else if (nowPlaying) "now playing" else level.title, onBack = { menu() })
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // The wheel takes a bit under half the page; the list gets the rest.
            // (settings › wheel size: a smaller wheel leaves room for more songs)
            val wheel = min(maxWidth * MusicSettings.wheelSize.width, maxHeight * MusicSettings.wheelSize.height)
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        openPopupNow != null -> PopupBox(
                            openPopupNow.title,
                            openPopupNow.items.map { MEntry(it.label, "") { } },
                            popupSel,
                            showSelection = mode != ScrollMode.TOUCH,
                            swipe = mode != ScrollMode.WHEEL,
                            onSelect = { i -> popupSel = i }
                        ) { i -> popupSel = i; choosePopup(i) }
                        nowPlaying -> NowPlaying(scrubbing, scrubPos)
                        tracks.isEmpty() && levels.isNotEmpty() ->
                            Hint(
                                if (Music.scanning) "Looking for music…"
                                else if (MusicSettings.folder != null) "No songs in the chosen folder. Pick another one in settings › music folder, or choose \"all\"."
                                else "No music found. Copy audio files into the Music folder over USB, then open settings › update the library."
                            )
                        else -> Column(Modifier.fillMaxSize()) {
                            level.cover?.let { AlbumHeader(it, level.build().size) }
                            Box(Modifier.weight(1f)) {
                                // touchwheel: the wheel moves the highlight. touch / both: swipe up or down
                                // for the next or previous page, tap a row to open it, hold it for options.
                                WheelList(
                                    entries, selected,
                                    showSelection = mode != ScrollMode.TOUCH,
                                    onPage = if (mode == ScrollMode.WHEEL) null else turnPage
                                ) { i -> selected = i; entries[i].action() }
                            }
                        }
                    }
                    letterHint?.let { if (!nowPlaying && openPopupNow == null) LetterBox(it, remember(entries) { entries.map { e -> letterOf(e.label) }.distinct() }, Modifier.align(Alignment.Center)) }
                }
                SolidRule(thickness = 3.dp)
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (touchy && !nowPlaying && Music.current != null) Modifier.press { nowPlaying = true } else Modifier)
                        .padding(horizontal = 18.dp, vertical = if (touchy) 8.dp else 3.dp)
                ) {
                    val extras = listOfNotNull(
                        if (MusicSettings.shuffle) "shuffle" else null,
                        if (MusicSettings.repeat != com.hmj.twotone.music.Repeat.OFF) "repeat ${MusicSettings.repeat.label}" else null,
                        if (Music.sleepAt > 0) "sleep " + java.time.Instant.ofEpochMilli(Music.sleepAt).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0) else null
                    ).joinToString(" · ").let { if (it.isEmpty()) "" else " · $it" }
                    val status = (Music.current?.let { (if (Music.isPlaying) "▸ " else "‖ ") + it.title } ?: if (tracks.isEmpty()) "no songs" else "${tracks.size} songs · hold a row for options") + extras
                    val where = if (scrubbing) "turn to move · press middle to finish · " else if (nowPlaying) "turn for volume · hold middle to scrub · " else if (count > 0 && mode != ScrollMode.TOUCH) "${selected.coerceIn(0, count - 1) + 1} of $count · " else ""
                    BasicText(where + status, style = textStyle(14f), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
                if (showWheel) Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                    ClickWheel(
                        size = wheel,
                        onStep = { d ->
                            val t = Music.current
                            if (openPopupNow != null) {
                                popupSel = (popupSel + d).coerceIn(0, max(0, openPopupNow.items.size - 1))
                            } else if (nowPlaying && scrubbing && t != null) {
                                scrubPos = (scrubPos + d * 5_000L).coerceIn(0L, t.durationMs)
                                Music.seekTo(scrubPos)
                            } else if (nowPlaying) adjustVolume(ctx, d)
                            else if (count > 0) {
                                // Turning fast (several steps in quick succession) skips by letter, but
                                // only one letter per few steps and never faster than you can read it:
                                // the letter stays up long enough for the screen to show it.
                                val now = android.os.SystemClock.uptimeMillis()
                                fastRun = if (now - lastStepAt < 140L) fastRun + 1 else 0
                                lastStepAt = now
                                if (fastRun >= 3 && count >= 30) {
                                    letterSteps += d
                                    if (kotlin.math.abs(letterSteps) >= 3 && now - lastLetterAt >= 450L) {
                                        val to = jumpLetter(entries, selected, if (letterSteps > 0) 1 else -1)
                                        selected = to
                                        letterHint = letterOf(entries[to].label)
                                        hintTick++
                                        letterSteps = 0
                                        lastLetterAt = now
                                    } else if (letterHint == null) {
                                        letterHint = letterOf(entries[selected].label); hintTick++
                                    }
                                } else {
                                    letterSteps = 0
                                    selected = (selected + d).coerceIn(0, count - 1)
                                }
                            }
                        },
                        onCenter = {
                            if (openPopupNow != null) choosePopup(popupSel)
                            else if (scrubbing) scrubbing = false
                            else if (nowPlaying) Music.toggle(ctx)
                            else entries.getOrNull(selected)?.action?.invoke()
                        },
                        onMenu = { menu() },
                        onPrevious = { Music.previous(ctx) },
                        onNext = { Music.next(ctx) },
                        onPlayPause = { Music.toggle(ctx) },
                        onCenterHold = {
                            val t = Music.current
                            if (openPopupNow != null) Unit
                            else if (nowPlaying && t != null) { scrubPos = Music.positionMs(); scrubbing = true }
                            else entries.getOrNull(selected)?.hold?.invoke()
                        }
                    )
                }
            }
        }
    }
}

/**
 * The page of the list that holds the selected row; the selected row is inverted.
 * With [onPage] the list can also be swiped: one swipe turns one whole page (no scrolling
 * animation), and a page counter shows under the rows. [onPage] gets the first row of the new page.
 */
@Composable
private fun WheelList(
    entries: List<MEntry>,
    selected: Int,
    showSelection: Boolean = true,
    onPage: ((Int) -> Unit)? = null,
    onTap: (Int) -> Unit
) {
    val rowH = rowHeight()
    val footerH = 34.dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fitsAll = max(1, (maxHeight / rowH).toInt())
        // The counter takes a row's worth of room, but only when there is more than one page.
        val perPage = if (onPage == null || entries.size <= fitsAll) fitsAll
        else max(1, ((maxHeight - footerH) / rowH).toInt())
        val pages = max(1, ceil(entries.size / perPage.toFloat()).toInt())
        val sel = selected.coerceIn(0, max(0, entries.lastIndex))
        val first = (sel / perPage) * perPage
        val page = first / perPage
        var shownFirst by remember { mutableIntStateOf(first) }
        LaunchedEffect(first) {
            if (first != shownFirst) { shownFirst = first; com.hmj.twotone.Ghosting.pageTurned() }
        }
        fun turn(by: Int) {
            val next = (page + by).coerceIn(0, pages - 1)
            if (next != page) onPage?.invoke(next * perPage)
        }
        val swipe = if (onPage != null) {
            Modifier.pointerInput(page, pages, perPage) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total < -40f) turn(1) else if (total > 40f) turn(-1) },
                    onVerticalDrag = { change, dy -> total += dy; change.consume() }
                )
            }
        } else Modifier
        Column(Modifier.fillMaxSize().then(swipe)) {
            Column(Modifier.weight(1f)) {
                entries.drop(first).take(perPage).forEachIndexed { j, e ->
                    val i = first + j
                    ListRow(e.label, trailing = e.shown, selected = showSelection && i == sel, onLongPress = e.hold) { onTap(i) }
                }
            }
            if (onPage != null && pages > 1) {
                Row(Modifier.fillMaxWidth().height(footerH), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.press(onPress = { turn(-1) }).padding(horizontal = 18.dp, vertical = 4.dp)) {
                        BasicText(if (page > 0) "◂" else " ", style = textStyle(18f, bold = true, fixed = true))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        BasicText("${page + 1} / $pages", style = textStyle(14f, fixed = true), maxLines = 1)
                    }
                    Box(Modifier.press(onPress = { turn(1) }).padding(horizontal = 18.dp, vertical = 4.dp)) {
                        BasicText(if (page < pages - 1) "▸" else " ", style = textStyle(18f, bold = true, fixed = true))
                    }
                }
            }
        }
    }
}

/** The box of actions for a song: a title bar and a short list, wheel or touch. */
@Composable
private fun PopupBox(
    title: String,
    entries: List<MEntry>,
    selected: Int,
    showSelection: Boolean,
    swipe: Boolean,
    onSelect: (Int) -> Unit,
    onTap: (Int) -> Unit
) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxSize().padding(10.dp).background(p.paper).border(3.dp, p.ink)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().background(p.ink).padding(horizontal = 12.dp, vertical = 6.dp)) {
                BasicText(
                    title.lowercase(),
                    style = textStyle(18f, color = p.paper),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(Modifier.weight(1f)) {
                WheelList(entries, selected, showSelection = showSelection, onPage = if (swipe) onSelect else null, onTap = onTap)
            }
        }
    }
}

/** The big letter shown while a long list is being moved through quickly, with the letters either side. */
@Composable
private fun LetterBox(letter: String, letters: List<String>, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val i = letters.indexOf(letter)
    val before = if (i > 0) letters[i - 1] else " "
    val after = if (i in 0 until letters.lastIndex) letters[i + 1] else " "
    Column(modifier.background(p.paper).border(4.dp, p.ink).padding(horizontal = 18.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(letter, style = textStyle(56f, bold = true, fixed = true), maxLines = 1, softWrap = false)
        BasicText("$before  ·  $after", style = textStyle(18f, fixed = true), maxLines = 1, softWrap = false)
    }
}

/**
 * Title, artist, a progress bar and the times: only what fits in the space the
 * wheel leaves, so nothing gets cut off. The album shows when there is room.
 */
@Composable
private fun NowPlaying(scrubbing: Boolean = false, scrubPos: Long = 0L) {
    val t = Music.current
    val playing = Music.isPlaying
    var pos by remember { mutableLongStateOf(0L) }
    // Every five seconds: a calm page for E-ink (less ghosting) that saves battery. Pausing, skipping
    // and scrubbing show the exact time at once.
    LaunchedEffect(t, playing, com.hmj.twotone.Visible.on) {
        while (com.hmj.twotone.Visible.on) {
            pos = Music.positionMs()
            if (!playing) break
            delay(5_000)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 6.dp)) {
        val roomy = maxHeight > rowHeight() * 2.6f
        Column(Modifier.fillMaxSize(), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            if (t == null) {
                BasicText("Nothing is playing.", style = textStyle(18f))
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                AlbumArtImage(t, if (roomy) 120.dp else 64.dp, dots = if (roomy) 96 else 64)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    BasicText(t.title, style = textStyle(20f, bold = true), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    BasicText(t.artist, style = textStyle(15f), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    if (roomy) BasicText(t.album, style = textStyle(15f), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(8.dp))
            val ink = LocalPalette.current.ink
            val shownPos = if (scrubbing) scrubPos else pos
            val fraction = if (t.durationMs > 0) (shownPos.toFloat() / t.durationMs).coerceIn(0f, 1f) else 0f
            if (scrubbing) {
                // While scrubbing: an empty bar with a tall marker, like a playhead.
                androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(22.dp)) {
                    val line = 3.dp.toPx()
                    val top = 5.dp.toPx()
                    drawRect(ink, androidx.compose.ui.geometry.Offset(0f, top), androidx.compose.ui.geometry.Size(size.width, size.height - 2 * top), style = androidx.compose.ui.graphics.drawscope.Stroke(line))
                    val x = size.width * fraction
                    drawRect(ink, androidx.compose.ui.geometry.Offset((x - 4.dp.toPx()).coerceAtLeast(0f), 0f), androidx.compose.ui.geometry.Size(8.dp.toPx(), size.height))
                }
            } else {
                Box(Modifier.fillMaxWidth().height(12.dp).border(3.dp, ink)) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(ink))
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 3.dp)) {
                BasicText(clock(shownPos), Modifier.weight(1f), style = textStyle(14f), maxLines = 1)
                BasicText(if (scrubbing) "scrubbing" else if (playing) "playing" else "paused", Modifier.weight(1f), style = textStyle(14f).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center), maxLines = 1)
                BasicText("-" + clock((t.durationMs - shownPos).coerceAtLeast(0)), Modifier.weight(1f), style = textStyle(14f).copy(textAlign = androidx.compose.ui.text.style.TextAlign.End), maxLines = 1)
            }
            // Shuffle and repeat: tap either word to change it.
            val ctx = LocalContext.current
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Box(Modifier.weight(1f).press { Music.setShuffle(ctx, !MusicSettings.shuffle) }.padding(vertical = 4.dp)) {
                    BasicText("shuffle " + (if (MusicSettings.shuffle) "[x]" else "[ ]"), style = textStyle(15f), maxLines = 1)
                }
                Box(Modifier.weight(1f).press { Music.cycleRepeat(ctx) }.padding(vertical = 4.dp), contentAlignment = Alignment.CenterEnd) {
                    BasicText("repeat " + bracket(MusicSettings.repeat.label), style = textStyle(15f), maxLines = 1)
                }
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

private fun adjustVolume(ctx: Context, d: Int) {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    am.adjustStreamVolume(
        AudioManager.STREAM_MUSIC,
        if (d > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
        AudioManager.FLAG_SHOW_UI
    )
}


/** Type a name for a new (or renamed) playlist. */
@Composable
private fun PlaylistNamePage(onSave: (String) -> Unit, onCancel: () -> Unit) {
    val palette = LocalPalette.current
    var name by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    BackHandler { onCancel() }
    PageColumn {
        PageHeader("playlist name", onBack = onCancel)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText("name: ", style = textStyle(18f, bold = true), maxLines = 1, softWrap = false)
            androidx.compose.foundation.text.BasicTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                textStyle = textStyle(18f),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.ink),
                modifier = Modifier.weight(1f).focusRequester(focus),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onSave(name.trim()) })
            )
        }
        SolidRule()
        ListRow("save", bold = true, trailing = "") { onSave(name.trim()) }
        ListRow("cancel", trailing = "") { onCancel() }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}


/** The album's cover, big, with its name, artist, number of songs and length. */
@Composable
private fun AlbumHeader(t: Track, songCount: Int) {
    val minutes = Music.tracks.filter { it.albumId == t.albumId }.sumOf { it.durationMs } / 60_000L
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AlbumArtImage(t, 84.dp, dots = 84)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                BasicText(t.album, style = textStyle(20f, bold = true), maxLines = 2, overflow = TextOverflow.Ellipsis)
                BasicText(t.artist, style = textStyle(15f), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                BasicText("$songCount songs · $minutes min", style = textStyle(14f), maxLines = 1, softWrap = false)
            }
        }
        SolidRule(thickness = 3.dp)
    }
}


/**
 * Type part of a song title, artist or album. Matching songs are listed;
 * tap one to play it (the rest of the matches follow), hold it for its options.
 */
@Composable
private fun MusicFindPage(
    tracks: List<Track>,
    onPlay: (List<Track>, Int) -> Unit,
    onOptions: (List<Track>, Int) -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalPalette.current
    var query by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    BackHandler { onClose() }
    val q = query.trim()
    val found = remember(q, tracks) {
        if (q.isEmpty()) emptyList()
        else tracks.filter {
            it.title.contains(q, ignoreCase = true) || it.artist.contains(q, ignoreCase = true) || it.album.contains(q, ignoreCase = true)
        }.sortedWith(compareBy({ !it.title.startsWith(q, ignoreCase = true) }, { it.title.lowercase() }))
    }
    PageColumn {
        PageHeader("find music", onBack = onClose)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText("find: ", style = textStyle(18f, bold = true), maxLines = 1, softWrap = false)
            androidx.compose.foundation.text.BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = textStyle(18f),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.ink),
                modifier = Modifier.weight(1f).focusRequester(focus)
            )
        }
        SolidRule()
        when {
            q.isEmpty() -> Hint("Type part of a song, artist or album.")
            found.isEmpty() -> Hint("Nothing matches \u201c$q\u201d.")
            else -> PagedList(found, Modifier.weight(1f), resetKey = q) { t ->
                val i = found.indexOf(t)
                ListRow(t.title.lowercase(), trailing = t.artist.lowercase().take(16), onLongPress = { onOptions(found, i) }) { onPlay(found, i) }
            }
        }
        if (q.isEmpty() || found.isEmpty()) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        FooterLine(if (q.isEmpty()) "${tracks.size} songs" else "${found.size} found")
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
