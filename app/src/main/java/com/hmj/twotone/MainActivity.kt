package com.hmj.twotone

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.hmj.twotone.music.MusicSettings
import com.hmj.twotone.ui.FontSlot
import com.hmj.twotone.ui.InkOnPaper
import com.hmj.twotone.ui.LocalFontFamily
import com.hmj.twotone.ui.LocalOwnStatusBar
import com.hmj.twotone.ui.LocalPalette
import com.hmj.twotone.ui.LocalPixelGrids
import com.hmj.twotone.ui.LocalResumeTick
import com.hmj.twotone.ui.LocalSmallFontFamily
import com.hmj.twotone.ui.LocalTextScale
import com.hmj.twotone.ui.LocalTextSizeStep
import com.hmj.twotone.ui.MusicFolderScreen
import com.hmj.twotone.ui.MusicScreen
import com.hmj.twotone.ui.MusicSettingsScreen
import com.hmj.twotone.ui.MusicStatsScreen
import com.hmj.twotone.ui.PixelGrids
import com.hmj.twotone.ui.TEXT_SIZES
import com.hmj.twotone.ui.isAssetFontPresent
import com.hmj.twotone.ui.pixelGrid
import com.hmj.twotone.ui.resolveFont
import kotlinx.coroutines.delay

private enum class Page { Music, Settings, Folder, Stats }

/**
 * The music player from the Two Tone launcher, as an app of its own.
 * It looks the same (black on white, UNSCII 16 / UNSCII 8, click wheel) and works
 * with any launcher. The launcher's other sections are not part of it.
 */
class MainActivity : ComponentActivity() {

    private val stack = mutableStateListOf(Page.Music)
    private val resumeTick = mutableIntStateOf(0)

    /** 0 = normal, 1 = full black frame, 2 = full white frame (clears E-ink ghosting). */
    private val refreshPhase = mutableIntStateOf(0)
    private var leftForAnotherApp = false

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Read before the first frame so the chosen scroll mode is already in place.
        MusicSettings.load(this)

        setContent {
            val ctx = this@MainActivity
            // Same look as the launcher's default: medium text, UNSCII 16 with UNSCII 8 for small text.
            val step = 1
            val largeChoice = if (isAssetFontPresent(ctx, "unscii16")) "unscii16" else "mono"
            val smallChoice = if (largeChoice == "unscii16" && isAssetFontPresent(ctx, "unscii8")) "unscii8" else largeChoice
            val font = remember(largeChoice) { resolveFont(ctx, largeChoice, FontSlot.LARGE) }
            val smallFont = remember(smallChoice) { resolveFont(ctx, smallChoice, FontSlot.LARGE) }

            CompositionLocalProvider(
                LocalPalette provides InkOnPaper,
                LocalTextScale provides TEXT_SIZES[step].second,
                LocalTextSizeStep provides step,
                LocalFontFamily provides font,
                LocalSmallFontFamily provides smallFont,
                LocalOwnStatusBar provides false,
                LocalPixelGrids provides PixelGrids(
                    large = pixelGrid(largeChoice, FontSlot.LARGE, false),
                    small = pixelGrid(smallChoice, FontSlot.LARGE, false)
                ),
                LocalResumeTick provides resumeTick.intValue,
                // No stretch / glow at the end of a list: nothing animates on E-ink.
                LocalOverscrollConfiguration provides null
            ) {
                Box(Modifier.fillMaxSize().background(InkOnPaper.paper)) {
                    // Clean refresh: how often follows the "clean refresh" setting.
                    Ghosting.everyTurns = when (MusicSettings.refreshMode) { 2 -> 10; 3 -> 5; else -> 0 }
                    // On the settings pages, back returns to the player. On the player itself the
                    // screen's own back handling walks up its menus and then closes the app.
                    BackHandler(enabled = stack.size > 1) { stack.removeAt(stack.lastIndex) }
                    when (stack.last()) {
                        Page.Music -> MusicScreen(
                            onBack = { finish() },
                            onSettings = { stack.add(Page.Settings) },
                            onStats = { stack.add(Page.Stats) }
                        )
                        Page.Stats -> MusicStatsScreen(onBack = { stack.removeAt(stack.lastIndex) })
                        Page.Settings -> MusicSettingsScreen(
                            onFolder = { stack.add(Page.Folder) },
                            onBack = { stack.removeAt(stack.lastIndex) }
                        )
                        Page.Folder -> MusicFolderScreen(onBack = { stack.removeAt(stack.lastIndex) })
                    }

                    // One black frame, one white frame, then the page again.
                    val ghostRequests = Ghosting.requests.intValue
                    LaunchedEffect(ghostRequests) { if (ghostRequests > 0) refreshPhase.intValue = 1 }
                    val phase = refreshPhase.intValue
                    if (phase != 0) {
                        Box(Modifier.fillMaxSize().background(if (phase == 1) InkOnPaper.ink else InkOnPaper.paper))
                    }
                    LaunchedEffect(phase) {
                        if (phase == 1) { delay(160); refreshPhase.intValue = 2 }
                        else if (phase == 2) { delay(160); refreshPhase.intValue = 0 }
                    }
                }
            }
        }
        handleIntent(intent)
    }

    /** The notification's "open" tap lands on the player. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_MUSIC) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
        }
    }

    override fun onStart() {
        super.onStart()
        Visible.on = true
    }

    override fun onStop() {
        Visible.on = false
        leftForAnotherApp = true
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        // Share with the Two Tone launcher, if it is installed: playlists (the newer set wins)
        // and what each app has counted of your listening.
        val appCtx = applicationContext
        Thread {
            com.hmj.twotone.music.Playlists.sync(appCtx)
            com.hmj.twotone.music.Listening.sync(appCtx, force = false)
        }.start()
        // Coming back from another app (or the screen being off): wipe the ghosting.
        if (leftForAnotherApp && MusicSettings.refreshMode >= 1) refreshPhase.intValue = 1
        leftForAnotherApp = false
    }

    companion object {
        const val ACTION_OPEN_MUSIC = "com.hmj.twotone.OPEN_MUSIC"
    }
}
