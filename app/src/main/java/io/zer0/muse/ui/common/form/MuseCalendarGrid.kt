package io.zer0.muse.ui.common.form

import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import kotlin.math.abs
import kotlin.math.sign
import io.zer0.muse.data.primaryLocale

@Composable
internal fun MuseCalendarGrid(
    month: YearMonth,
    selection: LocalDate,
    today: LocalDate,
    onDateChange: (LocalDate) -> Unit,
    planned: Set<LocalDate> = emptySet(),
    latest: LocalDate? = null,
) {
    val locale = LocalResources.current.primaryLocale()
    val formatter = remember(locale) {
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "yMMMMEEEEd"), locale)
    }
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek
    val leading = (month.atDay(1).dayOfWeek.value - firstWeekday.value + 7) % 7
    val daysInMonth = month.lengthOfMonth()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val motion = rememberCalendarGridMotion(month, selection, maxWidth)
        val gridWidth = maxOf(maxWidth, MusePaddings.touchTarget * 7)
        Column(Modifier.horizontalScroll(rememberScrollState()).width(gridWidth).selectableGroup()) {
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { offset ->
                    Text(
                        firstWeekday.plus(offset.toLong()).getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                        modifier = Modifier.weight(1f).padding(vertical = MuseSpacing.sm),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Reserve the six week rows so a month change leaves the content below the grid anchored.
            repeat(6) { week ->
                Row(Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget)) {
                    repeat(7) { column ->
                        val day = week * 7 + column - leading + 1
                        if (day in 1..daysInMonth) {
                            val cell = month.atDay(day)
                            key(cell) {
                                CalendarDay(
                                    number = numbers.format(day),
                                    dateLabel = cell.format(formatter),
                                    selected = cell == selection,
                                    today = cell == today,
                                    hasPlan = cell in planned,
                                    enabled = latest == null || cell <= latest,
                                    filled = latest != null && cell == selection,
                                    motion = motion,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onDateChange(cell) },
                                )
                            }
                        } else {
                            Box(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDay(
    dateLabel: String,
    number: String,
    selected: Boolean,
    today: Boolean,
    hasPlan: Boolean,
    enabled: Boolean,
    filled: Boolean,
    motion: CalendarGridMotion,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    val description = if (hasPlan) stringResource(R.string.ui106_schedule_date_with_tasks, dateLabel) else dateLabel
    val background = when {
        filled -> colors.primary
        selected -> colors.surfaceContainer
        else -> colors.surface
    }
    val ink = when {
        !enabled -> colors.onSurface.copy(alpha = MuseAlpha.disabledContent)
        filled -> colors.onPrimary
        today || selected -> accent
        else -> colors.onSurface
    }
    Column(
        modifier = modifier.heightIn(min = MusePaddings.touchTarget).clip(MuseShapes.small)
            .drawBehind {
                drawRect(background)
                if (enabled && selected) {
                    val glow = motion.selectionPulse.value
                    if (glow > 0f) drawRect(ink.copy(alpha = glow * MuseAlpha.statusTint))
                }
            }
            .selectable(selected = selected, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(vertical = MuseSpacing.xs)
            .drawWithContent {
                val shift = motion.monthOffset.value * MuseSpacing.md.toPx()
                if (shift == 0f) {
                    drawContent()
                } else {
                    translate(left = shift) { this@drawWithContent.drawContent() }
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(number, style = MaterialTheme.typography.bodyMedium, color = ink)
        Box(
            Modifier.size(MuseSpacing.xs).then(
                if (hasPlan) Modifier.background(accent, MuseShapes.small) else Modifier,
            ),
        )
    }
}

private class CalendarGridMotion(
    val monthOffset: Animatable<Float, AnimationVector1D>,
    val selectionPulse: Animatable<Float, AnimationVector1D>,
)

@Composable
private fun rememberCalendarGridMotion(month: YearMonth, selection: LocalDate, width: Dp): CalendarGridMotion {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = !MuseMotion.isReducedMotion() && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val direction = LocalLayoutDirection.current
    val density = LocalDensity.current
    val monthOffset = remember(animate, width, density, direction) { Animatable(0f) }
    val selectionPulse = remember(monthOffset, month) { Animatable(0f) }
    val monthSpec = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS, MuseAnimation.EaseOutCubic)
    val selectionSpec = MuseMotion.tween<Float>(MuseAnimation.TACTILE_MS, MuseAnimation.EaseOutCubic)
    var previousMonth by remember(monthOffset) { mutableStateOf(month) }
    var previousSelection by remember(selectionPulse) { mutableStateOf(selection) }

    LaunchedEffect(month, monthOffset) {
        val initial = calendarMonthEntryOffset(previousMonth, month, monthOffset.value, direction)
        previousMonth = month
        if (animate && initial != 0f) {
            monthOffset.snapTo(initial)
            monthOffset.animateTo(0f, monthSpec)
        }
    }
    LaunchedEffect(selection, selectionPulse) {
        val changed = selection != previousSelection
        previousSelection = selection
        if (animate && changed) {
            selectionPulse.snapTo(1f)
            selectionPulse.animateTo(0f, selectionSpec)
        }
    }
    return remember(monthOffset, selectionPulse) { CalendarGridMotion(monthOffset, selectionPulse) }
}

internal fun calendarMonthEntryOffset(
    from: YearMonth,
    to: YearMonth,
    currentOffset: Float,
    direction: LayoutDirection,
): Float {
    val travel = if (currentOffset == 0f) 1f else abs(currentOffset)
    val sign = if (direction == LayoutDirection.Ltr) 1 else -1
    return to.compareTo(from).sign * sign * travel
}
