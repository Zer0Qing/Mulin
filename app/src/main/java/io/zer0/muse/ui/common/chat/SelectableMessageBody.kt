package io.zer0.muse.ui.common.chat

import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R

internal val LocalSelectableMessageBody = staticCompositionLocalOf { false }
internal val LocalMessageMultiSelect = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalReadingCount = staticCompositionLocalOf<androidx.compose.runtime.MutableIntState?> { null }

/** Overlapping selection and menu lifetimes must not release each other's reading position. */
@Composable
internal fun KeepMessagePosition(active: Boolean) {
    val count = LocalReadingCount.current ?: return
    if (active) {
        androidx.compose.runtime.DisposableEffect(count) {
            count.intValue++
            onDispose { count.intValue-- }
        }
    }
}

@Composable
internal fun SelectableMessageBody(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onOpenMenu: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (!enabled || LocalMessageMultiSelect.current) {
        content()
        return
    }
    var focused by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    KeepMessagePosition(focused)
    val focusManager = LocalFocusManager.current
    val openMenu by rememberUpdatedState(onOpenMenu)
    val doubleTap = if (onOpenMenu != null) {
        Modifier.bodyDoubleTap {
            focusManager.clearFocus()
            openMenu?.invoke()
        }
    } else {
        Modifier
    }
    CompositionLocalProvider(LocalSelectableMessageBody provides true) {
        MessageSelectionLens { lens ->
            SelectionContainer(
                modifier = modifier.onFocusChanged { focused = it.hasFocus }.then(doubleTap).then(lens),
                content = content,
            )
        }
    }
}

@Composable
internal fun messageMenuAccess(onOpenMenu: () -> Unit, onSecondaryClick: (() -> Unit)? = null, allowLongPress: Boolean = false): Modifier {
    val label = stringResource(R.string.chat_message_menu_actions)
    val openSecondary by rememberUpdatedState(onSecondaryClick)
    return Modifier.semantics {
        customActions = listOf(
            CustomAccessibilityAction(label) {
                onOpenMenu()
                true
            },
        )
    }.then(
        if (allowLongPress) {
            Modifier.combinedClickable(
                indication = null,
                interactionSource = null,
                onClick = {},
                onLongClickLabel = label,
                onLongClick = onOpenMenu,
            )
        } else {
            Modifier
        },
    ).then(
        if (onSecondaryClick != null) {
            Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.type == PointerType.Mouse && currentEvent.buttons.isSecondaryPressed) {
                        down.consume()
                        openSecondary?.invoke()
                    }
                }
            }
        } else {
            Modifier
        },
    )
}

private fun Modifier.bodyDoubleTap(onDoubleTap: () -> Unit): Modifier = pointerInput(Unit) {
    var firstUpTime: Long? = null
    var firstUpPosition = Offset.Zero
    awaitEachGesture {
        // Interactive children get first refusal, including code controls and other buttons.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        val elapsed = firstUpTime?.let { down.uptimeMillis - it }
        firstUpTime = null
        if (down.isConsumed || (down.type != PointerType.Touch && down.type != PointerType.Stylus)) return@awaitEachGesture
        val isSecondTap = elapsed != null &&
            elapsed in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
            (down.position - firstUpPosition).getDistance() <= viewConfiguration.touchSlop
        // A quick second lift can be consumed by word selection. Handle the menu before that release.
        while (true) {
            val event = awaitPointerEvent(if (isSecondTap) PointerEventPass.Initial else PointerEventPass.Final)
            val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
            if (change.isConsumed || change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis ||
                (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            ) {
                break
            }
            if (change.changedToUp()) {
                if (isSecondTap) {
                    change.consume()
                    onDoubleTap()
                } else {
                    firstUpTime = change.uptimeMillis
                    firstUpPosition = change.position
                }
                break
            }
            if (isSecondTap && awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
        }
    }
}
