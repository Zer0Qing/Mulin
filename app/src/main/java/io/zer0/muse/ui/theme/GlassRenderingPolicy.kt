package io.zer0.muse.ui.theme

internal fun usesSolidGlassFallback(highContrast: Boolean, reducedMotion: Boolean): Boolean =
    highContrast || reducedMotion
