package io.zer0.muse.ui.artifact

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.artifact.FLOW_CANVAS_MARGIN
import io.zer0.muse.data.artifact.FLOW_NODE_HEIGHT
import io.zer0.muse.data.artifact.FLOW_NODE_WIDTH
import io.zer0.muse.data.artifact.FLOW_POSITION_LIMIT
import io.zer0.muse.data.artifact.FlowchartLayout
import io.zer0.muse.data.artifact.FlowchartPoint
import io.zer0.muse.data.artifact.FlowchartShape
import io.zer0.muse.data.artifact.MERMAID_SOURCE_LIMIT
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlin.math.roundToInt

@Composable
internal fun ArtifactFlowchartEditor(
    graph: FlowchartLayout,
    busy: Boolean,
    conflicted: Boolean,
    error: Int?,
    saveCopy: Boolean,
    onClose: () -> Unit,
    onSave: (String) -> Unit,
) {
    var positions by rememberSaveable(
        graph,
        stateSaver = Saver<Map<String, FlowchartPoint>, String>(
            save = { AppJson.encodeToString(it) },
            restore = { text -> FlowchartLayout.decodePositions(text).takeIf { it.keys == graph.positions.keys } },
        ),
    ) { mutableStateOf(graph.positions) }
    var discard by rememberSaveable { mutableStateOf(false) }
    val changed = positions != graph.positions
    val close = {
        if (!busy) {
            if (changed) discard = true else onClose()
        }
    }
    BackHandler(onBack = close)
    val encoded = remember(graph, positions) { if (changed) graph.encode(positions) else null }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
        MuseTopBar(stringResource(R.string.mermaid_edit_layout), onBack = close)
        Text(
            text = stringResource(R.string.mermaid_layout_gesture),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(MusePaddings.screen),
        )
        ArtifactFlowchartCanvas(
            graph = graph.copy(positions = positions),
            modifier = Modifier.weight(1f),
            onMove = if (busy || conflicted) null else { id, point -> positions = positions + (id to point) },
        )
        val status = when {
            conflicted -> R.string.mermaid_copy_conflict
            encoded != null && encoded.length > MERMAID_SOURCE_LIMIT -> R.string.mermaid_source_too_long
            else -> error
        }
        Column(Modifier.padding(MusePaddings.screen), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            if (status != null) Text(stringResource(status), color = MaterialTheme.colorScheme.error)
            MuseCapsuleButton(
                text = stringResource(if (saveCopy) R.string.mermaid_save_copy else R.string.common_save),
                onClick = { encoded?.let(onSave) },
                enabled = encoded != null && encoded.length <= MERMAID_SOURCE_LIMIT && !conflicted,
                loading = busy,
            )
        }
    }
    if (discard) {
        MuseDialog(
            title = stringResource(R.string.deck_discard_title),
            onDismissRequest = { discard = false },
            content = { Text(stringResource(R.string.deck_discard_detail)) },
            confirmText = stringResource(R.string.deck_discard),
            destructive = true,
            onConfirm = onClose,
        )
    }
}

@Composable
internal fun ArtifactFlowchartCanvas(
    graph: FlowchartLayout,
    modifier: Modifier = Modifier,
    onMove: ((String, FlowchartPoint) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val directions = listOf(
        stringResource(R.string.agent_directives_move_up) to FlowchartPoint(0, -FLOW_CANVAS_MARGIN),
        stringResource(R.string.agent_directives_move_down) to FlowchartPoint(0, FLOW_CANVAS_MARGIN),
        stringResource(R.string.mermaid_move_left) to FlowchartPoint(-FLOW_CANVAS_MARGIN, 0),
        stringResource(R.string.mermaid_move_right) to FlowchartPoint(FLOW_CANVAS_MARGIN, 0),
    )
    var panX by rememberSaveable { mutableFloatStateOf(0f) }
    var panY by rememberSaveable { mutableFloatStateOf(0f) }
    val canMove = onMove != null
    BoxWithConstraints(modifier.fillMaxWidth().clipToBounds().background(colors.surfaceContainerLow)) {
        val maxPanX = (graph.positions.values.maxOf { it.x } + FLOW_NODE_WIDTH + FLOW_CANVAS_MARGIN - maxWidth.value).coerceAtLeast(0f)
        val maxPanY = (graph.positions.values.maxOf { it.y } + FLOW_NODE_HEIGHT + FLOW_CANVAS_MARGIN - maxHeight.value).coerceAtLeast(0f)
        val xLimit by rememberUpdatedState(maxPanX)
        val yLimit by rememberUpdatedState(maxPanY)
        val viewX = panX.coerceIn(0f, maxPanX)
        val viewY = panY.coerceIn(0f, maxPanY)
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectDragGestures { change, movement ->
                    change.consume()
                    panX = (panX.coerceIn(0f, xLimit) - movement.x / density).coerceIn(0f, xLimit)
                    panY = (panY.coerceIn(0f, yLimit) - movement.y / density).coerceIn(0f, yLimit)
                }
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                graph.edges.forEach { edge ->
                    val start = graph.attachment(edge.from, edge.to)
                    val end = graph.attachment(edge.to, edge.from)
                    val from = Offset((start.x - viewX) * density, (start.y - viewY) * density)
                    val to = Offset((end.x - viewX) * density, (end.y - viewY) * density)
                    val stroke = MuseBorderWidth.thick.toPx()
                    drawLine(colors.outline, from, to, stroke)
                    val delta = to - from
                    if (edge.arrow && delta.getDistance() > 0f) {
                        val length = minOf(MuseSpacing.sm.toPx(), delta.getDistance())
                        val back = delta / delta.getDistance() * length
                        val wing = Offset(-back.y, back.x) * 0.5f
                        drawLine(colors.outline, to, to - back + wing, stroke)
                        drawLine(colors.outline, to, to - back - wing, stroke)
                    }
                }
            }
            graph.edges.forEach { edge ->
                val label = edge.label ?: return@forEach
                val start = graph.attachment(edge.from, edge.to)
                val end = graph.attachment(edge.to, edge.from)
                Box(
                    Modifier.absoluteOffset {
                        IntOffset(
                            (((start.x + end.x - FLOW_NODE_WIDTH) / 2f - viewX) * density).roundToInt(),
                            (((start.y + end.y) / 2f - viewY) * density).roundToInt(),
                        )
                    }.size(width = FLOW_NODE_WIDTH.dp, height = MuseSpacing.xl),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        modifier = Modifier.background(colors.surfaceContainerLow).padding(horizontal = MuseSpacing.xs),
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            graph.nodes.forEach { node ->
                key(node.id) {
                    val position = graph.positions.getValue(node.id)
                    val currentPosition by rememberUpdatedState(position)
                    val moveNode by rememberUpdatedState(onMove)
                    val drag = if (canMove) {
                        Modifier.pointerInput(node.id) {
                            var origin = Offset.Zero
                            var delta = Offset.Zero
                            detectDragGestures(
                                onDragStart = {
                                    origin = Offset(currentPosition.x.toFloat(), currentPosition.y.toFloat())
                                    delta = Offset.Zero
                                },
                                onDrag = { change, movement ->
                                    change.consume()
                                    delta += movement / density
                                    moveNode?.invoke(node.id, boundedPoint(origin.x + delta.x, origin.y + delta.y))
                                },
                            )
                        }
                    } else {
                        Modifier
                    }
                    Box(
                        Modifier.absoluteOffset {
                            IntOffset(((position.x - viewX) * density).roundToInt(), ((position.y - viewY) * density).roundToInt())
                        }.size(FLOW_NODE_WIDTH.dp, FLOW_NODE_HEIGHT.dp).then(drag).semantics {
                            contentDescription = node.label
                            if (onMove != null) {
                                customActions = directions.map { (label, shift) ->
                                    CustomAccessibilityAction(label) {
                                        onMove(node.id, boundedPoint((position.x + shift.x).toFloat(), (position.y + shift.y).toFloat()))
                                        true
                                    }
                                }
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val border = MuseBorderWidth.thin.toPx()
                            if (node.shape == FlowchartShape.Decision) {
                                val diamond = Path().apply {
                                    moveTo(center.x, border)
                                    lineTo(size.width - border, center.y)
                                    lineTo(center.x, size.height - border)
                                    lineTo(border, center.y)
                                    close()
                                }
                                drawPath(diamond, colors.primaryContainer)
                                drawPath(diamond, colors.primary, style = Stroke(border))
                            } else {
                                val radius = if (node.shape == FlowchartShape.Rounded) center.y else MuseSpacing.xs.toPx()
                                drawRoundRect(colors.primaryContainer, cornerRadius = CornerRadius(radius))
                                drawRoundRect(colors.primary, cornerRadius = CornerRadius(radius), style = Stroke(border))
                            }
                        }
                        Text(
                            node.label,
                            modifier = Modifier.fillMaxWidth(if (node.shape == FlowchartShape.Decision) 0.6f else 0.9f),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onPrimaryContainer,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private fun boundedPoint(x: Float, y: Float) = FlowchartPoint(
    x.roundToInt().coerceIn(0, FLOW_POSITION_LIMIT),
    y.roundToInt().coerceIn(0, FLOW_POSITION_LIMIT),
)
