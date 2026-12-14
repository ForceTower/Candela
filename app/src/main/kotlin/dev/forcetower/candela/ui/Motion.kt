package dev.forcetower.candela.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigationevent.NavigationEvent

/**
 * Screen-to-screen motion. Navigation 3 keeps the page being opened (or, going back, the page
 * being closed) on top; these specs slide it over the other page, which drifts a quarter of the
 * width and dims against the app background, like Android's own activity transitions.
 */
object Motion {
    private const val DURATION = 380

    /** Material 3 "emphasized" easing: quick start, long gentle settle. */
    private val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    private const val DIMMED = 0.45f

    /** Opening a page: it slides in from the right over the current one. */
    fun <T : Any> forward(): AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform = {
        slideInHorizontally(tween(DURATION, easing = Emphasized)) { it } togetherWith
            (
                slideOutHorizontally(tween(DURATION, easing = Emphasized)) { -it / 4 } +
                    fadeOut(tween(DURATION, easing = Emphasized), targetAlpha = DIMMED)
                )
    }

    /** Going back (button, or a back gesture that wasn't predictive): the reverse of [forward]. */
    fun <T : Any> back(): AnimatedContentTransitionScope<Scene<T>>.() -> ContentTransform = {
        (
            slideInHorizontally(tween(DURATION, easing = Emphasized)) { -it / 4 } +
                fadeIn(tween(DURATION, easing = Emphasized), initialAlpha = DIMMED)
            ) togetherWith
            slideOutHorizontally(tween(DURATION, easing = Emphasized)) { it }
    }

    /**
     * Predictive back: the page follows the finger (linear, so the gesture's progress is the page's
     * position), shrinking with rounded corners ([screenDecorator]) while the previous page comes
     * out from under it. Releasing finishes the same motion; cancelling plays it back.
     */
    fun <T : Any> predictiveBack(): AnimatedContentTransitionScope<Scene<T>>.(Int) -> ContentTransform = { edge ->
        // A swipe from the right edge moves the page to the left.
        val direction = if (edge == NavigationEvent.EDGE_RIGHT) -1 else 1
        (
            slideInHorizontally(tween(DURATION, easing = LinearEasing)) { -direction * it / 4 } +
                fadeIn(tween(DURATION, easing = LinearEasing), initialAlpha = DIMMED)
            ) togetherWith
            (
                slideOutHorizontally(tween(DURATION, easing = LinearEasing)) { direction * it } +
                    scaleOut(tween(DURATION, easing = LinearEasing), targetScale = 0.85f)
                )
    }

    /**
     * Gives every page its own opaque background (so two pages never show through each other
     * mid-transition) and rounds a page's corners as it leaves.
     */
    @Composable
    fun <T : Any> rememberScreenDecorator(): NavEntryDecorator<T> = remember {
        NavEntryDecorator { entry -> Screen { entry.Content() } }
    }

    @Composable
    private fun Screen(content: @Composable () -> Unit) {
        val transition = LocalNavAnimatedContentScope.current.transition
        val corner by transition.animateDp(
            transitionSpec = {
                if (targetState == EnterExitState.PostExit) {
                    // Round early, so the corners show as soon as a back gesture starts.
                    keyframes {
                        durationMillis = DURATION
                        28.dp at DURATION / 6
                    }
                } else {
                    tween(DURATION)
                }
            },
            label = "screen-corner",
        ) { state -> if (state == EnterExitState.PostExit) 28.dp else 0.dp }
        Box(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(corner))
                .background(MaterialTheme.colorScheme.background),
        ) {
            content()
        }
    }
}
