package io.zer0.muse.ui.onboarding

import android.content.res.Configuration
import android.view.ViewTreeObserver
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.muse.R
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseButtonSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.edgeGlowIndication
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.museDisplayGreeting
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

internal const val WELCOME_WORD_INTERVAL_MS = 2_200L
private const val WELCOME_WORD_ENTER_MS = 480

internal fun welcomeLocaleSequence(configuration: Configuration): List<Locale> {
    val supported = listOf("zh-CN", "en", "ja", "fr", "ko", "es", "ru", "pt-BR", "de")
        .map(Locale::forLanguageTag)
    val locales = configuration.locales
    for (index in 0 until locales.size()) {
        val locale = locales[index]
        if (supported.any { it.language == locale.language }) {
            // Keep the user's script and region for Android's glyph and resource selection.
            return listOf(locale) + supported.filterNot { it.language == locale.language }
        }
    }
    return supported
}

@Composable
internal fun StepWelcome(
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
    saveFailed: Boolean = false,
    active: Boolean = true,
    saving: Boolean = false,
) {
    val configuration = LocalConfiguration.current
    val resourcesContext = LocalContext.current
    val locales = remember(configuration) { welcomeLocaleSequence(configuration) }
    val words = remember(resourcesContext, configuration, locales) {
        locales.map { locale ->
            val localized = Configuration(configuration).apply { setLocale(locale) }
            resourcesContext.createConfigurationContext(localized).getString(R.string.onboarding_first_run_hello)
        }
    }
    val continueLabel = stringResource(R.string.onboarding_first_run_continue)
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val view = LocalView.current
    var windowFocused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    DisposableEffect(view) {
        val observer = ViewTreeObserver.OnWindowFocusChangeListener { windowFocused = it }
        val tree = view.viewTreeObserver
        tree.addOnWindowFocusChangeListener(observer)
        windowFocused = view.hasWindowFocus()
        onDispose { if (tree.isAlive) tree.removeOnWindowFocusChangeListener(observer) }
    }
    val moving = lifecycleState == Lifecycle.State.RESUMED && windowFocused && !MuseMotion.isReducedMotion()
    var wordIndex by remember(locales, moving) { mutableIntStateOf(0) }
    LaunchedEffect(locales, moving, active) {
        if (moving && active) {
            while (true) {
                delay(WELCOME_WORD_INTERVAL_MS)
                wordIndex = (wordIndex + 1) % words.size
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.sectionGap),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth().clearAndSetSemantics {}) {
            val style = MaterialTheme.typography.museDisplayGreeting
            val offset = with(LocalDensity.current) {
                (style.lineHeight.toPx() * MuseAnimation.SLIDE_FRACTION_CONTENT).roundToInt()
            }
            val word: @Composable (Int) -> Unit = { index ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.onboarding_mulin_mark),
                            contentDescription = null,
                            modifier = Modifier.padding(bottom = MusePaddings.contentGap).size(MuseIconSizes.iconLarge),
                            tint = MaterialTheme.accentColors.accent,
                        )
                        Text(
                            words[index],
                            modifier = Modifier.fillMaxWidth(),
                            style = style.copy(localeList = LocaleList(locales[index].toLanguageTag())),
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            key(locales) {
                if (moving) {
                    AnimatedContent(
                        targetState = wordIndex,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val enter = MuseMotion.verticalSlideFadeEnter(
                                durationMillis = WELCOME_WORD_ENTER_MS,
                                initialOffsetY = { offset },
                            )
                            val exit = MuseMotion.verticalSlideFadeExit(targetOffsetY = { -offset })
                            (enter togetherWith exit).using(null)
                        },
                        label = "onboarding-greeting",
                    ) { word(it) }
                } else {
                    word(wordIndex)
                }
            }
        }
        if (saveFailed) {
            Text(
                text = stringResource(R.string.onboarding_progress_save_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        // The page owns the action and focus while the bottom surface supplies its visible label.
        Surface(
            color = MuseActionColors.container,
            contentColor = MuseActionColors.content,
            shape = MuseShapes.pill,
            modifier = Modifier
                .clip(MuseShapes.pill)
                .focusProperties { canFocus = active && !saving }
                .clickable(
                    enabled = active && !saving,
                    indication = edgeGlowIndication(darkTheme = MuseActionColors.container.luminance() < 0.5f),
                    interactionSource = remember { MutableInteractionSource() },
                    role = Role.Button,
                    onClick = onContinue,
                )
                .semantics { contentDescription = continueLabel },
        ) {
            Row(
                modifier = Modifier.heightIn(min = MuseButtonSizes.largeHeight).padding(
                    horizontal = MuseButtonSizes.largePaddingH,
                    vertical = MuseButtonSizes.largePaddingV,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
            ) {
                if (saving) MuseSpinner()
                Text(
                    text = continueLabel,
                    style = MaterialTheme.typography.labelLargeStrong,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
