package io.zer0.muse.ui.chat

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

// 滚动中无需订阅每一帧的坐标，停止本身会触发读取最终位置。
internal fun settledChatPositions(scrolling: () -> Boolean, position: () -> Pair<Int, Int>): Flow<Pair<Int, Int>> = snapshotFlow {
    if (scrolling()) null else position()
}.filterNotNull().distinctUntilChanged()
