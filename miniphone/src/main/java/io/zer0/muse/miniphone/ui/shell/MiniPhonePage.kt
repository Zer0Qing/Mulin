package io.zer0.muse.miniphone.ui.shell

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.miniphone.data.call.MpCallKind
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import io.zer0.muse.miniphone.ui.theme.miniPhoneFeedbackSpec
import io.zer0.muse.miniphone.ui.theme.miniPhoneMotionEnabled
import io.zer0.muse.miniphone.ui.theme.miniPhonePageSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal sealed class MiniPhonePage(val depth: Int) {
    data object Launcher : MiniPhonePage(0)
    data class Tab(val tab: MiniPhoneTab) : MiniPhonePage(1)
    data object Group : MiniPhonePage(2)
    data class Feature(val feature: MiniPhoneFeature, val onlyMine: Boolean) : MiniPhonePage(2)
    data class Chat(val threadId: String) : MiniPhonePage(3)
    data class Call(val threadId: String, val characterId: String, val kind: MpCallKind) : MiniPhonePage(4)
}

@Composable
internal fun MiniPhonePageMotion(
    page: MiniPhonePage,
    keyboardVisible: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val motionEnabled = miniPhoneMotionEnabled() && !keyboardVisible
    val canMove by rememberUpdatedState(motionEnabled)
    val layoutSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val distance = MiniPhoneTheme.dimens.pageMargin
    val enter = miniPhonePageSpec()
    val restore = miniPhoneFeedbackSpec()
    val scope = rememberCoroutineScope()
    var previousPage by remember { mutableStateOf(page) }
    val offset = remember(page) { Animatable(pageEntryOffset(previousPage, page) * layoutSign) }
    val currentOffset by rememberUpdatedState(offset)
    val returnFromPage by rememberUpdatedState(onBack)
    SideEffect { previousPage = page }

    LaunchedEffect(offset, motionEnabled) {
        if (motionEnabled) offset.animateTo(0f, enter) else offset.snapTo(0f)
    }
    PredictiveBackHandler(enabled = page != MiniPhonePage.Launcher) { events ->
        val start = offset.value
        try {
            events.collect { event ->
                if (canMove && currentOffset === offset) {
                    val edge = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    offset.snapTo(start + (edge - start) * event.progress.coerceIn(0f, 1f))
                }
            }
            if (currentOffset === offset) returnFromPage()
        } catch (cancelled: CancellationException) {
            if (canMove && currentOffset === offset) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) { offset.animateTo(0f, restore) }
            }
            throw cancelled
        }
    }

    Box(modifier.clipToBounds()) {
        // 离页立即释放手势、焦点和订阅，位移只更新当前页的图层。
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationX = if (motionEnabled) offset.value.coerceIn(-1f, 1f) * distance.toPx() else 0f
            },
        ) {
            key(page) { content() }
        }
    }
}

private fun pageEntryOffset(previous: MiniPhonePage, page: MiniPhonePage): Float = when {
    previous == page -> 0f
    previous is MiniPhonePage.Tab && page is MiniPhonePage.Tab -> page.tab.ordinal.compareTo(previous.tab.ordinal).toFloat()
    else -> if (page.depth < previous.depth) -1f else 1f
}
