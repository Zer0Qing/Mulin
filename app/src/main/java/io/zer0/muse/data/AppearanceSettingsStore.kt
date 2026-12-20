package io.zer0.muse.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.CustomTheme
import io.zer0.muse.ui.theme.CustomThemeFile
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.ThemeAutoPolicy
import io.zer0.muse.ui.theme.ThemeSettingsSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import java.io.IOException

/**
 * P2-2 拆分：外观/主题子仓库。
 *
 * 与 SettingsRepository 共用同一个 `muse_settings` DataStore 文件，
 * 只承载主题模式、主题 id、深色主题、定时切换、动态取色与自定义主题。
 * 后续 SettingsRepository 将逐步委托到本类，最终只保留聚合门面。
 */
/** 派生配置流去重：DataStore.data 只对整份 Preferences 去重，map 后各自去重以抑制无关 key 触发的相同值重复发射。 */
private fun <T> Flow<Preferences>.mapDistinct(transform: suspend (Preferences) -> T): Flow<T> = map(transform).distinctUntilChanged()

class AppearanceSettingsStore(private val context: Context) {

    private val store get() = context.museSettingsDataStore
    internal val pageDisplay = PageDisplaySettings(context)

    val themeModeFlow: Flow<String> = store.data.mapDistinct { prefs -> prefs[KEY_THEME_MODE] ?: "system" }
    val baseThemeModeFlow: Flow<BaseThemeMode> = themeModeFlow.map { BaseThemeMode.fromWire(it) }.distinctUntilChanged()
    val themeIdFlow: Flow<String> = store.data.mapDistinct { prefs -> prefs[KEY_THEME_ID] ?: "mono" }
    val darkThemeIdFlow: Flow<String> = store.data.mapDistinct { prefs -> prefs[KEY_DARK_THEME_ID] ?: "" }
    val themeScheduleFlow: Flow<ThemeScheduleConfig> = store.data.mapDistinct { prefs ->
        decodeThemeSchedule(prefs[KEY_THEME_SCHEDULE]).config
    }
    val themeScheduleDiagnosticFlow: Flow<String?> = store.data.mapDistinct { prefs ->
        decodeThemeSchedule(prefs[KEY_THEME_SCHEDULE]).diagnostic
    }
    val themeSettingsFlow: Flow<ThemeSettingsSnapshot> = store.data.mapDistinct { prefs ->
        ThemeSettingsSnapshot(
            BaseThemeMode.fromWire(prefs[KEY_THEME_MODE] ?: "system"),
            decodeThemeSchedule(prefs[KEY_THEME_SCHEDULE]).config,
        )
    }
    val dynamicColorFlow: Flow<Boolean> = store.data.mapDistinct { prefs -> prefs[KEY_DYNAMIC_COLOR] ?: false }
    val fontSizeScaleFlow: Flow<String> = store.data.mapDistinct { prefs -> prefs[KEY_FONT_SIZE_SCALE] ?: "medium" }
    internal val homeLaunchPreferencesFlow: Flow<HomeLaunchPreferences> = store.data.mapDistinct { prefs ->
        val layout = HomeLayoutMode.fromWire(prefs[KEY_HOME_LAYOUT_MODE])
        HomeLaunchPreferences(
            layout = layout,
            defaultPage = (prefs[KEY_DEFAULT_HOME_PAGE] ?: 0).coerceIn(0, 2),
            spaceId = prefs[SettingsRepository.KEY_CURRENT_SPACE_ID] ?: "default",
            drawerHistory = if (layout == HomeLayoutMode.DRAWER) {
                decodePrefsOrNull(prefs[KEY_DRAWER_HISTORY], DrawerHistory.serializer(), "DrawerHistory")
            } else null,
        )
    }.catch { error ->
        if (error !is IOException) throw error
        Logger.w("AppearanceStore", "Could not load the saved home layout", error)
        emit(HomeLaunchPreferences())
    }

    val defaultHomePageFlow: Flow<Int> = homeLaunchPreferencesFlow.map { it.defaultPage }.distinctUntilChanged()
    val homeLayoutModeFlow: Flow<HomeLayoutMode> =
        homeLaunchPreferencesFlow.map { it.layout }.distinctUntilChanged()
    val onboardingShownFlow: Flow<Boolean> = store.data.mapDistinct { prefs -> prefs[KEY_ONBOARDING_SHOWN] == true }
    val asrTipShownFlow: Flow<Boolean> = store.data.mapDistinct { prefs -> prefs[KEY_ASR_TIP_SHOWN] ?: false }
    val customThemesFlow: Flow<List<CustomTheme>> = store.data.mapDistinct { prefs ->
        decodePrefsOrNull(prefs[KEY_CUSTOM_THEMES], ListSerializer(CustomTheme.serializer()), "CustomThemes") ?: emptyList()
    }

    internal val customFontFlow: Flow<CustomFontReference?> = store.data.mapDistinct(::readCustomFont)

    /** H5: 高对比主题开关 — 增强前景/背景对比,面向弱视用户(a11y 策略)。 */
    val highContrastFlow: Flow<Boolean> = store.data.mapDistinct { prefs -> prefs[KEY_HIGH_CONTRAST] ?: false }

    val liquidGlassFlow: Flow<LiquidGlassConfig> = store.data.mapDistinct { prefs ->
        val mode = readGlassMode(prefs)
        val strength = prefs[KEY_LIQUID_GLASS_STRENGTH]?.coerceIn(0, 100) ?: when (prefs[KEY_LIQUID_GLASS_LEVEL]) {
            null -> LiquidGlassConfig.DEFAULT_STRENGTH
            0 -> 25
            2 -> 85
            else -> 50
        }
        LiquidGlassConfig(
            mode = mode,
            strength = strength / 100f,
            highContrast = prefs[KEY_HIGH_CONTRAST] == true,
            refractionEnabled = prefs[KEY_LIQUID_GLASS_REFRACTION] ?: true,
            blurStrength = prefs[KEY_LIQUID_GLASS_BLUR]?.coerceIn(0, 100) ?: LiquidGlassConfig.DEFAULT_BLUR,
            highlightsEnabled = prefs[KEY_LIQUID_GLASS_HIGHLIGHTS] ?: true,
        )
    }

    val liquidGlassModeFlow: Flow<String> = liquidGlassFlow.map { it.mode }.distinctUntilChanged()
    val liquidGlassStrengthFlow: Flow<Int> = liquidGlassFlow.map { it.opacityPercent }.distinctUntilChanged()
    val liquidGlassRefractionFlow: Flow<Boolean> = liquidGlassFlow.map { it.refractionEnabled }.distinctUntilChanged()

    suspend fun saveThemeMode(mode: String) {
        store.edit { it[KEY_THEME_MODE] = mode }
    }
    suspend fun saveThemeId(id: String) {
        store.edit { it[KEY_THEME_ID] = id }
    }

    internal suspend fun selectManualTheme(id: String) {
        store.edit { it.applyManualTheme(id) }
    }

    private fun MutablePreferences.applyManualTheme(id: String) {
        this[KEY_THEME_ID] = id
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) this[KEY_DYNAMIC_COLOR] = false
    }
    suspend fun saveDarkThemeId(id: String) {
        store.edit { it[KEY_DARK_THEME_ID] = id }
    }
    suspend fun saveThemeSchedule(config: ThemeScheduleConfig) = updateThemeSchedule { config }

    suspend fun updateThemeSchedule(update: (ThemeScheduleConfig) -> ThemeScheduleConfig) {
        store.edit { prefs ->
            val canonical = update(decodeThemeSchedule(prefs[KEY_THEME_SCHEDULE]).config).copy(
                enabled = false,
                schemaVersion = ThemeScheduleConfig.CURRENT_SCHEMA_VERSION,
            )
            prefs[KEY_THEME_SCHEDULE] = AppJson.encodeToString(ThemeScheduleConfig.serializer(), canonical)
        }
    }
    suspend fun saveDynamicColor(enabled: Boolean) {
        store.edit { it[KEY_DYNAMIC_COLOR] = enabled }
    }
    suspend fun saveFontSizeScale(scale: String) {
        store.edit { it[KEY_FONT_SIZE_SCALE] = scale }
    }
    suspend fun saveDefaultHomePage(page: Int) {
        store.edit { it[KEY_DEFAULT_HOME_PAGE] = page.coerceIn(0, 2) }
    }
    internal suspend fun saveDrawerHistory(history: DrawerHistory, generation: Long) {
        store.edit { prefs ->
            if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation ||
                HomeLayoutMode.fromWire(prefs[KEY_HOME_LAYOUT_MODE]) != HomeLayoutMode.DRAWER ||
                (prefs[SettingsRepository.KEY_CURRENT_SPACE_ID] ?: "default") != history.spaceId
            ) return@edit
            prefs[KEY_DRAWER_HISTORY] = AppJson.encodeToString(DrawerHistory.serializer(), history)
        }
    }
    suspend fun saveHomeLayoutMode(mode: HomeLayoutMode) {
        store.edit { it[KEY_HOME_LAYOUT_MODE] = mode.normalized().wireValue }
    }

    suspend fun markOnboardingShown() {
        store.edit { it[KEY_ONBOARDING_SHOWN] = true }
    }
    suspend fun saveAsrTipShown(shown: Boolean) {
        store.edit { it[KEY_ASR_TIP_SHOWN] = shown }
    }
    suspend fun saveCustomThemes(themes: List<CustomTheme>) {
        store.edit {
            themesForUpdate(it[KEY_CUSTOM_THEMES])
            it[KEY_CUSTOM_THEMES] = AppJson.encodeToString(ListSerializer(CustomTheme.serializer()), themes)
        }
    }
    internal suspend fun replaceCustomFont(
        previous: CustomFontReference?,
        replacement: CustomFontReference?,
        expectedGeneration: Long,
    ): Boolean {
        val gate = io.zer0.common.ProcessWriteGate
        var committed = false
        store.edit { prefs ->
            if (gate.restoring || gate.generation != expectedGeneration || readCustomFont(prefs) != previous) return@edit
            if (replacement == null) prefs.remove(KEY_CUSTOM_FONT_PATH) else prefs[KEY_CUSTOM_FONT_PATH] = replacement.path
            val name = replacement?.displayName
            if (name == null) prefs.remove(KEY_CUSTOM_FONT_NAME) else prefs[KEY_CUSTOM_FONT_NAME] = name
            committed = true
        }
        return committed
    }

    private fun readCustomFont(prefs: Preferences): CustomFontReference? =
        prefs[KEY_CUSTOM_FONT_PATH]?.takeIf { it.isNotBlank() }?.let { path ->
            CustomFontReference(path, prefs[KEY_CUSTOM_FONT_NAME])
        }

    /** H5: 保存高对比主题开关。 */
    suspend fun saveHighContrast(enabled: Boolean) {
        store.edit { it[KEY_HIGH_CONTRAST] = enabled }
    }

    suspend fun saveLiquidGlassMode(mode: String) {
        store.edit {
            val selected = LiquidGlassConfig.modeFrom(mode)
            val previous = readGlassMode(it)
            val lastVisible = if (selected == LiquidGlassConfig.MODE_OFF) previous else selected
            if (lastVisible != LiquidGlassConfig.MODE_OFF) it[KEY_LAST_VISIBLE_GLASS_MODE] = lastVisible
            it[KEY_LIQUID_GLASS_MODE] = selected
            it.remove(KEY_LIQUID_GLASS) // 清理旧布尔键
        }
    }

    private fun readGlassMode(prefs: Preferences): String =
        prefs[KEY_LIQUID_GLASS_MODE]?.let { LiquidGlassConfig.modeFrom(it) }
            ?: if (prefs[KEY_LIQUID_GLASS] == true) LiquidGlassConfig.MODE_FROST else LiquidGlassConfig.MODE_OFF

    internal suspend fun saveLiquidGlassVisible(visible: Boolean) {
        store.edit { prefs ->
            check(prefs[KEY_HIGH_CONTRAST] != true) { "高对比度开启时，液态玻璃不可用。" }
            val mode = readGlassMode(prefs)
            if (visible && mode == LiquidGlassConfig.MODE_OFF) {
                prefs[KEY_LIQUID_GLASS_MODE] = prefs[KEY_LAST_VISIBLE_GLASS_MODE] ?: LiquidGlassConfig.MODE_FROST
            } else if (!visible && mode != LiquidGlassConfig.MODE_OFF) {
                // Restore the same material when its visibility is enabled again.
                prefs[KEY_LAST_VISIBLE_GLASS_MODE] = mode
                prefs[KEY_LIQUID_GLASS_MODE] = LiquidGlassConfig.MODE_OFF
            }
        }
    }

    suspend fun saveLiquidGlassStrength(strength: Int) {
        store.edit {
            it[KEY_LIQUID_GLASS_STRENGTH] = strength.coerceIn(0, 100)
            it.remove(KEY_LIQUID_GLASS_LEVEL)
        }
    }

    internal fun supportsGlassRefractionOnDevice(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true

    suspend fun saveLiquidGlassRefraction(enabled: Boolean) {
        store.edit { it[KEY_LIQUID_GLASS_REFRACTION] = enabled }
    }

    suspend fun saveLiquidGlassBlur(strength: Int) {
        store.edit { it[KEY_LIQUID_GLASS_BLUR] = strength.coerceIn(0, 100) }
    }

    suspend fun saveLiquidGlassHighlights(enabled: Boolean) {
        store.edit { it[KEY_LIQUID_GLASS_HIGHLIGHTS] = enabled }
    }

    suspend fun resetLiquidGlassTuning() {
        store.edit {
            it.remove(KEY_LIQUID_GLASS_STRENGTH)
            it.remove(KEY_LIQUID_GLASS_LEVEL)
            it.remove(KEY_LIQUID_GLASS_BLUR)
            it.remove(KEY_LIQUID_GLASS_REFRACTION)
            it.remove(KEY_LIQUID_GLASS_HIGHLIGHTS)
        }
    }

    suspend fun upsertCustomTheme(theme: CustomTheme) {
        store.edit { prefs ->
            val current = themesForUpdate(prefs[KEY_CUSTOM_THEMES])
            val updated = current.filterNot { it.id == theme.id } + theme
            prefs[KEY_CUSTOM_THEMES] = AppJson.encodeToString(ListSerializer(CustomTheme.serializer()), updated)
        }
    }

    internal suspend fun importCustomTheme(theme: CustomTheme, apply: Boolean): CustomTheme {
        var saved = theme
        store.edit { prefs ->
            val serializer = ListSerializer(CustomTheme.serializer())
            val current = themesForUpdate(prefs[KEY_CUSTOM_THEMES])
            saved = CustomThemeFile.resolveImport(theme, current)
            if (saved !in current) {
                prefs[KEY_CUSTOM_THEMES] = AppJson.encodeToString(serializer, current + saved)
                if (!apply) {
                    // A missing selection can match the ID in a file being saved for later.
                    if (prefs[KEY_THEME_ID] == saved.id) prefs.remove(KEY_THEME_ID)
                    if (prefs[KEY_DARK_THEME_ID] == saved.id) prefs.remove(KEY_DARK_THEME_ID)
                }
            }
            if (apply) prefs.applyManualTheme(saved.id)
        }
        return saved
    }

    suspend fun deleteCustomTheme(id: String) {
        store.edit { prefs ->
            val current = themesForUpdate(prefs[KEY_CUSTOM_THEMES])
            prefs[KEY_CUSTOM_THEMES] = AppJson.encodeToString(ListSerializer(CustomTheme.serializer()), current.filterNot { it.id == id })
            if (prefs[KEY_THEME_ID] == id) prefs.remove(KEY_THEME_ID)
            if (prefs[KEY_DARK_THEME_ID] == id) prefs.remove(KEY_DARK_THEME_ID)
        }
    }

    private fun themesForUpdate(raw: String?): List<CustomTheme> {
        if (raw.isNullOrEmpty()) return emptyList()
        return decodePrefsOrNull(raw, ListSerializer(CustomTheme.serializer()), "CustomThemes")
            ?: throw java.io.IOException("无法读取已有主题")
    }

    private fun <T> decodePrefsOrNull(value: String?, serializer: kotlinx.serialization.KSerializer<T>, label: String): T? {
        if (value.isNullOrBlank()) return null
        return runCatching { AppJson.decodeFromString(serializer, value) }
            .onFailure { e -> android.util.Log.w("AppearanceStore", "$label 解析失败", e) }
            .getOrNull()
    }

    private fun decodeThemeSchedule(raw: String?): ThemeScheduleRead {
        if (raw.isNullOrBlank()) return ThemeScheduleRead(ThemeScheduleConfig(), null)
        return runCatching {
            val decoded = AppJson.decodeFromString(ThemeScheduleConfig.serializer(), raw)
            val hasExplicitPolicy = AppJson.parseToJsonElement(raw).jsonObject.containsKey("autoPolicy")

            @Suppress("DEPRECATION")
            val migratedPolicy = if (hasExplicitPolicy) {
                decoded.autoPolicy
            } else if (decoded.enabled) {
                ThemeAutoPolicy.CUSTOM_TIME
            } else {
                ThemeAutoPolicy.OFF
            }
            decoded.copy(
                enabled = false,
                schemaVersion = ThemeScheduleConfig.CURRENT_SCHEMA_VERSION,
                autoPolicy = migratedPolicy,
            )
        }.fold(
            onSuccess = { ThemeScheduleRead(it, null) },
            onFailure = { error ->
                android.util.Log.w("AppearanceStore", "ThemeSchedule 解析失败；保留基础主题模式并停用自动策略", error)
                ThemeScheduleRead(
                    ThemeScheduleConfig(),
                    "ThemeSchedule parse failed: ${error.message ?: error.javaClass.simpleName}",
                )
            },
        )
    }

    private data class ThemeScheduleRead(
        val config: ThemeScheduleConfig,
        val diagnostic: String?,
    )

    companion object {
        /** 默认主题 id — 与 MainActivity/ThemeSection 保持一致(R-UI-03)。 */
        const val DEFAULT_THEME_ID = "mono"

        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_THEME_ID = stringPreferencesKey("theme_id")
        private val KEY_DARK_THEME_ID = stringPreferencesKey("dark_theme_id")
        private val KEY_THEME_SCHEDULE = stringPreferencesKey("theme_schedule_json")
        internal val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        private val KEY_FONT_SIZE_SCALE = stringPreferencesKey("font_size_scale")
        private val KEY_DEFAULT_HOME_PAGE = intPreferencesKey("default_home_page")
        private val KEY_DRAWER_HISTORY = stringPreferencesKey("drawer_chat_history")
        internal val KEY_HOME_LAYOUT_MODE = stringPreferencesKey("home_layout_mode")
        private val KEY_ONBOARDING_SHOWN = booleanPreferencesKey("onboarding_shown")
        private val KEY_ASR_TIP_SHOWN = booleanPreferencesKey("asr_tip_shown")
        private val KEY_CUSTOM_THEMES = stringPreferencesKey("custom_themes_json")
        private val KEY_CUSTOM_FONT_PATH = stringPreferencesKey("custom_font_path")
        private val KEY_CUSTOM_FONT_NAME = stringPreferencesKey("custom_font_display_name")
        internal val KEY_HIGH_CONTRAST = booleanPreferencesKey("high_contrast")
        internal val KEY_LIQUID_GLASS = booleanPreferencesKey("liquid_glass_enabled")
        internal val KEY_LIQUID_GLASS_MODE = stringPreferencesKey("liquid_glass_mode")
        internal val KEY_LAST_VISIBLE_GLASS_MODE = stringPreferencesKey("mu316_uisurface_last_visible_glass_mode")
        internal val KEY_LIQUID_GLASS_LEVEL = intPreferencesKey("liquid_glass_level")
        internal val KEY_LIQUID_GLASS_STRENGTH = intPreferencesKey("liquid_glass_strength")
        internal val KEY_LIQUID_GLASS_REFRACTION = booleanPreferencesKey("liquid_glass_refraction")
        private val KEY_LIQUID_GLASS_BLUR = intPreferencesKey("liquid_glass_blur")
        internal val KEY_LIQUID_GLASS_HIGHLIGHTS = booleanPreferencesKey("liquid_glass_highlights")
    }
}
