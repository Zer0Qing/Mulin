package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry

@Composable
fun ExperimentsSettingsPage(onBack: () -> Unit) {
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    if (entry == null) {
        Ui106ExperimentsContent(onBack)
    } else {
        SettingsSearchLanding(entry) { Ui106ExperimentsContent(onBack) }
    }
}
