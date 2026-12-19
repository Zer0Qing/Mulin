package io.zer0.muse.ui.knowledge

import android.content.res.Resources
import io.zer0.muse.R
import io.zer0.muse.data.LegacyDisplayText
import io.zer0.muse.data.knowledge.KnowledgeDefaultKbEnsurer
import io.zer0.muse.data.usesAuditLocalization

internal fun Resources.defaultLibraryName(id: String, name: String): String =
    if (usesAuditLocalization() && id == KnowledgeDefaultKbEnsurer.DEFAULT_KB_ID && name == LegacyDisplayText.defaultLibraryName) {
        getString(R.string.audit_kb_default)
    } else name

internal fun Resources.defaultLibraryDescription(id: String, description: String): String =
    if (usesAuditLocalization() && id == KnowledgeDefaultKbEnsurer.DEFAULT_KB_ID &&
        description == LegacyDisplayText.defaultLibraryDescription
    ) {
        getString(R.string.audit_kb_default_description)
    } else description
