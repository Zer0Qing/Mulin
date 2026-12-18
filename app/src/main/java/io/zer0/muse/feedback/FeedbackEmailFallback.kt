package io.zer0.muse.feedback

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.zer0.common.Logger
import io.zer0.muse.util.ShareIntentHelper

enum class FeedbackEmailLaunchResult {
    OPENED,
    COPIED,
    FAILED,
}

object FeedbackEmailFallback {
    fun buildBody(
        typeLabel: String,
        content: FeedbackContent,
        contactLabel: String,
        versionLabel: String,
    ): String = buildString {
        appendLine(typeLabel)
        appendLine()
        append(content.message)
        if (content.contact.isNotBlank()) {
            appendLine()
            appendLine()
            append("$contactLabel: ${content.contact}")
        }
        if (!content.appVersion.isNullOrBlank()) {
            appendLine()
            append("$versionLabel: ${content.appVersion}")
        }
    }

    internal fun buildIntent(
        recipient: String,
        subject: String,
        body: String,
        attachmentUris: List<Uri>,
    ): Intent {
        val intent = when (attachmentUris.size) {
            0 -> mailQuery()
            1 -> Intent(Intent.ACTION_SEND).setType("*/*")
            else -> Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
        }
        intent.putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient))
        intent.putExtra(Intent.EXTRA_SUBJECT, subject)
        intent.putExtra(Intent.EXTRA_TEXT, body)
        if (attachmentUris.isNotEmpty()) {
            if (attachmentUris.size == 1) {
                intent.putExtra(Intent.EXTRA_STREAM, attachmentUris.first())
            } else {
                intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(attachmentUris))
            }
            val clip = ClipData.newRawUri("feedback", attachmentUris.first())
            attachmentUris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            intent.clipData = clip
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return intent
    }

    fun launch(
        context: Context,
        recipient: String,
        subject: String,
        body: String,
        attachmentUris: List<Uri>?,
        chooserTitle: String,
    ): FeedbackEmailLaunchResult {
        if (attachmentUris != null) {
            val intent = buildIntent(recipient, subject, body, attachmentUris)
            val opened = try {
                if (attachmentUris.isEmpty()) {
                    ShareIntentHelper.tryStartChooser(context, intent, chooserTitle)
                } else {
                    launchAttachmentChooser(context, intent, chooserTitle)
                }
            } catch (error: RuntimeException) {
                Logger.w(TAG, "A feedback email could not be opened: ${error.javaClass.simpleName}")
                false
            }
            if (opened) return FeedbackEmailLaunchResult.OPENED
        }
        return copyBody(context, subject, body)
    }

    private fun launchAttachmentChooser(context: Context, intent: Intent, title: String): Boolean {
        val manager = context.packageManager
        val handlers = if (Build.VERSION.SDK_INT >= 33) {
            manager.queryIntentActivities(
                mailQuery(),
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
            )
        } else {
            manager.queryIntentActivities(mailQuery(), PackageManager.MATCH_DEFAULT_ONLY)
        }
        val mailPackages = handlers.map { it.activityInfo.packageName }.distinct()
        // Restrict streams to apps that also handle mail addresses.
        val targets = mailPackages.mapNotNull { packageName ->
            val target = Intent(intent).setPackage(packageName)
            target.takeIf { it.resolveActivity(manager) != null }
        }
        val first = targets.firstOrNull() ?: return false
        val chooser = ShareIntentHelper.buildChooserIntent(context, first, title)
        if (targets.size > 1) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).take(2).toTypedArray())
        context.startActivity(chooser)
        return true
    }

    private fun copyBody(context: Context, label: String, body: String): FeedbackEmailLaunchResult = try {
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText(label, body))
        FeedbackEmailLaunchResult.COPIED
    } catch (error: RuntimeException) {
        Logger.w(TAG, "Feedback text could not be copied: ${error.javaClass.simpleName}")
        FeedbackEmailLaunchResult.FAILED
    }

    private fun mailQuery(): Intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))

    private const val TAG = "FeedbackEmail"
}
