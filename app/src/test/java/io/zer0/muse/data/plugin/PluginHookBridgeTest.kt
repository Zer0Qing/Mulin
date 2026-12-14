package io.zer0.muse.data.plugin

import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.hook.HookRegistry
import io.zer0.muse.hook.PromptFinalizeHook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PluginHookBridgeTest {
    @Test
    fun `turning off plugins invalidates an in flight hook load`() = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        val revision = MutableStateFlow(1)
        val enabled = MutableStateFlow(true)
        val plugin = PluginManager.InstalledPlugin("plugin", "Plugin", "1")
        val pluginManager = mockk<PluginManager>()
        val settings = mockk<SettingsRepository>()
        val loadStarted = CountDownLatch(1)
        val releaseLoad = CountDownLatch(1)
        every { pluginManager.revisionFlow } returns revision
        every { pluginManager.list() } returns listOf(plugin)
        every { pluginManager.toolPkgDependencyOrder(listOf(plugin)) } returns listOf(plugin)
        every { pluginManager.getPluginConfigJson(any()) } returns "{}"
        every { pluginManager.loadVerifiedFunction(plugin.id, PluginHookBridge.HOOK_FUNCTION_NAME) } answers {
            loadStarted.countDown()
            check(releaseLoad.await(5, TimeUnit.SECONDS))
            val manifest = PluginManifest(id = plugin.id, name = plugin.name, hooks = listOf(PluginHookBridge.HOOK_PROMPT_FINALIZE))
            PluginManager.VerifiedPlugin(plugin.id, manifest, emptyList(), emptyList(), "")
        }
        val disabledApplied = CountDownLatch(1)
        every { settings.pluginsGloballyEnabledFlow } returns flow {
            enabled.collect {
                emit(it)
                if (!it) disabledApplied.countDown()
            }
        }
        coEvery { settings.arePluginsGloballyEnabled() } answers { enabled.value }
        val hooks = HookRegistry()
        try {
            PluginHookBridge(mockk<Context>(), pluginManager, hooks, scope, settings).start()
            assertTrue(loadStarted.await(3, TimeUnit.SECONDS))
            val pendingJobs = parent.children.toList()
            enabled.value = false
            assertTrue(disabledApplied.await(3, TimeUnit.SECONDS))
            releaseLoad.countDown()
            pendingJobs.filter { it.isCancelled }.forEach { it.join() }
            assertTrue(hooks.getHooks(PromptFinalizeHook::class).isEmpty())
        } finally {
            releaseLoad.countDown()
            parent.cancelAndJoin()
        }
    }
}
