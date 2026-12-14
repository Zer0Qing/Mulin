package io.zer0.muse.desktoppet

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.intent.ShareIntentHandler
import io.zer0.muse.ui.chat.requiredShortcutAssistant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DesktopPetActionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun menuActionsUseRealEntrypointsWithoutAnyPayload() {
        val expected = mapOf(
            PetAction.XIAOLING to ACTION_PET_CHAT,
            PetAction.NEW_CHAT to ACTION_PET_DEFAULT_CHAT,
            PetAction.QUICK_NOTES to ShareIntentHandler.ACTION_QUICK_NOTES,
            PetAction.INBOX to ACTION_PET_INBOX,
            PetAction.SEARCH to ACTION_PET_SEARCH,
            PetAction.BRIEFING to ACTION_PET_BRIEFING,
            PetAction.WORKSPACE to ACTION_PET_WORKSPACE,
            PetAction.SCHEDULED_TASKS to ACTION_PET_SCHEDULED_TASKS,
        )
        expected.forEach { (action, name) ->
            val intent = checkNotNull(petActionIntent(context, action))
            assertEquals(name, intent.action)
            assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertNull(intent.data)
            assertNull(intent.extras)
        }
    }

    @Test
    fun assistantManagementUsesTheExistingUnscopedDeepLink() = runBlocking {
        val intent = checkNotNull(petActionIntent(context, PetAction.ASSISTANT_MANAGEMENT))
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("muse://assistants", intent.dataString)
        assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
        assertEquals(flags, intent.flags)
        assertNull(intent.extras)
        assertEquals(ShareIntentHandler.ShareResult.OpenAssistants, ShareIntentHandler(context).handle(intent))
    }

    @Test
    fun chatShortcutsKeepTheirExactAssistantAndUseItsCurrentName() = runBlocking {
        val named = AssistantEntity(id = "default", name = "Renamed companion")
        val preferred = AssistantEntity(id = "custom", name = "My assistant")
        val assistants = mutableMapOf(named.id to named, preferred.id to preferred)
        var defaultId = preferred.id
        val find: suspend (String) -> AssistantEntity? = { assistants[it] }
        assertEquals(named, requiredShortcutAssistant(named.id, { defaultId }, find))
        assertEquals(preferred, requiredShortcutAssistant(null, { defaultId }, find))
        assertEquals(
            context.getString(R.string.desktop_pet_chat, named.name),
            PetAction.XIAOLING.label(context, named.petChatName()),
        )

        val disabled = preferred.copy(enabled = false, name = "Renamed default")
        assistants[preferred.id] = disabled
        assertEquals(disabled, requiredShortcutAssistant(null, { defaultId }, find))
        assertEquals("Renamed default", disabled.petChatName())
        assistants.remove(preferred.id)
        assertNull(requiredShortcutAssistant(null, { defaultId }, find))

        defaultId = named.id
        assertEquals(named, requiredShortcutAssistant(null, { defaultId }, find))
        assistants.remove(named.id)
        assistants[preferred.id] = preferred
        defaultId = preferred.id
        assertNull(requiredShortcutAssistant(named.id, { defaultId }, find))
        assertEquals(
            context.getString(R.string.desktop_pet_chat, context.getString(R.string.desktop_pet_built_in_assistant)),
            PetAction.XIAOLING.label(context, null),
        )
    }

    @Test
    fun externalLaunchChecksCurrentLauncherComponentAfterAnUninstall() {
        val exported = registerActivity("test.launcher.allowed", launcher = true, exported = true)
        val hidden = registerActivity("test.launcher.hidden", launcher = true, exported = false)
        val nonLauncher = registerActivity("test.nonlauncher", launcher = false, exported = true)
        val candidates = context.petLauncherTargets().map { it.component }
        assertTrue(exported in candidates)
        assertFalse(hidden in candidates)
        assertFalse(nonLauncher in candidates)

        val launch = checkNotNull(petActionIntent(context, PetAction.APP, exported))
        assertEquals(exported, launch.component)
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
        val packages = shadowOf(context.packageManager)
        packages.clearIntentFilterForActivity(exported)
        packages.removePackage(exported.packageName)
        assertNull(petActionIntent(context, PetAction.APP, exported))
        assertNull(petActionIntent(context, PetAction.APP, hidden))
        assertNull(petActionIntent(context, PetAction.APP, nonLauncher))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun petArtIsPresentAndTransparent() {
        val sprite = BitmapFactory.decodeResource(context.resources, R.drawable.desktop_pet_xiaoling)
        assertTrue(sprite.hasAlpha())
        assertTrue(sprite.width >= 144 && sprite.height >= 144)
        assertEquals(0, sprite.getPixel(0, 0) ushr 24)
    }

    @Test
    fun manifestDeclaresASeparatePrivateSpecialUseService() {
        val service = context.packageManager.getServiceInfo(ComponentName(context, DesktopPetService::class.java), 0)
        assertFalse(service.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, service.foregroundServiceType)
    }

    private fun registerActivity(packageName: String, launcher: Boolean, exported: Boolean): ComponentName {
        val component = ComponentName(packageName, "$packageName.Main")
        val packages = shadowOf(context.packageManager)
        packages.addOrUpdateActivity(
            ActivityInfo().apply {
                this.packageName = packageName
                name = component.className
                this.exported = exported
                applicationInfo = ApplicationInfo().apply { this.packageName = packageName }
            },
        )
        if (launcher) {
            packages.addIntentFilterForActivity(
                component,
                IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                },
            )
        }
        return component
    }
}
