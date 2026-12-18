package io.zer0.muse.data

internal object OnboardingProgress {
    const val WELCOME = 0
    const val PREFERENCES = 2
    const val PROVIDER = 5
    const val LOCAL_DOWNLOADS = 9

    val pages = listOf(WELCOME, PREFERENCES, PROVIDER, LOCAL_DOWNLOADS)

    // Preserve the saved step IDs used by earlier versions of setup.
    fun resumablePage(page: Int, providerSkipped: Boolean): Int = when (page) {
        WELCOME -> WELCOME
        1, PREFERENCES -> PREFERENCES
        3, 4, PROVIDER -> PROVIDER
        6 -> if (providerSkipped) LOCAL_DOWNLOADS else PROVIDER
        7, 8, LOCAL_DOWNLOADS -> LOCAL_DOWNLOADS
        else -> WELCOME
    }
}
