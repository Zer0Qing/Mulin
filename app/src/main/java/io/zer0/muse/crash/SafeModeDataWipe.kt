package io.zer0.muse.crash

import android.app.ActivityManager
import android.content.Context
import io.zer0.common.Logger

internal fun requestApplicationDataWipe(context: Context): Boolean {
    val requested = try {
        context.getSystemService(ActivityManager::class.java)?.clearApplicationUserData() == true
    } catch (error: RuntimeException) {
        Logger.w("SafeModeDataWipe", "系统清除请求失败", error)
        false
    }
    if (!requested) Logger.w("SafeModeDataWipe", "系统未受理应用数据清除请求")
    return requested
}
