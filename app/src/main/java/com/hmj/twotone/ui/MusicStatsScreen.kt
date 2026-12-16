package com.hmj.twotone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hmj.twotone.music.Listening
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.YearMonth

/** A period to look at: one month, one year, or all time. */
private class Period(val month: YearMonth?, val year: Int?)

/**
 * Your listening, like Spotify's yearly summary but for any month: how long, top artists,
 * songs and albums, when in the day, the busiest day and artists new to you. All counted on
 * this phone from what Music Wheel and Two Tone play: with both installed they share one
 * history (see [Listening.sync]).
 */
@Composable
fun MusicStatsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    // Ask the other app for its listening first (if it is installed), then list the months.
    val loaded by produceState<List<Period>?>(null) {
        value = withContext(Dispatchers.IO) {
            Listening.sync(ctx)
            val months = Listening.months(ctx)
            months.map { Period(it, null) } + months.map { it.year }.distinct().map { Period(null, it) } +
                (if (months.isNotEmpty()) listOf(Period(null, null)) else emptyList())
        }
    }
    var at by remember { mutableIntStateOf(0) }
    PageColumn {
        PageHeader("listening", onBack)
        val periods = loaded
        if (periods == null) { Hint("Counting."); return@PageColumn }
        if (periods.isEmpty()) {
            Hint("Nothing yet. Music Wheel counts what you play from now on: a song counts once you've listened to 30 seconds of it. Come back after some music.")
            return@PageColumn
        }
        val period = periods[at.coerceIn(0, periods.lastIndex)]
        val s by produceState<Listening.Summary?>(null, at) {
            value = withContext(Dispatchers.IO) { Listening.summary(ctx, period.month, period.year) }
        }
        // ◂ december 2026 ▸ : tap either side to move between months, years and all time
        Row(Modifier.fillMaxWidth().height(rowHeight(20f))) {
            Box(Modifier.weight(1f).fillMaxHeight().press { if (at < periods.lastIndex) at++ }.padding(start = 14.dp), contentAlignment = Alignment.CenterStart) {
                BasicText(if (at < periods.lastIndex) "◂" else " ", style = textStyle(20f, bold = true))
            }
            Box(Modifier.weight(4f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                OneLine(s?.title ?: "…", textStyle(20f, bold = true))
            }
            Box(Modifier.weight(1f).fillMaxHeight().press { if (at > 0) at-- }.padding(end = 14.dp), contentAlignment = Alignment.CenterEnd) {
                BasicText(if (at > 0) "▸" else " ", style = textStyle(20f, bold = true))
            }
        }
        SolidRule()
        val sum = s
        if (sum == null) { Hint("Counting."); return@PageColumn }
        val rows = buildList<@Composable () -> Unit> {
            add { TextRow(Listening.duration(sum.seconds), bold = true, size = 28f) }
            add { TextRow("${sum.plays} plays · ${sum.songs} songs · ${sum.daysListened} days", size = 16f) }
            if (sum.artists.isNotEmpty()) {
                add { SectionBar("top artists") }
                val max = sum.artists.first().seconds.coerceAtLeast(1)
                sum.artists.forEachIndexed { i, a -> add { RankRow(i + 1, a.name, "", a.seconds.toFloat() / max, Listening.duration(a.seconds)) } }
            }
            if (sum.tracks.isNotEmpty()) {
                add { SectionBar("top songs") }
                val max = sum.tracks.first().plays.coerceAtLeast(1)
                sum.tracks.forEachIndexed { i, t -> add { RankRow(i + 1, t.name, t.detail, t.plays.toFloat() / max, "${t.plays}×") } }
            }
            if (sum.albums.isNotEmpty()) {
                add { SectionBar("top albums") }
                val max = sum.albums.first().seconds.coerceAtLeast(1)
                sum.albums.forEachIndexed { i, a -> add { RankRow(i + 1, a.name, a.detail, a.seconds.toFloat() / max, Listening.duration(a.seconds)) } }
            }
            add { SectionBar("when you listen") }
            val parts = listOf("morning", "afternoon", "evening", "night")
            val most = sum.partsOfDay.maxOrNull()?.coerceAtLeast(1) ?: 1
            parts.forEachIndexed { i, name -> add { RankRow(0, name, "", sum.partsOfDay[i].toFloat() / most, Listening.duration(sum.partsOfDay[i])) } }
            sum.busiestDay?.let { b -> add { SectionBar("busiest day") }; add { TextRow(b, size = 16f) } }
            if (sum.newArtists.isNotEmpty()) {
                add { SectionBar("new to you") }
                sum.newArtists.forEach { n -> add { ListRow(n.lowercase(), trailing = "", size = 18f) { } } }
            }
        }
        PagedList(rows, Modifier.weight(1f), resetKey = at, rowSize = 24f) { it() }
        FooterLine(if (Listening.partnerPresent(ctx)) "shared with ${Listening.partnerName(ctx)} · a play is 30 seconds or more" else "counted on this phone · a play is 30 seconds or more")
    }
}

/** One line of text that ends in "…" instead of wrapping. */
@Composable
private fun OneLine(text: String, style: androidx.compose.ui.text.TextStyle) {
    BasicText(text, style = style, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

/** "1  geese                       3 h 05 min" with a bar underneath for how much. */
@Composable
private fun RankRow(rank: Int, name: String, detail: String, frac: Float, trailing: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().height(rowHeight(24f)).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (rank > 0) {
            BasicText("$rank", Modifier.width(30.dp), style = textStyle(18f, bold = true, fixed = true), maxLines = 1)
        }
        Column(Modifier.weight(1f)) {
            OneLine(name.lowercase(), textStyle(18f, bold = rank in 1..3))
            if (detail.isNotEmpty()) OneLine(detail.lowercase(), textStyle(13f))
            Spacer(Modifier.height(3.dp))
            Box(Modifier.fillMaxWidth(frac.coerceIn(0.02f, 1f)).height(4.dp).background(p.ink))
        }
        Spacer(Modifier.width(10.dp))
        BasicText(trailing, style = textStyle(14f), maxLines = 1, softWrap = false)
    }
}
