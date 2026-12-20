package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.common.ProcessWriteGate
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
    fun drawerHistoryNeverReplacesTabChoiceOrAcceptsAStaleSpaceOrGeneration() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AppearanceSettingsStore(context)
        val original = context.museSettingsDataStore.data.first()
        val history = DrawerHistory("fixture-A", "helper", 5L, "agent-room")
        val generation = ProcessWriteGate.generation
        try {
            store.saveHomeLayoutMode(HomeLayoutMode.DRAWER)
            store.saveDefaultHomePage(2)
            context.museSettingsDataStore.edit { it[SettingsRepository.KEY_CURRENT_SPACE_ID] = "fixture-A" }
            store.saveDrawerHistory(history, generation)
            val reopened = AppearanceSettingsStore(context)
            assertEquals(history, reopened.homeLaunchPreferencesFlow.first().drawerHistory)
            store.saveDrawerHistory(history.copy(agentSessionId = null), generation - 1)
            assertEquals(history, reopened.homeLaunchPreferencesFlow.first().drawerHistory)
            context.museSettingsDataStore.edit { it[SettingsRepository.KEY_CURRENT_SPACE_ID] = "fixture-B" }
            store.saveDrawerHistory(history.copy(agentSessionId = null), generation)
            assertEquals(history, reopened.homeLaunchPreferencesFlow.first().drawerHistory)
            store.saveHomeLayoutMode(HomeLayoutMode.CLASSIC)
            assertEquals(HomeLaunchPreferences(HomeLayoutMode.CLASSIC, 2, "fixture-B"), reopened.homeLaunchPreferencesFlow.first())
        } finally {
            context.museSettingsDataStore.edit { prefs ->
                fun <T> restore(key: androidx.datastore.preferences.core.Preferences.Key<T>) {
                    val previous = original[key]
                    if (previous == null) prefs.remove(key) else prefs[key] = previous
                }
                restore(SettingsRepository.KEY_CURRENT_SPACE_ID)
                restore(AppearanceSettingsStore.KEY_HOME_LAYOUT_MODE)
                restore(intPreferencesKey("default_home_page"))
                restore(stringPreferencesKey("drawer_chat_history"))
            }
        }
    }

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
            assertEquals(HomeLaunchPreferences(HomeLayoutMode.CLASSIC, 2), reopened.homeLaunchPreferencesFlow.first())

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
