package io.zer0.muse.data.groupchat

/** 显式选中的文档与助手范围取交集。交集为空时，不能扩大到其他文档。 */
internal fun groupSelectedKnowledgeScope(selected: List<String>, permitted: List<String>?): List<String> =
    if (permitted == null) selected else selected.filter(permitted.toHashSet()::contains)
