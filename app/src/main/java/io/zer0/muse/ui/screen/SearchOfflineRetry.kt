package io.zer0.muse.ui.screen

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/** 仅在 [enabled] 为真时监听网络恢复事件；恢复时回调一次，离开组合或条件结束时注销。 */
@Composable
internal fun OnNetworkRestored(enabled: Boolean, onRestored: () -> Unit) {
    val context = LocalContext.current
    val current by rememberUpdatedState(onRestored)
    DisposableEffect(enabled, context) {
        if (!enabled) return@DisposableEffect onDispose {}
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        // 当前已经联网时不注册：否则注册回调会立刻收到 onAvailable，把普通超时刷成死循环重试。
        val active = manager?.activeNetwork
        val online = active != null && manager.getNetworkCapabilities(active)?.let { caps ->
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
        if (manager == null || online) return@DisposableEffect onDispose {}
        val restored = java.util.concurrent.atomic.AtomicBoolean(false)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val validated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (validated && network == manager.activeNetwork && restored.compareAndSet(false, true)) current()
            }
        }
        val registered = runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            manager.registerNetworkCallback(request, callback)
        }.onFailure { io.zer0.common.Logger.w("SearchScreen", "Could not watch network for retrying search", it) }.isSuccess
        onDispose {
            restored.set(true)
            if (registered) runCatching { manager.unregisterNetworkCallback(callback) }
                .onFailure { io.zer0.common.Logger.w("SearchScreen", "Could not stop watching network", it) }
        }
    }
}
