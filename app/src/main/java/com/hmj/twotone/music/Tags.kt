package com.hmj.twotone.music

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Reads the song details (title, artist, album, track number, length) straight from FLAC,
 * WAV and AIFF files. Android's own scanner often skips these for WAV (it ignores the
 * LIST/INFO and id3 chunks) and sometimes for FLAC, leaving "unknown artist" and the file
 * name as the title. What is read is remembered per file, so each file is only read once
 * (or again after it changes).
 */
object Tags {
    data class Info(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val albumArtist: String? = null,
        val trackNo: Int = 0,
        val durationMs: Long = 0
    )

    private var cache: JSONObject? = null
    private var dirty = false

    fun wants(name: String, mime: String?): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in setOf("flac", "wav", "wave", "aif", "aiff", "aifc")) return true
        val m = mime.orEmpty().lowercase()
        return "flac" in m || "wav" in m || "wave" in m || "aiff" in m
    }

    /** The details for one file; [key] changes when the file does (id + date modified). */
    fun read(ctx: Context, uri: Uri, key: String): Info? {
        val c = cache ?: load(ctx).also { cache = it }
        c.optJSONObject(key)?.let { return fromJson(it) }
        val info = try {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).channel.use { ch -> parse(ch) }
            }
        } catch (e: Exception) { null } ?: Info()
        c.put(key, toJson(info)); dirty = true
        return info
    }

    /** Writes what was read to disk; call after a library scan. */
    fun flush(ctx: Context) {
        val c = cache ?: return
        if (!dirty) return
        try { File(ctx.filesDir, "tags.json").writeText(c.toString()); dirty = false } catch (e: Exception) { }
    }

    private fun load(ctx: Context): JSONObject =
        try { JSONObject(File(ctx.filesDir, "tags.json").readText()) } catch (e: Exception) { JSONObject() }

    private fun toJson(i: Info) = JSONObject().apply {
        i.title?.let { put("t", it) }; i.artist?.let { put("a", it) }; i.album?.let { put("al", it) }
        i.albumArtist?.let { put("aa", it) }; put("n", i.trackNo); put("d", i.durationMs)
    }

    private fun fromJson(o: JSONObject) = Info(
        o.optString("t").ifEmpty { null }, o.optString("a").ifEmpty { null }, o.optString("al").ifEmpty { null },
        o.optString("aa").ifEmpty { null }, o.optInt("n"), o.optLong("d")
    )

    // ---- parsing ----

    private fun parse(ch: FileChannel): Info? {
        val head = readAt(ch, 0, 12) ?: return null
        val magic = String(head, 0, 4, Charsets.ISO_8859_1)
        return when {
            magic == "fLaC" -> parseFlac(ch, 4)
            magic.startsWith("ID3") -> {
                // FLAC with an ID3 tag stuck in front of it
                val size = synchsafe(readAt(ch, 6, 4) ?: return null)
                val at = 10L + size
                val m = readAt(ch, at, 4)?.let { String(it, Charsets.ISO_8859_1) }
                val id3 = parseId3(readAt(ch, 0, (10 + size).coerceAtMost(4 shl 20)) ?: ByteArray(0))
                if (m == "fLaC") merge(parseFlac(ch, at + 4), id3) else id3
            }
            magic == "RIFF" && String(head, 8, 4, Charsets.ISO_8859_1).let { it == "WAVE" } -> parseWav(ch)
            magic == "FORM" && String(head, 8, 4, Charsets.ISO_8859_1).let { it == "AIFF" || it == "AIFC" } -> parseAiff(ch)
            else -> null
        }
    }

    private fun merge(a: Info?, b: Info?): Info? {
        if (a == null) return b
        if (b == null) return a
        return Info(a.title ?: b.title, a.artist ?: b.artist, a.album ?: b.album, a.albumArtist ?: b.albumArtist,
            if (a.trackNo > 0) a.trackNo else b.trackNo, if (a.durationMs > 0) a.durationMs else b.durationMs)
    }

    /** FLAC: STREAMINFO gives the length, the VORBIS_COMMENT block the tags. */
    private fun parseFlac(ch: FileChannel, start: Long): Info? {
        var pos = start
        var duration = 0L
        var tags: Map<String, String> = emptyMap()
        repeat(64) {
            val h = readAt(ch, pos, 4) ?: return@repeat
            val last = h[0].toInt() and 0x80 != 0
            val type = h[0].toInt() and 0x7f
            val len = ((h[1].toInt() and 0xff) shl 16) or ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
            if (type == 0 && len >= 18) {
                val b = readAt(ch, pos + 4, 18)
                if (b != null) {
                    val rate = ((b[10].toInt() and 0xff) shl 12) or ((b[11].toInt() and 0xff) shl 4) or ((b[12].toInt() and 0xf0) shr 4)
                    var samples = (b[13].toLong() and 0x0f)
                    for (i in 14..17) samples = (samples shl 8) or (b[i].toLong() and 0xff)
                    if (rate > 0) duration = samples * 1000 / rate
                }
            } else if (type == 4 && len in 1..(8 shl 20)) {
                readAt(ch, pos + 4, len)?.let { tags = vorbis(it) }
            }
            pos += 4 + len
            if (last) return fromMap(tags, duration)
        }
        return fromMap(tags, duration)
    }

    private fun vorbis(b: ByteArray): Map<String, String> {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val out = HashMap<String, String>()
        try {
            val vendor = bb.int; bb.position(bb.position() + vendor)
            val n = bb.int
            repeat(n.coerceAtMost(500)) {
                val l = bb.int
                if (l < 0 || l > bb.remaining()) return out
                val s = String(b, bb.position(), l, Charsets.UTF_8); bb.position(bb.position() + l)
                val eq = s.indexOf('=')
                if (eq > 0) out.putIfAbsent(s.substring(0, eq).uppercase(), s.substring(eq + 1).trim())
            }
        } catch (e: Exception) { }
        return out
    }

    private fun fromMap(t: Map<String, String>, duration: Long) = Info(
        title = t["TITLE"].nn(), artist = t["ARTIST"].nn() ?: t["ALBUMARTIST"].nn() ?: t["ALBUM ARTIST"].nn(),
        album = t["ALBUM"].nn(), albumArtist = t["ALBUMARTIST"].nn() ?: t["ALBUM ARTIST"].nn(),
        trackNo = t["TRACKNUMBER"]?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0, durationMs = duration
    )

    /** WAV: walk the RIFF chunks for fmt (length), LIST/INFO and an id3 chunk. */
    private fun parseWav(ch: FileChannel): Info? {
        var pos = 12L
        var byteRate = 0L
        var dataSize = 0L
        var info: Info? = null
        var id3: Info? = null
        val size = ch.size()
        repeat(200) {
            if (pos + 8 > size) return@repeat
            val h = readAt(ch, pos, 8) ?: return@repeat
            val id = String(h, 0, 4, Charsets.ISO_8859_1)
            val len = ByteBuffer.wrap(h, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            when {
                id == "fmt " && len >= 16 -> readAt(ch, pos + 8, 16)?.let {
                    byteRate = ByteBuffer.wrap(it, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                }
                id == "data" -> dataSize = len.coerceAtMost(size - pos - 8)
                id == "LIST" && len in 4..(4 shl 20) -> readAt(ch, pos + 8, len.toInt())?.let { b ->
                    if (String(b, 0, 4, Charsets.ISO_8859_1) == "INFO") info = riffInfo(b)
                }
                (id == "id3 " || id == "ID3 ") && len in 10..(8 shl 20) -> readAt(ch, pos + 8, len.toInt())?.let { id3 = parseId3(it) }
            }
            pos += 8 + len + (len and 1)
        }
        val d = if (byteRate > 0) dataSize * 1000 / byteRate else 0
        return merge(id3, info)?.let { if (it.durationMs == 0L) it.copy(durationMs = d) else it } ?: Info(durationMs = d)
    }

    private fun riffInfo(b: ByteArray): Info {
        var p = 4
        val t = HashMap<String, String>()
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.ISO_8859_1)
            val len = ByteBuffer.wrap(b, p + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (len < 0 || p + 8 + len > b.size) break
            var s = String(b, p + 8, len, Charsets.UTF_8).trimEnd('\u0000').trim()
            if (s.contains('�')) s = String(b, p + 8, len, Charsets.ISO_8859_1).trimEnd('\u0000').trim()
            t[id] = s
            p += 8 + len + (len and 1)
        }
        return Info(
            title = t["INAM"].nn(), artist = t["IART"].nn(), album = t["IPRD"].nn(),
            trackNo = (t["ITRK"] ?: t["IPRT"])?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
        )
    }

    /** AIFF: big-endian chunks; tags live in an "ID3 " chunk, names in NAME/AUTH. */
    private fun parseAiff(ch: FileChannel): Info? {
        var pos = 12L
        var id3: Info? = null
        var name: String? = null
        var auth: String? = null
        var duration = 0L
        val size = ch.size()
        repeat(200) {
            if (pos + 8 > size) return@repeat
            val h = readAt(ch, pos, 8) ?: return@repeat
            val id = String(h, 0, 4, Charsets.ISO_8859_1)
            val len = ByteBuffer.wrap(h, 4, 4).int.toLong() and 0xffffffffL
            when {
                id == "COMM" && len >= 18 -> readAt(ch, pos + 8, 18)?.let { b ->
                    val frames = ByteBuffer.wrap(b, 2, 4).int.toLong() and 0xffffffffL
                    val rate = extended(b, 8)
                    if (rate > 0) duration = (frames * 1000 / rate).toLong()
                }
                (id == "ID3 " || id == "id3 ") && len in 10..(8 shl 20) -> readAt(ch, pos + 8, len.toInt())?.let { id3 = parseId3(it) }
                id == "NAME" && len < 1024 -> name = readAt(ch, pos + 8, len.toInt())?.let { String(it, Charsets.ISO_8859_1).trim() }
                id == "AUTH" && len < 1024 -> auth = readAt(ch, pos + 8, len.toInt())?.let { String(it, Charsets.ISO_8859_1).trim() }
            }
            pos += 8 + len + (len and 1)
        }
        return merge(id3, Info(title = name.nn(), artist = auth.nn()))?.let { if (it.durationMs == 0L) it.copy(durationMs = duration) else it }
    }

    /** 80-bit IEEE extended (AIFF sample rate). */
    private fun extended(b: ByteArray, at: Int): Double {
        val exp = (((b[at].toInt() and 0x7f) shl 8) or (b[at + 1].toInt() and 0xff)) - 16383 - 63
        var mant = 0L
        for (i in 0..7) mant = (mant shl 8) or (b[at + 2 + i].toLong() and 0xff)
        return (mant ushr 1).toDouble() * 2.0 * Math.pow(2.0, exp.toDouble())
    }

    /** ID3v2.2–2.4 text frames: title, artist, album, album artist, track. */
    private fun parseId3(b: ByteArray): Info? {
        if (b.size < 10 || b[0] != 'I'.code.toByte() || b[1] != 'D'.code.toByte() || b[2] != '3'.code.toByte()) return null
        val ver = b[3].toInt()
        val flags = b[5].toInt()
        val end = (10 + synchsafe(b.copyOfRange(6, 10))).coerceAtMost(b.size)
        var p = 10
        if (flags and 0x40 != 0 && ver >= 3) {
            p += if (ver == 4) synchsafe(b.copyOfRange(10, 14)) else 4 + ByteBuffer.wrap(b, 10, 4).int
        }
        val t = HashMap<String, String>()
        val idLen = if (ver == 2) 3 else 4
        val hLen = if (ver == 2) 6 else 10
        while (p + hLen <= end) {
            val id = String(b, p, idLen, Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break
            val len = when (ver) {
                2 -> ((b[p + 3].toInt() and 0xff) shl 16) or ((b[p + 4].toInt() and 0xff) shl 8) or (b[p + 5].toInt() and 0xff)
                4 -> synchsafe(b.copyOfRange(p + 4, p + 8))
                else -> ByteBuffer.wrap(b, p + 4, 4).int
            }
            if (len <= 0 || p + hLen + len > end) break
            if (id[0] == 'T') t[id] = id3Text(b, p + hLen, len)
            p += hLen + len
        }
        fun g(a: String, b2: String) = (t[a] ?: t[b2]).nn()
        return Info(
            title = g("TIT2", "TT2"), artist = g("TPE1", "TP1"), album = g("TALB", "TAL"), albumArtist = g("TPE2", "TP2"),
            trackNo = g("TRCK", "TRK")?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
        )
    }

    private fun id3Text(b: ByteArray, at: Int, len: Int): String {
        if (len < 1) return ""
        val cs = when (b[at].toInt()) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(b, at + 1, len - 1, cs).trimEnd('\u0000').substringBefore('\u0000').trim()
    }

    private fun synchsafe(b: ByteArray) =
        ((b[0].toInt() and 0x7f) shl 21) or ((b[1].toInt() and 0x7f) shl 14) or ((b[2].toInt() and 0x7f) shl 7) or (b[3].toInt() and 0x7f)

    private fun readAt(ch: FileChannel, at: Long, n: Int): ByteArray? {
        if (n <= 0 || at < 0) return null
        val buf = ByteBuffer.allocate(n)
        var p = at
        while (buf.hasRemaining()) {
            val r = ch.read(buf, p)
            if (r <= 0) break
            p += r
        }
        return if (buf.position() == n) buf.array() else null
    }

    private fun String?.nn(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
