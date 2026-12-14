package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UserBubblePart
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.agentbot.AgentMessageBubble
import io.zer0.muse.ui.agentbot.AgentStreamingBubble
import io.zer0.muse.ui.common.chat.LocalMoodCardHasCustomBackdrop
import io.zer0.muse.ui.groupchat.GroupChatLiveReply
import io.zer0.muse.ui.groupchat.GroupChatMessageBubble
import io.zer0.muse.ui.groupchat.GroupLiveReply
import io.zer0.muse.ui.settings.BubblePreviewPanel
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleRoleStyle
import io.zer0.muse.ui.theme.BubbleSkin
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatTextColorRenderingDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun appearancePreviewAndRealMessagesUseEachSlotsSavedColorWithoutReplacingTheBubbleSurface() {
        compose.setContent {
            ChatColorFrame {
                BubblePreviewPanel(custom)
                SampleChatMessage(MessageRole.USER, USER_BODY, custom)
                SampleChatMessage(MessageRole.ASSISTANT, ASSISTANT_BODY, custom)
            }
        }
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.withAppLanguage("zh-CN").resources
        val previewUser = resources.getString(R.string.settings_preview_user_bubble)
        val previewAssistant = resources.getString(R.string.settings_preview_assistant_bubble)
        for (body in listOf(previewUser, USER_BODY)) {
            val pixels = pixels(body)
            pixels.assertContainsInk(body, USER_INK)
            pixels.assertDominantNear(body, BLACK)
        }
        for (body in listOf(previewAssistant, ASSISTANT_BODY)) {
            val pixels = pixels(body)
            pixels.assertContainsInk(body, ASSISTANT_INK)
            pixels.assertDominantNear(body, WHITE)
        }
        exportFrame("preview-and-chat-zh")
    }

    @Test
    fun historySplitBubblesAndLiveRepliesUseTheSameSlotsInChatBotAndGroup() {
        var conversation by mutableStateOf(ColorConversation.CHAT)
        var live by mutableStateOf(false)
        val split = custom.copy(showAssistantReplyBubbles = true)
        compose.setContent {
            ChatColorFrame {
                val prefs = if (live) custom else split
                when (conversation) {
                    ColorConversation.CHAT -> {
                        if (!live) SampleChatMessage(MessageRole.USER, userBody, prefs, parts = userParts)
                        SampleChatMessage(MessageRole.ASSISTANT, if (live) LIVE_BODY else splitReply, prefs, streaming = live)
                    }
                    ColorConversation.BOT -> {
                        if (live) {
                            AgentStreamingBubble(AgentBotUiState.StreamingBubble(active = true, text = LIVE_BODY), chatPreferences = prefs)
                        } else {
                            SampleBotMessage(AgentBotUiState.Role.USER, userBody, prefs, parts = userParts)
                            SampleBotMessage(AgentBotUiState.Role.BOT, splitReply, prefs)
                        }
                    }
                    ColorConversation.GROUP -> {
                        if (live) {
                            GroupChatLiveReply(
                                GroupLiveReply("speaker", null, GROUP_NAME, 1L, false, null, null, LIVE_BODY),
                                prefs,
                            )
                        } else {
                            GroupChatMessageBubble(groupMessage("user", USER_BODY), emptyList(), prefs)
                            GroupChatMessageBubble(groupMessage("assistant", splitReply), emptyList(), prefs)
                        }
                    }
                }
            }
        }
        for (source in ColorConversation.entries) {
            compose.runOnUiThread {
                conversation = source
                live = false
            }
            pixels(USER_BODY).assertContainsInk("$source user", USER_INK)
            if (source != ColorConversation.GROUP) pixels(USER_SECOND).assertContainsInk("$source second user bubble", USER_INK)
            pixels(REPLY_FIRST).assertContainsInk("$source first reply bubble", ASSISTANT_INK)
            pixels(REPLY_SECOND).assertContainsInk("$source second reply bubble", ASSISTANT_INK)
            if (source == ColorConversation.GROUP) exportFrame("group-split-zh")

            compose.runOnUiThread { live = true }
            // Streaming Markdown is parsed asynchronously after the next frame.
            compose.waitUntil(10_000) {
                compose.onNodeWithText(LIVE_BODY, useUnmergedTree = true).isDisplayed()
            }
            pixels(LIVE_BODY).assertContainsInk("$source live reply", ASSISTANT_INK)
        }
    }

    @Test
    fun autoUsesActualSkinSurfacesAndBubblelessWallpaperRemainsReadableInHighContrast() {
        var wallpaper by mutableStateOf<SampleWallpaper?>(null)
        var highContrast by mutableStateOf(false)
        var bodyMode by mutableStateOf(ChatTextColorMode.AUTO)
        val skinStyles = BubbleRole.entries.associateWith { role ->
            if (role == BubbleRole.USER) {
                BubbleRoleStyle(surfaceArgb = 0xFFFFFFFF, contentArgb = 0xFF000000)
            } else {
                BubbleRoleStyle(surfaceArgb = 0xFF000000, contentArgb = 0xFFFFFFFF)
            }
        }
        val skin = BubbleSkin(id = "chat-color-test", name = "明暗气泡", light = skinStyles, dark = skinStyles)
        compose.setContent {
            val current = wallpaper
            val prefs = base.copy(
                userTextColorMode = ChatTextColorMode.AUTO,
                assistantTextColorMode = bodyMode,
                assistantTextColorArgb = MID_GRAY,
                assistantBubbleless = current != null,
            )
            ChatColorFrame(wallpaper = current, highContrast = highContrast) {
                if (current == null) SampleChatMessage(MessageRole.USER, USER_BODY, prefs, skin = skin)
                SampleChatMessage(MessageRole.ASSISTANT, ASSISTANT_BODY, prefs, skin = skin, wallpaper = current)
            }
        }
        val user = pixels(USER_BODY)
        user.assertDominantNear("light skin", WHITE)
        user.assertContrast("light skin", 4.5)
        val assistant = pixels(ASSISTANT_BODY)
        assistant.assertDominantNear("dark skin", BLACK)
        assistant.assertContrast("dark skin", 4.5)

        for (surface in SampleWallpaper.entries) {
            compose.runOnUiThread { wallpaper = surface }
            pixels(ASSISTANT_BODY).assertContrast("${surface.name} wallpaper", 4.5)
            exportFrame("wallpaper-${surface.name.lowercase()}-zh")
        }
        compose.runOnUiThread {
            bodyMode = ChatTextColorMode.CUSTOM
            highContrast = true
        }
        pixels(ASSISTANT_BODY).assertContrast("high contrast custom gray over dark wallpaper", 7.0)
        exportFrame("wallpaper-high-contrast-zh")
        compose.runOnUiThread { highContrast = false }
        pixels(ASSISTANT_BODY).assertContainsInk("custom preference after disabling high contrast", MID_GRAY)
    }

    @Test
    fun lowContrastCustomColorRetainsTheInkWhileCodeModelAndGroupIdentityKeepTheirColors() {
        var prefs by mutableStateOf(base.copy(assistantBubbleColorArgb = WHITE, showModelName = true))
        var group by mutableStateOf(false)
        val code = "val sample = 42"
        val model = "示例模型"
        val system = "系统提示已就绪"
        compose.setContent {
            ChatColorFrame {
                if (group) {
                    GroupChatMessageBubble(groupMessage("assistant", ASSISTANT_BODY), emptyList(), prefs)
                    GroupChatMessageBubble(groupMessage("system", system), emptyList(), prefs)
                } else {
                    SampleChatMessage(MessageRole.ASSISTANT, "$ASSISTANT_BODY\n\n```kotlin\n$code\n```", prefs, model = model)
                }
            }
        }
        val unchangedCode = pixels(code)
        val unchangedModel = pixels(model, substring = true)
        val themePreferences = prefs
        val selected = themePreferences.copy(assistantTextColorMode = ChatTextColorMode.CUSTOM, assistantTextColorArgb = WHITE)
        compose.runOnUiThread { prefs = selected }
        pixels(ASSISTANT_BODY).apply {
            assertContainsInk("white custom body", WHITE)
            assertContrast("white custom body with contrast backing", 4.5)
        }
        assertEquals("syntax highlighter pixels", unchangedCode, pixels(code))
        assertEquals("model name pixels", unchangedModel, pixels(model, substring = true))
        exportFrame("custom-contrast-zh")

        compose.runOnUiThread {
            group = true
            prefs = themePreferences
        }
        val unchangedIdentity = pixels(GROUP_NAME, substring = true)
        val unchangedSystem = pixels(system)
        compose.runOnUiThread { prefs = selected }
        assertEquals("group identity pixels", unchangedIdentity, pixels(GROUP_NAME, substring = true))
        assertEquals("system message pixels", unchangedSystem, pixels(system))
    }

    private fun pixels(text: String, substring: Boolean = false): ChatColorPixels = chatColorPixels(
        compose.onNodeWithText(text, substring = substring, useUnmergedTree = true).assertIsDisplayed(),
    )

    private fun exportFrame(name: String) = exportChatTextColorCapture(name, compose.onNodeWithTag(FRAME))
}

private enum class ColorConversation { CHAT, BOT, GROUP }

private enum class SampleWallpaper(val dark: Boolean, val start: Int, val end: Int) {
    LIGHT(false, 0xFFFFF5DD.toInt(), 0xFFF2DFBC.toInt()),
    DARK(true, 0xFF202835.toInt(), 0xFF141A21.toInt()),
}

@Composable
private fun ChatColorFrame(wallpaper: SampleWallpaper? = null, highContrast: Boolean = false, content: @Composable () -> Unit) {
    RuntimeLocaleProvider("zh-CN") {
        MuseTheme(darkTheme = false, highContrast = highContrast) {
            Box(Modifier.safeDrawingPadding().fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().testTag(FRAME).background(MaterialTheme.colorScheme.background)) {
                    if (wallpaper != null) {
                        val image = remember(wallpaper) {
                            val width = 96
                            val height = 64
                            val pixels = IntArray(width * height) { index ->
                                val shade = (index / width).toFloat() / (height - 1)
                                ColorUtils.blendARGB(wallpaper.start, wallpaper.end, shade)
                            }
                            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
                        }
                        Image(
                            image,
                            contentDescription = null,
                            modifier = Modifier.matchParentSize(),
                            contentScale = ContentScale.FillBounds,
                        )
                    }
                    CompositionLocalProvider(LocalMoodCardHasCustomBackdrop provides (wallpaper != null)) {
                        Column(
                            Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MusePaddings.auxGap),
                        ) { content() }
                    }
                }
            }
        }
    }
}

@Composable
private fun SampleChatMessage(
    role: MessageRole,
    body: String,
    preferences: ChatPreferences,
    streaming: Boolean = false,
    model: String? = null,
    parts: List<UserBubblePart> = emptyList(),
    skin: BubbleSkin? = null,
    wallpaper: SampleWallpaper? = null,
) {
    val message = remember(role, body, parts) { UIMessage(role = role, content = body, userBubbles = parts) }
    MessageBubble(
        msg = message,
        isStreaming = streaming,
        isLastAssistant = role == MessageRole.ASSISTANT,
        isTranslating = false,
        onEdit = null,
        onQuote = {},
        onRegenerate = null,
        onTranslate = {},
        modelName = model,
        chatPrefs = preferences,
        showAvatar = false,
        showTimestamp = false,
        bubbleSkin = skin,
        hasBackgroundImage = wallpaper != null,
        backgroundIsDark = wallpaper?.dark == true,
    )
}

@Composable
private fun SampleBotMessage(
    role: AgentBotUiState.Role,
    body: String,
    preferences: ChatPreferences,
    parts: List<UserBubblePart> = emptyList(),
) {
    AgentMessageBubble(
        message = AgentBotUiState.PublishedMessage("bot-${role.name}", role, body, createdAt = 1L, userBubbles = parts),
        reactions = emptyList(),
        onDelete = {},
        onReact = {},
        onRemoveReaction = {},
        readOnly = true,
        chatPreferences = preferences,
    )
}

private fun groupMessage(role: String, body: String) = GroupChatMessageEntity(
    id = "group-$role",
    chatId = "synthetic-chat",
    senderType = role,
    senderId = role,
    senderName = if (role == "assistant") GROUP_NAME else "群聊记录",
    body = body,
    messageType = if (role == "system") "system" else "normal",
)

private const val FRAME = "chat-text-color-fixture"
private const val USER_BODY = "请记下窗边那盆薄荷。"
private const val USER_SECOND = "明早出门前再浇水。"
private const val ASSISTANT_BODY = "已记下。明早看看盆土，再决定浇多少水。"
private const val REPLY_FIRST = "先摸一摸盆土。"
private const val REPLY_SECOND = "土干了就浇透。"
private const val LIVE_BODY = "盆土如果还潮，可以晚一点浇。"
private const val GROUP_NAME = "园艺助手"
private val splitReply = "$REPLY_FIRST$REPLY_SECOND"
private val userParts = listOf(UserBubblePart(USER_BODY, 0, 0), UserBubblePart(USER_SECOND, 0, 0))
private val userBody = userParts.joinToString("\n\n", transform = UserBubblePart::content)
private val BLACK = 0xFF000000.toInt()
private val WHITE = 0xFFFFFFFF.toInt()
private val MID_GRAY = 0xFF777777.toInt()
private val USER_INK = 0xFFF590CC.toInt()
private val ASSISTANT_INK = 0xFF162D86.toInt()
private val base = ChatPreferences(
    showUserAvatar = false,
    showUserName = false,
    showAssistantName = false,
    quickActionCopy = false,
    quickActionTranslate = false,
    quickActionShare = false,
    quickActionRegenerate = false,
)
private val custom = base.copy(
    userBubbleColorArgb = BLACK,
    assistantBubbleColorArgb = WHITE,
    userTextColorMode = ChatTextColorMode.CUSTOM,
    assistantTextColorMode = ChatTextColorMode.CUSTOM,
    userTextColorArgb = USER_INK,
    assistantTextColorArgb = ASSISTANT_INK,
)
