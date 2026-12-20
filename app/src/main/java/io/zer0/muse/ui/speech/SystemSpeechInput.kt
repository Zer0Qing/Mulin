package io.zer0.muse.ui.speech

import android.app.Activity
import android.view.ViewTreeObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.asr.ASRState
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** 告知和权限回调均不代替下一次按下麦克风。 */
@Composable
internal fun rememberSystemSpeechNotice(): () -> Boolean {
    val settings = koinInject<SettingsRepository>()
    val shown by settings.asrTipShownFlow.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    if (visible) {
        MuseDialog(
            onDismissRequest = { visible = false },
            title = stringResource(R.string.chat_asr_tip_title),
            confirmText = stringResource(R.string.common_got_it),
            content = {
                Text(stringResource(R.string.agent_steer_voice_system), style = MaterialTheme.typography.bodyMedium)
            },
            onConfirm = {
                visible = false
                scope.launch {
                    resultOf { settings.saveAsrTipShown(true) }.onError { _, error ->
                        Logger.w("SystemSpeech", "Could not save notice: ${error?.javaClass?.simpleName}")
                    }
                }
            },
            onDismiss = { visible = false },
        )
    }
    return {
        if (!shown) visible = true
        shown && !visible
    }
}

@Composable
internal fun rememberInlineSpeech(current: () -> Boolean): SystemSpeechCapture {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val owner by rememberUpdatedState(current)
    val scope = rememberCoroutineScope()
    val capture = remember(context, scope, view, lifecycle) {
        androidSystemSpeechCapture(context, scope) {
            lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus() && owner()
        }
    }
    DisposableEffect(capture) {
        onDispose { capture.cancelListening() }
    }
    return capture
}

@Composable
internal fun SpeechFocusEffect(onLoss: () -> Unit) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val interrupt by rememberUpdatedState(onLoss)
    DisposableEffect(view, lifecycle) {
        val tree = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) interrupt() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) interrupt()
        }
        tree.addOnWindowFocusChangeListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(listener)
            lifecycle.removeObserver(observer)
        }
    }
}

/** 外部识别页会让宿主失焦。只接收本实例发起且仍有效的一次返回，取消后先等旧结果排空。 */
internal class SystemSpeechActivity(
    private val available: () -> Boolean,
    private val launch: () -> Boolean,
    private val noTranscript: String,
) : VoiceConversationAsr {
    private val mutableState = MutableStateFlow(ASRState())
    override val state = mutableState.asStateFlow()
    private var callback: ((String) -> Unit)? = null
    var outstanding = false
        private set

    override fun shouldUseApiRecording(): Boolean = available()

    override fun startListening(onTranscript: (String) -> Unit): Boolean {
        if (outstanding || !available()) return false
        outstanding = true
        callback = onTranscript
        mutableState.value = ASRState(status = ASRStatus.Listening, isAvailable = true)
        if (!launch()) {
            outstanding = false
            cancelListening()
        }
        return outstanding
    }

    fun returned(text: String?, cancelled: Boolean) {
        outstanding = false
        val deliver = callback ?: return
        callback = null
        mutableState.value = when {
            cancelled -> ASRState()
            text.isNullOrBlank() -> ASRState(status = ASRStatus.Error, errorMessage = noTranscript)
            else -> ASRState(isAvailable = true, transcript = text)
        }
        if (!cancelled && !text.isNullOrBlank()) deliver(text)
    }

    override fun stopListening() = cancelListening()

    override fun cancelListening() {
        callback = null
        mutableState.value = ASRState()
    }
}

@Composable
internal fun rememberSpeechActivity(prompt: String, canLaunch: () -> Boolean = { true }): SystemSpeechActivity {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val window = LocalWindowInfo.current
    val view = LocalView.current
    val currentPrompt by rememberUpdatedState(prompt)
    val allowed by rememberUpdatedState(canLaunch)
    var pending by remember { mutableStateOf<ActivityResult?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { pending = it }
    val speech = remember(context, lifecycle, launcher) {
        SystemSpeechActivity(
            available = { SpeechInput.isAvailable(context) },
            launch = {
                lifecycle.currentState == Lifecycle.State.RESUMED && allowed() &&
                    launcher.launchSafely(SpeechInput.createIntent(currentPrompt), context, context.getString(R.string.asr_system_unavailable))
            },
            noTranscript = context.getString(R.string.chat_voice_no_transcript),
        )
    }
    LaunchedEffect(pending, lifecycleState, window.isWindowFocused, speech) {
        val result = pending ?: return@LaunchedEffect
        if (lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus()) {
            pending = null
            speech.returned(
                SpeechInput.parseResult(result.resultCode, result.data?.extras),
                cancelled = result.resultCode == Activity.RESULT_CANCELED,
            )
        }
    }
    DisposableEffect(speech) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && pending != null) speech.cancelListening()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            speech.cancelListening()
        }
    }
    return speech
}
