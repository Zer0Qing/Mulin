package io.zer0.muse.ui.knowledge

// A document version has a single automatic landing. Explicit navigation
// never waits for a late search, citation or reading-history result.
internal class KnowledgeEntryPosition {
    private var claimed = false
    private var userControlled = false

    fun takeOver() {
        userControlled = true
    }

    fun claim(resolved: Boolean, historyReady: Boolean, hit: Int?, history: Int?): Int? {
        if (claimed || userControlled || !resolved || !historyReady) return null
        claimed = true
        return hit ?: history?.takeIf { it > 0 }
    }
}
