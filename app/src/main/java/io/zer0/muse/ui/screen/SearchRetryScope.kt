package io.zer0.muse.ui.screen

/**
 * H33：离线时正文检索失败只提示可重试；网络恢复后自动补搜一次当前查询。
 */
internal fun shouldRetrySearchOnReconnect(searchError: String?, isSearching: Boolean): Boolean =
    searchError != null && !isSearching

internal fun retryCurrentSearch(
    tab: Int,
    allError: String?,
    searchingAll: Boolean,
    messageError: String?,
    searchingMessages: Boolean,
): Boolean = when (tab) {
    0 -> shouldRetrySearchOnReconnect(allError, searchingAll)
    1 -> shouldRetrySearchOnReconnect(messageError, searchingMessages)
    else -> false
}
