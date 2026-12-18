@file:Suppress("FunctionNaming", "LongMethod")

package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

// ──────────────────────────────────────────────────────────────────────────────
// 子页 5: 高级
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 高级子页 — 自定义请求 / 标签。
 *
 * 注:助手背景图/透明度/渐变设置已移除(无渲染消费端,半成品原则)。
 */
@Composable
fun AssistantAdvancedPage(assistantId: String, onOpenCollaboration: (() -> Unit)? = null, onBack: () -> Unit) {
    AssistantAdvancedPage(assistantId, onOpenCollaboration, onOpenChannels = null, onBack = onBack)
}

@Composable
fun AssistantAdvancedPage(
    assistantId: String,
    onOpenCollaboration: (() -> Unit)? = null,
    onOpenChannels: ((String) -> Unit)?,
    onOpenModelManagement: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val assistantResult = rememberUi106AssistantResult(assistantId)
    val assistant = assistantResult?.getOrNull()
    val scope = rememberCoroutineScope()
    val update = rememberAssistantUpdater(assistantId)

    AssistantTextEditorScaffold(
        assistant = assistant,
        section = AssistantTextSection.ADVANCED,
        title = stringResource(R.string.ui106_assistant_model_advanced),
        onBack = onBack,
    ) { editor ->
        val a = assistant
        if (a == null || editor == null) {
            item { Ui106AssistantUnavailable(assistantResult) }
            return@AssistantTextEditorScaffold
        }
        item(key = "assistant_model_settings") {
            Ui106AssistantModelSection(a, editor, update, onOpenModelManagement)
        }
        if (onOpenModelManagement != null || onOpenChannels != null) {
            item(key = "assistant_connections") {
                CardGroup {
                    if (onOpenModelManagement != null) {
                        item(
                            onClick = onOpenModelManagement,
                            leadingContent = { Icon(MuseIcons.sparkle, null, Modifier.size(MuseIconSizes.iconMedium)) },
                            headlineContent = { Text(stringResource(R.string.ui107_assistant_manage_models)) },
                            trailingContent = { ChevronRight() },
                        )
                    }
                    if (onOpenChannels != null) {
                        assistantChannelsRow { onOpenChannels(a.id) }
                    }
                }
            }
        }
        // 卡片组 1: 自定义请求
        // v2.x: 动效补齐 — 卡片组入场(令牌 animateItem)
        item {
            Box(museAnimateItem()) {
                CardGroup {
                    item(
                        headlineContent = {
                            AssistantDraftTextField(
                                editor,
                                AssistantTextField.HEADERS,
                                label = R.string.assistant_detail_custom_headers_label,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 2),
                            )
                        },
                    )
                    item(
                        headlineContent = {
                            AssistantDraftTextField(
                                editor,
                                AssistantTextField.BODY,
                                label = R.string.assistant_detail_custom_bodies_label,
                                modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 2),
                            )
                        },
                    )
                }
            }
        }
        // 卡片组 3: 标签
        // v2.x: 动效补齐 — 卡片组入场(令牌 animateItem)
        item {
            Box(museAnimateItem()) {
                CardGroup {
                    item(
                        headlineContent = {
                            AssistantDraftTextField(
                                editor,
                                AssistantTextField.TAGS,
                                label = R.string.assistant_detail_tags_label,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        },
                    )
                }
            }
        }
        // 卡片组 2: 多 Agent 能力标签
        // v2.x: 动效补齐 — 能力标签卡片入场(令牌 animateItem)
        item {
            Box(museAnimateItem()) {
                AssistantCapabilitySection(a, onOpenCollaboration)
            }
        }
        // 卡片组 3: v1.97 正则替换规则
        // v2.x: 动效补齐 — 正则规则卡片入场(令牌 animateItem)
        item {
            Box(museAnimateItem()) {
                AssistantRegexRulesSection(a, scope)
            }
        }
    }
}

internal fun CardGroupScope.assistantChannelsRow(onClick: () -> Unit) {
    item(
        onClick = onClick,
        leadingContent = { Icon(MuseIcons.link, null, Modifier.size(MuseIconSizes.iconMedium)) },
        headlineContent = { Text(stringResource(R.string.ui107_assistant_channels)) },
        trailingContent = { ChevronRight() },
    )
}
