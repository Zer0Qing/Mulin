package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.tools.BrowserSearchEngine
import io.zer0.muse.tools.BrowserSettingsStore
import io.zer0.muse.tools.clearBrowserSiteData
import io.zer0.muse.ui.channel.Ui106ChannelsHeading
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import java.util.Date
import kotlinx.coroutines.launch

/**
 * 内置浏览器设置页（整改计划 第 2 条）。
 *
 * 三项都对应一个真实行为，不是把参数堆成页面：
 *  - **地址栏搜索**：以前地址栏不做检索，输入关键词会被当网址打开（`https://天气`）；
 *  - **接受 Cookies**：接 `BrowserManager.applyCookiePolicy()`，关掉只影响之后是否继续保存，
 *    不会顺手把已有登录态清掉 —— 那是下面那颗按钮的职责；
 *  - **清除 Cookies 与站点数据**：与会话浏览器共用
 *    `clearBrowserSiteData()` 一处定义，避免两处对「清除」各有理解。
 *
 * 状态取自 `BrowserSettingsStore.of(context)` 这个**全应用单例**：注册表里可能同时存在多个
 * `BrowserManager`（shared + 每会话各一个），各存一份内存态就会出现"改了却没生效"。
 */
@Composable
fun BrowserSettingsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { BrowserSettingsStore.of(context) }
    val engine by store.engine.collectAsStateWithLifecycle()
    val acceptCookies by store.acceptCookies.collectAsStateWithLifecycle()
    var showClearConfirm by rememberSaveable { mutableStateOf(false) }
    var showEngines by rememberSaveable { mutableStateOf(false) }
    val clearedAt by store.clearedAt.collectAsStateWithLifecycle()
    val automationAllowed by store.automationAllowed.collectAsStateWithLifecycle()
    var confirmAutomation by rememberSaveable { mutableStateOf(false) }
    var changingAutomation by remember { mutableStateOf(false) }
    val saveFailed = stringResource(R.string.common_save_failed)

    fun updateAutomation(allowed: Boolean) {
        if (changingAutomation) return
        changingAutomation = true
        scope.launch {
            try {
                store.setAutomationAllowed(allowed)
                confirmAutomation = false
            } catch (error: IllegalStateException) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Logger.w("BrowserSettings", "Unable to save browser access: ${error.javaClass.simpleName}")
                MuseToast.show(saveFailed)
            } finally {
                changingAutomation = false
            }
        }
    }

    SettingsSubPageScaffold(title = stringResource(R.string.settings_screen_browser), onBack = onBack) {
        item(key = "browser_search") {
            CardGroup(
                title = { Ui106ChannelsHeading(stringResource(R.string.ui106_channels_address_bar)) },
                footer = { Text(stringResource(R.string.settings_browser_search_hint)) },
            ) {
                navigationItem(
                    title = stringResource(R.string.settings_browser_search_title),
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.AddressBar),
                    value = browserEngineLabel(engine),
                    icon = MuseIcons.search,
                    onClick = { showEngines = true },
                )
            }
        }
        item(key = "browser_assistant_access") {
            CardGroup {
                switchItem(
                    key = "assistant_browser_access",
                    title = stringResource(R.string.ui107_connectors_browser_access),
                    checked = automationAllowed,
                    enabled = !changingAutomation,
                    onCheckedChange = { enabled ->
                        if (enabled) confirmAutomation = true else updateAutomation(false)
                    },
                )
            }
        }
        browserCookiesSection(
            acceptCookies = acceptCookies,
            clearedAt = clearedAt,
            onToggleCookies = { accept ->
                scope.launch {
                    try {
                        store.setAcceptCookies(accept)
                    } catch (error: RuntimeException) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        Logger.w("BrowserSettings", "Unable to save cookie policy: ${error.javaClass.simpleName}")
                        MuseToast.show(saveFailed)
                    }
                }
            },
            onRequestClear = { showClearConfirm = true },
        )
    }

    if (confirmAutomation) {
        val dismiss = { if (!changingAutomation) confirmAutomation = false }
        MuseDialog(
            title = stringResource(R.string.ui107_connectors_browser_access),
            content = { Text(stringResource(R.string.ui107_connectors_browser_effect)) },
            confirmText = stringResource(R.string.ui107_connectors_enable),
            confirmEnabled = !changingAutomation,
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = dismiss,
            onDismiss = dismiss,
            onConfirm = { updateAutomation(true) },
        )
    }

    if (showEngines) {
        MuseSelectionSheet(
            title = stringResource(R.string.settings_browser_search_title),
            onDismissRequest = { showEngines = false },
        ) {
            val dismiss = LocalMuseSheetDismiss.current ?: { showEngines = false }
            Column(
                Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                BrowserSearchEngine.entries.forEach { candidate ->
                    val selected = candidate == engine
                    MuseChoiceRow(
                        title = browserEngineLabel(candidate),
                        selected = selected,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        scope.launch {
                            try {
                                store.setEngine(candidate)
                                dismiss()
                            } catch (error: RuntimeException) {
                                if (error is kotlinx.coroutines.CancellationException) throw error
                                MuseToast.show(saveFailed)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        BrowserSiteDataDialog(
            clearSiteData = {
                clearBrowserSiteData().also { cleared ->
                    if (cleared) {
                        try {
                            store.recordSiteDataCleared()
                        } catch (error: IllegalStateException) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            Logger.w("BrowserSettings", "Unable to save website data removal time: ${error.javaClass.simpleName}")
                        }
                    }
                }
            },
            onDismiss = { showClearConfirm = false },
        )
    }
}

@Composable
internal fun BrowserSiteDataDialog(clearSiteData: suspend () -> Boolean = { clearBrowserSiteData() }, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clearedText = stringResource(R.string.ux89_web_clear_browser_done)
    var clearing by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    val dismiss: () -> Unit = { if (!clearing) onDismiss() }
    MuseDialog(
        onDismissRequest = dismiss,
        title = stringResource(R.string.ux89_web_clear_browser_data),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                Text(stringResource(R.string.ux89_web_clear_browser_confirm))
                if (clearing || unconfirmed) {
                    Text(
                        stringResource(
                            if (clearing) R.string.ux89_web_clear_browser_active else R.string.ux89_web_clear_browser_unconfirmed,
                        ),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmText = stringResource(if (unconfirmed) R.string.ux89_web_clear_browser_retry else R.string.ux89_web_clear_browser_action),
        confirmEnabled = !clearing,
        destructive = true,
        onConfirm = {
            if (!clearing) {
                clearing = true
                unconfirmed = false
                scope.launch {
                    try {
                        if (clearSiteData()) {
                            MuseToast.show(clearedText)
                            onDismiss()
                        } else {
                            unconfirmed = true
                        }
                    } catch (error: RuntimeException) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        Logger.w("BrowserSettings", "Unable to clear website data: ${error.javaClass.simpleName}")
                        unconfirmed = true
                    } finally {
                        clearing = false
                    }
                }
            }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = dismiss,
    )
}

private fun LazyListScope.browserCookiesSection(
    acceptCookies: Boolean,
    clearedAt: Long,
    onToggleCookies: (Boolean) -> Unit,
    onRequestClear: () -> Unit,
) {
    item(key = "browser_cookies") {
        CardGroup(
            title = { Ui106ChannelsHeading(stringResource(R.string.ui106_channels_site_data)) },
            footer = if (clearedAt > 0) {
                {
                    Text(
                        text = stringResource(
                            R.string.ui106_channels_site_data_cleared,
                            MuseDateFormats.dateTimeShort().format(Date(clearedAt)),
                        ),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            } else {
                null
            },
        ) {
            switchItem(
                key = "browser_accept_cookies",
                title = stringResource(R.string.settings_browser_accept_cookies),
                checked = acceptCookies,
                onCheckedChange = onToggleCookies,
            )
            destructiveItem(
                key = "browser_clear_data",
                title = stringResource(R.string.ux89_web_clear_browser_data),
                onClick = onRequestClear,
            )
        }
    }
}

/**
 * 引擎显示名一律走字符串资源：这里曾直接写 `"必应"`/`"百度"` 之类的中文字面量，
 * 那既过不了 `hardcoded_cjk`（UI 上出现的文字必须在资源里），也没法跟着用户语言切换。
 */
@Composable
private fun browserEngineLabel(engine: BrowserSearchEngine): String = stringResource(
    when (engine) {
        BrowserSearchEngine.BING -> R.string.settings_browser_engine_bing
        BrowserSearchEngine.BAIDU -> R.string.settings_browser_engine_baidu
        BrowserSearchEngine.SOGOU -> R.string.settings_browser_engine_sogou
        BrowserSearchEngine.THREE_SIX_ZERO -> R.string.settings_browser_engine_360
        BrowserSearchEngine.GOOGLE -> R.string.settings_browser_engine_google
        BrowserSearchEngine.DUCKDUCKGO -> R.string.settings_browser_engine_duckduckgo
    },
)
