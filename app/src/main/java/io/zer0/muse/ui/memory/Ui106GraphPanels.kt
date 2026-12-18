package io.zer0.muse.ui.memory

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseConstellationPalette
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

@Composable
internal fun Ui106GraphToolbar(
    nodeCount: Int,
    edgeCount: Int,
    isFullscreen: Boolean,
    useObservatorySky: Boolean,
    onBrowse: () -> Unit,
    onToggleSkyTheme: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    onRebuildEdges: (() -> Unit)?,
    linkSource: MemoryGraphNode?,
    onCancelLink: () -> Unit,
    onToggleFullscreen: (() -> Unit)?,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MuseListItem(
            modifier = Modifier.weight(1f),
            minHeight = MuseIconSizes.touchTarget,
            onClick = onBrowse,
            contentHorizontalPadding = MuseSpacing.sm,
            headlineContent = {
                Text(
                    stringResource(R.string.memory_graph_browse_nodes),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    stringResource(R.string.memory_constellation_stats, nodeCount, edgeCount),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { Ui106GraphIcon(MuseIcons.chevronRight) },
        )
        if (onToggleFullscreen != null) {
            MuseTactileButton(
                icon = if (isFullscreen) MuseIcons.x else MuseIcons.maximize,
                contentDescription = stringResource(
                    if (isFullscreen) {
                        R.string.memory_constellation_exit_fullscreen_cd
                    } else {
                        R.string.memory_constellation_fullscreen_cd
                    },
                ),
                onClick = onToggleFullscreen,
            )
        }
        Ui106GraphMenu { dismiss ->
            val themeLabel = if (useObservatorySky) {
                R.string.memory_constellation_theme_paper_cd
            } else {
                R.string.memory_constellation_theme_observatory_cd
            }
            Ui106GraphMenuItem(
                themeLabel,
                if (useObservatorySky) MuseIcons.sun else MuseIcons.moonStars,
                onClick = {
                    dismiss()
                    onToggleSkyTheme()
                },
            )
            if (onOpenSettings != null) {
                Ui106GraphMenuItem(R.string.memory_graph_settings_title, MuseIcons.sliders) {
                    dismiss()
                    onOpenSettings()
                }
            }
            if (onRebuildEdges != null) {
                Ui106GraphMenuItem(R.string.memory_constellation_rebuild_cd, MuseIcons.refresh) {
                    dismiss()
                    onRebuildEdges()
                }
            }
        }
    }
    if (linkSource != null) {
        Row(
            modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.memory_constellation_link_banner, linkSource.title),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(MuseSpacing.sm),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            MuseTactileButton(
                icon = MuseIcons.x,
                contentDescription = stringResource(R.string.common_cancel),
                onClick = onCancelLink,
            )
        }
    }
}

@Composable
internal fun Ui106GraphLegendBar(
    clusters: List<ClusterAnchor>,
    focusedCategory: String?,
    palette: MuseConstellationPalette,
    onSelectCategory: (String?) -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetView: () -> Unit,
    focusedNode: MemoryGraphNode?,
    onInspectFocus: () -> Unit,
) {
    var showLegend by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MuseTactileButton(
            icon = MuseIcons.info,
            contentDescription = stringResource(R.string.ui106_graph_legend),
            onClick = { showLegend = true },
        )
        if (focusedNode != null) {
            MuseListItem(
                modifier = Modifier.weight(1f),
                minHeight = MuseIconSizes.touchTarget,
                onClick = onInspectFocus,
                contentHorizontalPadding = MuseSpacing.xs,
                headlineContent = {
                    Text(
                        focusedNode.title.ifBlank { stringResource(R.string.memory_constellation_untitled_node, focusedNode.factId) },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingContent = { Ui106GraphIcon(MuseIcons.chevronRight) },
            )
        }
        Row {
            MuseTactileButton(
                icon = MuseIcons.minus,
                contentDescription = stringResource(R.string.memory_constellation_zoom_out_cd),
                onClick = onZoomOut,
            )
            MuseTactileButton(
                icon = MuseIcons.plus,
                contentDescription = stringResource(R.string.memory_constellation_zoom_in_cd),
                onClick = onZoomIn,
            )
            MuseTactileButton(
                icon = MuseIcons.compass,
                contentDescription = stringResource(R.string.memory_graph_reset_view),
                onClick = onResetView,
            )
        }
    }

    if (showLegend) {
        MuseBottomSheet(
            onDismissRequest = { showLegend = false },
            headerContent = { Text(stringResource(R.string.ui106_graph_legend), style = MaterialTheme.typography.titleMedium) },
        ) {
            Ui106GraphLegendMark(R.string.ui106_graph_group, palette.labelText, isLine = false)
            Ui106GraphLegendMark(R.string.ui106_graph_link, palette.edgeRelated, isLine = true)
            MuseDivider()
            Column(Modifier.selectableGroup()) {
                Ui106GraphChoiceRow(
                    text = stringResource(R.string.memory_constellation_all_clusters),
                    selected = focusedCategory == null,
                    onClick = {
                        onSelectCategory(null)
                        showLegend = false
                    },
                )
                clusters.forEach { cluster ->
                    key(cluster.category) {
                        Ui106GraphChoiceRow(
                            text = stringResource(
                                R.string.memory_constellation_cluster_chip,
                                memoryCategoryLabel(cluster.category),
                                cluster.memberCount,
                            ),
                            selected = focusedCategory.equals(cluster.category, ignoreCase = true),
                            marker = memoryCategoryColor(cluster.category, palette),
                            onClick = {
                                onSelectCategory(cluster.category)
                                showLegend = false
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106GraphLegendMark(label: Int, color: Color, isLine: Boolean) {
    Row(
        modifier = Modifier.padding(vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(MuseIconSizes.iconSmallTiny)) {
            if (isLine) {
                drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), MuseBorderWidth.thick.toPx())
            } else {
                drawCircle(color, radius = size.minDimension / 3f, center = center)
            }
        }
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun Ui106GraphChoiceRow(text: String, selected: Boolean, onClick: () -> Unit, marker: Color? = null) {
    val accent = MaterialTheme.accentColors.accent
    MuseListItem(
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        minHeight = MuseIconSizes.touchTarget,
        headlineContent = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        leadingContent = marker?.let { color ->
            { Canvas(Modifier.size(MuseIconSizes.iconSmallTiny)) { drawCircle(color) } }
        },
        trailingContent = if (selected) {
            { Ui106GraphIcon(MuseIcons.check, accent) }
        } else {
            null
        },
    )
}

@Composable
internal fun Ui106GraphNodeList(
    nodes: List<MemoryGraphNode>,
    focusedCategory: String?,
    linkSource: MemoryGraphNode?,
    onDismiss: () -> Unit,
    onSelect: (MemoryGraphNode) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val sorted = remember(nodes, focusedCategory, linkSource?.factId) {
        nodes.filterNot { it.factId == linkSource?.factId }.sortedWith(
            compareByDescending<MemoryGraphNode> { it.category.equals(focusedCategory, ignoreCase = true) }
                .thenByDescending { it.isPinned }
                .thenByDescending { it.importance },
        )
    }
    val visible = remember(sorted, query) {
        sorted.filter { it.title.contains(query.trim(), ignoreCase = true) }
    }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Text(
                stringResource(if (linkSource == null) R.string.memory_graph_browse_nodes else R.string.ui106_graph_pick_target),
                style = MaterialTheme.typography.titleMedium,
            )
        },
    ) {
        LazyColumn {
            item(key = "ui106_graph_query") {
                MuseTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(bottom = MuseSpacing.sm),
                    label = { Text(stringResource(R.string.ui106_graph_search_nodes)) },
                    leadingIcon = { Ui106GraphIcon(MuseIcons.search) },
                    singleLine = true,
                )
            }
            if (visible.isEmpty()) {
                item(key = "ui106_graph_empty") {
                    Text(
                        text = stringResource(R.string.ui106_graph_no_match),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(MuseSpacing.md),
                    )
                }
            }
            items(visible, key = { it.factId }) { node ->
                MuseListItem(
                    onClick = { onSelect(node) },
                    headlineContent = { Text(node.title) },
                    supportingContent = { Text(memoryCategoryLabel(node.category)) },
                    leadingContent = { Ui106GraphIcon(if (node.isPinned) MuseIcons.pin else MuseIcons.atom) },
                    trailingContent = { Ui106GraphIcon(MuseIcons.chevronRight) },
                )
                MuseDivider()
            }
        }
    }
}

@Composable
internal fun MemoryGraphInspector(
    node: MemoryGraphNode,
    onLoadFullContent: ((Long, (String?) -> Unit) -> Unit)?,
    nodesById: Map<Long, MemoryGraphNode>,
    relatedEdges: List<MemoryGraphEdge>,
    onSelectNeighbor: (MemoryGraphNode) -> Unit,
    onEdgeAction: ((MemoryGraphEdge, EdgeAction) -> Unit)?,
    onStartLink: (() -> Unit)?,
    onNodeAction: ((MemoryGraphNode, NodeAction) -> Unit)?,
    onDismiss: () -> Unit,
    onInspectNode: ((MemoryGraphNode) -> Unit)? = null,
) {
    var fullContent by remember(node.factId, node.title) { mutableStateOf<String?>(null) }
    var loadingFullContent by remember(node.factId, node.title) { mutableStateOf(onLoadFullContent != null) }
    LaunchedEffect(node.factId, node.title, onLoadFullContent == null) {
        if (onLoadFullContent == null) {
            fullContent = node.title
            loadingFullContent = false
        } else {
            loadingFullContent = true
            onLoadFullContent(node.factId) { content ->
                fullContent = content
                loadingFullContent = false
            }
        }
    }

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = memoryCategoryLabel(node.category),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onStartLink != null || onNodeAction != null) {
                    Ui106GraphMenu { dismiss ->
                        if (onStartLink != null) {
                            Ui106GraphMenuItem(R.string.memory_constellation_action_link, MuseIcons.link) {
                                dismiss()
                                onStartLink()
                            }
                        }
                        if (onNodeAction != null) {
                            Ui106GraphMenuItem(R.string.common_edit, MuseIcons.edit) {
                                dismiss()
                                onDismiss()
                                onNodeAction(node, NodeAction.EDIT)
                            }
                            Ui106GraphMenuItem(
                                if (node.isPinned) R.string.memory_menu_unpin else R.string.memory_menu_pin,
                                MuseIcons.pin,
                            ) {
                                dismiss()
                                onNodeAction(node, NodeAction.PIN)
                            }
                            Ui106GraphMenuItem(R.string.common_delete, MuseIcons.trash, destructive = true) {
                                dismiss()
                                onDismiss()
                                onNodeAction(node, NodeAction.DELETE)
                            }
                        }
                    }
                }
            }
        },
    ) {
        key(node.factId) {
            LazyColumn {
                item(key = "ui106_graph_body") {
                    Ui106GraphNodeBody(node, fullContent, loadingFullContent)
                }
                if (onInspectNode != null) {
                    item(key = "ui107_graph_evidence") {
                        Ui106MemoryRow(stringResource(R.string.ui107_memory_open_evidence), MuseIcons.fileText, {
                            onDismiss()
                            onInspectNode(node)
                        })
                    }
                }
                item(key = "ui106_graph_related") {
                    Text(
                        text = stringResource(R.string.memory_constellation_related_section, relatedEdges.size),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = MuseSpacing.lg, bottom = MuseSpacing.xs),
                    )
                }
                items(relatedEdges, key = { it.id }) { edge ->
                    Ui106GraphEdgeRow(node, edge, nodesById, onSelectNeighbor, onEdgeAction)
                }
            }
        }
    }
}

@Composable
private fun Ui106GraphNodeBody(node: MemoryGraphNode, fullContent: String?, loading: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        if (node.isPinned) {
            Text(stringResource(R.string.memory_card_pinned_badge), style = MaterialTheme.typography.labelLarge)
        }
        if (node.importance > 0) {
            Text(
                stringResource(if (node.importance >= 2) R.string.memory_importance_critical else R.string.memory_importance_important),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (loading || fullContent == null) {
            Text(
                text = stringResource(
                    if (loading) R.string.memory_constellation_loading_detail else R.string.ui106_graph_detail_unavailable,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (loading) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
        }
        SelectionContainer {
            Text(
                text = fullContent?.takeIf { it.isNotBlank() } ?: node.title,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
private fun Ui106GraphEdgeRow(
    node: MemoryGraphNode,
    edge: MemoryGraphEdge,
    nodesById: Map<Long, MemoryGraphNode>,
    onSelectNeighbor: (MemoryGraphNode) -> Unit,
    onEdgeAction: ((MemoryGraphEdge, EdgeAction) -> Unit)?,
) {
    val outgoing = edge.sourceFactId == node.factId
    val neighborId = if (outgoing) edge.targetFactId else edge.sourceFactId
    val neighbor = nodesById[neighborId]
    val fallback = if (outgoing) edge.targetTitle else edge.sourceTitle
    val title = neighbor?.title ?: fallback.ifBlank {
        stringResource(R.string.memory_constellation_untitled_node, neighborId)
    }
    MuseDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        MuseListItem(
            modifier = Modifier.weight(1f),
            onClick = neighbor?.let { { onSelectNeighbor(it) } },
            headlineContent = {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                val relation = stringResource(memoryRelationStringRes(edge.relationType))
                val direction = when (edge.relationType.lowercase()) {
                    "causes", "part_of" -> stringResource(
                        if (outgoing) R.string.ui106_graph_edge_outgoing else R.string.ui106_graph_edge_incoming,
                    )
                    else -> ""
                }
                Text(
                    if (direction.isEmpty()) {
                        relation
                    } else {
                        stringResource(R.string.ui106_graph_edge_label, relation, direction)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = if (neighbor != null) {
                { Ui106GraphIcon(MuseIcons.chevronRight) }
            } else {
                null
            },
        )
        if (onEdgeAction != null) {
            Ui106GraphMenu { dismiss ->
                Ui106GraphMenuItem(R.string.memory_constellation_confirm_edge_cd, MuseIcons.check) {
                    dismiss()
                    onEdgeAction(edge, EdgeAction.CONFIRM)
                }
                Ui106GraphMenuItem(R.string.memory_constellation_delete_edge_cd, MuseIcons.trash, destructive = true) {
                    dismiss()
                    onEdgeAction(edge, EdgeAction.DELETE)
                }
            }
        }
    }
}

@Composable
private fun Ui106GraphMenu(content: @Composable (dismiss: () -> Unit) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            contentDescription = stringResource(R.string.settings_mcp_more),
            onClick = { expanded = true },
        )
        MuseAnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }, alignEnd = true) {
            content { expanded = false }
        }
    }
}

@Composable
private fun Ui106GraphMenuItem(label: Int, icon: ImageVector, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    MuseListItem(
        onClick = onClick,
        leadingContent = { Ui106GraphIcon(icon, color) },
        headlineContent = { Text(stringResource(label), color = color) },
    )
}

@Composable
private fun Ui106GraphIcon(icon: ImageVector, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(MuseIconSizes.iconMedium))
}
