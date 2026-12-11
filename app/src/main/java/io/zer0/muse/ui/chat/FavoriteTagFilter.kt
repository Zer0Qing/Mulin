package io.zer0.muse.ui.chat

sealed interface FavoriteTagFilter {
    data object All : FavoriteTagFilter
    data object Ungrouped : FavoriteTagFilter
    data class Named(val name: String) : FavoriteTagFilter

    fun matches(tag: String?): Boolean = when (this) {
        All -> true
        Ungrouped -> tag == null
        is Named -> tag == name
    }
}
