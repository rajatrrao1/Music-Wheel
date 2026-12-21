package com.hmj.twotone.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.hmj.twotone.music.Music
import com.hmj.twotone.music.MusicSettings
import com.hmj.twotone.music.Repeat
import com.hmj.twotone.music.ScrollMode
import com.hmj.twotone.music.WheelSensitivity
import com.hmj.twotone.music.WheelSize

/** One row of the settings: a switch ("[x]"), a choice that cycles ("[value]"), a page that opens ("▸") or an action. */
private class MusicSetting(val label: String, val trailing: String, val action: () -> Unit)

/** A row, or the heading of a group of rows. */
private sealed interface SettingsItem {
    class Heading(val title: String) : SettingsItem
    class Row(val setting: MusicSetting) : SettingsItem
}

/** Playback, wheel, screen and library settings, in groups. */
@Composable
fun MusicSettingsScreen(onFolder: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    LaunchedEffect(Unit) { MusicSettings.load(ctx) }
    // A switch looks the same everywhere: "[x]" is on, "[ ]" is off.
    fun box(b: Boolean) = if (b) "[x]" else "[ ]"
    var vibrationReport by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val sleepSteps = listOf(0, 15, 30, 45, 60, 90)
    val sleepNow = if (Music.sleepAt > System.currentTimeMillis())
        "${((Music.sleepAt - System.currentTimeMillis()) / 60_000L) + 1} min" else "off"

    val items: List<SettingsItem> = listOf(
        SettingsItem.Heading("playback"),
        SettingsItem.Row(MusicSetting("shuffle", box(MusicSettings.shuffle)) { Music.setShuffle(ctx, !MusicSettings.shuffle) }),
        SettingsItem.Row(MusicSetting("repeat", MusicSettings.repeat.label) { Music.cycleRepeat(ctx) }),
        SettingsItem.Row(MusicSetting("gapless", box(MusicSettings.gapless)) {
            MusicSettings.setGapless(ctx, !MusicSettings.gapless)
            Music.prepareNext(ctx)
        }),
        SettingsItem.Row(MusicSetting("sleep timer", sleepNow) {
            // Step through off → 15 → 30 → 45 → 60 → 90 → off
            val current = if (Music.sleepAt > System.currentTimeMillis())
                sleepSteps.firstOrNull { it * 60_000L >= Music.sleepAt - System.currentTimeMillis() } ?: 90 else 0
            val next = sleepSteps[(sleepSteps.indexOf(current) + 1) % sleepSteps.size]
            Music.setSleepTimer(next)
        }),

        SettingsItem.Heading("wheel"),
        // touchwheel → touch → both → touchwheel
        SettingsItem.Row(MusicSetting("scroll with", MusicSettings.scrollMode.label) {
            val all = ScrollMode.entries
            MusicSettings.setScrollMode(ctx, all[(all.indexOf(MusicSettings.scrollMode) + 1) % all.size])
        }),
        SettingsItem.Row(MusicSetting("wheel size", MusicSettings.wheelSize.label) {
            val all = WheelSize.entries
            MusicSettings.setWheelSize(ctx, all[(all.indexOf(MusicSettings.wheelSize) + 1) % all.size])
            MusicSettings.tick(view)
        }),
        // low (10 steps to a turn) → normal (16) → high (24) → very high (32)
        SettingsItem.Row(MusicSetting("wheel sensitivity", MusicSettings.wheelSensitivity.label) {
            val all = WheelSensitivity.entries
            MusicSettings.setWheelSensitivity(ctx, all[(all.indexOf(MusicSettings.wheelSensitivity) + 1) % all.size])
            MusicSettings.tick(view)
        }),
        SettingsItem.Row(MusicSetting("click sound", box(MusicSettings.clickSound)) {
            MusicSettings.setClickSound(ctx, !MusicSettings.clickSound); MusicSettings.tick(view)
        }),
        SettingsItem.Row(MusicSetting("vibrate on click", box(MusicSettings.haptics)) {
            MusicSettings.setHaptics(ctx, !MusicSettings.haptics); MusicSettings.tick(view)
        }),
        SettingsItem.Row(MusicSetting("test vibration", "") { vibrationReport = MusicSettings.testVibration(ctx) }),

        SettingsItem.Heading("screen"),
        // off → after other apps → also every 10 page turns → also every 5
        SettingsItem.Row(MusicSetting("clean refresh", MusicSettings.refreshLabels[MusicSettings.refreshMode]) {
            MusicSettings.setRefreshMode(ctx, (MusicSettings.refreshMode + 1) % MusicSettings.refreshLabels.size)
        }),

        SettingsItem.Heading("library"),
        SettingsItem.Row(MusicSetting("music folder", (MusicSettings.folder?.trimEnd('/')?.substringAfterLast('/')?.lowercase() ?: "all") + " ▸", onFolder)),
        SettingsItem.Row(MusicSetting("update the library", if (Music.scanning) "looking…" else Music.lastScan.ifEmpty { "${Music.tracks.size} songs" }) {
            if (!Music.scanning) Thread { Music.updateLibrary(ctx) }.start()
        })
    )
    PageColumn {
        PageHeader("music settings", onBack)
        vibrationReport?.let { Hint(it) }
        PagedList(items, Modifier.weight(1f)) { item ->
            when (item) {
                is SettingsItem.Heading -> SectionBar(item.title)
                is SettingsItem.Row -> ListRow(item.setting.label, trailing = item.setting.trailing.let { if (it.startsWith("[")) it else bracket(it) }, onPress = item.setting.action)
            }
        }
        FooterLine("tap a row to change it · [x] is on")
    }
}

/** Choose the folder music comes from: every folder that holds songs, with counts. */
@Composable
fun MusicFolderScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { MusicSettings.load(ctx); Music.load(ctx) }
    // Each folder, plus every folder above it, so "Music/" covers "Music/Geese/".
    val counts = Music.tracks.flatMap { t ->
        val parts = t.folder.trimEnd('/').split('/').filter { it.isNotBlank() }
        (1..parts.size).map { n -> parts.take(n).joinToString("/") + "/" }
    }.groupingBy { it }.eachCount().toSortedMap(String.CASE_INSENSITIVE_ORDER)
    val choices: List<String?> = listOf<String?>(null) + counts.keys

    PageColumn {
        PageHeader("music folder", onBack)
        PagedList(choices, Modifier.weight(1f)) { f ->
            if (f == null) {
                ListRow("all music", trailing = if (MusicSettings.folder == null) "• ${Music.tracks.size}" else "${Music.tracks.size}") {
                    MusicSettings.setFolder(ctx, null); onBack()
                }
            } else {
                val depth = f.count { it == '/' } - 1
                ListRow(
                    "  ".repeat(depth) + f.trimEnd('/').substringAfterLast('/').lowercase(),
                    trailing = (if (MusicSettings.folder == f) "• " else "") + "${counts[f]}"
                ) { MusicSettings.setFolder(ctx, f); onBack() }
            }
        }
        FooterLine("only songs in the chosen folder are shown")
    }
}
