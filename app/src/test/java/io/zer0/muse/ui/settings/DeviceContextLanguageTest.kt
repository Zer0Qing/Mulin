package io.zer0.muse.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.devicecontext.DeviceContextConsent
import io.zer0.muse.devicecontext.DeviceContextSource
import io.zer0.muse.devicecontext.DeviceContextStore
import io.zer0.muse.devicecontext.HealthAccess
import io.zer0.muse.devicecontext.HealthField
import io.zer0.muse.devicecontext.HealthValue
import io.zer0.muse.devicecontext.LocalHealthDay
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-w360dp-h760dp-xhdpi")
class DeviceContextLanguageTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun japaneseConsentOnChineseSystemCanBeDismissedWithoutGrantingAccess() {
        val consent = object : DeviceContextConsent {
            override val cityEnabled = false
            override val healthEnabled = false
            override fun saveCityEnabled(enabled: Boolean): Unit = error("Unexpected location consent")
            override fun saveHealthEnabled(enabled: Boolean): Unit = error("Unexpected health consent")
        }
        val source = object : DeviceContextSource {
            override fun canUseLocation(): Boolean = false
            override suspend fun locateCity(): String = error("Unexpected location lookup")
            override suspend fun healthAccess(): HealthAccess = HealthAccess(false)
            override suspend fun readHealth(day: LocalHealthDay, fields: Set<HealthField>): Map<HealthField, HealthValue> =
                error("Unexpected health read")
        }
        val store = DeviceContextStore(source, consent)
        compose.setContent {
            RuntimeLocaleProvider("ja") {
                MuseTheme { DeviceContextPage(onBack = {}, store = store) }
            }
        }
        compose.onNodeWithText("現在の都市").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("クラウドモデル", substring = true).assertExists()
        compose.onNodeWithText("都市名").assertExists()
        compose.onNodeWithText("おおよその位置から都市を取得").assertExists()
        compose.onNodeWithText("保存").assertIsDisplayed()
        compose.onNodeWithText("後で").performClick()
        compose.onNodeWithText("今日の健康サマリー").performClick()
        compose.onNodeWithText("クラウドモデル", substring = true).assertExists()
        compose.onNodeWithText("権限の設定に進む").assertIsDisplayed()
        compose.onNodeWithText("後で").performClick()
        compose.runOnIdle {
            assertFalse(store.state.value.cityEnabled)
            assertFalse(store.state.value.healthEnabled)
        }
    }
}
