package io.zer0.muse.desktoppet

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import io.zer0.common.Logger
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.intent.ShareIntentHandler
import java.text.Collator
import io.zer0.muse.data.primaryLocale

internal const val ACTION_PET_CHAT = "io.zer0.muse.action.DESKTOP_PET_CHAT"
internal const val ACTION_PET_DEFAULT_CHAT = "io.zer0.muse.action.DESKTOP_PET_DEFAULT_CHAT"
internal const val ACTION_PET_INBOX = "io.zer0.muse.action.DESKTOP_PET_INBOX"
internal const val ACTION_PET_SEARCH = "io.zer0.muse.action.DESKTOP_PET_SEARCH"
internal const val ACTION_PET_BRIEFING = "io.zer0.muse.action.DESKTOP_PET_BRIEFING"
internal const val ACTION_PET_WORKSPACE = "io.zer0.muse.action.DESKTOP_PET_WORKSPACE"
internal const val ACTION_PET_SCHEDULED_TASKS = "io.zer0.muse.action.DESKTOP_PET_SCHEDULED_TASKS"

internal data class PetLauncherTarget(val component: ComponentName, val label: String)

internal fun PetAction.label(context: Context, builtInName: String?): String = if (this == PetAction.XIAOLING) {
    context.getString(titleRes, builtInName ?: context.getString(R.string.desktop_pet_built_in_assistant))
} else {
    context.getString(titleRes)
}

internal fun AssistantEntity.petChatName(): String? = name.takeIf(String::isNotBlank)

private fun launcherIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

internal fun Context.petLauncherTargets(): List<PetLauncherTarget> {
    val collator = Collator.getInstance(resources.primaryLocale())
    return packageManager.queryIntentActivities(launcherIntent(), 0)
        .mapNotNull { candidate ->
            val activity = candidate.activityInfo ?: return@mapNotNull null
            if (!activity.exported || activity.packageName == packageName || !hasLauncherPermission(activity.permission)) {
                return@mapNotNull null
            }
            val component = ComponentName(activity.packageName, activity.name)
            PetLauncherTarget(component, candidate.loadLabel(packageManager).toString())
        }
        .distinctBy { it.component }
        .sortedWith(compareBy(collator) { it.label })
}

private fun Context.hasLauncherPermission(permission: String?): Boolean =
    permission == null || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun petActionIntent(context: Context, action: PetAction, target: ComponentName? = null): Intent? = when (action) {
    PetAction.XIAOLING -> Intent(ACTION_PET_CHAT, null, context, MainActivity::class.java)
    PetAction.NEW_CHAT -> Intent(ACTION_PET_DEFAULT_CHAT, null, context, MainActivity::class.java)
    PetAction.QUICK_NOTES -> Intent(ShareIntentHandler.ACTION_QUICK_NOTES, null, context, MainActivity::class.java)
    PetAction.INBOX -> Intent(ACTION_PET_INBOX, null, context, MainActivity::class.java)
    PetAction.SEARCH -> Intent(ACTION_PET_SEARCH, null, context, MainActivity::class.java)
    PetAction.ASSISTANT_MANAGEMENT -> Intent(
        Intent.ACTION_VIEW,
        Uri.parse("muse://assistants"),
        context,
        MainActivity::class.java,
    )
    PetAction.BRIEFING -> Intent(ACTION_PET_BRIEFING, null, context, MainActivity::class.java)
    PetAction.WORKSPACE -> Intent(ACTION_PET_WORKSPACE, null, context, MainActivity::class.java)
    PetAction.SCHEDULED_TASKS -> Intent(ACTION_PET_SCHEDULED_TASKS, null, context, MainActivity::class.java)
    PetAction.APP -> target?.takeIf(context::isAvailableLauncherTarget)?.let { component ->
        launcherIntent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    }
    PetAction.GREET -> null
}?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ?.apply {
        if (action != PetAction.APP) addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

private fun Context.isAvailableLauncherTarget(target: ComponentName): Boolean {
    if (target.packageName == packageName) return false
    val packages = packageManager
    val component = try {
        packages.getActivityInfo(target, 0)
    } catch (exception: PackageManager.NameNotFoundException) {
        Logger.w("DesktopPet", "The selected launcher activity is no longer installed", exception)
        return false
    }
    if (!component.exported || !hasLauncherPermission(component.permission)) return false
    return packages.queryIntentActivities(launcherIntent().setPackage(target.packageName), 0).any {
        val activity = it.activityInfo
        activity != null && activity.packageName == target.packageName && activity.name == target.className
    }
}

internal fun Context.launchPetAction(action: PetAction, target: ComponentName?, languageContext: Context) {
    if (action == PetAction.GREET) return
    try {
        val intent = petActionIntent(this, action, target)
        if (intent != null) {
            startActivity(intent)
            return
        }
    } catch (exception: ActivityNotFoundException) {
        Logger.w("DesktopPet", "The selected activity disappeared before launch", exception)
    } catch (exception: SecurityException) {
        Logger.w("DesktopPet", "The system blocked the selected activity", exception)
    }
    val message = if (action == PetAction.APP) R.string.desktop_pet_target_unavailable else R.string.desktop_pet_launch_failed
    Toast.makeText(languageContext, message, Toast.LENGTH_SHORT).show()
}
