package io.zer0.muse.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.util.lerp
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpringTier
import kotlin.math.roundToInt

internal enum class ComposerSlot { Start, Input, Tools, ExpandedEnd, Hidden }

internal fun Modifier.composerSlot(slot: ComposerSlot): Modifier = layoutId(slot)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberComposerExpanded(
    focused: State<Boolean>,
    ime: WindowInsets = WindowInsets.ime,
    imeTarget: WindowInsets = WindowInsets.imeAnimationTarget,
): Boolean {
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    var keyboardClosing by remember { mutableStateOf(false) }
    LaunchedEffect(focused, focusManager, ime, imeTarget, density) {
        var usedKeyboard = false
        snapshotFlow {
            Triple(focused.value, ime.getBottom(density) > 0, imeTarget.getBottom(density) > 0)
        }.collect { (hasFocus, keyboardVisible, keyboardOpeningOrOpen) ->
            // A hardware keyboard can focus the field without ever reporting an IME inset.
            usedKeyboard = hasFocus && (usedKeyboard || keyboardVisible || keyboardOpeningOrOpen)
            keyboardClosing = usedKeyboard && !keyboardOpeningOrOpen
            // Let a reversed IME animation keep the same focus and selection.
            if (keyboardClosing && !keyboardVisible && focused.value &&
                ime.getBottom(density) == 0 && imeTarget.getBottom(density) == 0
            ) {
                focusManager.clearFocus()
            }
        }
    }
    return focused.value && !keyboardClosing
}

@Composable
internal fun rememberComposerExpansion(expanded: Boolean): State<Float> {
    val target = if (expanded) 1f else 0f
    return if (MuseMotion.isReducedMotion()) {
        rememberUpdatedState(target)
    } else {
        animateFloatAsState(target, MuseMotion.spring(MuseSpringTier.STEADY), label = "composerExpansion")
    }
}

internal val LocalComposerWidthObserver = compositionLocalOf<((Int) -> Unit)?> { null }

@Composable
internal fun ComposerWidth(expanded: Boolean, content: @Composable (Modifier) -> Unit) =
    ComposerWidth(rememberComposerExpansion(expanded), content = content)

@Composable
internal fun ComposerWidth(expansion: State<Float>, voiceExpansion: State<Float>? = null, content: @Composable (Modifier) -> Unit) {
    val observeWidth = LocalComposerWidthObserver.current
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val measuredWidth = if (observeWidth == null) Modifier else Modifier.onSizeChanged { observeWidth(it.width) }
        content(Modifier.composerWidth(expansion, voiceExpansion).then(measuredWidth))
    }
}

internal fun Modifier.composerWidth(expansion: State<Float>, voiceExpansion: State<Float>?): Modifier =
    layout { measurable, constraints ->
        // Read the animation in measurement so the input and its tool sheet stay composed.
        val fraction = maxOf(expansion.value, voiceExpansion?.value ?: 0f)
        val childConstraints = if (constraints.hasBoundedWidth) {
            val width = (constraints.maxWidth * (0.9f + 0.1f * fraction)).roundToInt()
            constraints.copy(minWidth = width, maxWidth = width)
        } else {
            constraints
        }
        val child = measurable.measure(childConstraints)
        layout(child.width, child.height) { child.placeRelative(0, 0) }
    }

@Composable
internal fun ComposerLayout(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    expansion: State<Float>? = null,
    content: @Composable () -> Unit,
) {
    val motion = if (expansion != null || MuseMotion.isReducedMotion()) {
        Modifier
    } else {
        Modifier.animateContentSize(MuseMotion.springSpec(MuseSpringTier.STEADY))
    }
    Layout(content = content, modifier = modifier.then(motion)) { children, constraints ->
        val fraction = expansion?.value ?: if (expanded) 1f else 0f
        val gap = MusePaddings.tightGap.roundToPx()
        val available = constraints.maxWidth
        val controlConstraints = Constraints(maxWidth = available, maxHeight = constraints.maxHeight)
        val input = children.singleOrNull { it.layoutId == ComposerSlot.Input }
        val leading = children.filter { it.layoutId == ComposerSlot.Start || it.layoutId == ComposerSlot.Tools }
            .map { it.layoutId to it.measure(controlConstraints) }
        val trailing = children.filter { it.layoutId == null || it.layoutId == ComposerSlot.ExpandedEnd }
            .map { it.layoutId to it.measure(controlConstraints) }
        val controls = leading + trailing
        val compactControlsWidth = controls.sumOf { (slot, child) ->
            if (slot == ComposerSlot.Tools || slot == ComposerSlot.ExpandedEnd) 0 else child.width + gap
        }
        val compactFieldWidth = (available - compactControlsWidth).coerceAtLeast(0)
        val fieldWidth = lerp(compactFieldWidth, available, fraction)
        val field = input?.measure(Constraints.fixedWidth(fieldWidth).copy(maxHeight = constraints.maxHeight))
        val controlsHeight = controls.maxOfOrNull { it.second.height } ?: 0
        val fieldHeight = field?.height ?: 0
        val rowHeight = maxOf(controlsHeight, fieldHeight)
        val height = constraints.constrainHeight(lerp(rowHeight, fieldHeight + controlsHeight + gap, fraction))
        layout(available, height) {
            val controlsCenter = lerp(height / 2, height - controlsHeight / 2, fraction)
            var start = 0
            leading.forEach { (_, child) ->
                child.placeRelative(start, controlsCenter - child.height / 2)
                start += child.width + gap
            }
            var end = available
            trailing.asReversed().forEach { (slot, child) ->
                val advance = if (slot == ComposerSlot.ExpandedEnd) lerp(0, child.width + gap, fraction) else child.width + gap
                child.placeRelative(end - child.width, controlsCenter - child.height / 2)
                end -= advance
            }
            val compactStart = leading.filter { it.first == ComposerSlot.Start }.sumOf { it.second.width + gap }
            field?.placeRelative(lerp(compactStart, 0, fraction), lerp((height - fieldHeight) / 2, 0, fraction))
        }
    }
}
