package io.zer0.muse.devicecontext

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import io.zer0.muse.R

class DeviceHealthRationaleActivity : Activity() {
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
