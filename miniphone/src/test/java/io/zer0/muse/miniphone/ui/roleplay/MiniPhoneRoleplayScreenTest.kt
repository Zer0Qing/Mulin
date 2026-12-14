package io.zer0.muse.miniphone.ui.roleplay

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.entity.MpRpEndingEntity
import io.zer0.muse.miniphone.data.db.entity.MpRpSaveEntity
import io.zer0.muse.miniphone.data.db.entity.MpRpScriptEntity
import io.zer0.muse.miniphone.data.roleplay.MpRoleplayState
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 跑团页：剧本、存档与结局全部由 Flow 与回调驱动，不碰 Room。 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MiniPhoneRoleplayScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val scripts = MutableStateFlow(emptyList<MpRpScriptEntity>())
    private val saves = MutableStateFlow(emptyList<MpRpSaveEntity>())
    private val endings = MutableStateFlow(emptyList<MpRpEndingEntity>())
    private val created = mutableListOf<Pair<String, String>>()
    private val updated = mutableListOf<Triple<String, String, String>>()
    private val deletedScripts = mutableListOf<String>()
    private val started = mutableListOf<Triple<String, String, String>>()
    private val advanced = mutableListOf<Pair<String, String>>()
    private val concluded = mutableListOf<String>()
    private val deletedSaves = mutableListOf<String>()
    private var backClicks = 0

    private fun text(res: Int, vararg format: String): String = ApplicationProvider.getApplicationContext<Context>().getString(res, *format)

    private fun script(id: String = "s1", title: String = "雾港", body: String = "午夜抵达") = MpRpScriptEntity(
        id = id,
        title = title,
        body = body,
        createdAt = 1,
        updatedAt = 1,
    )

    private fun save(id: String = "v1", scriptId: String = "s1") = MpRpSaveEntity(
        id = id,
        scriptId = scriptId,
        title = "第一次冒险",
        stateJson = MpRoleplayState("c1", "你抵达车站。", emptyList()).toJson(),
        turn = 2,
        updatedAt = 1,
    )

    private fun ending(id: String = "e1", scriptId: String = "s1", saveId: String = "v1") = MpRpEndingEntity(
        id = id,
        scriptId = scriptId,
        saveId = saveId,
        title = "末班车",
        text = "雾散了",
        createdAt = 1,
    )

    private fun render(
        failWrite: Boolean = false,
        fontScale: Float? = null,
        deleteScript: suspend (MpRpScriptEntity) -> Boolean = { true },
        deleteSave: suspend (MpRpSaveEntity) -> Boolean = { true },
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                MiniPhoneTheme(darkTheme = false) {
                    MiniPhoneRoleplayScreen(
                        scripts = scripts,
                        characters = listOf(MpCharacter(id = "c0", name = "小聆"), MpCharacter(id = "c1", name = "阿离")),
                        savesFor = { scriptId -> saves.map { rows -> rows.filter { it.scriptId == scriptId } } },
                        endingsFor = { scriptId -> endings.map { rows -> rows.filter { it.scriptId == scriptId } } },
                        onCreateScript = { title, body ->
                            if (failWrite) error("保存失败")
                            created += title to body
                        },
                        onUpdateScript = { id, title, body -> updated += Triple(id, title, body) },
                        onDeleteScript = {
                            deletedScripts += it.id
                            deleteScript(it)
                        },
                        onStartRun = { scriptId, characterId, title -> started += Triple(scriptId, characterId, title) },
                        onAdvance = { saveId, action -> advanced += saveId to action },
                        onConclude = { concluded += it },
                        onDeleteSave = {
                            deletedSaves += it.id
                            deleteSave(it)
                        },
                        onBack = { backClicks += 1 },
                        onFork = { _, _, _ -> },
                    )
                }
            }
        }
    }

    private fun waitUntilTag(tag: String) {
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun scrollToTag(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo()
    }

    /** 屏幕外的节点点下去会落在可见区之外：先滚进可见区再点，点的才是用户真能点到的东西。 */
    private fun clickTag(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun clickScriptMenu(id: String, action: String) {
        clickTag(MiniPhoneRoleplayTags.scriptMenu(id))
        clickTag(action)
    }

    private fun askToDeleteScript(id: String) = clickScriptMenu(id, MiniPhoneRoleplayTags.deleteScript(id))

    private fun openNewScript() = compose.onNodeWithTag(MiniPhoneRoleplayTags.NEW_SCRIPT).performClick()

    private fun dismissEditor() = clickTag(MiniPhoneRoleplayTags.CANCEL_EDIT)

    private fun assertEditableValue(tag: String, value: String) {
        compose.onNodeWithTag(tag).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value)))
    }

    @Test
    @Config(qualifiers = "en-rUS-w240dp-h720dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextKeepsScriptMenuSeparateFromStartAndConfirmationReachable() {
        val title = "The last train through the valley at midnight"
        scripts.value = listOf(script(title = title))
        render(fontScale = 2f)
        waitUntilTag(MiniPhoneRoleplayTags.startRun("s1"))
        val start = compose.onNodeWithTag(MiniPhoneRoleplayTags.startRun("s1"))
        val menu = compose.onNodeWithTag(MiniPhoneRoleplayTags.scriptMenu("s1"))
        menu.performScrollTo().assertIsDisplayed()
        val startBounds = start.getUnclippedBoundsInRoot()
        val menuBounds = menu.getUnclippedBoundsInRoot()
        assertTrue("start=$startBounds menu=$menuBounds", menuBounds.bottom <= startBounds.top)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.deleteScript("s1")).assertDoesNotExist()
        askToDeleteScript("s1")
        compose.onNodeWithText(text(R.string.mp_rp_delete_target, title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_CONFIRM).performScrollTo().assertIsDisplayed()
        clickTag(MiniPhoneRoleplayTags.DELETE_CANCEL)
        assertTrue(deletedScripts.isEmpty())
    }

    @Test
    fun failedCreatePreservesBothDraftFields() {
        render(failWrite = true)
        openNewScript()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.TITLE_INPUT).performTextInput("标题")
        compose.onNodeWithTag(MiniPhoneRoleplayTags.BODY_INPUT).performTextInput("正文")
        clickTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT)
        compose.waitForIdle()
        assertEditableValue(MiniPhoneRoleplayTags.TITLE_INPUT, "标题")
        assertEditableValue(MiniPhoneRoleplayTags.BODY_INPUT, "正文")
        assertEquals(0, created.size)
    }

    @Test
    fun switchingScriptRequiresConsentAndDeletingActiveScriptKeepsANewDraft() {
        scripts.value = listOf(script())
        render()
        waitUntilTag(MiniPhoneRoleplayTags.scriptMenu("s1"))
        openNewScript()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.TITLE_INPUT).performTextInput("草稿")
        dismissEditor()
        clickScriptMenu("s1", MiniPhoneRoleplayTags.editScript("s1"))
        compose.onNodeWithText(text(R.string.mp_cancel)).performClick()
        openNewScript()
        assertEditableValue(MiniPhoneRoleplayTags.TITLE_INPUT, "草稿")
        dismissEditor()
        clickScriptMenu("s1", MiniPhoneRoleplayTags.editScript("s1"))
        compose.onNodeWithText(text(R.string.mp_discard_draft)).performClick()
        assertEditableValue(MiniPhoneRoleplayTags.TITLE_INPUT, "雾港")
        dismissEditor()
        askToDeleteScript("s1")
        clickTag(MiniPhoneRoleplayTags.DELETE_CONFIRM)
        waitUntilTag(MiniPhoneRoleplayTags.NEW_SCRIPT)
        openNewScript()
        clickTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT)
        assertEquals(listOf("雾港" to "午夜抵达"), created)
        assertEquals(0, updated.size)
    }

    @Test
    fun `没有剧本时显示空态与页面骨架`() {
        render()
        waitUntilTag(MiniPhoneRoleplayTags.PAGE)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.EMPTY).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.mp_rp_empty)).assertIsDisplayed()
    }

    @Test
    fun `空白草稿不提交且完整草稿会原样交给门面`() {
        render()
        openNewScript()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT).assertIsNotEnabled()
        assertEquals(0, created.size)

        compose.onNodeWithTag(MiniPhoneRoleplayTags.TITLE_INPUT).performTextInput("雨夜列车")
        compose.onNodeWithTag(MiniPhoneRoleplayTags.BODY_INPUT).performTextInput("车上没有人回答广播。")
        compose.onNodeWithTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { created.isNotEmpty() }
        assertEquals(listOf("雨夜列车" to "车上没有人回答广播。"), created)
    }

    @Test
    fun `编辑既有剧本会回填并使用更新回调`() {
        scripts.value = listOf(script())
        render()
        waitUntilTag(MiniPhoneRoleplayTags.scriptRow("s1"))
        scrollToTag(MiniPhoneRoleplayTags.scriptRow("s1"))
        clickScriptMenu("s1", MiniPhoneRoleplayTags.editScript("s1"))
        scrollToTag(MiniPhoneRoleplayTags.TITLE_INPUT)
        assertEditableValue(MiniPhoneRoleplayTags.TITLE_INPUT, "雾港")
        assertEditableValue(MiniPhoneRoleplayTags.BODY_INPUT, "午夜抵达")
        compose.onNodeWithTag(MiniPhoneRoleplayTags.TITLE_INPUT).performTextClearance()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.TITLE_INPUT).performTextInput("雾港车站")
        scrollToTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { updated.isNotEmpty() }
        assertEquals(listOf(Triple("s1", "雾港车站", "午夜抵达")), updated)
    }

    @Test
    fun `选择角色后可以开一局并删除剧本`() {
        scripts.value = listOf(script())
        render()
        waitUntilTag(MiniPhoneRoleplayTags.character("s1", "c1"))
        clickTag(MiniPhoneRoleplayTags.character("s1", "c1"))
        clickTag(MiniPhoneRoleplayTags.startRun("s1"))
        compose.waitUntil(timeoutMillis = 5_000) { started.isNotEmpty() }
        assertEquals(listOf(Triple("s1", "c1", "雾港")), started)

        askToDeleteScript("s1")
        compose.onNodeWithText(text(R.string.mp_rp_delete_script_scope)).assertIsDisplayed()
        assertTrue(deletedScripts.isEmpty())
        clickTag(MiniPhoneRoleplayTags.DELETE_CONFIRM)
        compose.waitUntil(timeoutMillis = 5_000) { deletedScripts.isNotEmpty() }
        assertEquals(listOf("s1"), deletedScripts)
    }

    @Test
    fun `展开剧本后能看到存档动作与结局册`() {
        scripts.value = listOf(script())
        saves.value = listOf(save())
        endings.value = listOf(ending())
        render()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.SAVES_TAB).performClick()
        waitUntilTag(MiniPhoneRoleplayTags.saveRow("v1"))
        scrollToTag(MiniPhoneRoleplayTags.saveRow("v1"))
        compose.onNodeWithTag(MiniPhoneRoleplayTags.endingRow("e1")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.mp_rp_endings)).performScrollTo().assertIsDisplayed()
        clickTag(MiniPhoneRoleplayTags.continueSave("v1"))
        scrollToTag(MiniPhoneRoleplayTags.actionInput("v1"))

        compose.onNodeWithTag(MiniPhoneRoleplayTags.actionInput("v1")).performTextInput("走向月台")
        clickTag(MiniPhoneRoleplayTags.advance("v1"))
        clickTag(MiniPhoneRoleplayTags.conclude("v1"))
        clickTag(MiniPhoneRoleplayTags.deleteSave("v1"))
        compose.onNodeWithText(text(R.string.mp_rp_delete_save_scope)).assertIsDisplayed()
        clickTag(MiniPhoneRoleplayTags.DELETE_CANCEL)
        assertTrue(deletedSaves.isEmpty())
        assertTrue(deletedScripts.isEmpty())
        clickTag(MiniPhoneRoleplayTags.deleteSave("v1"))
        clickTag(MiniPhoneRoleplayTags.DELETE_CONFIRM)
        compose.waitUntil(timeoutMillis = 5_000) {
            advanced.isNotEmpty() && concluded.isNotEmpty() && deletedSaves.isNotEmpty()
        }
        assertEquals(listOf("v1" to "走向月台"), advanced)
        assertEquals(listOf("v1"), concluded)
        assertEquals(listOf("v1"), deletedSaves)
    }

    @Test
    fun duplicateScriptTitleUsesTheChosenSnapshotAndStaleConfirmationCannotDeleteAgain() {
        scripts.value = listOf(script(), script(id = "s2"))
        var snapshot: MpRpScriptEntity? = null
        render(deleteScript = {
            snapshot = it
            false
        })
        askToDeleteScript("s2")
        assertTrue(deletedScripts.isEmpty())
        compose.onNodeWithText(text(R.string.mp_rp_delete_target, "雾港")).assertIsDisplayed()
        scripts.value = listOf(script())
        clickTag(MiniPhoneRoleplayTags.DELETE_CONFIRM)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_ERROR).assertTextEquals(text(R.string.mp_rp_delete_stale))
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_CONFIRM).assertIsNotEnabled()
        assertEquals(script(id = "s2"), snapshot)
        assertEquals(listOf("s2"), deletedScripts)
        clickTag(MiniPhoneRoleplayTags.DELETE_CANCEL)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.scriptRow("s1")).assertIsDisplayed()
    }

    @Test
    fun saveFailureKeepsNameAndScopeAndCanRetryExactlyOnce() {
        scripts.value = listOf(script())
        saves.value = listOf(save(), save(id = "v2"))
        val finishWrite = CompletableDeferred<Unit>()
        var attempts = 0
        render(deleteSave = {
            if (attempts++ == 0) error("fixture failure")
            finishWrite.await()
            saves.value = saves.value.filterNot { row -> row.id == it.id }
            true
        })
        compose.onNodeWithTag(MiniPhoneRoleplayTags.SAVES_TAB).performClick()
        clickTag(MiniPhoneRoleplayTags.continueSave("v2"))
        clickTag(MiniPhoneRoleplayTags.deleteSave("v2"))
        clickTag(MiniPhoneRoleplayTags.DELETE_CONFIRM)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_ERROR).assertTextEquals(text(R.string.mp_rp_delete_failed))
        compose.onNodeWithText(text(R.string.mp_rp_delete_target, "第一次冒险")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.mp_rp_delete_save_scope)).assertIsDisplayed()

        clickTag(MiniPhoneRoleplayTags.DELETE_CONFIRM)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_CANCEL).assertIsNotEnabled()
        assertEquals(listOf("v2", "v2"), deletedSaves)
        assertTrue(deletedScripts.isEmpty())
        finishWrite.complete(Unit)
        compose.waitForIdle()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.DELETE_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.saveRow("v1")).assertIsDisplayed()
        compose.onNodeWithTag(MiniPhoneRoleplayTags.saveRow("v2")).assertDoesNotExist()
    }

    @Test
    fun `点返回触发回调`() {
        render()
        waitUntilTag(MiniPhoneRoleplayTags.BACK)
        compose.onNodeWithTag(MiniPhoneRoleplayTags.BACK).performClick()
        assertEquals(1, backClicks)
    }
}
