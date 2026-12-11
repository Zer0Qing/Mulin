package io.zer0.muse.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

internal val LocalEffectiveThemeDecision = compositionLocalOf<ThemeDecision?> { null }

@Composable
internal fun rememberEffectiveThemeDecision(settings: SettingsRepository, systemIsDark: Boolean): ThemeDecision {
    val scheduler: ThemeScheduler = koinInject()
    val scheduled by scheduler.decisionFlow.collectAsStateWithLifecycle()
    val snapshot by settings.appearance.themeSettingsFlow.collectAsStateWithLifecycle(
        initialValue = ThemeSettingsSnapshot(BaseThemeMode.SYSTEM, ThemeScheduleConfig()),
    )
    var now by remember { mutableStateOf(Instant.now()) }
    LifecycleResumeEffect(Unit) {
        now = Instant.now()
        onPauseOrDispose {}
    }
    LaunchedEffect(snapshot, scheduled, systemIsDark) { now = Instant.now() }
    val decision = snapshot.decisionAt(now, systemIsDark, ZoneId.systemDefault())
    val deadline = listOfNotNull(decision.nextChangeAt, decision.nextRefreshAt).minOrNull()
    LaunchedEffect(now, deadline) {
        if (deadline != null) {
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(1L))
            now = Instant.now()
        }
    }
    return decision
}
