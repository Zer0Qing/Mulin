package io.zer0.muse.ui.plugin

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.FileObserver
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import io.zer0.common.Logger
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginKillSwitch
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import java.util.UUID

internal object ToolPkgDesktopWidgets {
    data class Binding(val owner: String, val identity: String, val widget: String, val token: String = UUID.randomUUID().toString())
    data class Choice(val plugin: PluginManager.InstalledPlugin, val id: String, val title: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pending = mutableMapOf<Int, kotlinx.coroutines.Job>()
    private val invalid = mutableMapOf<Int, Binding>()
    private var monitored: ToolPkgHost? = null
    private var killSwitch: FileObserver? = null
    private var observation: kotlinx.coroutines.Job? = null

    private fun manager(context: Context) = AppWidgetManager.getInstance(context)
    private fun provider(context: Context) = ComponentName(context, ToolPkgDesktopWidgetProvider::class.java)
    fun owns(context: Context, id: Int): Boolean =
        id != AppWidgetManager.INVALID_APPWIDGET_ID && manager(context).getAppWidgetInfo(id)?.provider == provider(context)

    private fun prefs(context: Context) = context.getSharedPreferences("toolpkg_desktop_widgets", Context.MODE_PRIVATE)

    fun binding(context: Context, id: Int): Binding? {
        val saved = prefs(context).getString(id.toString(), null) ?: return null
        val fields = saved.split('\n', limit = 4)
        if (fields.size < 3) return null
        val token = fields.getOrNull(3) ?: UUID.nameUUIDFromBytes(saved.toByteArray(Charsets.UTF_8)).toString()
        return Binding(fields[0], fields[1], fields[2], token)
    }

    fun configure(context: Context, id: Int, binding: Binding): Boolean = owns(context, id) &&
        prefs(context).edit().putString(id.toString(), listOf(binding.owner, binding.identity, binding.widget, binding.token).joinToString("\n")).commit()

    fun delete(context: Context, id: Int) {
        pending.remove(id)?.cancel()
        invalid.remove(id)
        prefs(context).edit().remove(id.toString()).apply()
    }

    suspend fun eligible(host: ToolPkgHost, binding: Binding): PluginManager.InstalledPlugin? {
        val plugin = host.manager.findPlugin(binding.owner) ?: return null
        return plugin.takeIf {
            host.enabled() && host.currentPackage(binding.owner, binding.identity) &&
                host.permitted(it, PluginCapabilityGateway.UI_INTERACTIVE)
        }
    }

    suspend fun choices(host: ToolPkgHost): List<Choice> = buildList {
        if (!host.enabled()) return@buildList
        for (plugin in host.manager.list()) {
            if ("DesktopWidget" !in plugin.toolPkgFeatures || !host.permitted(plugin, PluginCapabilityGateway.UI_INTERACTIVE)) continue
            try {
                val catalog = withTimeoutOrNull(5_000) {
                    host.dispatch(plugin.id, plugin.contentSha256, buildJsonObject { put("op", "catalog") })
                } as? JsonObject ?: continue
                (catalog["widgets"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().forEach { widget ->
                    val id = widget.string("id") ?: return@forEach
                    add(Choice(plugin, id, widget.string("title") ?: id))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("ToolPkgWidget", "Widget selection could not read a package catalog", failure)
            }
        }
    }

    fun observe(context: Context, host: ToolPkgHost) {
        if (monitored === host) return
        monitored = host
        val application = context.applicationContext
        killSwitch?.stopWatching()
        @Suppress("DEPRECATION")
        val observer = object : FileObserver(application.filesDir.absolutePath, CREATE or MOVED_TO or DELETE or MOVED_FROM) {
            override fun onEvent(event: Int, path: String?) {
                if (path == PluginKillSwitch.FLAG_FILE) scope.launch { clearInvalid(application, host) }
            }
        }
        killSwitch = observer
        observer.startWatching()
        observation?.cancel()
        observation = scope.launch {
            combine(host.manager.revisionFlow, host.ledger.changes, host.settings.pluginsGloballyEnabledFlow) { _, _, _ -> Unit }
                .collect { clearInvalid(application, host) }
        }
    }

    private suspend fun clearInvalid(context: Context, host: ToolPkgHost) {
        manager(context).getAppWidgetIds(provider(context)).forEach { id ->
            val binding = binding(context, id)
            if (binding != null && eligible(host, binding) == null) {
                if (owns(context, id) && binding == binding(context, id)) {
                    pending.remove(id)?.cancel()
                    invalid[id] = binding
                    show(context, id, null, null)
                }
            } else if (invalid.remove(id) == binding && binding != null && owns(context, id)) {
                update(context, id)
            }
        }
    }

    fun update(context: Context, id: Int, settled: () -> Unit = {}) {
        val application = context.applicationContext
        pending.remove(id)?.cancel()
        pending[id] = scope.launch {
            val host = ToolPkgHost.current()
            if (host != null) observe(application, host)
            val binding = binding(application, id)
            try {
                val screen = if (binding != null && host != null && eligible(host, binding) != null) {
                    withTimeoutOrNull(6_000) {
                        host.dispatch(
                            binding.owner, binding.identity,
                            buildJsonObject {
                                put("op", "widget")
                                put("id", binding.widget)
                            },
                        )
                    } as? JsonObject
                } else {
                    null
                }
                if (owns(application, id) && binding == binding(application, id)) {
                    val valid = binding != null && host != null && eligible(host, binding) != null
                    if (owns(application, id) && binding == binding(application, id)) {
                        val visible = screen.takeIf { valid }
                        show(application, id, binding.takeIf { visible != null && visible["clickable"] != JsonPrimitive(false) }, visible)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("ToolPkgWidget", "Widget refresh failed", failure)
                if (owns(application, id) && binding == binding(application, id)) show(application, id, null, null)
            }
        }.also { job ->
            job.invokeOnCompletion {
                scope.launch { pending.remove(id, job) }
                settled()
            }
        }
    }

    private fun show(context: Context, id: Int, binding: Binding?, screen: JsonObject?) {
        val snapshot = snapshot(screen?.get("tree") as? JsonObject)
        val views = RemoteViews(context.packageName, R.layout.widget_toolpkg).apply {
            setTextViewText(R.id.toolpkg_widget_title, screen?.string("title") ?: context.getString(R.string.toolpkg_widget_title))
            setTextViewText(
                R.id.toolpkg_widget_body,
                snapshot.lines.joinToString("\n").ifBlank {
                    context.getString(R.string.toolpkg_widget_unavailable)
                },
            )
            setViewVisibility(
                R.id.toolpkg_widget_progress,
                if (snapshot.progress != null) android.view.View.VISIBLE else android.view.View.GONE,
            )
            snapshot.progress?.let { setProgressBar(R.id.toolpkg_widget_progress, 100, it, false) }
            val click = binding?.let {
                val intent = Intent(context, ToolPkgWidgetClickActivity::class.java)
                    .setData(clickUri(id, it))
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            setOnClickPendingIntent(R.id.toolpkg_widget_root, click)
        }
        manager(context).updateAppWidget(id, views)
    }

    data class Snapshot(val lines: List<String>, val progress: Int?)

    fun clickUri(id: Int, binding: Binding): Uri = Uri.Builder()
        .scheme("mulin-widget").authority("open").appendPath(id.toString()).appendPath(binding.token).build()

    suspend fun clickTarget(context: Context, host: ToolPkgHost, id: Int, uri: Uri?): ToolPkgLaunch? {
        val binding = binding(context, id) ?: return null
        if (uri != clickUri(id, binding) || !owns(context, id)) return null
        val plugin = eligible(host, binding) ?: return null
        val catalog = withTimeoutOrNull(5_000) {
            host.dispatch(plugin.id, plugin.contentSha256, buildJsonObject { put("op", "catalog") })
        } as? JsonObject ?: return null
        val registered = (catalog["widgets"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.any { it.string("id") == binding.widget && it["clickable"] != JsonPrimitive(false) } == true
        val current = if (registered) eligible(host, binding) else null
        return current?.takeIf { owns(context, id) && binding == binding(context, id) }
            ?.let { ToolPkgLaunch(it, openKey = "widget:${binding.widget}") }
    }

    internal fun snapshot(tree: JsonObject?): Snapshot {
        val lines = mutableListOf<String>()
        var progress: Int? = null
        fun visit(node: JsonObject, depth: Int) {
            if (depth > 20 || lines.size >= 10 || node["visible"] == JsonPrimitive(false)) return
            when (node.string("type")) {
                "Text", "Markdown", "Label", "Button", "OutlinedButton", "TextButton" ->
                    node.string("text")?.takeIf(String::isNotBlank)?.let { lines.add(it.take(180)) }
                "LinearProgressIndicator" ->
                    progress = (node["progress"] as? JsonPrimitive)?.floatOrNull?.takeIf(Float::isFinite)
                        ?.coerceIn(0f, 1f)?.times(100)?.toInt()
            }
            (node["children"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { visit(it, depth + 1) }
        }
        tree?.let { visit(it, 0) }
        return Snapshot(lines, progress)
    }
}

class ToolPkgDesktopWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val result = goAsync()
        val remaining = java.util.concurrent.atomic.AtomicInteger(ids.size)
        ids.forEach { id ->
            ToolPkgDesktopWidgets.update(context, id) { if (remaining.decrementAndGet() == 0) result.finish() }
        }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { ToolPkgDesktopWidgets.delete(context, it) }
    }
}

class ToolPkgWidgetConfigureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (!ToolPkgDesktopWidgets.owns(this, id)) {
            finish()
            return
        }
        setContent { MuseTheme { WidgetChoices(id) } }
    }

    @Composable
    private fun WidgetChoices(id: Int) {
        val scope = rememberCoroutineScope()
        val host = remember { ToolPkgHost.current() }
        var items by remember { mutableStateOf<List<ToolPkgDesktopWidgets.Choice>?>(null) }
        var failed by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        LaunchedEffect(host) { items = if (host != null) ToolPkgDesktopWidgets.choices(host) else emptyList() }
        MuseSurface(modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Text(stringResource(R.string.toolpkg_widget_title), style = MaterialTheme.typography.titleLarge)
                if (items == null || saving) MuseIndeterminateProgressBar()
                if (items?.isEmpty() == true || failed) Text(stringResource(R.string.toolpkg_widget_unavailable))
                items.orEmpty().forEach { (plugin, widget, title) ->
                    MuseActionSheetRow(
                        text = stringResource(R.string.toolpkg_widget_choice, plugin.name, title),
                        icon = MuseIcons.puzzle,
                        enabled = !saving,
                    ) {
                        val binding = ToolPkgDesktopWidgets.Binding(plugin.id, plugin.contentSha256, widget)
                        saving = true
                        scope.launch {
                            if (host != null && ToolPkgDesktopWidgets.eligible(host, binding) != null &&
                                ToolPkgDesktopWidgets.configure(this@ToolPkgWidgetConfigureActivity, id, binding)
                            ) {
                                ToolPkgDesktopWidgets.update(this@ToolPkgWidgetConfigureActivity, id)
                                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                finish()
                            } else {
                                failed = true
                                saving = false
                            }
                        }
                    }
                }
            }
        }
    }
}

class ToolPkgWidgetClickActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val host = ToolPkgHost.current()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        lifecycleScope.launch {
            try {
                val launch = host?.let { ToolPkgDesktopWidgets.clickTarget(this@ToolPkgWidgetClickActivity, it, id, intent.data) }
                if (launch != null) {
                    ToolPkgPanels.launch = launch
                    startActivity(
                        Intent(this@ToolPkgWidgetClickActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    )
                } else if (ToolPkgDesktopWidgets.owns(this@ToolPkgWidgetClickActivity, id)) {
                    ToolPkgDesktopWidgets.update(this@ToolPkgWidgetClickActivity, id)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("ToolPkgWidget", "Widget click was no longer available", failure)
                if (ToolPkgDesktopWidgets.owns(this@ToolPkgWidgetClickActivity, id)) {
                    ToolPkgDesktopWidgets.update(this@ToolPkgWidgetClickActivity, id)
                }
            } finally {
                finish()
            }
        }
    }
}
