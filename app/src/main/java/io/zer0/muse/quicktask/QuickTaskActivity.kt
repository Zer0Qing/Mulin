package io.zer0.muse.quicktask

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.rememberAppFontFamily
import io.zer0.muse.ui.theme.rememberEffectiveThemeDecision
import io.zer0.muse.util.AppLocales
import io.zer0.muse.util.withAppLanguage
import org.koin.compose.koinInject
import org.koin.core.context.GlobalContext

internal class QuickTaskRequests : androidx.lifecycle.ViewModel() {
    val incoming = mutableStateListOf<Intent>()
}

internal class QuickTaskActivity : ComponentActivity() {
    private val requests by viewModels<QuickTaskRequests>()
    private val incoming get() = requests.incoming

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("quick_task_pending", incoming.isNotEmpty())
        super.onSaveInstanceState(outState)
    }

    override fun attachBaseContext(newBase: Context) {
        val settings = GlobalContext.getOrNull()?.get<SettingsRepository>()
        super.attachBaseContext(newBase.withAppLanguage(settings?.getLanguageSync() ?: AppLocales.SYSTEM))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            incoming.add(intent)
        } else if (savedInstanceState.getBoolean("quick_task_pending") && incoming.isEmpty()) {
            io.zer0.muse.ui.common.feedback.MuseToast.show(getString(io.zer0.muse.R.string.files_share_interrupted))
        }
        setContent {
            val settings = koinInject<SettingsRepository>()
            val themeId by settings.themeIdFlow.collectAsStateWithLifecycle(initialValue = AppearanceSettingsStore.DEFAULT_THEME_ID)
            val fontScale by settings.fontSizeScaleFlow.collectAsStateWithLifecycle(initialValue = "medium")
            val highContrast by settings.highContrastFlow.collectAsStateWithLifecycle(initialValue = false)
            val dynamicColor by settings.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = false)
            val customThemes by settings.customThemesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
            val dark = rememberEffectiveThemeDecision(settings, isSystemInDarkTheme()).isDark
            MuseTheme(
                darkTheme = dark,
                themeId = themeId,
                fontSizeScale = fontScale,
                highContrast = highContrast,
                dynamicColor = dynamicColor,
                customThemes = customThemes,
                bodyFontFamily = rememberAppFontFamily(settings),
            ) {
                QuickTaskScreen(
                    initialIntent = incoming.firstOrNull(),
                    platform = platform,
                    store = store,
                    onIntentConsumed = { if (incoming.firstOrNull() === it) incoming.removeAt(0) },
                    onBack = ::finish,
                )
                io.zer0.muse.ui.common.feedback.MuseToastHost()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incoming.add(intent)
    }

    private val platform by lazy { QuickTaskPlatform(this) }
    private val store by lazy { QuickTaskStore(this) }

    companion object {
        const val EXTRA_TEMPLATE_ID = "io.zer0.muse.extra.QUICK_TASK_TEMPLATE"
        const val EXTRA_RECEIPT_ID = "io.zer0.muse.extra.QUICK_TASK_RECEIPT"
        const val EXTRA_SAMPLE = "io.zer0.muse.extra.QUICK_TASK_SAMPLE"
        const val EXTRA_INBOX = "io.zer0.muse.extra.QUICK_TASK_INBOX"
        const val EXTRA_MATERIAL_ID = "io.zer0.muse.extra.QUICK_TASK_MATERIAL"

        fun openSample(context: Context) {
            context.startActivity(Intent(context, QuickTaskActivity::class.java).putExtra(EXTRA_SAMPLE, true))
        }

        fun open(context: Context, receiptId: String? = null) {
            context.startActivity(
                Intent(context, QuickTaskActivity::class.java).apply {
                    if (receiptId != null) putExtra(EXTRA_RECEIPT_ID, receiptId)
                },
            )
        }

        fun openInbox(context: Context, materialId: String? = null) {
            context.startActivity(
                Intent(context, QuickTaskActivity::class.java).apply {
                    putExtra(EXTRA_INBOX, true)
                    if (materialId != null) putExtra(EXTRA_MATERIAL_ID, materialId)
                },
            )
        }
    }
}
