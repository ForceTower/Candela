package dev.forcetower.candela.ui.components

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A top app bar the content scrolls underneath: instead of a solid container it fades from the
 * background colour (behind the status bar and title) to transparent at its bottom edge, so lists
 * run to the very top of the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FadingTopAppBar(
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    val background = MaterialTheme.colorScheme.background
    TopAppBar(
        title = title,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        // Clear of the display cutout in landscape, not only the status bar.
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
        modifier = Modifier.background(
            Brush.verticalGradient(
                0f to background.copy(alpha = 0.97f),
                0.7f to background.copy(alpha = 0.88f),
                1f to background.copy(alpha = 0f),
            ),
        ),
    )
}

/**
 * Padding for a list that fills the screen behind the bars: the Scaffold's [padding] (top bar,
 * status and navigation bars) becomes content padding, so items scroll under the bars and the
 * first / last ones still rest clear of them. [bottom] is extra space after the last item.
 */
@Composable
fun listPadding(padding: PaddingValues, horizontal: Dp = 0.dp, top: Dp = 0.dp, bottom: Dp = 24.dp): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = padding.calculateStartPadding(direction) + horizontal,
        end = padding.calculateEndPadding(direction) + horizontal,
        top = padding.calculateTopPadding() + top,
        bottom = padding.calculateBottomPadding() + bottom,
    )
}

/**
 * The left / right insets content must stay clear of: the display cutout and a side navigation
 * bar in landscape. Backgrounds and artwork can run under them; text and buttons can't.
 */
@Composable
fun safeHorizontalInsets(): PaddingValues = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).asPaddingValues()

/** Pads by [safeHorizontalInsets]. */
fun Modifier.safeHorizontalPadding(): Modifier = composed { windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)) }

/** Row content padding: [horizontal] plus the safe insets, so a carousel scrolls edge to edge but rests clear of the cutout. */
@Composable
fun rowPadding(horizontal: Dp = 16.dp, vertical: Dp = 0.dp): PaddingValues {
    val safe = safeHorizontalInsets()
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = safe.calculateStartPadding(direction) + horizontal,
        end = safe.calculateEndPadding(direction) + horizontal,
        top = vertical,
        bottom = vertical,
    )
}

/**
 * Over a full-bleed page (artwork under the status bar): a fade behind the status bar, so its
 * icons stay readable over whatever scrolls under them, and a back button that stays put while
 * the page scrolls (clear of the status bar and a landscape cutout).
 */
@Composable
fun BoxScope.PageChrome(onBack: () -> Unit) {
    val background = MaterialTheme.colorScheme.background
    Box(
        Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(background.copy(alpha = 0.8f), background.copy(alpha = 0f))))
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
            .height(24.dp),
    )
    FilledTonalIconButton(
        onClick = onBack,
        modifier = Modifier
            .align(Alignment.TopStart)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
            .padding(8.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
    }
}

/**
 * Height of a page's header artwork: 16:10 of the width, but at most 45% of the screen's height,
 * so in landscape the title and play button are on screen without scrolling.
 */
@Composable
fun heroHeight(): Dp {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return with(density) { minOf(window.width / 1.6f, window.height * 0.45f).toDp() }
}
