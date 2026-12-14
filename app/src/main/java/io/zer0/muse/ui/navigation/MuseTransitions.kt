package io.zer0.muse.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import kotlin.math.roundToInt

/** 同一目的地的快速重复打开只占一个返回栈条目。 */
fun <T : Any> NavHostController.navigateSingleTop(route: T) {
    navigate(route) {
        launchSingleTop = true
    }
}

/** 根页面的返回交给宿主处理。 */
fun NavHostController.popBackStackSafe(): Boolean = if (previousBackStackEntry != null) {
    popBackStack()
} else {
    false
}

@Composable
internal fun MuseNavHost(
    navController: NavHostController,
    startDestination: HomeRoute,
    modifier: Modifier,
    builder: NavGraphBuilder.() -> Unit,
) {
    val direction = LocalLayoutDirection.current
    // 普通返回与预测返回共用同一对位移，取消手势由导航宿主还原。
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = { MuseTransitions.horizontalPushEnter(direction) },
        exitTransition = { MuseTransitions.horizontalPushExit(direction) },
        popEnterTransition = { MuseTransitions.horizontalPopEnter(direction) },
        popExitTransition = { MuseTransitions.horizontalPushPopExit(direction) },
        builder = builder,
    )
}

internal fun pageOffset(width: Int, direction: LayoutDirection, foreground: Boolean): Int {
    val fraction = if (foreground) MuseAnimation.SLIDE_FRACTION_NAV_PAGE else -MuseAnimation.SLIDE_FRACTION_NAV_UNDER
    val ltrOffset = (width * fraction).roundToInt()
    return if (direction == LayoutDirection.Ltr) ltrOffset else -ltrOffset
}

object MuseTransitions {
    private fun navSpec() = MuseMotion.tweenSpec<IntOffset>(
        durationMillis = MuseAnimation.NAV_HORIZONTAL_MS,
        easing = MuseAnimation.EaseOutCubic,
    )

    fun horizontalPushEnter(): EnterTransition = horizontalPushEnter(LayoutDirection.Ltr)

    internal fun horizontalPushEnter(direction: LayoutDirection): EnterTransition = horizontalEnter(direction, foreground = true)

    fun horizontalPushExit(): ExitTransition = horizontalPushExit(LayoutDirection.Ltr)

    internal fun horizontalPushExit(direction: LayoutDirection): ExitTransition = horizontalExit(direction, foreground = false)

    fun horizontalPopEnter(): EnterTransition = horizontalPopEnter(LayoutDirection.Ltr)

    internal fun horizontalPopEnter(direction: LayoutDirection): EnterTransition = horizontalEnter(direction, foreground = false)

    fun horizontalPushPopExit(): ExitTransition = horizontalPushPopExit(LayoutDirection.Ltr)

    internal fun horizontalPushPopExit(direction: LayoutDirection): ExitTransition = horizontalExit(direction, foreground = true)

    private fun horizontalEnter(direction: LayoutDirection, foreground: Boolean): EnterTransition =
        if (MuseMotion.isReducedMotionForTransition()) {
            EnterTransition.None
        } else {
            slideInHorizontally(navSpec()) { pageOffset(it, direction, foreground) }
        }

    private fun horizontalExit(direction: LayoutDirection, foreground: Boolean): ExitTransition =
        if (MuseMotion.isReducedMotionForTransition()) {
            ExitTransition.None
        } else {
            slideOutHorizontally(navSpec()) { pageOffset(it, direction, foreground) }
        }

    fun verticalPushEnter(): EnterTransition = verticalEnter(MuseAnimation.SLIDE_FRACTION_PAGE)

    fun verticalPushExit(): ExitTransition = verticalExit(-MuseAnimation.SLIDE_FRACTION_SECONDARY)

    fun verticalPopEnter(): EnterTransition = verticalEnter(-MuseAnimation.SLIDE_FRACTION_SECONDARY)

    fun verticalPushPopExit(): ExitTransition = verticalExit(MuseAnimation.SLIDE_FRACTION_PAGE)

    private fun verticalEnter(fraction: Float): EnterTransition = if (MuseMotion.isReducedMotionForTransition()) {
        EnterTransition.None
    } else {
        val duration = MuseAnimation.NAV_VERTICAL_ENTER_MS
        slideInVertically(MuseMotion.tweenSpec(duration, easing = MuseAnimation.EaseOutCubic)) {
            (it * fraction).roundToInt()
        } + fadeIn(MuseMotion.tweenSpec(duration, easing = MuseAnimation.EaseOutCubic))
    }

    private fun verticalExit(fraction: Float): ExitTransition = if (MuseMotion.isReducedMotionForTransition()) {
        ExitTransition.None
    } else {
        val duration = MuseAnimation.NAV_VERTICAL_EXIT_MS
        slideOutVertically(MuseMotion.tweenSpec(duration, easing = MuseAnimation.EaseOutCubic)) {
            (it * fraction).roundToInt()
        } + fadeOut(MuseMotion.tweenSpec(duration, easing = MuseAnimation.EaseInCubic))
    }
}
