package io.zer0.muse.ui.workspace

/**
 * 目录列表滚动锚点：按条目路径记住当前首个可见文件，刷新后回到原文件。
 *
 * 刷新期间插入了文件、列表顺序变化时下标会漂移，因此锚点只认路径；
 * 原文件已消失时退到它刷新前的前后邻居（先看后一项，再看前一项），
 * 邻居也找不到时按旧下标夹取到最近位置，并标记为非精确恢复以便界面说明。
 */
object WorkspaceDirectoryScrollAnchor {

    data class Anchor(
        val directory: String,
        val path: String,
        val index: Int,
        val beforePath: String?,
        val afterPath: String?,
    )

    data class Resolution(
        val index: Int,
        val path: String,
        val exact: Boolean,
    )

    /** 记录某个目录当前首个可见项；下标越界（列表为空或尚未布局）时不产生锚点。 */
    fun capture(
        directory: String,
        paths: List<String>,
        visibleIndex: Int,
    ): Anchor? {
        val index = visibleIndex.takeIf { it in paths.indices } ?: return null
        return Anchor(
            directory = directory,
            path = paths[index],
            index = index,
            beforePath = paths.getOrNull(index - 1),
            afterPath = paths.getOrNull(index + 1),
        )
    }

    /**
     * 在新列表中定位锚点。
     *
     * 换了目录、锚点为空或新列表为空时返回 null（不恢复）；
     * [Resolution.exact] 为 false 表示原文件已消失，[Resolution.path] 是就近落点。
     */
    fun resolve(
        anchor: Anchor?,
        directory: String,
        paths: List<String>,
    ): Resolution? {
        if (anchor == null || anchor.directory != directory || anchor.path.isEmpty()) return null
        val exact = paths.indexOf(anchor.path)
        if (exact >= 0) return Resolution(index = exact, path = anchor.path, exact = true)
        if (paths.isEmpty()) return null
        val after = anchor.afterPath?.let(paths::indexOf)?.takeIf { it >= 0 }
        if (after != null) return Resolution(index = after, path = paths[after], exact = false)
        val before = anchor.beforePath?.let(paths::indexOf)?.takeIf { it >= 0 }
        if (before != null) return Resolution(index = before, path = paths[before], exact = false)
        val fallback = anchor.index.coerceIn(0, paths.lastIndex)
        return Resolution(index = fallback, path = paths[fallback], exact = false)
    }
}
