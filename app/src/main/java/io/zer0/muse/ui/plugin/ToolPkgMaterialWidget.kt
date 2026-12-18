@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package io.zer0.muse.ui.plugin

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DismissibleDrawerSheet
import androidx.compose.material3.ElevatedAssistChip
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ElevatedSuggestionChip
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.LeadingIconTab
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedIconToggleButton
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun ToolPkgUnavailable(type: String, modifier: Modifier) {
    Text(
        text = stringResource(R.string.toolpkg_component_unavailable, type),
        modifier = modifier,
        color = MaterialTheme.colorScheme.error,
    )
}

internal fun JsonObject.widgetNodes(name: String = "children"): List<JsonObject> =
    (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

internal class ToolPkgWidget(
    val node: JsonObject,
    val active: Boolean,
    private val depth: Int,
    private val visual: ToolPkgVisualState,
    private val submit: ToolPkgAction,
) {
    val type = node.string("type").orEmpty()
    val label = node.string("text") ?: node.string("label") ?: node.string("title")
    val children = node.widgetNodes()

    fun slotNodes(name: String): List<JsonObject> = (node["slots"] as? JsonObject)?.widgetNodes(name).orEmpty()

    fun hasAction(name: String): Boolean = active && node.string(name) != null

    fun send(name: String, value: JsonElement = JsonNull, close: Boolean = false) {
        if (active) {
            val action = node.string(name)
            if (action != null || close) submit(action, value, close)
        }
    }

    fun actionsFor(child: JsonObject) = ToolPkgWidget(child, active && child["enabled"] != JsonPrimitive(false), depth + 1, visual, submit)

    @Composable
    fun content(interactive: Boolean = true) {
        ToolPkgChildren(children, active && interactive, depth, ToolPkgModifierParent.Unscoped, visual, submit)
    }

    fun slot(name: String, interactive: Boolean = false): (@Composable () -> Unit)? {
        val nodes = slotNodes(name)
        val text = node.string(name)
        if (nodes.isEmpty() && text == null) return null
        return {
            if (nodes.isEmpty() && text != null) {
                Text(text)
            } else {
                ToolPkgChildren(nodes, active && interactive, depth, ToolPkgModifierParent.Unscoped, visual, submit)
            }
        }
    }

    @Composable
    fun actionContent() {
        if (children.isNotEmpty()) {
            content(interactive = false)
        } else if (label != null) {
            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else {
            node.string("icon")?.let { name ->
                ToolPkgView(
                    JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("Icon"),
                            "name" to JsonPrimitive(name),
                            "contentDescription" to JsonPrimitive(node.string("contentDescription") ?: name),
                        ),
                    ),
                    false,
                    depth + 1,
                    submit = submit,
                )
            }
        }
    }
}

@Composable
internal fun ToolPkgMaterialWidget(
    node: JsonObject,
    active: Boolean,
    depth: Int,
    modifier: Modifier,
    visual: ToolPkgVisualState,
    submit: ToolPkgAction,
): Boolean {
    val widget = ToolPkgWidget(node, active, depth, visual, submit)
    val layout = modifier.clipToBounds()
    when (widget.type) {
        "DropdownMenu" -> widget.Menu(layout)
        "DropdownMenuItem", "ListItem" -> widget.Item(layout)
        "Badge" -> Badge(
            modifier = layout,
            contentColor = pluginColor(node.string("contentColor"), MaterialTheme.colorScheme.onError),
            content = widget.children.takeIf(List<JsonObject>::isNotEmpty)?.let { { widget.content(false) } },
        )
        "BadgedBox" -> Box(layout.padding(top = MuseSpacing.sm, end = MuseSpacing.sm)) {
            BadgedBox(badge = { widget.slot("badge")?.invoke() }) { widget.content() }
        }
        "TextField", "OutlinedTextField", "BasicTextField" -> widget.Field(layout)
        "Dialog", "AlertDialog", "TimePickerDialog" -> widget.Confirmation(layout)
        "DatePicker" -> widget.Calendar(layout)
        "TimePicker" -> widget.Clock(layout)
        "Accordion", "AdaptiveSidePanel" -> widget.Disclosure(layout)
        "AssistChip", "ElevatedAssistChip", "FilterChip", "ElevatedFilterChip", "SuggestionChip",
        "ElevatedSuggestionChip", "InputChip",
        -> widget.Chip(layout)
        "FilledIconButton", "FilledTonalIconButton", "OutlinedIconButton", "IconToggleButton",
        "FilledIconToggleButton", "FilledTonalIconToggleButton", "OutlinedIconToggleButton",
        "SmallFloatingActionButton", "LargeFloatingActionButton", "ExtendedFloatingActionButton",
        -> widget.IconAction(layout)
        "Tab", "LeadingIconTab" -> widget.TabItem(layout)
        "PrimaryTabRow", "SecondaryTabRow", "PrimaryScrollableTabRow", "SecondaryScrollableTabRow" -> widget.Tabs(layout)
        "NavigationBar", "ShortNavigationBar", "NavigationRail", "WideNavigationRail" -> widget.Navigation(layout)
        "NavigationDrawerItem", "NavigationRailItem", "WideNavigationRailItem", "ShortNavigationBarItem" -> widget.NavigationItem(layout)
        "PermanentDrawerSheet", "DismissibleDrawerSheet" -> widget.DrawerSheet(layout)
        "MaterialTheme" -> Box(layout) { MaterialTheme { widget.content() } }
        "ProvideTextStyle" -> Box(layout) {
            ProvideTextStyle(widgetTextStyle(node.string("style"), LocalTextStyle.current)) { widget.content() }
        }
        "BasicText" -> BasicText(
            text = widget.label.orEmpty(),
            modifier = if (widget.hasAction("onClick")) {
                layout.clickable { widget.send("onClick") }
            } else {
                layout
            },
            style = widgetTextStyle(node.string("style"), LocalTextStyle.current)
                .copy(color = LocalContentColor.current),
            softWrap = node["softWrap"] != JsonPrimitive(false),
            overflow = if (node.string("overflow")?.equals("ellipsis", ignoreCase = true) == true) TextOverflow.Ellipsis else TextOverflow.Clip,
            maxLines = node.number("maxLines")?.toInt()?.coerceIn(1, 100) ?: Int.MAX_VALUE,
        )
        "DisableSelection" -> Box(layout) { DisableSelection { widget.content() } }
        "BoxWithConstraints" -> Box(
            modifier = layout,
            contentAlignment = widgetAlignment(node.string("contentAlignment")),
            propagateMinConstraints = node.bool("propagateMinConstraints"),
        ) { widget.content() }
        "Scaffold" -> widget.PrivateScaffold(layout)
        "Snackbar" -> Snackbar(
            modifier = layout,
            action = widget.slot("action", interactive = true),
            dismissAction = widget.slot("dismissAction", interactive = true),
            actionOnNewLine = node.bool("actionOnNewLine"),
            contentColor = pluginColor(node.string("contentColor"), MaterialTheme.colorScheme.inverseOnSurface),
        ) { widget.content(false) }
        "VerticalDivider" -> VerticalDivider(
            modifier = Modifier.height(MuseIconSizes.touchTarget).then(layout),
            color = pluginColor(node.string("color"), MaterialTheme.colorScheme.outlineVariant),
            thickness = node.number("thickness")?.coerceIn(0f, 16f)?.dp ?: androidx.compose.ui.unit.Dp.Hairline,
        )
        else -> return false
    }
    return true
}

private fun widgetAlignment(value: String?): Alignment = when (value?.lowercase()) {
    "topleft", "topstart" -> Alignment.TopStart
    "topcenter" -> Alignment.TopCenter
    "topright", "topend" -> Alignment.TopEnd
    "centerleft", "centerstart" -> Alignment.CenterStart
    "center" -> Alignment.Center
    "centerright", "centerend" -> Alignment.CenterEnd
    "bottomleft", "bottomstart" -> Alignment.BottomStart
    "bottomcenter" -> Alignment.BottomCenter
    "bottomright", "bottomend" -> Alignment.BottomEnd
    else -> Alignment.TopStart
}

@Composable
internal fun widgetTextStyle(name: String?, fallback: TextStyle): TextStyle = when (name) {
    "headlineLarge" -> MaterialTheme.typography.headlineLarge
    "headlineSmall" -> MaterialTheme.typography.headlineSmall
    "titleLarge" -> MaterialTheme.typography.titleLarge
    "titleMedium" -> MaterialTheme.typography.titleMedium
    "titleSmall" -> MaterialTheme.typography.titleSmall
    "bodyLarge" -> MaterialTheme.typography.bodyLarge
    "bodyMedium" -> MaterialTheme.typography.bodyMedium
    "bodySmall" -> MaterialTheme.typography.bodySmall
    "labelLarge" -> MaterialTheme.typography.labelLarge
    "labelMedium" -> MaterialTheme.typography.labelMedium
    "labelSmall" -> MaterialTheme.typography.labelSmall
    else -> fallback
}

@Composable
private fun ToolPkgWidget.Menu(modifier: Modifier) {
    if (!node.bool("expanded")) return
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().selectableGroup().padding(MuseSpacing.sm)) {
            content()
            if (node.string("onDismiss") != null) {
                MuseCapsuleButton(
                    text = stringResource(R.string.common_close),
                    onClick = { send("onDismiss") },
                    enabled = active,
                    fillWidth = false,
                    variant = IosCapsuleButtonVariant.Text,
                )
            }
        }
    }
}

@Composable
private fun ToolPkgWidget.Item(modifier: Modifier) {
    val menu = type == "DropdownMenuItem"
    val click = { send("onClick") }
    val interaction = when {
        !menu -> Modifier
        "selected" in node -> Modifier.selectable(
            selected = node.bool("selected"),
            enabled = hasAction("onClick"),
            role = Role.RadioButton,
            onClick = click,
        )
        else -> Modifier.clickable(enabled = hasAction("onClick"), role = Role.Button, onClick = click)
    }
    val trailing = slot(if (menu) "trailingIcon" else "trailingContent")
    ListItem(
        headlineContent = slot(if (menu) "text" else "headlineContent") ?: { actionContent() },
        modifier = modifier.then(interaction),
        leadingContent = slot(if (menu) "leadingIcon" else "leadingContent"),
        trailingContent = if (menu && node.bool("selected")) {
            {
                Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    trailing?.invoke()
                    Icon(MuseIcons.check, null)
                }
            }
        } else {
            trailing
        },
        overlineContent = slot("overlineContent"),
        supportingContent = slot("supportingContent"), // essential: 保留插件显式提供的动态内容和数值，避免正文信息丢失。
    )
}

@Composable
private fun ToolPkgWidget.Disclosure(modifier: Modifier) {
    val panel = type == "AdaptiveSidePanel"
    val expanded = node.bool(if (panel) "open" else "expanded")
    val layout = if (MuseMotion.isReducedMotion()) modifier else modifier.animateContentSize(
        MuseMotion.tween(MuseAnimation.NORMAL_MS),
    )
    // Collapsed children leave composition immediately, including their focus and action handlers.
    Column(layout, verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        val actionLabel = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand)
        val header = slot("header")
        if (header != null) header() else label?.let { Text(it) }
        MuseCapsuleButton(
            actionLabel,
            { send("onChange", JsonPrimitive(!expanded)) },
            enabled = hasAction("onChange"),
            fillWidth = false,
        )
        if (panel || expanded) content()
        if (panel && expanded) slot("side", interactive = true)?.invoke()
    }
}

@Composable
private fun ToolPkgWidget.Chip(modifier: Modifier) {
    val click = { send("onClick") }
    val enabled = hasAction("onClick")
    val selected = node.bool("selected")
    val labelContent = slot("label") ?: { Text(label.orEmpty()) }
    val leading = slot("leadingIcon") ?: slot("icon")
    val trailing = slot("trailingIcon")
    when (type) {
        "ElevatedAssistChip" -> ElevatedAssistChip(click, labelContent, modifier, enabled, leading, trailing)
        "ElevatedFilterChip" -> ElevatedFilterChip(selected, click, labelContent, modifier, enabled, leading, trailing)
        "ElevatedSuggestionChip" -> ElevatedSuggestionChip(click, labelContent, modifier, enabled, leading)
        else -> {
            val labelNodes = slotNodes("label")
            val text = label ?: labelNodes.mapNotNull { it.string("text") }.joinToString(" ").take(16384)
            MuseChip(
                selected,
                click,
                text,
                modifier.heightIn(min = MuseIconSizes.touchTarget),
                leading ?: slot("avatar"),
                trailing,
                enabled,
                chipRole = when {
                    type == "FilterChip" || (type == "InputChip" && "selected" in node) -> MuseChipRole.Checkbox
                    else -> MuseChipRole.Button
                },
                labelContent = labelContent.takeIf {
                    labelNodes.isNotEmpty() && labelNodes.singleOrNull()?.string("type") != "Text"
                },
            )
        }
    }
}

@Composable
private fun ToolPkgWidget.IconAction(modifier: Modifier) {
    val action = { send("onClick") }
    val toggle: (Boolean) -> Unit = { send("onChange", JsonPrimitive(it)) }
    val click = hasAction("onClick")
    val change = hasAction("onChange")
    val checked = node.bool("checked")
    val content: @Composable () -> Unit = { actionContent() }
    val color = pluginColor(node.string("contentColor"), MaterialTheme.colorScheme.onPrimaryContainer)
    // The FAB variants lack a disabled parameter. A static label preserves the content during a pending event.
    if (type.endsWith("FloatingActionButton") && !click) {
        Box(modifier) { content() }
        return
    }
    when (type) {
        "FilledIconButton" -> FilledIconButton(action, modifier, click, content = content)
        "FilledTonalIconButton" -> FilledTonalIconButton(action, modifier, click, content = content)
        "OutlinedIconButton" -> OutlinedIconButton(action, modifier, click, content = content)
        "IconToggleButton" -> IconToggleButton(checked, toggle, modifier, change, content = content)
        "FilledIconToggleButton" -> FilledIconToggleButton(checked, toggle, modifier, change, content = content)
        "FilledTonalIconToggleButton" -> FilledTonalIconToggleButton(checked, toggle, modifier, change, content = content)
        "OutlinedIconToggleButton" -> OutlinedIconToggleButton(checked, toggle, modifier, change, content = content)
        "SmallFloatingActionButton" -> SmallFloatingActionButton(action, modifier, contentColor = color, content = content)
        "LargeFloatingActionButton" -> LargeFloatingActionButton(action, modifier, contentColor = color, content = content)
        "ExtendedFloatingActionButton" -> ExtendedFloatingActionButton(action, modifier, contentColor = color) { content() }
    }
}

@Composable
private fun ToolPkgWidget.TabItem(modifier: Modifier) {
    val selected = node.bool("selected")
    val click = { send("onClick") }
    if (type == "LeadingIconTab") {
        LeadingIconTab(selected, click, slot("text") ?: { Text(label.orEmpty()) }, slot("icon") ?: {}, modifier, hasAction("onClick"))
    } else {
        Tab(selected, click, modifier, enabled = hasAction("onClick")) { actionContent() }
    }
}

@Composable
private fun ToolPkgWidget.Tabs(modifier: Modifier) {
    val tabs = slotNodes("tabs").ifEmpty { children }
    val selected = node.number("selectedTabIndex")?.toInt()
    if (selected == null || selected !in tabs.indices ||
        tabs.any { it["visible"] == JsonPrimitive(false) || it.string("type") !in setOf("Tab", "LeadingIconTab") }
    ) {
        ToolPkgUnavailable(type, modifier)
        return
    }
    val divider = slot("divider") ?: { HorizontalDivider() }
    val content: @Composable () -> Unit = {
        tabs.forEachIndexed { index, tab ->
            key(index, tab.string("key"), tab.string("type")) {
                actionsFor(JsonObject(tab + ("selected" to JsonPrimitive(index == selected)))).TabItem(Modifier)
            }
        }
    }
    val theme = MaterialTheme.colorScheme
    val color = pluginColor(node.string("contentColor"), theme.primary)
    val edge = node.number("edgePadding")?.coerceIn(0f, 96f)?.dp ?: MuseSpacing.md
    when (type) {
        "PrimaryTabRow" -> PrimaryTabRow(selected, modifier, contentColor = color, divider = divider, tabs = content)
        "SecondaryTabRow" -> SecondaryTabRow(selected, modifier, contentColor = color, divider = divider, tabs = content)
        "PrimaryScrollableTabRow" -> PrimaryScrollableTabRow(
            selected,
            modifier,
            contentColor = color,
            edgePadding = edge,
            divider = divider,
            tabs = content,
        )
        "SecondaryScrollableTabRow" -> SecondaryScrollableTabRow(
            selected,
            modifier,
            contentColor = color,
            edgePadding = edge,
            divider = divider,
            tabs = content,
        )
    }
}

@Composable
private fun ToolPkgWidget.Navigation(modifier: Modifier) {
    val insets = WindowInsets(0, 0, 0, 0)
    val color = pluginColor(node.string("contentColor"), MaterialTheme.colorScheme.onSurface)
    when (type) {
        "NavigationBar" -> NavigationBar(
            modifier,
            contentColor = color,
            tonalElevation = node.number("tonalElevation")?.coerceIn(0f, 24f)?.dp ?: MuseSpacing.xs,
            windowInsets = insets,
        ) {
            children.forEachIndexed { index, child ->
                if (child["visible"] != JsonPrimitive(false)) {
                    key(index, child.string("key")) {
                        val item = actionsFor(child)
                        if (item.type == "NavigationBarItem") {
                            NavigationBarItem(
                                selected = child.bool("selected"),
                                onClick = { item.send("onClick") },
                                icon = item.slot("icon") ?: {},
                                enabled = item.hasAction("onClick"),
                                label = item.slot("label"),
                                alwaysShowLabel = child["alwaysShowLabel"] != JsonPrimitive(false),
                            )
                        } else {
                            ToolPkgUnavailable(item.type, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        "ShortNavigationBar" -> ShortNavigationBar(modifier, contentColor = color, windowInsets = insets) { content() }
        "NavigationRail" -> NavigationRail(modifier, contentColor = color, windowInsets = insets, header = { slot("header")?.invoke() }) {
            content()
        }
        "WideNavigationRail" -> WideNavigationRail(modifier, windowInsets = insets, header = slot("header")) { content() }
    }
}

@Composable
private fun ToolPkgWidget.DrawerSheet(modifier: Modifier) {
    val insets = WindowInsets(0, 0, 0, 0)
    val elevation = node.number("drawerTonalElevation")?.coerceIn(0f, 24f)?.dp
        ?: androidx.compose.ui.unit.Dp.Hairline
    if (type == "PermanentDrawerSheet") {
        PermanentDrawerSheet(modifier, drawerTonalElevation = elevation, windowInsets = insets) { content() }
    } else {
        DismissibleDrawerSheet(modifier, drawerTonalElevation = elevation, windowInsets = insets) { content() }
    }
}

@Composable
private fun ToolPkgWidget.NavigationItem(modifier: Modifier) {
    val click = { send("onClick") }
    val enabled = hasAction("onClick")
    val selected = node.bool("selected")
    val text = slot("label") ?: { Text(label.orEmpty()) }
    val icon: @Composable () -> Unit = slot("icon") ?: {}
    when (type) {
        "NavigationDrawerItem" -> if (enabled) {
            NavigationDrawerItem(
                label = text,
                selected = selected,
                onClick = click,
                modifier = modifier,
                icon = slot("icon"),
                badge = slot("badge"),
            )
        } else {
            ListItem(
                headlineContent = text,
                modifier = modifier.semantics { disabled() },
                leadingContent = slot("icon"),
                trailingContent = slot("badge"),
            )
        }
        "ShortNavigationBarItem" -> ShortNavigationBarItem(selected, click, icon, text, modifier, enabled)
        "NavigationRailItem" -> NavigationRailItem(
            selected,
            click,
            icon,
            modifier,
            enabled,
            text,
            node["alwaysShowLabel"] != JsonPrimitive(false),
        )
        "WideNavigationRailItem" -> WideNavigationRailItem(
            selected = selected,
            onClick = click,
            icon = icon,
            label = text,
            modifier = modifier,
            enabled = enabled,
            railExpanded = node.bool("railExpanded"),
        )
    }
}

@Composable
private fun ToolPkgWidget.PrivateScaffold(modifier: Modifier) {
    Surface(
        modifier = modifier,
        color = pluginColor(node.string("containerColor"), MaterialTheme.colorScheme.surface),
        contentColor = pluginColor(node.string("contentColor"), MaterialTheme.colorScheme.onSurface),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            slot("topBar", interactive = true)?.invoke()
            content()
            slot("floatingActionButton", interactive = true)?.let { action ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { action() }
            }
            slot("snackbarHost", interactive = true)?.invoke()
            slot("bottomBar", interactive = true)?.invoke()
        }
    }
}
