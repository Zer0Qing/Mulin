package io.zer0.muse.ui.assistant

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.UserPersona
import io.zer0.muse.data.assistant.UserPersonaStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal sealed interface PersonaPickerPanel {
    data class Actions(val persona: UserPersona) : PersonaPickerPanel
    data class Form(val previous: UserPersona?) : PersonaPickerPanel
    data class Delete(val persona: UserPersona) : PersonaPickerPanel
}

internal sealed interface PersonaPickerFocus {
    data object Create : PersonaPickerFocus
    data class Actions(val id: String) : PersonaPickerFocus
    data class Selection(val removedId: String) : PersonaPickerFocus
}

internal enum class PersonaPickerError(@StringRes val message: Int) {
    Select(R.string.user_persona_picker_selection_failed),
    SelectionUnavailable(R.string.user_persona_picker_selection_unavailable),
    Save(R.string.common_save_failed),
    Delete(R.string.user_persona_picker_delete_failed),
    Conflict(R.string.user_persona_picker_conflict),
}

internal class UserPersonaPickerState(
    private val store: UserPersonaStore,
    private val assistantId: String,
    private val scope: CoroutineScope,
) {
    var panel by mutableStateOf<PersonaPickerPanel?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<PersonaPickerError?>(null)
        private set
    var returnFocus by mutableStateOf<PersonaPickerFocus?>(null)

    fun openCreate() = open(PersonaPickerPanel.Form(previous = null))

    fun openActions(persona: UserPersona) = open(PersonaPickerPanel.Actions(persona))

    fun openForm(persona: UserPersona) = open(PersonaPickerPanel.Form(persona))

    fun openDelete(persona: UserPersona) = open(PersonaPickerPanel.Delete(persona))

    private fun open(next: PersonaPickerPanel) {
        if (busy) return
        returnFocus = null
        error = null
        panel = next
    }

    fun closePanel() {
        if (busy) return
        dismissPanel()
    }

    private fun dismissPanel() {
        returnFocus = when (val current = panel) {
            null -> null
            is PersonaPickerPanel.Actions -> PersonaPickerFocus.Actions(current.persona.id)
            is PersonaPickerPanel.Form -> current.previous?.let { PersonaPickerFocus.Actions(it.id) } ?: PersonaPickerFocus.Create
            is PersonaPickerPanel.Delete -> PersonaPickerFocus.Actions(current.persona.id)
        }
        panel = null
        error = null
    }

    fun select(id: String?) {
        submit(PersonaPickerError.Select) {
            if (store.select(assistantId, id)) null else PersonaPickerError.SelectionUnavailable
        }
    }

    fun save(previous: UserPersona?, name: String, text: String) {
        if (name.isBlank() || text.isBlank()) return
        submit(PersonaPickerError.Save) {
            val next = UserPersona(previous?.id ?: UUID.randomUUID().toString(), name.trim(), text.trim())
            val saved = if (previous == null) {
                store.upsert(next)
                true
            } else {
                store.updateIfCurrent(previous, next)
            }
            if (saved) {
                dismissPanel()
                null
            } else {
                PersonaPickerError.Conflict
            }
        }
    }

    fun confirmDelete() {
        val target = (panel as? PersonaPickerPanel.Delete)?.persona ?: return
        if (error == PersonaPickerError.Conflict) return
        submit(PersonaPickerError.Delete) {
            if (store.deleteIfCurrent(target)) {
                dismissPanel()
                // The deleted row may still be present while the observed selection catches up.
                returnFocus = PersonaPickerFocus.Selection(removedId = target.id)
                null
            } else {
                PersonaPickerError.Conflict
            }
        }
    }

    private fun submit(failure: PersonaPickerError, change: suspend () -> PersonaPickerError?) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                error = when (val result = resultOf { change() }) {
                    is Result.Success -> result.data
                    is Result.Error -> failure
                }
            } finally {
                busy = false
            }
        }
    }
}
