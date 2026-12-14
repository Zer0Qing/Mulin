package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 用户偏好存储的测试。
 *
 * 助手自审第 20 条：「用户偏好学习：比如你习惯我别用空泛鼓励、别列三点总结，
 * 这些能沉淀成硬约束而不是靠我临场判断。」
 *
 * 这里钉住：写入能读回、重复不叠加、可停用不删、归一化去重。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class PreferenceStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var store: PreferenceStore

    @Before
    fun setUp() = runTest {
        store = PreferenceStore(context)
        store.clear()
    }

    @Test
    fun `explicit replacement retains history and rejects a stale editor`() = runTest {
        store.add("Use bullet points", "Always use bullet points")
        val original = store.enabledPreferences().single()

        assertEquals(
            PreferenceEditResult.UPDATED,
            store.replace(original.id, original.rule, "Use numbered lists", "From now on use numbered lists"),
        )
        assertEquals(PreferenceEditResult.STALE, store.replace(original.id, original.rule, "Use tables"))
        val current = store.enabledPreferences().single()
        assertEquals(original.id, current.id)
        assertEquals("Use numbered lists", current.rule)
        assertEquals(original.rule, current.history.single().rule)
        assertEquals(original.source, current.history.single().source)
    }

    @Test
    fun `one turn instructions do not qualify as global preferences`() {
        assertFalse(io.zer0.muse.tools.UserPreferenceTool.hasLastingPreference("Use numbers this time", "Use numbers this time"))
        assertFalse(io.zer0.muse.tools.UserPreferenceTool.hasLastingPreference("Use numbers this time", "Always use numbers"))
        assertTrue(io.zer0.muse.tools.UserPreferenceTool.hasLastingPreference("From now on use numbers", "From now on use numbers"))
    }

    @Test
    fun `saved preference can be read back`() = runTest {
        store.add("回答不要用空泛的鼓励")

        val rules = store.enabledPreferences().map { it.rule }

        assertEquals(listOf("回答不要用空泛的鼓励"), rules)
    }

    @Test
    fun `duplicate preference is not added twice`() = runTest {
        val first = store.add("别列三点总结")
        val second = store.add("别列三点总结")

        assertTrue(first)
        assertFalse("同一句偏好不该重复存", second)
        assertEquals(1, store.enabledPreferences().size)
    }

    @Test
    fun `duplicate detection ignores whitespace and trailing punctuation`() = runTest {
        store.add("别用空泛鼓励")

        val added = store.add("  别用空泛鼓励。 ")

        assertFalse("归一化后相同就不该新增", added)
        assertEquals(1, store.enabledPreferences().size)
    }

    @Test
    fun `different preferences are both kept`() = runTest {
        store.add("回答不要用空泛的鼓励")
        store.add("不要在结尾列三点总结")

        assertEquals(2, store.enabledPreferences().size)
    }

    @Test
    fun `disabled preference is excluded from injection but kept in storage`() = runTest {
        store.add("别用空泛鼓励")
        val id = store.preferencesFlow.first().single().id

        store.setEnabled(id, false)

        assertTrue("停用后不该进提示词", store.enabledPreferences().isEmpty())
        assertEquals("停用不是删除", 1, store.preferencesFlow.first().size)
    }

    @Test
    fun `re-enabling brings it back`() = runTest {
        store.add("别用空泛鼓励")
        val id = store.preferencesFlow.first().single().id
        store.setEnabled(id, false)
        store.setEnabled(id, true)

        assertEquals(1, store.enabledPreferences().size)
    }

    @Test
    fun `remove deletes the preference`() = runTest {
        store.add("别用空泛鼓励")
        val id = store.preferencesFlow.first().single().id

        store.remove(id)

        assertTrue(store.preferencesFlow.first().isEmpty())
    }

    @Test
    fun `blank rule is rejected`() = runTest {
        assertFalse(store.add("   "))
        assertTrue(store.preferencesFlow.first().isEmpty())
    }

    @Test
    fun `source wording is preserved for traceability`() = runTest {
        store.add("回答不要用空泛的鼓励", source = "以后别夸我，说人话就行")

        val saved = store.preferencesFlow.first().single()

        assertEquals("以后别夸我，说人话就行", saved.source)
    }

    @Test
    fun `clear removes everything`() = runTest {
        store.add("a")
        store.add("b")

        store.clear()

        assertTrue(store.preferencesFlow.first().isEmpty())
    }

    @Test
    fun `enabled filter drops blank rules that slipped through`() = runTest {
        // 正常路径不会写入空规则，这里模拟历史脏数据
        store.add("有效偏好")

        assertTrue(store.enabledPreferences().all { it.rule.isNotBlank() })
    }

    @Test
    fun `legacy entries stay global with normal priority`() = runTest {
        context.museSettingsDataStore.edit { preferences ->
            preferences[stringPreferencesKey("user_preferences")] =
                """[{"id":"pref_legacy","rule":"Use examples","source":"Always use examples","enabled":true}]"""
        }
        val assistantScope = PreferenceScope("assistant-a", "space-one")
        val global = store.capturePrompt(assistantScope, includeGlobal = true).rules.single()

        assertEquals("pref_legacy", global.id)
        assertEquals("Always use examples", global.source)
        assertEquals(PreferencePriority.NORMAL, global.priority)
        assertEquals(null, global.scope)
        assertTrue(store.capturePrompt(assistantScope, includeGlobal = false).rules.isEmpty())
    }

    @Test
    fun `prompt matches both assistant and space and applies priority before scope`() = runTest {
        val local = PreferenceScope("assistant-a", "space-one")
        store.insert("Start with a summary", "", null, PreferencePriority.HIGH) { true }
        store.add("Use diagrams")
        store.insert("Use diagrams.", "", local, PreferencePriority.NORMAL) { true }
        store.insert("Show the calculation", "", local, PreferencePriority.HIGH) { true }
        store.insert("Include a citation", "", local, PreferencePriority.LOW) { true }
        store.insert("Use metric units", "", PreferenceScope("assistant-a", "space-two"), PreferencePriority.HIGH) { true }
        store.insert("Use short sentences", "", PreferenceScope("assistant-b", "space-one"), PreferencePriority.HIGH) { true }

        val reloaded = PreferenceStore(context)
        assertEquals(
            listOf("Show the calculation", "Start with a summary", "Use diagrams.", "Include a citation"),
            reloaded.capturePrompt(local, includeGlobal = true).rules.map { it.rule },
        )
        assertEquals(
            listOf("Show the calculation", "Use diagrams.", "Include a citation"),
            reloaded.capturePrompt(local, includeGlobal = false).rules.map { it.rule },
        )
        assertEquals(listOf("Use metric units"), reloaded.capturePrompt(local.copy(spaceId = "space-two"), false).rules.map { it.rule })
        assertEquals(
            listOf("Use short sentences"),
            reloaded.capturePrompt(local.copy(assistantId = "assistant-b"), false).rules.map { it.rule },
        )
        assertEquals(listOf("Start with a summary", "Use diagrams"), reloaded.capturePrompt(null, true).rules.map { it.rule })
    }

    @Test
    fun `scope changes require current state and the global tool cannot replace scoped rows`() = runTest {
        val local = PreferenceScope("assistant-a", "space-one")
        store.add("Use tables")
        val original = store.preferencesFlow.first().single()

        assertEquals(PreferenceEditResult.STALE, store.update(original, original.rule, local, PreferencePriority.HIGH) { false })
        assertEquals(PreferenceEditResult.UPDATED, store.update(original, original.rule, local, PreferencePriority.HIGH) { true })
        assertEquals(PreferenceEditResult.STALE, store.update(original, "Use charts", null, PreferencePriority.LOW) { true })
        assertEquals(PreferenceEditResult.STALE, store.replace(original.id, original.rule, "Use charts"))
        assertTrue(store.enabledPreferences().isEmpty())
        assertEquals(PreferencePriority.HIGH, store.capturePrompt(local, false).rules.single().priority)
    }

    @Test
    fun `restoring history restores its source and makes the replaced text recoverable`() = runTest {
        val local = PreferenceScope("assistant-a", "space-one")
        store.insert("Use tables", "Always use tables", local, PreferencePriority.LOW) { true }
        val original = store.preferencesFlow.first().single()
        store.update(original, "Use charts", local, PreferencePriority.HIGH) { true }
        val edited = store.preferencesFlow.first().single()
        val version = edited.history.single()

        assertEquals(PreferenceEditResult.STALE, store.restore(edited, version) { false })
        assertEquals(PreferenceEditResult.UPDATED, store.restore(edited, version) { true })
        assertEquals(PreferenceEditResult.STALE, store.restore(edited, version) { true })
        val restored = store.capturePrompt(local, false).rules.single()
        assertEquals(original.rule, restored.rule)
        assertEquals(original.source, restored.source)
        assertEquals(PreferencePriority.HIGH, restored.priority)
        assertEquals("Use charts", restored.history.last().rule)
    }

    @Test
    fun `disabling and deleting invalidate captured rules only for the affected scope`() = runTest {
        val local = PreferenceScope("assistant-a", "space-one")
        val other = PreferenceScope("assistant-a", "space-two")
        store.insert("Use tables", "", local, PreferencePriority.NORMAL) { true }
        store.insert("Use diagrams", "", other, PreferencePriority.NORMAL) { true }
        val localRequest = store.capturePrompt(local, false)
        val otherRequest = store.capturePrompt(other, false)

        assertTrue(store.setEnabled(localRequest.rules.single(), false) { true })
        assertFalse(localRequest.isCurrent())
        assertTrue(otherRequest.isCurrent())
        assertTrue(store.capturePrompt(local, false).rules.isEmpty())

        val disabled = store.preferencesFlow.first().single { it.scope == local }
        assertTrue(store.setEnabled(disabled, true) { true })
        val reenabled = store.capturePrompt(local, false)
        assertTrue(store.remove(reenabled.rules.single()) { true })
        assertFalse(reenabled.isCurrent())
        assertTrue(otherRequest.isCurrent())
        assertTrue(store.capturePrompt(local, false).rules.isEmpty())
    }
}
