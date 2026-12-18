package io.zer0.muse.ui.chat

import android.view.KeyEvent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

internal class ComposerKeyboardState {
    var isComposing: Boolean = false
        private set
    private var committedAt: Long? = null

    fun onCompositionChanged(composing: Boolean, now: Long) {
        if (isComposing && !composing) committedAt = now
        isComposing = composing
    }

    fun enter(
        eventAt: Long,
        shift: Boolean,
        shortcut: Boolean,
        enterSends: Boolean,
        streaming: Boolean,
        canSend: Boolean,
    ): EnterKeyAction = resolveEnterKeyAction(
        EnterKeyContext(
            isComposingIme = isComposing || committedAt?.let { eventAt <= it } == true,
            isShiftPressed = shift,
            isCtrlOrMetaPressed = shortcut,
            enterSendsMessage = enterSends,
            isStreaming = streaming,
            hasSendableContent = canSend,
        ),
    )

    fun handleHardwareEnter(
        event: KeyEvent,
        value: TextFieldValue,
        enterSends: Boolean,
        streaming: Boolean,
        canSend: Boolean,
        applyEdit: (TextFieldValue) -> Unit,
        onSend: () -> Unit,
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN ||
            (event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) ||
            value.composition != null
        ) return false
        return when (enter(
            eventAt = event.eventTime,
            shift = event.isShiftPressed,
            shortcut = event.isCtrlPressed || event.isMetaPressed,
            enterSends = enterSends,
            streaming = streaming,
            canSend = canSend,
        )) {
            EnterKeyAction.PASS_TO_IME -> false
            EnterKeyAction.INSERT_NEWLINE -> {
                // 多行输入的原生映射不会把 Shift+Enter 当成普通回车。
                if (!event.isShiftPressed) return false
                if (event.repeatCount == 0) applyEdit(composerLineBreak(value))
                true
            }
            EnterKeyAction.BLOCKED_WHILE_STREAMING, EnterKeyAction.NO_OP -> true
            EnterKeyAction.SEND_MESSAGE -> {
                if (event.repeatCount == 0) onSend()
                true
            }
        }
    }

    // Some keyboards dispatch the Send callback immediately after committing their candidate.
    fun canAcceptImeSend(now: Long): Boolean =
        !isComposing && committedAt?.let { now - it < IME_COMMIT_GUARD_MS } != true

    fun reset() {
        isComposing = false
        committedAt = null
    }

    private companion object {
        const val IME_COMMIT_GUARD_MS = 32L
    }
}

internal fun composerLineBreak(value: TextFieldValue): TextFieldValue {
    val start = value.selection.min
    return value.copy(
        text = value.text.replaceRange(start, value.selection.max, "\n"),
        selection = TextRange(start + 1),
        composition = null,
    )
}
