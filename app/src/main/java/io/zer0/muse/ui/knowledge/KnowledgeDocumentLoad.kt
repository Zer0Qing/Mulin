package io.zer0.muse.ui.knowledge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// The DAO flow stays open after its first response. Later updates may still
// fail, but an obsolete subscription must never finish a newer refresh.
internal class KnowledgeDocumentLoad {
    var request by mutableIntStateOf(0)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    private var delivered by mutableStateOf(false)

    fun writable(token: Int): Boolean = delivered && !refreshing && !failed && token == request

    fun refresh() {
        if (refreshing) return
        delivered = false
        refreshing = true
        failed = false
        request++
    }

    fun receive(token: Int, failed: Boolean): Boolean {
        if (token != request) return false
        refreshing = false
        delivered = !failed
        this.failed = failed
        return true
    }
}
