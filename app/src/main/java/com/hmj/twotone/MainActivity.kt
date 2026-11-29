package com.hmj.twotone

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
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
import com.hmj.twotone.ui.PixelGrids
import com.hmj.twotone.ui.TEXT_SIZES
import com.hmj.twotone.ui.isAssetFontPresent
import com.hmj.twotone.ui.pixelGrid
import com.hmj.twotone.ui.resolveFont

private enum class Page { Music, Settings, Folder }

/**
 * The music player from the Two Tone launcher, as an app of its own.
 * It looks the same (black on white, UNSCII 16 / UNSCII 8, click wheel) and works
 * with any launcher. The launcher's other sections are not part of it.
 */
class MainActivity : ComponentActivity() {

    private val stack = mutableStateListOf(Page.Music)
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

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
                LocalResumeTick provides resumeTick.intValue
            ) {
                Box(Modifier.fillMaxSize().background(InkOnPaper.paper)) {
                    // On the settings pages, back returns to the player. On the player itself the
                    // screen's own back handling walks up its menus and then closes the app.
                    BackHandler(enabled = stack.size > 1) { stack.removeAt(stack.lastIndex) }
                    when (stack.last()) {
                        Page.Music -> MusicScreen(
                            onBack = { finish() },
                            onSettings = { stack.add(Page.Settings) }
                        )
                        Page.Settings -> MusicSettingsScreen(
                            onFolder = { stack.add(Page.Folder) },
                            onBack = { stack.removeAt(stack.lastIndex) }
                        )
                        Page.Folder -> MusicFolderScreen(onBack = { stack.removeAt(stack.lastIndex) })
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
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    companion object {
        const val ACTION_OPEN_MUSIC = "com.hmj.twotone.OPEN_MUSIC"
    }
}
