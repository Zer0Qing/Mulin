package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.connector.ConnectorConfig
import io.zer0.muse.connector.ConnectorStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectorEditDialogTest {
    @get:Rule val compose = createComposeRule()

    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun emptySaveShowsEndpointErrorWithoutSubmitting() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var saved: ConnectorConfig? = null
        compose.setContent {
            MaterialTheme { ConnectorEditDialog(initial = null, onDismiss = {}, onSave = { saved = it }) }
        }
        compose.onNodeWithText(context.getString(R.string.common_save)).performClick()
        compose.onNodeWithText(context.getString(R.string.connector_endpoint_invalid)).assertIsDisplayed()
        compose.runOnIdle { assertNull(saved) }
    }

    @Test
    fun apiOriginShowsFallbackRejectsInvalidInputAndReopensSavedValue() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val files = temporary.newFolder()
        val storeContext = object : ContextWrapper(context) {
            override fun getFilesDir() = files
        }
        val initial =
            ConnectorConfig(
                id = "fixture",
                clientId = "fixture",
                authorizeUrl = "https://login.example.test/auth",
                tokenUrl = "https://login.example.test:8443/oauth/token",
            )
        var editing: ConnectorConfig? by mutableStateOf(initial)
        var saved: ConnectorConfig? = null
        compose.setContent {
            MaterialTheme {
                editing?.let { config ->
                    ConnectorEditDialog(
                        initial = config,
                        onDismiss = { editing = null },
                        onSave = {
                            saved = it
                            editing = null
                        },
                    )
                }
            }
        }

        val fallback = context.getString(R.string.connector_api_origin_fallback, "https://login.example.test:8443")
        compose.onNodeWithText(fallback).performScrollTo().assertIsDisplayed()
        val field = compose.onNode(
            hasSetTextAction() and hasAnyAncestor(hasTestTag(CONNECTOR_API_ORIGIN_FIELD_TAG)),
            useUnmergedTree = true,
        )
        val save = compose.onNodeWithText(context.getString(R.string.common_save))
        field.performScrollTo().performTextReplacement("https://api.example.test/v1")
        save.performClick()
        compose.onNodeWithText(context.getString(R.string.connector_api_origin_invalid)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertNull(saved) }

        field.performTextReplacement("HTTPS://API.example.test:8443/")
        save.performClick()
        val config = compose.runOnIdle { requireNotNull(saved) }
        assertEquals("https://api.example.test:8443", config.apiOrigin)
        val reopened = runBlocking {
            ConnectorStore(storeContext).save(listOf(config))
            requireNotNull(ConnectorStore(storeContext).loadOrNull()).single()
        }
        compose.runOnIdle { editing = reopened }
        field.assertTextContains("https://api.example.test:8443")
    }
}
