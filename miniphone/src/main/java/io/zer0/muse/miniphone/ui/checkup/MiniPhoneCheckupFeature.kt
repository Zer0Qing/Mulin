package io.zer0.muse.miniphone.ui.checkup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MiniPhoneHost
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.checkup.MpCheckupStore
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import org.koin.compose.koinInject

/**
 * 查岗模块的装配点：从容器取库与宿主，持有门面与协程作用域，把纯渲染的页面接上动作。
 *
 * 立案后立刻解读一次 —— 用户点「发起查岗」期望看到结果，而不是再点一次「解读」。
 * 解读失败会把案卷标成未完成，列表里照样看得见，不会静默消失。
 */
@Composable
internal fun MiniPhoneCheckupFeature(characters: List<MpCharacter>, onBack: () -> Unit) {
    val db = koinInject<MiniPhoneDb>()
    val host = koinInject<MiniPhoneHost>()
    val store = remember(db, host) { MpCheckupStore(db, host) }
    val runCase = io.zer0.muse.miniphone.ui.rememberMiniWrite(R.string.mp_generation_failed)
    val delete = io.zer0.muse.miniphone.ui.rememberMiniWrite()
    MiniPhoneCheckupScreen(
        cases = store.observeRecent(),
        characters = characters,
        evidenceFor = { caseId -> store.observeEvidence(caseId) },
        onStart = { characterId, direction, intensity ->
            runCase {
                val caseId = store.openCase(characterId, direction, intensity)
                check(store.interpret(caseId))
            }
        },
        onInterpret = { caseId -> runCase { check(store.interpret(caseId)) } },
        onDelete = { caseId -> delete { store.deleteCase(caseId) } },
        onBack = onBack,
    )
}
