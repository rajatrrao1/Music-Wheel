package com.hmj.twotone.music

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * Keeps track of what you listen to, month by month, on this phone only (nothing leaves it).
 * Every few seconds while music plays, the time goes to that song, its day and its hour; a
 * song counts as played once you've listened to 30 seconds of it, as Spotify counts.
 *
 * One small file a month: files/listening/2026-12.json
 * { "tracks": { "<id>": { "t": title, "a": artist, "al": album, "s": seconds, "p": plays } },
 *   "days": { "11": seconds }, "hours": [24 × seconds] }
 *
 * Shared with the other app. Music Wheel and the Two Tone launcher each count only what
 * they play themselves (files/listening/), and keep a copy of what the other counted
 * (files/listening-partner/, replaced each time they sync, see [sync]). Everything shown
 * adds the two together, so both apps show the same history, nothing is counted twice,
 * and with only one app installed it is simply that app's own file.
 */
object Listening {
    private const val TICK_MS = 5_000L
    private const val PLAY_AFTER_S = 30

    private var started = false
    private var lastTick = 0L
    private var sessionId = -1L
    private var sessionSeconds = 0
    private var counted = false
    private var dirty = false
    private var lastSave = 0L
    private var month: YearMonth? = null
    private var data: JSONObject? = null
    private lateinit var appCtx: Context

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, TICK_MS)
        }
    }

    fun start(ctx: Context) {
        if (started) return
        started = true
        appCtx = ctx.applicationContext
        lastTick = System.currentTimeMillis()
        handler.postDelayed(ticker, TICK_MS)
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "listening").apply { mkdirs() }
    private fun file(ctx: Context, m: YearMonth) = File(dir(ctx), "$m.json")

    private fun tick() {
        val now = System.currentTimeMillis()
        val gap = ((now - lastTick) / 1000L).toInt().coerceIn(0, 10)   // never count a long sleep
        lastTick = now
        val t = Music.current
        if (!Music.isPlaying || t == null) {
            if (dirty && now - lastSave > 10_000L) save()
            return
        }
        if (t.id != sessionId) { sessionId = t.id; sessionSeconds = 0; counted = false }
        if (gap <= 0) return
        sessionSeconds += gap
        add(t, gap, countPlay = !counted && sessionSeconds >= PLAY_AFTER_S)
        if (sessionSeconds >= PLAY_AFTER_S) counted = true
        if (now - lastSave > 60_000L) save()
    }

    @Synchronized
    private fun add(t: Track, seconds: Int, countPlay: Boolean) {
        val nowDt = LocalDateTime.now()
        val m = YearMonth.from(nowDt)
        if (m != month) { if (dirty) save(); month = m; data = readOwn(appCtx, m) }
        val d = data ?: return
        val tracks = d.optJSONObject("tracks") ?: JSONObject().also { d.put("tracks", it) }
        val e = tracks.optJSONObject(t.id.toString())
            ?: JSONObject().put("t", t.title).put("a", t.artist).put("al", t.album).put("s", 0).put("p", 0).also { tracks.put(t.id.toString(), it) }
        e.put("s", e.optInt("s") + seconds)
        if (countPlay) e.put("p", e.optInt("p") + 1)
        val days = d.optJSONObject("days") ?: JSONObject().also { d.put("days", it) }
        val day = nowDt.dayOfMonth.toString()
        days.put(day, days.optInt(day) + seconds)
        val hours = d.optJSONArray("hours") ?: JSONArray().also { a -> repeat(24) { a.put(0) }; d.put("hours", a) }
        hours.put(nowDt.hour, hours.optInt(nowDt.hour) + seconds)
        dirty = true
    }

    @Synchronized
    fun save() {
        val m = month ?: return
        val d = data ?: return
        try {
            val f = file(appCtx, m)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(d.toString())
            tmp.renameTo(f)
            dirty = false
            lastSave = System.currentTimeMillis()
        } catch (e: Exception) { }
    }

    private fun readOwn(ctx: Context, m: YearMonth): JSONObject =
        try { JSONObject(file(ctx, m).readText()) } catch (e: Exception) { JSONObject() }

    private fun partnerDir(ctx: Context) = File(ctx.filesDir, "listening-partner").apply { mkdirs() }
    private fun partnerFile(ctx: Context, m: YearMonth) = File(partnerDir(ctx), "$m.json")
    private fun readPartner(ctx: Context, m: YearMonth): JSONObject =
        try { JSONObject(partnerFile(ctx, m).readText()) } catch (e: Exception) { JSONObject() }

    /** One month as the sum of what this app counted and what the other app counted. */
    private fun read(ctx: Context, m: YearMonth): JSONObject = merged(readOwn(ctx, m), readPartner(ctx, m))

    private fun merged(a: JSONObject, b: JSONObject): JSONObject {
        val out = JSONObject(a.toString())
        val ot = out.optJSONObject("tracks") ?: JSONObject().also { out.put("tracks", it) }
        b.optJSONObject("tracks")?.let { bt ->
            bt.keys().forEach { k ->
                val e = bt.getJSONObject(k)
                val have = ot.optJSONObject(k)
                if (have == null) ot.put(k, JSONObject(e.toString()))
                else { have.put("s", have.optInt("s") + e.optInt("s")); have.put("p", have.optInt("p") + e.optInt("p")) }
            }
        }
        val od = out.optJSONObject("days") ?: JSONObject().also { out.put("days", it) }
        b.optJSONObject("days")?.let { bd -> bd.keys().forEach { k -> od.put(k, od.optInt(k) + bd.optInt(k)) } }
        val bh = b.optJSONArray("hours")
        if (bh != null) {
            val oh = out.optJSONArray("hours") ?: JSONArray().also { arr -> repeat(24) { arr.put(0) }; out.put("hours", arr) }
            for (i in 0 until minOf(24, bh.length())) oh.put(i, oh.optInt(i) + bh.optInt(i))
        }
        return out
    }

    // ---- sharing with the other app ------------------------------------------------

    private fun meta(ctx: Context) = ctx.getSharedPreferences("twotone_listening_sync", Context.MODE_PRIVATE)
    private var lastSync = 0L

    /** What this app counted itself, every month, as one JSON object, for the other app. */
    fun exportOwn(ctx: Context): String {
        if (dirty) save()
        val months = JSONObject()
        dir(ctx).listFiles().orEmpty().filter { it.name.endsWith(".json") }.forEach { f ->
            try { months.put(f.name.removeSuffix(".json"), JSONObject(f.readText())) } catch (e: Exception) { }
        }
        return JSONObject().put("months", months).toString()
    }

    /** The other app's own counts have arrived: keep them as they are (replacing the last copy). */
    @Synchronized
    fun receivePartner(ctx: Context, json: String) {
        val months = try { JSONObject(json).optJSONObject("months") } catch (e: Exception) { null } ?: return
        months.keys().forEach { name ->
            val m = runCatching { YearMonth.parse(name) }.getOrNull() ?: return@forEach
            val o = months.optJSONObject(name) ?: return@forEach
            try {
                val f = partnerFile(ctx, m)
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(o.toString())
                tmp.renameTo(f)
            } catch (e: Exception) { }
        }
    }

    /**
     * Fetches the other app's listening, if it is installed. Call off the main thread.
     * [force] skips the short wait between two fetches.
     */
    fun sync(ctx: Context, force: Boolean = true) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSync < 30_000L) return
        lastSync = now
        val json = PlaylistSync.fetchListening(ctx)
        meta(ctx).edit().putBoolean("partner", json != null).apply()
        if (json != null) receivePartner(ctx, json)
    }

    /** Whether the other app was there at the last sync. Cheap: no call to the other app. */
    fun partnerPresent(ctx: Context): Boolean = meta(ctx).getBoolean("partner", false)

    fun partnerName(ctx: Context) = PlaylistSync.partnerName(ctx)

    // ---- reading it back -----------------------------------------------------------

    /** Months with any listening, newest first. */
    fun months(ctx: Context): List<YearMonth> {
        if (dirty) save()
        return (dir(ctx).listFiles()?.toList().orEmpty() + partnerDir(ctx).listFiles()?.toList().orEmpty())
            .mapNotNull { f -> f.name.removeSuffix(".json").takeIf { f.name.endsWith(".json") }?.let { runCatching { YearMonth.parse(it) }.getOrNull() } }
            .distinct()
            .sortedDescending()
    }

    class Item(val name: String, val detail: String, val seconds: Int, val plays: Int)

    class Summary(
        val title: String,
        val seconds: Int,
        val plays: Int,
        val songs: Int,
        val artists: List<Item>,
        val tracks: List<Item>,
        val albums: List<Item>,
        /** Seconds in the morning (6–12), afternoon (12–18), evening (18–24) and night (0–6). */
        val partsOfDay: List<Int>,
        val busiestDay: String?,
        val daysListened: Int,
        /** Artists heard for the first time in this period. */
        val newArtists: List<String>
    )

    private class Acc { var s = 0; var p = 0; var detail = "" }

    /** The summary for one month, a whole year (month = null, year given), or all time (both null). */
    fun summary(ctx: Context, month: YearMonth?, year: Int?): Summary {
        if (dirty) save()
        val all = months(ctx)
        val chosen = when {
            month != null -> listOf(month)
            year != null -> all.filter { it.year == year }
            else -> all
        }
        val earlier = all.filter { m -> chosen.isNotEmpty() && m < chosen.min() }
        val seenBefore = earlier.flatMap { m -> artistsIn(read(ctx, m)) }.toSet()

        val tracks = HashMap<String, Acc>(); val artists = HashMap<String, Acc>(); val albums = HashMap<String, Acc>()
        val hours = IntArray(24)
        val perDay = HashMap<LocalDate, Int>()
        var seconds = 0; var plays = 0
        for (m in chosen) {
            val d = read(ctx, m)
            d.optJSONObject("tracks")?.let { ts ->
                ts.keys().forEach { k ->
                    val e = ts.getJSONObject(k)
                    val s = e.optInt("s"); val p = e.optInt("p")
                    val title = e.optString("t"); val artist = e.optString("a"); val album = e.optString("al")
                    seconds += s; plays += p
                    tracks.getOrPut("$title\u0000$artist") { Acc().also { it.detail = artist } }.let { it.s += s; it.p += p }
                    artists.getOrPut(artist) { Acc() }.let { it.s += s; it.p += p }
                    albums.getOrPut("$album\u0000$artist") { Acc().also { it.detail = artist } }.let { it.s += s; it.p += p }
                }
            }
            d.optJSONArray("hours")?.let { h -> for (i in 0 until minOf(24, h.length())) hours[i] += h.optInt(i) }
            d.optJSONObject("days")?.let { ds -> ds.keys().forEach { k -> k.toIntOrNull()?.let { day -> runCatching { m.atDay(day) }.getOrNull()?.let { perDay[it] = (perDay[it] ?: 0) + ds.optInt(k) } } } }
        }
        fun top(map: HashMap<String, Acc>, n: Int = 10) = map.entries
            .sortedWith(compareByDescending<Map.Entry<String, Acc>> { it.value.p }.thenByDescending { it.value.s })
            .take(n).map { Item(it.key.substringBefore('\u0000'), it.value.detail, it.value.s, it.value.p) }
        val busiest = perDay.maxByOrNull { it.value }?.key
        val title = when {
            month != null -> month.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()).lowercase() + " ${month.year}"
            year != null -> "$year"
            else -> "all time"
        }
        return Summary(
            title = title, seconds = seconds, plays = plays, songs = tracks.size,
            artists = top(artists).let { list -> list.map { Item(it.name, "", it.seconds, it.plays) } },
            tracks = top(tracks), albums = top(albums),
            partsOfDay = listOf((6 until 12).sumOf { hours[it] }, (12 until 18).sumOf { hours[it] }, (18 until 24).sumOf { hours[it] }, (0 until 6).sumOf { hours[it] }),
            busiestDay = busiest?.let { it.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.getDefault())).lowercase() + " · " + duration(perDay[it] ?: 0) },
            daysListened = perDay.count { it.value > 0 },
            newArtists = if (earlier.isEmpty()) emptyList() else artists.keys.filter { it !in seenBefore }
                .sortedByDescending { artists[it]?.s ?: 0 }.take(10)
        )
    }

    private fun artistsIn(d: JSONObject): List<String> {
        val ts = d.optJSONObject("tracks") ?: return emptyList()
        return ts.keys().asSequence().map { ts.getJSONObject(it).optString("a") }.toList()
    }

    /** "38 h 12 min", "45 min". */
    fun duration(seconds: Int): String {
        val min = seconds / 60
        return if (min < 60) "$min min" else "${min / 60} h ${"%02d".format(min % 60)} min"
    }
}
