package com.wave.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedDockTest {
    @Test fun dockIsFixedWithAndWithoutTrack() {
        val withTrack = unifiedDockGeometry(hasTrack = true)
        assertEquals(UnifiedDockMiniHeight, withTrack.miniHeight)
        assertEquals(1.dp, withTrack.dividerHeight)
        assertEquals(UnifiedDockTabsHeight, withTrack.tabsHeight)
        assertEquals(0.dp, withTrack.gap)
        assertEquals(UnifiedDockMiniHeight + 1.dp + UnifiedDockTabsHeight, withTrack.totalHeight)
        assertEquals(28.dp, withTrack.radius)
        assertEquals(16.dp, withTrack.horizontalMargin)
        assertEquals(8.dp, withTrack.bottomMargin)
        assertEquals(520.dp, withTrack.maxWidth)

        val withoutTrack = unifiedDockGeometry(hasTrack = false)
        assertEquals(0.dp, withoutTrack.miniHeight)
        assertEquals(0.dp, withoutTrack.dividerHeight)
        assertEquals(UnifiedDockTabsHeight, withoutTrack.totalHeight)
        assertEquals(withTrack.tabsHeight, withoutTrack.tabsHeight)
    }

    @Test fun detailContextWinsOverNowPlayingButRootTabsGetSubtleTint() {
        val context = Tones(
            surface = Color(0xFFF2F5FA), container = Color(0xFFFCFDFF),
            ink = Color(0xFF121B2B), accent = Color(0xFF1D4EA8), onAccent = Color.White,
            surfaceHigh = Color(0xFFF0F4FB)
        )
        val music = Tones(
            surface = Color(0xFF170E0F), container = Color(0xFF211416),
            ink = Color(0xFFFBF2F2), accent = Color(0xFFFF8C8C), onAccent = Color(0xFF2D0A0C),
            surfaceHigh = Color(0xFF352125)
        )
        assertEquals(context.surfaceHigh, unifiedDockSurface(context, music, rootContext = false, hasTrack = true, dynamicColors = true))
        val rootTint = unifiedDockSurface(NeutralLight, music, rootContext = true, hasTrack = true, dynamicColors = true)
        assertEquals(androidx.compose.ui.graphics.lerp(NeutralLight.surfaceHigh, music.accent, .06f), rootTint)
        assertEquals(NeutralLight.surfaceHigh, unifiedDockSurface(NeutralLight, music, rootContext = true, hasTrack = false, dynamicColors = true))
        assertEquals(NeutralLight.surfaceHigh, unifiedDockSurface(NeutralLight, music, rootContext = true, hasTrack = true, dynamicColors = false))
    }

    @Test fun dockTabPigmentFollowsNowPlayingOnRootTabs() {
        val context = NeutralLight
        val music = Tones(
            surface = Color(0xFF101114), container = Color(0xFF17191E),
            ink = Color(0xFFF4F3F0), accent = Color(0xFF74A2FF), onAccent = Color(0xFF0B152B),
            accentSoft = Color(0xFF1E2E52), accentText = Color(0xFFB8CEFF)
        )
        assertEquals(music, unifiedDockNavigationContext(context, music, rootContext = true, hasTrack = true, dynamicColors = true))
        assertEquals(context, unifiedDockNavigationContext(context, music, rootContext = true, hasTrack = true, dynamicColors = false))
        assertEquals(context, unifiedDockNavigationContext(context, music, rootContext = false, hasTrack = true, dynamicColors = true))
        assertEquals(context, unifiedDockNavigationContext(context, music, rootContext = true, hasTrack = false, dynamicColors = true))
    }

    @Test fun failedStateUsesErrorRetryFace() {
        val music = NeutralLight
        val normal = unifiedDockPlayColors(failed = false, music = music, light = true)
        assertFalse(normal.retry)
        assertEquals(music.accent, normal.background)
        assertEquals(music.onAccent, normal.tint)

        val failedLight = unifiedDockPlayColors(failed = true, music = music, light = true)
        assertTrue(failedLight.retry)
        assertEquals(Color(0xFFFDECEB), failedLight.background)
        assertEquals(Color(0xFFB3261E), failedLight.tint)
        val failedDark = unifiedDockPlayColors(failed = true, music = NeutralDark, light = false)
        assertEquals(Color(0xFF411B1B), failedDark.background)
        assertEquals(Color(0xFFF2B8B5), failedDark.tint)
    }

    @Test fun mainFooterUsesFixedUnifiedDockAndNeverCollapsesOnScroll() {
        val main = File("src/main/java/com/wave/music/MainActivity.kt").readText()
        assertTrue(main.contains("UnifiedBottomDock("))
        assertFalse("main footer must not wire the bubble morph", main.contains("MiniPlayerMorph("))
        assertFalse("scroll collapse state must be gone", main.contains("MiniScrollState"))
        assertFalse("main footer must not install a collapse scroll connection", main.contains("miniScrollConnection"))
        assertTrue(main.contains("val navigationWidthPx = remember { mutableIntStateOf(0) }"))
        assertTrue(main.contains("onSizeChanged { navigationWidthPx.intValue = it.width }"))
        assertTrue(main.contains("navigationWidthPx = navWidthPx"))
        assertTrue(main.contains("navigationWidthPx.intValue.takeIf { it > 0 }"))
        assertTrue(main.contains("miniNavigationShift("))
        assertTrue(main.contains("Beside navigation keeps the slot constant"))
        val layout = File("src/main/java/com/wave/music/MiniMorph.kt").readText()
        assertTrue("legacy morph helpers stay compiled for their tests", layout.contains("fun MiniPlayerMorph("))
        val collapse = File("src/main/java/com/wave/music/MiniCollapse.kt").readText()
        assertTrue(collapse.contains("fun miniScrollStep("))
    }

    @Test fun miniPlayerKeepsTapSwipeBoundsAndErrorCopy() {
        val player = File("src/main/java/com/wave/music/NowPlaying.kt").readText()
        assertTrue(player.contains("detectHorizontalDragGestures"))
        assertTrue(player.contains("onClickLabel = stringResource(R.string.open_player), onClick = expand"))
        assertTrue(player.contains("panelBounds(it.boundsInRoot())"))
        assertTrue(player.contains("coverBounds(it.boundsInRoot())"))
        assertTrue(player.contains("titleBounds(it.boundsInRoot())"))
        assertTrue(player.contains("primaryBounds(it.boundsInRoot())"))
        assertTrue(player.contains("R.string.dock_tap_retry"))
        assertTrue(player.contains("Icons.Default.Refresh"))
    }
}
