package io.zer0.muse.ui.common.media

import kotlin.math.abs

// Only an outward horizontal gesture starting at the edge belongs to the pager.
internal fun passPanToPager(dx: Float, dy: Float, currentX: Float, boundedX: Float): Boolean =
    abs(dx) > abs(dy) && currentX == boundedX
