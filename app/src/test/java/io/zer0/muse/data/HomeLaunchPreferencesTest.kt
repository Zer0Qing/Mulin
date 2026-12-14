package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class HomeLaunchPreferencesTest {
    @Test
    fun readsPersistedLayoutAndPageTogetherAndBoundsLegacyPageValues() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AppearanceSettingsStore(context)
        val original = store.homeLaunchPreferencesFlow.first()
        try {
            store.saveHomeLayoutMode(HomeLayoutMode.DRAWER)
            store.saveDefaultHomePage(2)
            val reopened = AppearanceSettingsStore(context)
            assertEquals(HomeLaunchPreferences(HomeLayoutMode.DRAWER, 2), reopened.homeLaunchPreferencesFlow.first())

            store.saveHomeLayoutMode(HomeLayoutMode.MUSE_CLASSIC)
            assertEquals(HomeLaunchPreferences(HomeLayoutMode.MUSE_CLASSIC, 2), reopened.homeLaunchPreferencesFlow.first())

            store.saveHomeLayoutMode(HomeLayoutMode.CLASSIC)
            assertEquals(HomeLaunchPreferences(HomeLayoutMode.CLASSIC, 2), reopened.homeLaunchPreferencesFlow.first())

            context.museSettingsDataStore.edit { it[intPreferencesKey("default_home_page")] = -1 }
            assertEquals(0, reopened.homeLaunchPreferencesFlow.first().defaultPage)
            assertEquals(0, reopened.defaultHomePageFlow.first())
        } finally {
            store.saveHomeLayoutMode(original.layout)
            store.saveDefaultHomePage(original.defaultPage)
        }
    }
}
