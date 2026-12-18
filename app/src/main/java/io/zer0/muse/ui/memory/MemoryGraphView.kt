@file:Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod", "ReturnCount", "LongParameterList")

package io.zer0.muse.ui.memory

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseConstellationPalette
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.constellationColors
import kotlinx.coroutines.CancellationException
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private const val STARDUST_COUNT = 85
private const val MAX_TRACED_NODES = 150
private const val MAX_RELATION_BADGES = 8

private data class ConstellationLinkStart(val nodeId: Long, val pose: ConstellationPose)

@Composable
fun MemoryGraphView(
    state: MemoryGraphViewModel.GraphState,
    modifier: Modifier = Modifier,
    onNodeAction: ((MemoryGraphNode, NodeAction) -> Unit)? = null,
    onEdgeAction: ((MemoryGraphEdge, EdgeAction) -> Unit)? = null,
    onManualLink: ((MemoryGraphNode, MemoryGraphNode, String) -> Unit)? = null,
    onLoadFullContent: ((Long, (String?) -> Unit) -> Unit)? = null,
    onRebuildEdges: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (() -> Unit)? = null,
    onInspectNode: ((MemoryGraphNode) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val constellationColors = MaterialTheme.constellationColors
    var useObservatorySky by rememberSaveable { mutableStateOf(false) }
    val palette = if (useObservatorySky) {
        constellationColors.observatory
    } else {
        constellationColors.paper.copy(
            canvasBg = colors.surface,
            stardust = colors.outlineVariant,
            skeletonEdge = colors.outline,
            edgeRelated = colors.onSurfaceVariant,
            edgeCauses = colors.onSurface,
            edgePartOf = colors.onSurfaceVariant,
            edgeContradicts = colors.error,
            labelText = colors.onSurface,
            labelBg = colors.surface,
            labelBorder = colors.outlineVariant,
            clusterLabelText = colors.onSurfaceVariant,
            clusterLabelBg = colors.surfaceContainer,
            selectionGlow = MaterialTheme.accentColors.accent,
            starCore = colors.surface,
        )
    }

    var showNodeList by rememberSaveable { mutableStateOf(false) }
    var focusedCategory by remember(state.scope, state.spaceId) { mutableStateOf<String?>(null) }
    var linkTargetNode by remember(state.scope, state.spaceId) { mutableStateOf<MemoryGraphNode?>(null) }

    if (state.isLoading) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) { MuseLoadingState() }
        return
    }
    if (state.error != null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(state.error, color = colors.error, style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    if (state.nodes.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            MuseEmptyState(
                title = stringResource(R.string.memory_graph_empty_title),
                subtitle = stringResource(R.string.memory_graph_empty_subtitle),
            )
        }
        return
    }

    val nodes = state.nodes
    val nodesById = remember(nodes) { nodes.associateBy { it.factId } }
    val sizeDp = remember(nodes) {
        val maxClusterSize = nodes.groupingBy { it.category.lowercase() }.eachCount().values.maxOrNull() ?: 1
        val categoryCount = nodes.map { it.category.lowercase() }.distinct().size
        val ring = clusterNodeRing(maxClusterSize)
        maxOf(1280f, (ring + 260f) / 0.22f, categoryCount * 220f)
    }
    val constellation = remember(nodes, state.edges, sizeDp) {
        buildClusterConstellation(nodes, sizeDp, state.edges)
    }
    val clusterLabels = constellation.clusters.associate { anchor ->
        anchor.category to stringResource(
            R.string.memory_constellation_cluster_chip,
            memoryCategoryLabel(anchor.category),
            anchor.memberCount,
        )
    }
    val relationLabels = mapOf(
        "related_to" to stringResource(R.string.memory_graph_link_type_related),
        "causes" to stringResource(R.string.memory_graph_link_type_causes),
        "part_of" to stringResource(R.string.memory_graph_link_type_part_of),
        "contradicts" to stringResource(R.string.memory_graph_link_type_contradicts),
    )

    val density = LocalDensity.current
    val cameraScope = rememberCoroutineScope()
    val camera = remember(state.scope, state.spaceId) { ConstellationCamera(cameraScope) }
    val focusTrail = remember(camera) { ConstellationFocusTrail() }
    var selectedNodeId by remember(camera) { mutableStateOf<Long?>(null) }
    var showNodeDetails by remember(camera) { mutableStateOf(false) }
    var viewportSize by remember(camera) { mutableStateOf(IntSize.Zero) }
    val hits = remember(constellation) { ConstellationHits() }
    val reducedMotion = MuseMotion.isReducedMotion()
    val normalDuration = if (reducedMotion) 0 else MuseMotion.duration(MuseAnimation.NORMAL_MS)
    val focusDuration = if (reducedMotion) 0 else MuseMotion.duration(MuseAnimation.ENTER_MS)
    val fastDuration = if (reducedMotion) 0 else MuseMotion.duration(MuseAnimation.FAST_NORMAL_MS)
    val selectedNode = selectedNodeId?.let(nodesById::get)
    var linkStart by remember(camera) { mutableStateOf<ConstellationLinkStart?>(null) }
    val linkSourceNode = linkStart?.nodeId?.let(nodesById::get)
    val neighborhood = remember(selectedNode?.factId, nodesById, state.edges) {
        selectedNode?.let { constellationNeighborhood(it.factId, nodesById.keys, state.edges) }
    }
    val activeFocus = neighborhood?.takeIf { linkSourceNode == null }
    val dashedEdge = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 7f), 0f) }

    fun framePose(bounds: ConstellationBounds, viewport: IntSize, maxZoom: Float): ConstellationPose {
        val wPx = with(density) { (bounds.maxX - bounds.minX).coerceAtLeast(160f).dp.toPx() }
        val hPx = with(density) { (bounds.maxY - bounds.minY).coerceAtLeast(160f).dp.toPx() }
        val zoom = minOf(viewport.width / wPx, viewport.height / hPx).coerceIn(CONSTELLATION_MIN_ZOOM, maxZoom)
        val center = with(density) {
            Offset(((bounds.minX + bounds.maxX) / 2f).dp.toPx(), ((bounds.minY + bounds.maxY) / 2f).dp.toPx())
        }
        return ConstellationPose(zoom, center * -zoom)
    }

    fun frameOverview(viewport: IntSize): ConstellationPose =
        framePose(computeConstellationBounds(constellation.nodeCenters.values), viewport, maxZoom = 1.08f)

    fun focusOnStar(node: MemoryGraphNode) {
        val center = constellation.nodeCenters[node.factId] ?: return
        val pose = camera.frame.pose
        val relatives = constellationNeighborhood(node.factId, nodesById.keys, state.edges)
        val positions = relatives.nodeIds.mapNotNull { id ->
            constellation.nodeCenters[id]?.let { with(density) { Offset(it.x.dp.toPx(), it.y.dp.toPx()) } }
        }
        val target = constellationFocusPose(
            selected = with(density) { Offset(center.x.dp.toPx(), center.y.dp.toPx()) },
            neighbors = positions,
            viewport = Size(viewportSize.width.toFloat(), viewportSize.height.toFloat()),
            currentZoom = pose.zoom,
        )
        focusTrail.select(node.factId, pose)
        val duration = if (selectedNodeId == null) focusDuration else normalDuration
        selectedNodeId = node.factId
        showNodeDetails = false
        camera.moveTo(target, duration, revealRelations = true)
    }

    fun returnFromFocus() {
        val bookmark = focusTrail.back(nodesById.keys) ?: return
        selectedNodeId = bookmark.nodeId
        showNodeDetails = false
        camera.snapTo(camera.frame.pose)
        camera.moveTo(bookmark.pose, normalDuration)
    }

    fun pickNode(node: MemoryGraphNode) {
        val source = linkSourceNode
        when {
            source?.factId == node.factId -> Unit
            source != null -> linkTargetNode = node
            selectedNodeId == node.factId -> returnFromFocus()
            else -> focusOnStar(node)
        }
    }

    fun zoomAroundViewportCenter(factor: Float) {
        val pose = camera.frame.pose.transform(Offset.Zero, Offset.Zero, factor)
        camera.moveTo(pose, fastDuration)
    }

    LaunchedEffect(reducedMotion) { if (reducedMotion) camera.finish() }
    LifecycleResumeEffect(camera) {
        onPauseOrDispose { camera.finish() }
    }
    LaunchedEffect(nodesById, onManualLink == null) {
        if (onManualLink == null || linkSourceNode == null) {
            linkStart = null
            linkTargetNode = null
        } else if (linkTargetNode?.let { it.factId !in nodesById } == true) {
            linkTargetNode = null
        }
    }
    LaunchedEffect(nodesById, selectedNodeId) {
        if (selectedNodeId != null && selectedNode == null) returnFromFocus()
    }

    val resetView = {
        focusTrail.clear()
        selectedNodeId = null
        showNodeDetails = false
        focusedCategory = null
        camera.moveTo(frameOverview(viewportSize), normalDuration)
    }

    val nodeLabelTextSizePx = with(density) { MaterialTheme.typography.labelSmall.fontSize.toPx() }
    val clusterTextSizePx = with(density) { MaterialTheme.typography.labelSmall.fontSize.toPx() }
    val relationTextSizePx = with(density) { MaterialTheme.typography.labelSmall.fontSize.toPx() }
    val labelPaint = remember(nodeLabelTextSizePx) {
        android.graphics.Paint().apply {
            textSize = nodeLabelTextSizePx
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.LEFT
        }
    }
    val clusterPaint = remember(clusterTextSizePx) {
        android.graphics.Paint().apply {
            textSize = clusterTextSizePx
            isAntiAlias = true
            isFakeBoldText = true
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }
    val relationPaint = remember(relationTextSizePx) {
        android.graphics.Paint().apply {
            textSize = relationTextSizePx
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }

    val onSelectCategory: (String?) -> Unit = { category ->
        if (category == null) {
            resetView()
        } else {
            focusTrail.clear()
            selectedNodeId = null
            showNodeDetails = false
            focusedCategory = category
            focusBoundsForCategory(constellation, nodes, category)?.let { bounds ->
                camera.moveTo(framePose(bounds, viewportSize, maxZoom = 1.85f), normalDuration)
            }
        }
    }
    val onCanvasTap by rememberUpdatedState { tap: Offset, doubleTap: Boolean ->
        val hitRadius = with(density) { (MuseIconSizes.touchTarget / 2).toPx() }
        val hit = hits.nodeAt(tap, hitRadius, activeFocus?.nodeIds)
        val node = hit?.let(nodesById::get)
        val blankOverview = node == null && selectedNodeId == null && linkSourceNode == null
        when {
            node != null -> pickNode(node)
            linkSourceNode != null -> Unit
            selectedNodeId != null -> returnFromFocus()
            doubleTap && camera.frame.pose.zoom > 1.4f -> resetView()
            doubleTap -> {
                val center = Offset(viewportSize.width / 2f, viewportSize.height / 2f)
                val target = camera.frame.pose.transform(tap - center, Offset.Zero, 1.65f)
                camera.moveTo(target, fastDuration)
            }
            else -> focusedCategory = null
        }
        blankOverview && !doubleTap
    }
    val clearLink = {
        linkStart = null
        linkTargetNode = null
    }
    val cancelLink = {
        linkStart?.let { camera.moveTo(it.pose, normalDuration) }
        clearLink()
    }
    PredictiveBackHandler(enabled = selectedNode != null && linkSourceNode == null && !showNodeList && !showNodeDetails) { events ->
        val bookmark = focusTrail.previous(nodesById.keys) ?: run {
            events.collect {}
            return@PredictiveBackHandler
        }
        val preview = camera.beginBack()
        try {
            events.collect { event ->
                if (!reducedMotion) camera.seekBack(preview, bookmark, event.progress)
            }
            if (camera.isBackActive(preview)) returnFromFocus()
        } catch (cancelled: CancellationException) {
            camera.cancelBack(preview, fastDuration)
            throw cancelled
        }
    }
    BackHandler(enabled = linkSourceNode != null && linkTargetNode == null && !showNodeList, onBack = cancelLink)

    Column(modifier = modifier) {
        Ui106GraphToolbar(
            nodeCount = nodes.size,
            edgeCount = state.edges.size,
            isFullscreen = isFullscreen,
            useObservatorySky = useObservatorySky,
            onBrowse = { showNodeList = true },
            onToggleSkyTheme = { useObservatorySky = !useObservatorySky },
            onOpenSettings = onOpenSettings,
            onRebuildEdges = onRebuildEdges,
            linkSource = linkSourceNode,
            onCancelLink = cancelLink,
            onToggleFullscreen = onToggleFullscreen,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(MuseShapes.small)
                .background(palette.canvasBg)
                .onSizeChanged { size ->
                    if (size != viewportSize) {
                        if (viewportSize == IntSize.Zero) camera.snapTo(frameOverview(size)) else camera.finish()
                        hits.clear()
                        viewportSize = size
                    }
                }
                .pointerInput(camera) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        camera.snapTo(camera.frame.pose)
                    }
                }
                .pointerInput(camera) {
                    detectTransformGestures { centroid, panChange, zoomChange, _ ->
                        val center = Offset(size.width / 2f, size.height / 2f)
                        camera.snapTo(camera.frame.pose.transform(centroid - center, panChange, zoomChange))
                    }
                }
                .pointerInput(camera, hits) {
                    var blankTapAt = Long.MIN_VALUE
                    var blankTapPosition = Offset.Zero
                    detectTapGestures(onTap = { tap ->
                        val now = SystemClock.uptimeMillis()
                        val doubleTap = blankTapAt != Long.MIN_VALUE &&
                            now - blankTapAt in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
                            (tap - blankTapPosition).getDistance() <= viewConfiguration.touchSlop
                        blankTapAt = if (onCanvasTap(tap, doubleTap)) now else Long.MIN_VALUE
                        blankTapPosition = tap
                    })
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                hits.clear()
                val frame = camera.frame
                val currentZoom = frame.pose.zoom
                val screenOrigin = center + frame.pose.pan
                val selectedId = selectedNodeId.takeIf { activeFocus != null }
                val neighborIds = activeFocus?.nodeIds.orEmpty()
                if (useObservatorySky) drawStarfieldBackdrop(palette, size) else drawGraphGrid(palette)

                fun toScreen(center: ConstellationCenter): Offset =
                    Offset(center.x.dp.toPx(), center.y.dp.toPx()) * currentZoom + screenOrigin

                // 1. 星座星云软光晕
                if (useObservatorySky) {
                    constellation.clusters.forEach { anchor ->
                        val tone = memoryCategoryColor(anchor.category, palette)
                        val center = toScreen(ConstellationCenter(anchor.x, anchor.y))
                        val haloPx = (anchor.spread * 1.45f).dp.toPx() * currentZoom
                        if (center.x + haloPx < 0f || center.x - haloPx > size.width ||
                            center.y + haloPx < 0f || center.y - haloPx > size.height
                        ) {
                            return@forEach
                        }
                        val clusterFocused = focusedCategory == null || focusedCategory.equals(anchor.category, ignoreCase = true)
                        val alphaFactor = when {
                            selectedId != null -> 1f - 0.55f * frame.ring
                            clusterFocused -> 1f
                            else -> 0.25f
                        }
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(tone.copy(alpha = 0.14f * alphaFactor), Color.Transparent),
                                center = center,
                                radius = haloPx.coerceAtLeast(1f),
                            ),
                            radius = haloPx.coerceAtLeast(1f),
                            center = center,
                        )
                    }
                }

                // 2. 簇内最小生成树星座骨架连线
                if (useObservatorySky && selectedId == null) {
                    constellation.skeletonEdges.forEach { (aId, bId) ->
                        val aNode = nodesById[aId] ?: return@forEach
                        val aPos = constellation.nodeCenters[aId]?.let(::toScreen) ?: return@forEach
                        val bPos = constellation.nodeCenters[bId]?.let(::toScreen) ?: return@forEach
                        val activeCluster = focusedCategory == null || focusedCategory.equals(aNode.category, ignoreCase = true)
                        val skeletonAlpha = when {
                            activeCluster -> 0.18f
                            else -> 0.04f
                        }
                        drawLine(
                            color = palette.skeletonEdge.copy(alpha = skeletonAlpha),
                            start = aPos,
                            end = bPos,
                            strokeWidth = MuseBorderWidth.thin.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }

                val edgeMidPoints = mutableListOf<Triple<MemoryGraphEdge, Offset, Color>>()
                val path = Path()
                val relations = activeFocus?.edges ?: state.edges
                val relationProgress = if (activeFocus == null) 1f else frame.relations
                val traceRelations = activeFocus?.traceEdges == true && nodes.size <= MAX_TRACED_NODES
                if (relationProgress > 0f) {
                    relations.forEach { edge ->
                        val aPos = constellation.nodeCenters[edge.sourceFactId]?.let(::toScreen) ?: return@forEach
                        val bPos = constellation.nodeCenters[edge.targetFactId]?.let(::toScreen) ?: return@forEach
                        val delta = bPos - aPos
                        val ctrl = (aPos + bPos) * 0.5f + Offset(-delta.y, delta.x) * 0.10f
                        val arc = ConstellationArc(aPos, ctrl, bPos)
                        if (!arc.intersects(size, margin = MuseSpacing.sm.toPx())) return@forEach

                        val isContradiction = edge.relationType.equals("contradicts", ignoreCase = true)
                        val isCauses = edge.relationType.equals("causes", ignoreCase = true)
                        val relColor = memoryRelationColor(edge.relationType, palette)
                        val edgeAlpha = when {
                            selectedId != null -> 0.94f * if (traceRelations) 1f else relationProgress
                            focusedCategory != null -> {
                                val sCat = nodesById[edge.sourceFactId]?.category
                                val tCat = nodesById[edge.targetFactId]?.category
                                if (sCat.equals(focusedCategory, true) || tCat.equals(focusedCategory, true)) 0.72f else 0.12f
                            }
                            else -> if (edge.weight >= 0.7f) 0.58f else 0.34f
                        }
                        val partial = traceRelations && relationProgress < 1f
                        val painted = if (partial) arc.reveal(relationProgress, fromTarget = selectedId == edge.targetFactId) else arc
                        path.reset()
                        path.moveTo(painted.start.x, painted.start.y)
                        path.quadraticTo(painted.control.x, painted.control.y, painted.end.x, painted.end.y)
                        drawPath(
                            path = path,
                            color = relColor.copy(alpha = edgeAlpha),
                            style = Stroke(
                                width = when {
                                    selectedId != null -> MuseBorderWidth.thick.toPx()
                                    edge.weight >= 0.7f -> MuseBorderWidth.medium.toPx()
                                    else -> MuseBorderWidth.thin.toPx()
                                },
                                cap = StrokeCap.Round,
                                pathEffect = dashedEdge.takeIf { isContradiction },
                            ),
                        )

                        if (relationProgress < 1f) return@forEach
                        val mid = (aPos + bPos) * 0.25f + ctrl * 0.5f
                        if (isCauses && edgeAlpha > 0.25f) {
                            drawCauseArrow(mid, delta.x, delta.y, relColor.copy(alpha = edgeAlpha))
                        } else if (edge.weight >= 0.7f && !isContradiction && edgeAlpha > 0.25f) {
                            drawCircle(relColor.copy(alpha = edgeAlpha), radius = MuseSpacing.xxs.toPx(), center = mid)
                        }
                        if (selectedId != null && mid.x in 0f..size.width && mid.y in 0f..size.height) {
                            edgeMidPoints += Triple(edge, mid, relColor)
                        }
                    }
                }

                // 4. 发光星体
                nodes.forEach { node ->
                    val rawCenter = constellation.nodeCenters[node.factId] ?: return@forEach
                    val pos = toScreen(rawCenter)
                    val degree = constellation.nodeDegrees[node.factId] ?: 0
                    val radiusPx = starRadiusDp(node, degree).dp.toPx() * currentZoom.coerceIn(0.65f, 1.35f)
                    if (pos.x + radiusPx * 4 < 0f || pos.x - radiusPx * 4 > size.width ||
                        pos.y + radiusPx * 4 < 0f || pos.y - radiusPx * 4 > size.height
                    ) {
                        return@forEach
                    }
                    hits.stars[node.factId] = pos
                    val tone = memoryCategoryColor(node.category, palette)
                    val isSelected = selectedId == node.factId
                    val isLinkSource = linkSourceNode?.factId == node.factId
                    val inFocus = when {
                        selectedId != null -> node.factId in neighborIds
                        focusedCategory != null -> node.category.equals(focusedCategory, ignoreCase = true)
                        else -> true
                    }
                    val dim = when {
                        inFocus -> 1f
                        selectedId != null -> 1f - 0.80f * frame.ring
                        else -> 0.20f
                    }

                    if (useObservatorySky) {
                        drawCircle(tone.copy(alpha = 0.14f * dim), radius = radiusPx * 2.5f, center = pos)
                        drawCircle(tone.copy(alpha = 0.28f * dim), radius = radiusPx * 1.65f, center = pos)
                    }
                    drawCircle(tone.copy(alpha = 0.94f * dim), radius = radiusPx, center = pos)
                    drawCircle(palette.starCore.copy(alpha = 0.85f * dim), radius = radiusPx * 0.38f, center = pos)

                    if (node.isPinned) {
                        drawStarFlare(pos, radiusPx * 2.55f, tone.copy(alpha = 0.85f * dim))
                    }
                    if (isSelected) {
                        drawCircle(
                            color = palette.selectionGlow.copy(alpha = frame.ring),
                            radius = radiusPx * (1.38f + 0.27f * frame.ring),
                            center = pos,
                            style = Stroke(width = MuseBorderWidth.thick.toPx()),
                        )
                    } else if (isLinkSource) {
                        drawCircle(
                            color = palette.edgeCauses,
                            radius = radiusPx * 1.85f,
                            center = pos,
                            style = Stroke(
                                width = MuseBorderWidth.thick.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                            ),
                        )
                    }
                }

                // 5. 焦点模式：邻边中点关系标签
                val obstacles = mutableListOf<ScreenLabelBox>()
                edgeMidPoints.forEach { (edge, mid, relColor) ->
                    if (obstacles.size >= MAX_RELATION_BADGES) return@forEach
                    val relText = relationLabels[edge.relationType.lowercase()] ?: relationLabels["related_to"].orEmpty()
                    if (relText.isNotEmpty()) {
                        drawRelationBadge(
                            id = edge.id,
                            text = relText,
                            center = mid,
                            textColor = relColor,
                            bgColor = palette.labelBg,
                            borderColor = relColor.copy(alpha = 0.55f),
                            paint = relationPaint,
                            obstacles = obstacles,
                        )?.let(obstacles::add)
                    }
                }

                // 6. 星群标题徽标（记录为障碍物，避免节点标签与之重叠）
                if (selectedId == null) {
                    constellation.clusters.forEach { anchor ->
                        val clusterVisible = focusedCategory == null || focusedCategory.equals(anchor.category, ignoreCase = true)
                        if (!clusterVisible) return@forEach
                        val label = clusterLabels[anchor.category] ?: anchor.category
                        val anchorPos = toScreen(ConstellationCenter(anchor.x, anchor.y))
                        val labelY = anchorPos.y - (anchor.spread * 0.88f).dp.toPx() * currentZoom
                        val margin = MuseSpacing.xxl.toPx()
                        if (anchorPos.x in -80f..(size.width + 80f) && labelY in margin..(size.height - margin)) {
                            val tone = memoryCategoryColor(anchor.category, palette)
                            val box = drawClusterBadge(
                                id = -(anchor.category.hashCode().toLong()),
                                text = label,
                                center = Offset(anchorPos.x, labelY),
                                textColor = palette.clusterLabelText,
                                bgColor = palette.clusterLabelBg,
                                borderColor = tone.copy(alpha = 0.5f),
                                paint = clusterPaint,
                                density = density,
                            )
                            obstacles += box
                        }
                    }
                }

                // 7. 节点标签（碰撞避让 + 缩放分层数量限制）
                val labelMaxCount = when {
                    selectedId != null -> 14
                    currentZoom < 0.65f -> 10
                    currentZoom < 1.1f -> 22
                    else -> 46
                }
                val topMarginPx = MuseSpacing.md.toPx()
                val bottomReservePx = MuseSpacing.md.toPx()
                val padH = MuseSpacing.lg.toPx()
                val chipH = labelPaint.textSize + MuseSpacing.mdTight.toPx()
                val maxChipW = size.width / 2f

                val candidates = nodes.mapNotNull { node ->
                    val isSelected = node.factId == selectedId
                    val isNeighbor = selectedId != null && node.factId in neighborIds
                    if (selectedId != null && !isNeighbor) return@mapNotNull null
                    if (selectedId == null && focusedCategory != null && !node.category.equals(focusedCategory, ignoreCase = true)) {
                        return@mapNotNull null
                    }
                    val degree = constellation.nodeDegrees[node.factId] ?: 0
                    val showAtCurrentZoom = isSelected || isNeighbor || node.isPinned || node.importance >= 2 ||
                        currentZoom >= 0.68f || (currentZoom >= 0.50f && node.importance >= 1)
                    if (!showAtCurrentZoom) return@mapNotNull null

                    val center = constellation.nodeCenters[node.factId] ?: return@mapNotNull null
                    val pos = toScreen(center)
                    if (pos.x < padH || pos.x > size.width - padH ||
                        pos.y < topMarginPx || pos.y > size.height - bottomReservePx
                    ) {
                        return@mapNotNull null
                    }
                    val radiusPx = starRadiusDp(node, degree).dp.toPx() * currentZoom.coerceIn(0.65f, 1.35f)
                    val display = ellipsizeText(node.title, labelPaint, maxChipW - padH)
                    val chipW = labelPaint.measureText(display) + padH
                    val priority = (if (isSelected) 10_000 else 0) +
                        (if (isNeighbor) 4_000 else 0) +
                        (if (node.isPinned) 1_000 else 0) +
                        node.importance * 200 +
                        degree * 40
                    LabelCandidate(
                        node = node,
                        starScreenX = pos.x,
                        starScreenY = pos.y,
                        starRadiusPx = radiusPx,
                        chipWidthPx = chipW,
                        chipHeightPx = chipH,
                        priority = priority,
                    )
                }

                val placed = placeConstellationLabels(candidates, obstacles, labelMaxCount)
                placed.forEach { item ->
                    hits.labels += item.box
                    val isSelected = item.node.factId == selectedId
                    val tone = memoryCategoryColor(item.node.category, palette)
                    val display = ellipsizeText(item.node.title, labelPaint, maxChipW - padH)
                    drawRoundRect(
                        color = if (isSelected) tone.copy(alpha = 0.26f) else palette.labelBg,
                        topLeft = Offset(item.box.left, item.box.top),
                        size = Size(item.box.right - item.box.left, item.box.bottom - item.box.top),
                        cornerRadius = CornerRadius(chipH / 2f, chipH / 2f),
                    )
                    drawRoundRect(
                        color = if (isSelected) tone else palette.labelBorder,
                        topLeft = Offset(item.box.left, item.box.top),
                        size = Size(item.box.right - item.box.left, item.box.bottom - item.box.top),
                        cornerRadius = CornerRadius(chipH / 2f, chipH / 2f),
                        style = Stroke(width = if (isSelected) MuseBorderWidth.medium.toPx() else MuseBorderWidth.hairline.toPx()),
                    )
                    labelPaint.color = palette.labelText.toArgbInt()
                    drawContext.canvas.nativeCanvas.drawText(
                        display,
                        item.box.left + padH / 2f,
                        (item.box.top + item.box.bottom) / 2f + labelPaint.textSize / 3f,
                        labelPaint,
                    )
                }
            }
        }
        Ui106GraphLegendBar(
            clusters = constellation.clusters,
            focusedCategory = focusedCategory,
            palette = palette,
            onSelectCategory = onSelectCategory,
            onZoomIn = { zoomAroundViewportCenter(1.35f) },
            onZoomOut = { zoomAroundViewportCenter(0.74f) },
            onResetView = if (activeFocus != null) ::returnFromFocus else resetView,
            focusedNode = selectedNode?.takeIf { linkSourceNode == null },
            onInspectFocus = { showNodeDetails = true },
        )
    }

    val source = linkSourceNode
    val target = linkTargetNode?.let { nodesById[it.factId] }
    if (showNodeList) {
        Ui106GraphNodeList(
            nodes = nodes,
            focusedCategory = focusedCategory,
            linkSource = source,
            onDismiss = { showNodeList = false },
            onSelect = { node ->
                showNodeList = false
                if (source == null && selectedNodeId == node.factId) showNodeDetails = true else pickNode(node)
            },
        )
    } else if (source != null && target != null && onManualLink != null) {
        io.zer0.muse.ui.common.feedback.MuseDialog(
            onDismissRequest = { linkTargetNode = null },
            title = stringResource(R.string.memory_graph_link_type_title),
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { linkTargetNode = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    relationLabels.forEach { (type, label) ->
                        MuseActionSheetRow(text = label) {
                            onManualLink(source, target, type)
                            clearLink()
                            focusOnStar(target)
                        }
                    }
                }
            },
        )
    } else if (showNodeDetails && selectedNode != null && neighborhood != null) {
        MemoryGraphInspector(
            node = selectedNode,
            onLoadFullContent = onLoadFullContent,
            nodesById = nodesById,
            relatedEdges = neighborhood.edges,
            onSelectNeighbor = ::focusOnStar,
            onEdgeAction = onEdgeAction,
            onStartLink = if (onManualLink == null) {
                null
            } else {
                {
                    linkStart = ConstellationLinkStart(selectedNode.factId, camera.frame.pose)
                    showNodeDetails = false
                }
            },
            onNodeAction = onNodeAction,
            onInspectNode = onInspectNode,
            onDismiss = { showNodeDetails = false },
        )
    }
}

private fun DrawScope.drawGraphGrid(palette: MuseConstellationPalette) {
    val interval = MuseSpacing.xxl.toPx()
    val radius = MuseBorderWidth.thin.toPx()
    var y = interval / 2
    while (y < size.height) {
        var x = interval / 2
        while (x < size.width) {
            drawCircle(palette.stardust, radius = radius, center = Offset(x, y))
            x += interval
        }
        y += interval
    }
}

private fun starRadiusDp(node: MemoryGraphNode, degree: Int): Float = when {
    node.isPinned -> 14.5f
    node.importance >= 2 -> 13.5f
    node.importance == 1 || degree >= 3 -> 11f
    else -> 8.5f
}

private fun DrawScope.drawStarfieldBackdrop(palette: MuseConstellationPalette, canvasSize: Size) {
    drawRect(color = palette.canvasBg)
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(palette.canvasNebulaPrimary.copy(alpha = 0.24f), Color.Transparent),
            center = Offset(canvasSize.width * 0.28f, canvasSize.height * 0.30f),
            radius = maxOf(canvasSize.width, canvasSize.height) * 0.65f,
        ),
    )
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(palette.canvasNebulaSecondary.copy(alpha = 0.18f), Color.Transparent),
            center = Offset(canvasSize.width * 0.76f, canvasSize.height * 0.72f),
            radius = maxOf(canvasSize.width, canvasSize.height) * 0.55f,
        ),
    )
    for (i in 0 until STARDUST_COUNT) {
        val fx = (((i * 73 + 19) % 997) / 997f) * canvasSize.width
        val fy = (((i * 137 + 43) % 991) / 991f) * canvasSize.height
        val r = (0.7f + (i % 3) * 0.45f).dp.toPx()
        val a = 0.08f + (i % 4) * 0.045f
        drawCircle(
            color = palette.stardust.copy(alpha = a),
            radius = r,
            center = Offset(fx, fy),
        )
    }
}

private fun DrawScope.drawStarFlare(center: Offset, armPx: Float, color: Color) {
    val corePx = armPx * 0.18f
    val path = Path().apply {
        moveTo(center.x, center.y - armPx)
        quadraticTo(center.x, center.y, center.x + corePx, center.y - corePx)
        lineTo(center.x + armPx, center.y)
        quadraticTo(center.x, center.y, center.x + corePx, center.y + corePx)
        lineTo(center.x, center.y + armPx)
        quadraticTo(center.x, center.y, center.x - corePx, center.y + corePx)
        lineTo(center.x - armPx, center.y)
        quadraticTo(center.x, center.y, center.x - corePx, center.y - corePx)
        close()
    }
    drawPath(path = path, color = color)
}

private fun DrawScope.drawCauseArrow(mid: Offset, dx: Float, dy: Float, color: Color) {
    val angle = atan2(dy, dx)
    val arrowLen = MuseSpacing.sm.toPx()
    val spread = (PI / 5.5).toFloat()
    val left = Offset(
        mid.x - cos(angle - spread) * arrowLen,
        mid.y - sin(angle - spread) * arrowLen,
    )
    val right = Offset(
        mid.x - cos(angle + spread) * arrowLen,
        mid.y - sin(angle + spread) * arrowLen,
    )
    drawLine(color, mid, left, strokeWidth = MuseBorderWidth.medium.toPx(), cap = StrokeCap.Round)
    drawLine(color, mid, right, strokeWidth = MuseBorderWidth.medium.toPx(), cap = StrokeCap.Round)
}

private fun DrawScope.drawRelationBadge(
    id: Long,
    text: String,
    center: Offset,
    textColor: Color,
    bgColor: Color,
    borderColor: Color,
    paint: android.graphics.Paint,
    obstacles: List<ScreenLabelBox>,
): ScreenLabelBox? {
    val w = paint.measureText(text) + MuseSpacing.mdTight.toPx()
    val h = paint.textSize + MuseSpacing.smTight.toPx()
    val left = center.x - w / 2f
    val top = center.y - h / 2f
    val box = ScreenLabelBox(id, left, top, left + w, top + h)
    if (left < 0 || top < 0 || box.right > size.width || box.bottom > size.height || obstacles.any(box::overlaps)) {
        return null
    }
    drawRoundRect(
        color = bgColor,
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(h / 2f, h / 2f),
    )
    drawRoundRect(
        color = borderColor,
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(h / 2f, h / 2f),
        style = Stroke(width = MuseBorderWidth.hairline.toPx()),
    )
    paint.color = textColor.toArgbInt()
    drawContext.canvas.nativeCanvas.drawText(
        text,
        center.x,
        top + h / 2f + paint.textSize / 3f,
        paint,
    )
    return box
}

private fun ScreenLabelBox.overlaps(other: ScreenLabelBox): Boolean =
    left < other.right && right > other.left && top < other.bottom && bottom > other.top

private fun DrawScope.drawClusterBadge(
    id: Long,
    text: String,
    center: Offset,
    textColor: Color,
    bgColor: Color,
    borderColor: Color,
    paint: android.graphics.Paint,
    density: Density,
): ScreenLabelBox {
    val padH = with(density) { MuseSpacing.lg.toPx() }
    val w = paint.measureText(text) + padH
    val h = paint.textSize + with(density) { MuseSpacing.mdTight.toPx() }
    val left = center.x - w / 2f
    val top = center.y - h / 2f
    drawRoundRect(
        color = bgColor,
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(h / 2f, h / 2f),
    )
    drawRoundRect(
        color = borderColor,
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(h / 2f, h / 2f),
        style = Stroke(width = MuseBorderWidth.hairline.toPx()),
    )
    paint.color = textColor.toArgbInt()
    drawContext.canvas.nativeCanvas.drawText(
        text,
        center.x,
        top + h / 2f + paint.textSize / 3f,
        paint,
    )
    return ScreenLabelBox(id = id, left = left, top = top, right = left + w, bottom = top + h)
}

private fun ellipsizeText(text: String, paint: android.graphics.Paint, maxWidthPx: Float): String {
    if (text.isBlank() || paint.measureText(text) <= maxWidthPx) return text
    val ellipsis = "…"
    var cut = text.length
    while (cut > 0 && paint.measureText(text.substring(0, cut) + ellipsis) > maxWidthPx) {
        cut--
    }
    return if (cut <= 0) ellipsis else text.substring(0, cut) + ellipsis
}

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(),
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt(),
)

enum class NodeAction { EDIT, DELETE, PIN, LINK }
enum class EdgeAction { CONFIRM, DELETE }
