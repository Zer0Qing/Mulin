package io.zer0.muse.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.getValue
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState

/** 关闭预览时只处理当前详情页的返回提交。后组合的编辑器和浮层仍优先。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatDetailBack(
    nav: NavHostController,
    entry: NavBackStackEntry,
    predictive: Boolean,
    ime: WindowInsets = WindowInsets.ime,
    imeTarget: WindowInsets = WindowInsets.imeAnimationTarget,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    // 键盘刚开始进场时系统可能仍把返回交给页面。只收键盘，保留详情及输入。
    val imeActive by remember(ime, imeTarget, density) {
        derivedStateOf { ime.getBottom(density) > 0 || imeTarget.getBottom(density) > 0 }
    }
    val current by nav.currentBackStackEntryAsState()
    BackHandler(enabled = (!predictive || imeActive) && current === entry && nav.previousBackStackEntry != null) {
        if (nav.currentBackStackEntry !== entry) return@BackHandler
        if (imeActive) keyboard?.hide() else nav.popBackStackSafe()
    }
}
