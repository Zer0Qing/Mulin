package io.zer0.muse.miniphone.ui.roleplay

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MiniPhoneHost
import io.zer0.muse.miniphone.api.MiniPhoneModelBindingException
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.roleplay.MpRoleplayStore
import io.zer0.muse.miniphone.ui.launchGuarded
import org.koin.compose.koinInject

private const val TAG_ROLEPLAY = "MiniPhoneRoleplay"

/**
 * 跑团模块的装配点：从容器取库与宿主，把门面动作接到纯渲染页。
 *
 * 开局只建立局面，不调生成桥；推进与结案才让角色续写。生成失败由门面守住，
 * 回合与结局都不会被凭空写进存档。
 */
@Composable
internal fun MiniPhoneRoleplayFeature(characters: List<MpCharacter>, onBack: () -> Unit) {
    val db = koinInject<MiniPhoneDb>()
    val host = koinInject<MiniPhoneHost>()
    val store = remember(db, host) { MpRoleplayStore(db, host) }
    val scope = rememberCoroutineScope()
    val scripts = remember(store) { store.observeScripts() }
    val write = io.zer0.muse.miniphone.ui.rememberMiniWrite()
    val context = LocalContext.current
    val reportBindingError: suspend (Throwable) -> Unit = { error ->
        val message = if (error is MiniPhoneModelBindingException) R.string.mp_role_model_unavailable else R.string.mp_generation_failed
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    MiniPhoneRoleplayScreen(
        scripts = scripts,
        characters = characters,
        savesFor = { scriptId -> store.observeSaves(scriptId) },
        endingsFor = { scriptId -> store.observeEndings(scriptId) },
        onCreateScript = { title, body -> checkNotNull(store.createScript(title, body)) },
        onUpdateScript = { id, title, body ->
            check(store.updateScript(id, title, body))
        },
        onDeleteScript = store::deleteScript,
        onStartRun = { scriptId, characterId, title ->
            write { checkNotNull(store.startRun(scriptId = scriptId, characterId = characterId, title = title)) }
        },
        onAdvance = { saveId, action ->
            scope.launchGuarded(TAG_ROLEPLAY, "推进回合", onError = reportBindingError) { check(store.advance(saveId, action)) }
        },
        onConclude = { saveId ->
            scope.launchGuarded(
                TAG_ROLEPLAY,
                "生成结局",
                onError = reportBindingError,
            ) { checkNotNull(store.conclude(saveId)) }
        },
        onDeleteSave = store::deleteSave,
        onBack = onBack,
        onFork = { saveId, turn, title ->
            write { checkNotNull(store.fork(saveId, turn, title)) }
        },
    )
}
