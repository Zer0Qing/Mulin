package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class GlassRole {
    NAVIGATION,
    COMPOSER,
    CONTROL,
    SURFACE,
    ;

    /**
     * 液态玻璃仅允许用于浮动顶底栏、浮动输入胶囊与弹层控件；
     * 普通内容卡片与设置分组（[SURFACE]）保持纯净实色表面，不模糊内容层。
     */
    val isFloatingSurface: Boolean get() = this != SURFACE
}

data class LiquidGlassConfig(
    val strength: Float = DEFAULT_STRENGTH / 100f,
    val mode: String = MODE_OFF,
    val highContrast: Boolean = false,
    val refractionEnabled: Boolean = true,
    val blurStrength: Int = DEFAULT_BLUR,
    val highlightsEnabled: Boolean = true,
) {
    val opacity: Float get() = if (strength.isFinite()) strength.coerceIn(0f, 1f) else DEFAULT_STRENGTH / 100f
    val opacityPercent: Int get() = (opacity * 100f).roundToInt()
    val effectiveMode: String get() = if (highContrast) MODE_OFF else modeFrom(mode)
    val enabled: Boolean get() = effectiveMode != MODE_OFF
    internal val needsBackdrop: Boolean get() = enabled && opacity < 1f
    internal fun allowsGlassFor(role: GlassRole): Boolean = enabled && role.isFloatingSurface
    internal val hasCustomTuning: Boolean
        get() = opacityPercent != DEFAULT_STRENGTH || blurStrength != DEFAULT_BLUR || !refractionEnabled || !highlightsEnabled

    companion object {
        const val MODE_OFF = "off"
        const val MODE_WATER = "water"
        const val MODE_FROST = "frost"
        const val DEFAULT_STRENGTH = 55
        const val DEFAULT_BLUR = 50

        fun modeFrom(value: String?): String = when (value) {
            MODE_WATER, MODE_FROST -> value
            else -> MODE_OFF
        }
    }
}

internal enum class GlassTreatment { SOLID, TONAL, BACKDROP }

internal fun LiquidGlassConfig.treatment(supportsBackdrop: Boolean, hasSource: Boolean, recording: Boolean): GlassTreatment = when {
    !needsBackdrop -> GlassTreatment.SOLID
    supportsBackdrop && hasSource && !recording -> GlassTreatment.BACKDROP
    else -> GlassTreatment.TONAL
}

private data class GlassProfile(
    val clearTint: Float,
    val frostedTint: Float,
    val clearBlur: Dp,
    val frostedBlur: Dp,
    val lensDepth: Dp,
    val elevation: Dp,
)

private val navigationProfile = GlassProfile(0.36f, 0.68f, 12.dp, 40.dp, MuseSpacing.sm, MuseElevation.high)
private val composerProfile = GlassProfile(0.50f, 0.76f, 15.dp, 46.dp, MuseSpacing.sm, MuseElevation.high)
private val controlProfile = GlassProfile(0.28f, 0.58f, 8.dp, 28.dp, MuseSpacing.xs, MuseElevation.medium)
private val surfaceProfile = GlassProfile(0.56f, 0.80f, 10.dp, 34.dp, MuseSpacing.xs, MuseElevation.none)

internal data class GlassMaterial(
    val tint: Color,
    val tintAlpha: Float,
    val fallbackTint: Color,
    val blur: Dp,
    val lensDepth: Dp,
    val refraction: Dp,
    val elevation: Dp,
    val faceLight: Float,
    val edgeLight: Float,
    val edgeDark: Float,
)

internal fun resolveGlass(config: LiquidGlassConfig, role: GlassRole, tint: Color, foreground: Color): GlassMaterial =
    resolveGlass(config, role, tint, foreground, secondaryForeground = null)

internal fun resolveGlass(
    config: LiquidGlassConfig,
    role: GlassRole,
    tint: Color,
    foreground: Color,
    secondaryForeground: Color?,
): GlassMaterial {
    val profile = when (role) {
        GlassRole.NAVIGATION -> navigationProfile
        GlassRole.COMPOSER -> composerProfile
        GlassRole.CONTROL -> controlProfile
        GlassRole.SURFACE -> surfaceProfile
    }
    val frosted = config.mode == LiquidGlassConfig.MODE_FROST
    val opacity = config.opacity
    val clarity = 1f - opacity
    val baseTint = readableGlassTint(tint.copy(alpha = 1f), foreground)
    val lightGlass = baseTint.luminance() > foreground.luminance()
    val neutral = if (lightGlass) Color.White else Color.Black
    val additionalForeground = secondaryForeground?.takeIf {
        contrast(neutral.luminance(), it.luminance()) >= TextContrast
    }
    val tintColor = additionalForeground?.let { readableToward(baseTint, it, neutral) } ?: baseTint
    val roleHighlightScale = if (role == GlassRole.SURFACE) 0.62f else 1f
    val modeHighlightScale = if (frosted) 0.72f else 1.15f
    val highlight = if (config.highlightsEnabled) {
        (clarity * (2f - clarity) * roleHighlightScale * modeHighlightScale).coerceAtMost(
            1f,
        )
    } else {
        0f
    }
    val reflection = highlight * if (lightGlass) 0.18f else 0.09f
    val minimum = if (frosted) profile.frostedTint else profile.clearTint
    val coverage = minimum + (1f - minimum) * opacity
    val primaryCoverage = minimumReadableCoverage(tintColor, foreground, coverage, reflection)
    val tintAlpha = additionalForeground?.let {
        minimumReadableCoverage(tintColor, it, primaryCoverage, reflection)
    } ?: primaryCoverage
    val blur = if (frosted) profile.frostedBlur else profile.clearBlur
    val lens = if (frosted) 1.5.dp else 7.dp
    return GlassMaterial(
        tint = tintColor,
        tintAlpha = tintAlpha,
        fallbackTint = lerp(tintColor, if (lightGlass) Color.White else Color.Black, (1f - tintAlpha) * if (frosted) 0.28f else 0.18f),
        blur = blur * (config.blurStrength.coerceIn(0, 100) / 100f),
        lensDepth = profile.lensDepth,
        refraction = if (config.refractionEnabled) lens * clarity else 0.dp,
        elevation = profile.elevation,
        faceLight = reflection,
        edgeLight = (highlight * if (lightGlass) 0.84f else 0.52f).coerceAtMost(0.95f),
        edgeDark = (highlight * if (lightGlass) 0.20f else 0.28f).coerceAtMost(0.6f),
    )
}

private const val TextContrast = 4.5f

private fun contrast(first: Float, second: Float): Float = (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)

private fun readableGlassTint(tint: Color, foreground: Color): Color {
    val luminance = foreground.luminance()
    if (contrast(tint.luminance(), luminance) >= TextContrast) return tint
    // A custom theme can pair a mid-tone surface with a mid-tone foreground. Find the nearest readable shade.
    val neutral = if (contrast(1f, luminance) >= contrast(0f, luminance)) Color.White else Color.Black
    return readableToward(tint, foreground, neutral)
}

internal fun readableTextColor(foreground: Color, surface: Color): Color = readableGlassTint(foreground, surface)

private fun readableToward(color: Color, pairedColor: Color, neutral: Color): Color {
    val luminance = pairedColor.luminance()
    val lighter = neutral.luminance() > luminance
    return lerp(
        color,
        neutral,
        firstMatchingFraction(0f) { fraction ->
            val adjusted = lerp(color, neutral, fraction).luminance()
            (adjusted > luminance) == lighter && contrast(adjusted, luminance) >= TextContrast
        },
    )
}

internal fun minimumReadableCoverage(tint: Color, foreground: Color, coverage: Float, reflection: Float): Float {
    val foregroundLuminance = foreground.luminance()
    val lightGlass = tint.luminance() > foregroundLuminance
    val backdrop = if (lightGlass) Color.Black else Color.White
    return firstMatchingFraction(coverage) { alpha ->
        val fill = tint.copy(alpha = alpha).compositeOver(backdrop)
        val background = if (lightGlass) fill else Color.White.copy(alpha = reflection * (1f - alpha)).compositeOver(fill)
        val luminance = background.luminance()
        (luminance > foregroundLuminance) == lightGlass && contrast(luminance, foregroundLuminance) >= TextContrast
    }
}

private inline fun firstMatchingFraction(minimum: Float, matches: (Float) -> Boolean): Float {
    if (matches(minimum)) return minimum
    var low = minimum
    var high = 1f
    repeat(10) {
        val value = (low + high) / 2f
        if (matches(value)) high = value else low = value
    }
    return high
}
