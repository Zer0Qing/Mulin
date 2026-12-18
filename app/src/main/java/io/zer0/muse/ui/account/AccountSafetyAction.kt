package io.zer0.muse.ui.account

import io.zer0.muse.R

/** 账户相关操作的安全边界：清缓存、退出登录与注销账号必须分开确认，互不代替。 */
internal enum class AccountSafetyAction(val titleRes: Int, val messageRes: Int, val confirmRes: Int) {
    ClearCache(
        R.string.finish_n_account_clear_cache,
        R.string.finish_n_account_clear_cache_confirm,
        R.string.finish_n_account_clear_cache_action,
    ),
    Logout(
        R.string.finish_n_account_logout,
        R.string.finish_n_account_logout_confirm,
        R.string.finish_n_account_logout_action,
    ),
    DeleteAccount(
        R.string.finish_n_account_delete,
        R.string.finish_n_account_delete_confirm,
        R.string.finish_n_account_delete_action,
    ),
}

internal object AccountSafetyPolicy {
    /** 清缓存只去数据管理页处理可重建副本，不退出登录、不改账号字段。 */
    fun clearCacheLogsOut(): Boolean = false

    /** 退出登录只清账号会话字段，保留本机会话、缓存与电脑上的原文件。 */
    fun logoutClearsLocalData(): Boolean = false

    /** 注销账号不由本机代执行：没有服务端注销能力时不伪造成功。 */
    fun deleteAccountExecutesLocally(): Boolean = false

    fun destructive(action: AccountSafetyAction): Boolean = action != AccountSafetyAction.ClearCache
}
