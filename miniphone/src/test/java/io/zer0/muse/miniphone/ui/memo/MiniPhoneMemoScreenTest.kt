package io.zer0.muse.miniphone.ui.memo

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import io.zer0.muse.miniphone.data.db.entity.MpMemoEntity
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 备忘录页：状态由可替换的 Flow 与回调驱动，不碰 Room。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MiniPhoneMemoScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val rows = MutableStateFlow(emptyList<MpMemoEntity>())
    private val saved = mutableListOf<String>()
    private val deleted = mutableListOf<String>()
    private var backClicks = 0

    private fun render() {
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                MiniPhoneMemoScreen(
                    memoFlow = rows,
                    namesById = mapOf("c1" to "阿离"),
                    onSave = { memo ->
                        saved += memo.content.trim()
                        rows.value = rows.value.filterNot { it.id == memo.id } + memo.copy(content = memo.content.trim())
                        true
                    },
                    onDelete = { id ->
                        deleted += id
                        rows.value = rows.value.filterNot { it.id == id }
                    },
                    onBack = { backClicks += 1 },
                )
            }
        }
    }

    @Test
    fun `空态提示可见`() {
        render()
        compose.onNodeWithTag(MiniPhoneMemoTags.EMPTY).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneMemoTags.PAGE).assertIsDisplayed()
    }

    @Test
    fun `输入一条后出现并可删除`() {
        render()
        compose.onNodeWithTag(MiniPhoneMemoTags.INPUT).performTextInput("  记得买伞  ")
        compose.onNodeWithTag(MiniPhoneMemoTags.ADD).performClick()
        compose.waitForIdle()
        val id = rows.value.single().id
        compose.onNodeWithTag(MiniPhoneMemoTags.row(id)).assertIsDisplayed()
        assertEquals(listOf("记得买伞"), saved)
        compose.onNodeWithTag(MiniPhoneMemoTags.delete(id)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MiniPhoneMemoTags.EMPTY).assertIsDisplayed()
        assertEquals(listOf(id), deleted)
    }

    @Test
    fun `空白输入不写入`() {
        render()
        compose.onNodeWithTag(MiniPhoneMemoTags.INPUT).performTextInput("   ")
        compose.onNodeWithTag(MiniPhoneMemoTags.ADD).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(MiniPhoneMemoTags.EMPTY).assertIsDisplayed()
        assertEquals(0, saved.size)
    }

    @Test
    fun `个人备忘和角色备忘分开显示`() {
        rows.value = listOf(
            MpMemoEntity("private", "", "独立记录", 1, 1),
            MpMemoEntity("character", "c1", "角色记录", 1, 1),
        )
        render()
        compose.onNodeWithTag(MiniPhoneMemoTags.row("private")).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneMemoTags.row("character")).assertDoesNotExist()
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val personal = context.getString(io.zer0.muse.miniphone.R.string.mp_memo_personal)
        val expand = SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)
        val collapse = SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)
        val trigger = compose.onNode(hasText(personal) and expand)
        trigger.performSemanticsAction(SemanticsActions.Expand)
        compose.onNodeWithText("阿离").assertIsDisplayed()
        compose.onNode(hasText(personal) and collapse).performSemanticsAction(SemanticsActions.Collapse)
        compose.onNodeWithText("阿离").assertDoesNotExist()
        trigger.performClick()
        compose.onNodeWithText("阿离").performClick()
        compose.onNode(hasText("阿离") and expand).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneMemoTags.row("private")).assertDoesNotExist()
        compose.onNodeWithTag(MiniPhoneMemoTags.row("character")).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneMemoTags.INPUT).performTextInput("草稿")
        compose.onNodeWithText("阿离").assertIsNotEnabled()
        compose.onNode(hasText("阿离") and expand).assertDoesNotExist()
    }

    @Test
    fun `点返回触发回调`() {
        render()
        compose.onNodeWithTag(MiniPhoneMemoTags.BACK).performClick()
        assertEquals(1, backClicks)
    }
}
