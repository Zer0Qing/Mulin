package io.zer0.muse.devicecontext

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.util.AppLocales
import io.zer0.muse.util.withAppLanguage
import org.koin.core.context.GlobalContext

class DeviceHealthRationaleActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        val settings = GlobalContext.getOrNull()?.getOrNull<SettingsRepository>()
        super.attachBaseContext(newBase.withAppLanguage(settings?.getLanguageSync() ?: AppLocales.SYSTEM))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlertDialog.Builder(this)
            .setTitle(R.string.device_context_privacy)
            .setMessage(getString(R.string.device_context_health_consent) + "\n\n" + getString(R.string.device_context_privacy_body))
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
}
