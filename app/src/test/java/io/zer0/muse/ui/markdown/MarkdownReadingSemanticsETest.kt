package io.zer0.muse.ui.markdown

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** E 组读屏语义合成测试：标题 heading 标记、代码折叠按钮的展开状态。 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownReadingSemanticsETest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun headingExposesHeadingSemantics() {
        compose.setContent { MuseTheme { MarkdownText("# 一级标题\n\n正文") } }
        compose.onNodeWithText("一级标题", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("正文", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun codeCollapseButtonReportsExpandedState() {
        val code = (1..40).joinToString("\n") { "val line$it = $it" }
        compose.setContent {
            MuseTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MarkdownText("```kotlin\n$code\n```")
                }
            }
        }
        val collapsed = compose.activity.getString(R.string.ux91_traceui_collapsed)
        val expanded = compose.activity.getString(R.string.ux91_traceui_expanded)
        fun button(state: String) = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
        button(collapsed).assertHasClickAction().performClick()
        button(expanded).performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
        button(collapsed).assertExists()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.markdown_copy_code_cd)).assertExists()
    }

    @Test
    fun tableAlignmentAndRowsRenderInStaticState() {
        val md = "| 左 | 右 |\n|:---|---:|\n| a | b |"
        compose.setContent { MuseTheme { MarkdownText(md) } }
        compose.onNodeWithText("左", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("右", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("a", useUnmergedTree = true).assertExists()
    }
}
