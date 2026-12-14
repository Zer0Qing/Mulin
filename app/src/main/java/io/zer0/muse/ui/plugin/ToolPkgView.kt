package io.zer0.muse.ui.plugin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.zer0.muse.R
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull

internal typealias ToolPkgAction = (String?, JsonElement, Boolean) -> Unit

internal val LocalToolPkgPrivateMaterial = staticCompositionLocalOf { true }

internal fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.floatOrNull?.takeIf(Float::isFinite)

private fun JsonElement?.dimension(max: Float) = (this as? JsonPrimitive)?.floatOrNull?.takeIf(Float::isFinite)?.coerceIn(0f, max)?.dp

private fun Modifier.pluginLayout(node: JsonObject): Modifier {
    var layout = this
    if (node.bool("fillMaxSize")) layout = layout.fillMaxSize()
    if (node.bool("fillMaxWidth")) layout = layout.fillMaxWidth()
    if (node.bool("fillMaxHeight")) layout = layout.fillMaxHeight()
    node["size"].dimension(960f)?.let { layout = layout.size(it) }
    node["width"].dimension(960f)?.let { layout = layout.width(it) }
    node["height"].dimension(960f)?.let { layout = layout.height(it) }
    node.number("zIndex")?.let { layout = layout.zIndex(it.coerceIn(-8f, 8f)) }
    val padding = node["padding"]
    padding.dimension(96f)?.let { layout = layout.padding(it) }
    if (padding is JsonObject) {
        val horizontal = padding["horizontal"].dimension(96f) ?: androidx.compose.ui.unit.Dp.Hairline
        val vertical = padding["vertical"].dimension(96f) ?: androidx.compose.ui.unit.Dp.Hairline
        layout = layout.padding(
            start = padding["start"].dimension(96f) ?: horizontal,
            top = padding["top"].dimension(96f) ?: vertical,
            end = padding["end"].dimension(96f) ?: horizontal,
            bottom = padding["bottom"].dimension(96f) ?: vertical,
        )
    }
    return layout
}

@Composable
internal fun pluginColor(name: String?, fallback: Color): Color {
    val palette = MaterialTheme.colorScheme
    return when (name) {
        "primary" -> palette.primary
        "primaryContainer" -> palette.primaryContainer
        "onPrimary" -> palette.onPrimary
        "onPrimaryContainer" -> palette.onPrimaryContainer
        "secondary" -> palette.secondary
        "surface" -> palette.surface
        "surfaceVariant" -> palette.surfaceVariant
        "surfaceContainer" -> palette.surfaceContainer
        "onSurface" -> palette.onSurface
        "onSurfaceVariant" -> palette.onSurfaceVariant
        "outlineVariant" -> palette.outlineVariant
        "error" -> palette.error
        else -> {
            // Package colors use RGBA when alpha is present. Compose expects ARGB.
            val hex = name?.takeIf { it.matches(Regex("#(?:[A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})")) }
            val argb = if (hex?.length == 9) "#${hex.takeLast(2)}${hex.substring(1, 7)}" else hex
            argb?.let { Color(android.graphics.Color.parseColor(it)) } ?: fallback
        }
    }
}

@Composable
private fun ToolPkgSlider(node: JsonObject, enabled: Boolean, modifier: Modifier, submit: ToolPkgAction) {
    val minimum = node.number("min") ?: 0f
    val maximum = node.number("max")?.takeIf { it > minimum } ?: (minimum + 1f)
    if (maximum <= minimum || !(maximum - minimum).isFinite()) return
    val value = node.number("value") ?: minimum
    var draft by remember(value) { mutableStateOf(value.coerceIn(minimum, maximum)) }
    MuseSlider(
        value = draft,
        valueRange = minimum..maximum,
        showValueLabel = false,
        enabled = enabled && node.string("onChange") != null,
        modifier = modifier,
        onValueChange = { draft = it },
        onValueChangeFinished = { submit(node.string("onChange"), JsonPrimitive(draft), false) },
    )
}

@Composable
internal fun ToolPkgChildren(
    children: List<JsonObject>,
    enabled: Boolean,
    depth: Int,
    parent: ToolPkgModifierParent,
    visual: ToolPkgVisualState,
    submit: ToolPkgAction,
) {
    children.forEachIndexed { i, child ->
        key(i, child.string("key"), child.string("type")) {
            ToolPkgNode(child, enabled, depth + 1, parent, visual, legacyOverlay = i > 0, submit = submit)
        }
    }
}

/** Render only the structural DSL. Strings and callbacks never turn into native HTML or arbitrary intents. */
@Composable
internal fun ToolPkgView(node: JsonObject, enabled: Boolean, depth: Int = 0, parent: Modifier = Modifier, submit: ToolPkgAction) {
    ToolPkgViewport(parent) {
        ToolPkgNode(
            node,
            enabled,
            depth,
            ToolPkgModifierParent.Unscoped,
            ToolPkgVisualState(),
            legacyOverlay = false,
            submit = submit,
        )
    }
}

@Composable
private fun ToolPkgNode(
    node: JsonObject,
    enabled: Boolean,
    depth: Int,
    parent: ToolPkgModifierParent,
    parentVisual: ToolPkgVisualState,
    legacyOverlay: Boolean,
    submit: ToolPkgAction,
) {
    if (depth > 20 || node["visible"] == JsonPrimitive(false)) return
    val type = node.string("type").orEmpty()
    val children = (node["children"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    val ops = remember(node["modifierOps"]) { decodeToolPkgModifiers(node["modifierOps"]) }
    val visual = parentVisual.after(ops)
    val active = enabled && visual.interactive && node["enabled"] != JsonPrimitive(false)
    val label = sequenceOf("text", "label", "title", "description", "icon")
        .mapNotNull(node::string).firstOrNull(String::isNotBlank).orEmpty()
    if (node["unavailable"] == JsonPrimitive(true) ||
        node["privateUiOnly"] == JsonPrimitive(true) && !LocalToolPkgPrivateMaterial.current
    ) {
        ToolPkgUnavailable(type, Modifier)
        return
    }
    val propClick = node.string("onClick")
    val usesNativeClick = type in NativeClickTypes
    val click = propClick ?: if (usesNativeClick) ops.filterIsInstance<ToolPkgModifierOp.Click>().lastOrNull()?.action else null
    val legacy = when (parent) {
        is ToolPkgModifierParent.InRow -> with(parent.scope) {
            val weight = node.number("weight")?.takeIf { it > 0f }
            if (weight != null && ops.none { it is ToolPkgModifierOp.Weight }) {
                Modifier.weight(weight.coerceIn(0.01f, 32f))
            } else {
                Modifier
            }
        }
        is ToolPkgModifierParent.InBox -> with(parent.scope) {
            if (legacyOverlay && node.bool("fillMaxSize") && node.number("zIndex") != null &&
                ops.none { it is ToolPkgModifierOp.Align || it == ToolPkgModifierOp.MatchParentSize }
            ) {
                Modifier.matchParentSize()
            } else {
                Modifier
            }
        }
        is ToolPkgModifierParent.InColumn, ToolPkgModifierParent.Unscoped -> Modifier
    }
    val ordered = if (usesNativeClick) ops.filterNot { it is ToolPkgModifierOp.Click } else ops
    val layout = legacy.applyToolPkgModifiers(ordered, parent, active, visual.interactive, parentVisual.scale, submit)
        .pluginLayout(node)
    val widgetNode = if (propClick == null && click != null) {
        JsonObject(node + ("onClick" to JsonPrimitive(click)))
    } else {
        node
    }
    if (ToolPkgMaterialWidget(widgetNode, active, depth, layout, visual, submit)) return
    val wrapper = if (propClick != null && visual.interactive) {
        layout.clickable(enabled = active) { submit(propClick, JsonNull, false) }
    } else {
        layout
    }
    val spacing = node["spacing"].dimension(48f) ?: MuseSpacing.sm
    val horizontal = when (node.string("horizontalAlignment")?.lowercase()) {
        "center", "centerhorizontally" -> Alignment.CenterHorizontally
        "end", "right" -> Alignment.End
        else -> Alignment.Start
    }
    val vertical = when (node.string("verticalAlignment")?.lowercase()) {
        "top" -> Alignment.Top
        "bottom" -> Alignment.Bottom
        else -> Alignment.CenterVertically
    }
    when (type) {
        "Text", "Markdown", "Label" -> {
            val style = widgetTextStyle(node.string("style"), LocalTextStyle.current)
            Text(
                label,
                wrapper,
                color = pluginColor(node.string("color"), Color.Unspecified),
                style = style,
                maxLines = node.number("maxLines")?.toInt()?.coerceIn(1, 100) ?: Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        }
        "Button", "FilledTonalButton", "ElevatedButton", "IconButton", "OutlinedButton", "TextButton",
        "FloatingActionButton",
        -> {
            val text = label.ifBlank { children.firstNotNullOfOrNull { it.string("text") ?: it.string("icon") }.orEmpty() }
            MuseCapsuleButton(
                text = text.ifBlank { stringResource(R.string.common_confirm) },
                onClick = { submit(click, JsonNull, false) },
                enabled = active && click != null,
                modifier = layout,
                fillWidth = node.bool("fillMaxWidth"),
                variant = when (type) {
                    "Button" -> IosCapsuleButtonVariant.Primary
                    "TextButton" -> IosCapsuleButtonVariant.Text
                    else -> IosCapsuleButtonVariant.Secondary
                },
                labelMaxLines = 3,
            )
        }
        "Switch", "Checkbox" -> {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = layout.fillMaxWidth()) {
                if (label.isNotBlank()) {
                    Text(text = label, modifier = Modifier.weight(1f))
                }
                val change = node.string("onChange") ?: click
                val checked = node.bool("checked") || node.bool("selected") || node.bool("value")
                val onChange: ((Boolean) -> Unit)? = if (active && change != null) {
                    { value -> submit(change, JsonPrimitive(value), false) }
                } else {
                    null
                }
                when (type) {
                    "Checkbox" -> MuseCheckbox(checked, onChange, enabled = active)
                    else -> MuseSwitch(checked, onChange, contentDescription = label.ifBlank { stringResource(R.string.toolpkg_toggle) })
                }
            }
        }
        "Slider" -> ToolPkgSlider(node, active, layout, submit)
        "RadioButton" -> {
            val change = node.string("onChange")
            val checked = node.bool("checked") || node.bool("selected") || node.bool("value")
            Row(
                modifier = layout.fillMaxWidth().selectable(
                    selected = checked,
                    enabled = active && (click != null || change != null),
                    role = Role.RadioButton,
                    onClick = {
                        if (click != null) {
                            submit(click, JsonNull, false)
                        } else if (change != null) {
                            submit(change, JsonPrimitive(true), false)
                        }
                    },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (label.isNotBlank()) {
                    Text(text = label, modifier = Modifier.weight(1f))
                }
                Box(Modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                    MuseRadioIndicator(checked)
                }
            }
        }
        "Icon" -> {
            val symbol = when ((node.string("name") ?: node.string("icon"))?.lowercase()?.replace("_", "")) {
                "openinnew", "externallink" -> MuseIcons.externalLink
                "arrowback", "arrowleft" -> MuseIcons.arrowLeft
                "arrowforward", "arrowright" -> MuseIcons.arrowRight
                "check", "done" -> MuseIcons.check
                "add", "plus" -> MuseIcons.plus
                "remove", "minus" -> MuseIcons.minus
                "close", "cancel" -> MuseIcons.x
                "refresh", "replay" -> MuseIcons.refresh
                "playarrow", "play" -> MuseIcons.play
                "pause" -> MuseIcons.pause
                "language", "public" -> MuseIcons.globe
                "info" -> MuseIcons.info
                "search" -> MuseIcons.search
                else -> MuseIcons.puzzle
            }
            Icon(
                symbol,
                node.string("contentDescription") ?: label.takeIf(String::isNotBlank),
                wrapper.size(MuseIconSizes.iconSmall),
                tint = pluginColor(node.string("tint"), MaterialTheme.colorScheme.onSurfaceVariant),
            )
        }
        "Spacer" -> Spacer(layout.height(MuseSpacing.xs).width(MuseSpacing.xs))
        "HorizontalDivider", "Divider" -> HorizontalDivider(
            modifier = layout,
            color = pluginColor(node.string("color"), DividerDefaults.color),
            thickness = node.number("thickness")?.takeIf { it in 0f..16f }?.dp ?: DividerDefaults.Thickness,
        )
        "CircularProgressIndicator" -> {
            val progress = node.number("progress")
            val color = pluginColor(node.string("color"), ProgressIndicatorDefaults.circularColor)
            val stroke = node.number("strokeWidth")?.takeIf { it > 0f && it <= 16f }?.dp ?: ProgressIndicatorDefaults.CircularStrokeWidth
            MuseSpinner(
                modifier = layout,
                size = MuseIconSizes.iconMedium,
                color = color,
                strokeWidth = stroke,
                progress = progress,
            )
        }
        "LinearProgressIndicator" -> {
            val progress = node.number("progress")
            val color = pluginColor(node.string("color"), ProgressIndicatorDefaults.linearColor)
            val size = layout.fillMaxWidth()
            if (progress == null) {
                MuseIndeterminateProgressBar(size, color = color)
            } else {
                MuseProgressBar(progress = progress, modifier = size, color = color)
            }
        }
        "SelectionContainer" -> SelectionContainer(layout) {
            ToolPkgChildren(children, active, depth, ToolPkgModifierParent.Unscoped, visual, submit)
        }
        "WebView" -> if (visual.interactive) ToolPkgWeb(node, active, layout, submit)
        "Canvas", "AndroidView" -> Text(
            stringResource(R.string.toolpkg_component_unavailable, type),
            modifier = layout,
            color = MaterialTheme.colorScheme.error,
        )
        "Row", "LazyRow" -> Row(wrapper, horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = vertical) {
            ToolPkgChildren(children, active, depth, ToolPkgModifierParent.InRow(this), visual, submit)
        }
        "Column", "LazyColumn" -> Column(
            wrapper,
            horizontalAlignment = horizontal,
            verticalArrangement = when (node.string("verticalArrangement")?.lowercase()) {
                "bottom", "end" -> Arrangement.spacedBy(spacing, Alignment.Bottom)
                "center" -> Arrangement.spacedBy(spacing, Alignment.CenterVertically)
                else -> Arrangement.spacedBy(spacing)
            },
        ) { ToolPkgChildren(children, active, depth, ToolPkgModifierParent.InColumn(this), visual, submit) }
        "Box" -> Box(
            wrapper,
            contentAlignment = when (node.string("contentAlignment")?.lowercase()) {
                "center" -> Alignment.Center
                "bottomcenter" -> Alignment.BottomCenter
                "topcenter" -> Alignment.TopCenter
                else -> Alignment.TopStart
            },
        ) {
            ToolPkgChildren(children, active, depth, ToolPkgModifierParent.InBox(this), visual, submit)
        }
        "Card", "ElevatedCard", "OutlinedCard", "Surface" -> MuseSurface(
            modifier = wrapper,
            color = pluginColor(node.string("containerColor"), MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(MuseSpacing.sm), verticalArrangement = Arrangement.spacedBy(spacing)) {
                if (label.isNotBlank()) Text(label)
                ToolPkgChildren(children, active, depth, ToolPkgModifierParent.InColumn(this), visual, submit)
            }
        }
        else -> Column(wrapper, verticalArrangement = Arrangement.spacedBy(spacing)) {
            if (label.isNotBlank()) Text(label)
            Text(stringResource(R.string.toolpkg_component_unavailable, type))
            ToolPkgChildren(children, active, depth, ToolPkgModifierParent.InColumn(this), visual, submit)
        }
    }
}

private val NativeClickTypes = setOf(
    "Button", "FilledTonalButton", "ElevatedButton", "IconButton", "FilledIconButton", "OutlinedButton", "TextButton",
    "AssistChip", "FilterChip", "SuggestionChip", "InputChip", "FloatingActionButton", "ExtendedFloatingActionButton",
    "Switch", "Checkbox", "RadioButton",
)
