package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.util.AppLocales
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class AppSettingsStoreTest {
    @Test
    fun restoreUpdatesTheStartupLanguageEvenWhenTheCacheAlreadyExists() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = AppSettingsStore(context)
        val previous = settings.languageFlow.first()
        val languageKey = stringPreferencesKey("language")
        try {
            settings.saveLanguage("en")
            assertEquals("en", settings.getLanguageSync())

            context.museSettingsDataStore.edit { it[languageKey] = "pt-BR" }
            assertEquals("pt-rBR", settings.languageFlow.first())
            withTimeout(5_000L) {
                while (settings.getLanguageSync() != "pt-rBR") delay(10L)
            }

            settings.saveLanguage(AppLocales.SYSTEM)
            assertEquals(AppLocales.SYSTEM, settings.getLanguageSync())
            assertEquals(AppLocales.SYSTEM, settings.languageFlow.first())
        } finally {
            settings.saveLanguage(previous)
        }
    }
}
