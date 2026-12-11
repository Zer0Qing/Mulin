package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.UserPersona
import io.zer0.muse.data.assistant.UserPersonaStore
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UserPersonaCardDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun choosingAProfileUpdatesTheSelectionWhileTheSheetIsStillOpen() {
        val store = GlobalContext.get().get<UserPersonaStore>()
        val profile = UserPersona(UUID.randomUUID().toString(), "Verification profile", "Verification only")
        val assistantId = "profile-test-${profile.id}"
        val index = runBlocking {
            store.upsert(profile)
            store.personas().indexOfFirst { it.id == profile.id }
        }
        try {
            compose.setContent { MuseTheme { UserPersonaCard(assistantId) } }
            compose.onNodeWithText(context.getString(R.string.user_persona_current)).performClick()
            compose.onAllNodesWithText(context.getString(R.string.user_persona_select))[index].performScrollTo().performClick()
            compose.onNodeWithText(context.getString(R.string.user_persona_selected)).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            assertEquals(profile.id, runBlocking { store.selectedFor(assistantId)?.id })
        } finally {
            runBlocking { store.delete(profile.id) }
        }
    }
}
