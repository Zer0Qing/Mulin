package io.zer0.muse.data.plugin

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import java.util.UUID
import kotlin.time.TimeSource

internal class ToolPkgBrowser {
    data class Preview(
        val owner: ToolPkgVisits.Owner,
        val title: String,
        val url: String,
        val html: String,
        val index: Int,
        val tabs: Int,
        val canBack: Boolean,
        val canForward: Boolean,
        val sessionId: String,
        val renderId: Long,
    )

    interface Surface {
        suspend fun ready(page: Preview): Boolean
        suspend fun text(page: Preview): String
        suspend fun act(page: Preview, op: String, options: JsonObject, ref: String?, check: suspend () -> Unit): JsonObject
    }

    private class Tab(val id: String = UUID.randomUUID().toString()) {
        val history = mutableListOf<Page>()
        var index = -1
        val page get() = history.getOrNull(index)

        fun push(page: Page) {
            history.subList(index + 1, history.size).clear()
            if (history.size == MAX_HISTORY) history.removeAt(0)
            history.add(page)
            index = history.lastIndex
        }
    }

    private class Session {
        val tabs = mutableListOf<Tab>()
        var index = 0
        var visible = false
        val tab get() = tabs.getOrNull(index)

        fun create(): Tab {
            check(tabs.size < MAX_TABS) { "Too many package browser tabs" }
            return Tab().also {
                tabs.add(it)
                index = tabs.lastIndex
            }
        }

        fun close(index: Int) {
            require(index in tabs.indices) { "Unknown package browser tab" }
            tabs.removeAt(index)
            this.index = when {
                index < this.index -> this.index - 1
                this.index > tabs.lastIndex -> tabs.lastIndex.coerceAtLeast(0)
                else -> this.index
            }
        }
    }

    private class Page(val url: String, val title: String, val document: Document) {
        val elements = linkedMapOf<String, Element>()
        val inputs get() = elements.filterValues { it.tagName() in fieldTags }

        fun refreshRefs() {
            elements.values.forEach { it.removeAttr("data-mulin-ref") }
            elements.clear()
            val prefix = UUID.randomUUID().toString()
            val targets = document.select("input, textarea, select") + document.select("h1, h2, h3, h4, p, li, label, pre")
            targets.take(MAX_REFS).forEachIndexed { index, element ->
                val ref = "$prefix-${index + 1}"
                element.attr("data-mulin-ref", ref)
                elements[ref] = element
            }
        }

        fun field(args: JsonObject): Element {
            val ref = args.string("ref")
            if (ref != null) return requireNotNull(inputs[ref]) { "Unknown form reference" }
            val selector = requireNotNull(args.string("selector")) { "A form reference is required" }
            require(idSelector.matches(selector)) { "Only field ID selectors are supported" }
            return requireNotNull(inputs.values.singleOrNull { it.id() == selector.drop(1) }) { "Unknown form field" }
        }
    }

    private val sessions = linkedMapOf<ToolPkgVisits.Owner, Session>()
    private val visible = MutableStateFlow<Preview?>(null)
    val preview = visible.asStateFlow()
    private var renderId = 0L
    private var attached: Pair<ToolPkgVisits.Owner, Surface>? = null

    fun asset(url: String, bundle: ToolPkgBundle): ToolPkgBundle.Asset {
        val key = url.removePrefix("toolpkg:")
        require(key != url && key.isNotBlank() && key.length <= 128 && key.none(Char::isISOControl)) {
            "Use a declared package page such as toolpkg:help"
        }
        return requireNotNull(
            bundle.resources.singleOrNull {
                it.key == key && (it.name.endsWith(".html", true) || it.name.endsWith(".htm", true)) &&
                    it.mime in setOf(null, "text/html")
            },
        ) { "Package HTML page not found" }
    }

    fun navigatePage(url: String, html: String): Pair<String, Document> {
        val raw = Jsoup.parse(html)
        raw.select(
            "script, style, template, noscript, iframe, object, embed, [hidden], input[type=password], input[type=hidden], input[type=file]",
        ).remove()
        val sanitized = Cleaner(safeTags).clean(raw)
        sanitized.select("input").filterNot { it.attr("type").lowercase() in inputTypes }.forEach(Element::remove)
        sanitized.title(raw.title().take(256))
        if (sanitized.outerHtml().length <= MAX_PAGE_CHARS) return url to sanitized
        val shortened = Document.createShell("")
        shortened.title(sanitized.title())
        shortened.body().appendElement("pre").text(sanitized.body().wholeText().take(MAX_PAGE_CHARS / 2))
        return url to shortened
    }

    @Synchronized
    fun attach(owner: ToolPkgVisits.Owner, surface: Surface) {
        if (visible.value?.owner == owner) attached = owner to surface
    }

    @Synchronized
    fun detach(surface: Surface) {
        if (attached?.second === surface) attached = null
    }

    suspend fun execute(
        owner: ToolPkgVisits.Owner,
        args: JsonObject,
        page: Pair<String, Document>? = null,
        checkAccess: suspend () -> Unit,
    ): JsonObject {
        checkAccess()
        val op = requireNotNull(args.string("op"))
        if (op == "waitFor" || op in renderedActions || op in formActions || op == "snapshot") {
            val current = synchronized(this) {
                val active = requireNotNull(visible.value?.takeIf { it.owner == owner && it.url.isNotEmpty() }) {
                    "Open a package browser page"
                }
                require(args.string("session_id") in setOf(null, active.sessionId)) { "Select the browser tab first" }
                active
            }
            val surface = awaitSurface(current, checkAccess)
            suspend fun verify() {
                currentCoroutineContext().ensureActive()
                checkAccess()
                requireCurrent(current, surface)
            }
            val result = when {
                op == "waitFor" -> waitFor(current, surface, args, ::verify)
                op == "snapshot" -> synchronized(this) {
                    requireCurrent(current, surface)
                    apply(owner, args)
                }
                op in formActions -> {
                    val (receipt, changed, fields) = synchronized(this) {
                        requireCurrent(current, surface)
                        val receipt = apply(owner, args)
                        val model = requireNotNull(sessions[owner]?.tab?.page)
                        Triple(receipt, requireNotNull(visible.value), expectedFields(model, args, op))
                    }
                    val updatedSurface = awaitSurface(changed, checkAccess)
                    updatedSurface.act(changed, "verifyForm", fields, null) {
                        currentCoroutineContext().ensureActive()
                        checkAccess()
                        requireCurrent(changed, updatedSurface)
                    }
                    return receipt
                }
                else -> {
                    val ref = synchronized(this) {
                        requireCurrent(current, surface)
                        val currentPage = requireNotNull(sessions[owner]?.tab?.page)
                        val ref = args.string("ref")
                        if (op == "hover" || op == "takeScreenshot" && args.containsKey("ref")) {
                            val element = requireNotNull(ref?.let(currentPage.elements::get)) {
                                "Take a new snapshot to get an element reference"
                            }
                            if (op == "takeScreenshot") {
                                require(args.string("element") == description(element)) {
                                    "Use the element description from the snapshot"
                                }
                            }
                        }
                        ref
                    }
                    surface.act(current, op, args, ref, ::verify)
                }
            }
            verify()
            return result
        }
        val (receipt, active) = synchronized(this) {
            val receipt = apply(owner, args, page)
            receipt to visible.value?.takeIf { it.owner == owner && it.url.isNotEmpty() }
        }
        if (active != null && op in pageActions) awaitSurface(active, checkAccess)
        checkAccess()
        return receipt
    }

    private suspend fun awaitSurface(page: Preview, checkAccess: suspend () -> Unit): Surface {
        val surface = withTimeoutOrNull(RENDER_TIMEOUT_MS) {
            var ready: Surface? = null
            while (ready == null) {
                checkAccess()
                val candidate = synchronized(this@ToolPkgBrowser) {
                    requireCurrent(page)
                    attached?.takeIf { it.first == page.owner }?.second
                }
                if (candidate != null && candidate.ready(page)) {
                    ready = candidate
                } else {
                    delay(POLL_MS)
                }
            }
            ready
        }
        checkAccess()
        return requireNotNull(surface) { "Browser page could not be displayed" }.also { requireCurrent(page, it) }
    }

    @Synchronized
    private fun requireCurrent(page: Preview, surface: Surface? = null) {
        check(visible.value?.renderId == page.renderId && (surface == null || attached?.second === surface)) {
            "Browser page changed during the operation"
        }
    }

    private suspend fun waitFor(page: Preview, surface: Surface, args: JsonObject, check: suspend () -> Unit): JsonObject {
        val time = (args["time"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()
        val text = args.string("text")
        val gone = args.string("textGone")
        require(
            listOf(time, text, gone).count { it != null } == 1 &&
                args.keys.intersect(waitConditions).size == 1,
        ) { "Choose one browser wait condition" }
        if (time != null) {
            require(time in 0.0..MAX_WAIT_MS / 1000.0) { "Wait time is out of range" }
            delay((time * 1000).toLong())
        } else {
            require((text ?: requireNotNull(gone)).length in 1..MAX_SEARCH_CHARS) { "Browser wait text is out of range" }
            val started = TimeSource.Monotonic.markNow()
            while (true) {
                check()
                val content = surface.text(page)
                if (text?.let(content::contains) == true || gone?.let(content::contains) == false) break
                check(started.elapsedNow().inWholeMilliseconds < MAX_WAIT_MS) { "Browser text wait timed out" }
                delay(POLL_MS)
            }
        }
        return buildJsonObject {
            put("session_id", page.sessionId)
            put("matched", true)
        }
    }

    @Synchronized
    fun apply(owner: ToolPkgVisits.Owner, args: JsonObject, page: Pair<String, Document>? = null): JsonObject {
        val op = requireNotNull(args.string("op"))
        val session = sessions[owner] ?: when (op) {
            "start", "navigate" -> newSession(owner)
            "tabs" -> if (args.string("action") in setOf("new", "create")) newSession(owner) else Session()
            "closeAll", "stop" -> Session()
            else -> error("No browser tab for this package and source")
        }
        val before = session.tab
        val beforePage = before?.page
        val explicitSession = args.string("session_id")
        val target = explicitSession?.let { id -> session.tabs.singleOrNull { it.id == id } ?: error("Unknown package browser tab") }
        when (op) {
            "start", "navigate" -> {
                val tab = if (op == "start") session.create() else target ?: before ?: session.create()
                page?.let { (url, document) -> tab.push(Page(url, document.title(), document)) }
                session.visible = true
            }
            "back", "forward" -> {
                val tab = requireNotNull(target ?: before) { "No browser tab" }
                val next = tab.index + if (op == "back") -1 else 1
                require(next in tab.history.indices) { "No page in that direction" }
                tab.index = next
            }
            "closeAll" -> {
                session.tabs.clear()
                session.index = 0
            }
            "stop", "close" -> {
                if (args.bool("close_all")) {
                    session.tabs.clear()
                    session.index = 0
                } else if (target != null || before != null) session.close(session.tabs.indexOf(target ?: before))
            }
            "tabs" -> when (args.string("action") ?: "list") {
                "list" -> Unit
                "new", "create" -> {
                    session.create()
                    session.visible = true
                }
                "select", "switch" -> {
                    val index = requireNotNull(args.int("index"))
                    require(index in session.tabs.indices) { "Unknown package browser tab" }
                    session.index = index
                    session.visible = true
                }
                "close" -> session.close(args.int("index") ?: session.index)
                else -> error("Unknown package browser tab action")
            }
            "snapshot" -> return receipt(session, args)
            "type", "click", "selectOption", "fillForm" -> edit(requireNotNull((target ?: before)?.page), args, op)
            else -> error("Unknown package browser operation")
        }
        if (target != null && (op in formActions || op in setOf("back", "forward", "navigate"))) {
            session.index = session.tabs.indexOf(target)
        }
        if (before !== session.tab || beforePage !== session.tab?.page) session.tab?.page?.refreshRefs()
        if (session.tabs.isEmpty()) sessions.remove(owner)
        if (op != "tabs" || args.string("action") !in setOf(null, "list")) publish(owner, session)
        return receipt(session)
    }

    @Synchronized
    fun hide(owner: ToolPkgVisits.Owner) {
        sessions[owner]?.visible = false
        clearPreview(owner)
    }

    @Synchronized
    fun close(owner: ToolPkgVisits.Owner) {
        sessions.remove(owner)
        clearPreview(owner)
    }

    private fun clearPreview(owner: ToolPkgVisits.Owner) {
        if (visible.value?.owner == owner) visible.value = null
        if (attached?.first == owner) attached = null
    }

    @Synchronized
    fun closeSource(pkg: String, identity: String, source: String) {
        sessions.keys.filter { it.pkg == pkg && it.identity == identity && it.source == source }.forEach(::close)
    }

    private fun newSession(owner: ToolPkgVisits.Owner): Session {
        sessions.keys.filter { it.pkg == owner.pkg && it.source == owner.source && it != owner }.forEach(::close)
        if (sessions.size == MAX_SESSIONS) close(sessions.keys.first())
        return Session().also { sessions[owner] = it }
    }

    private fun publish(owner: ToolPkgVisits.Owner, session: Session) {
        val tab = session.tab
        if (!session.visible || tab == null) {
            clearPreview(owner)
            return
        }
        val page = tab.page
        visible.value = Preview(
            owner, page?.title.orEmpty(), page?.url.orEmpty(), page?.document?.outerHtml().orEmpty(),
            session.index, session.tabs.size, tab.index > 0, tab.index < tab.history.lastIndex, tab.id, ++renderId,
        )
    }

    private fun receipt(session: Session, snapshot: JsonObject? = null) = buildJsonObject {
        val tab = session.tab
        tab?.let { put("session_id", it.id) }
        put("index", session.index)
        put(
            "tabs",
            buildJsonArray {
                session.tabs.forEachIndexed { index, item ->
                    add(
                        buildJsonObject {
                            put("index", index)
                            put("session_id", item.id)
                            put("url", item.page?.url.orEmpty())
                            put("title", item.page?.title.orEmpty())
                        },
                    )
                }
            },
        )
        if (snapshot != null && tab?.page != null) {
            val page = requireNotNull(tab.page)
            require(!snapshot.containsKey("filename")) { "Browser snapshots are returned in the result" }
            val depth = if (snapshot.containsKey("depth")) {
                requireNotNull(snapshot.int("depth")) {
                    "Snapshot depth must be an integer"
                }
            } else {
                MAX_SNAPSHOT_DEPTH
            }
            require(
                depth in 0..MAX_SNAPSHOT_DEPTH &&
                    (!snapshot.containsKey("depth") || (snapshot["depth"] as? JsonPrimitive)?.isString == false),
            ) {
                "Snapshot depth is out of range"
            }
            val selector = snapshot.string("selector")
            require(selector != null || !snapshot.containsKey("selector")) { "Snapshot selector must be text" }
            val root = if (selector == null) {
                page.document.body()
            } else {
                require(idSelector.matches(selector)) { "Only ID selectors are supported" }
                requireNotNull(page.document.getElementsByAttributeValue("id", selector.drop(1)).singleOrNull()) {
                    "Snapshot element is unavailable"
                }
            }
            fun depthFromRoot(element: Element): Int = generateSequence(element) { it.parent() }.indexOf(root)
            val scoped = page.elements.filterValues { depthFromRoot(it) in 0..depth }
            val excerpt = root.clone()
            excerpt.getAllElements().filter {
                generateSequence(it) { node -> node.parent() }.indexOf(excerpt) == depth + 1
            }.forEach(Element::remove)
            put("text", excerpt.text().take(12_000))
            put(
                "fields",
                buildJsonArray {
                    scoped.filterValues { it.tagName() in fieldTags }.forEach { (ref, element) ->
                        add(
                            buildJsonObject {
                                put("ref", ref)
                                put("name", element.attr("aria-label").ifBlank { element.attr("name") }.take(128))
                                put("type", element.attr("type").ifBlank { element.tagName() }.take(32))
                            },
                        )
                    }
                },
            )
            put(
                "elements",
                buildJsonArray {
                    scoped.forEach { (ref, element) ->
                        add(
                            buildJsonObject {
                                put("ref", ref)
                                put("element", description(element))
                            },
                        )
                    }
                },
            )
        }
    }

    private fun description(element: Element): String = element.attr("aria-label")
        .ifBlank { element.attr("name") }.ifBlank { element.text() }.ifBlank { element.id() }
        .ifBlank { element.tagName() }.take(128)

    private fun edit(page: Page, args: JsonObject, op: String) {
        require(
            !args.bool("submit") && !args.bool("slowly") && !args.bool("doubleClick") &&
                args.string("button") in setOf(null, "left") && (args["modifiers"] as? JsonArray).orEmpty().isEmpty(),
        ) {
            "Only local form changes are supported"
        }
        val changes: List<() -> Unit> = when (op) {
            "fillForm" -> requireNotNull(args["fields"] as? JsonArray).also { require(it.size in 1..32) }.map { value ->
                val field = requireNotNull(value as? JsonObject)
                val primitive = requireNotNull(field["value"] as? JsonPrimitive)
                change(page.field(field), primitive.content, null)
            }
            "selectOption" -> listOf(
                change(
                    page.field(args),
                    "",
                    requireNotNull(args["values"] as? JsonArray).map {
                        requireNotNull((it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)).content
                    },
                ),
            )
            "click" -> {
                val field = page.field(args)
                require(field.attr("type").equals("checkbox", true)) { "Only checkbox clicks are supported" }
                listOf(change(field, (!field.hasAttr("checked")).toString(), null))
            }
            "type" -> listOf(change(page.field(args), requireNotNull(args.string("text")), null))
            else -> error("Unknown form operation")
        }
        changes.forEach { it() }
    }

    private fun change(element: Element, value: String, selected: List<String>?): () -> Unit {
        require(value.length <= 4096) { "Form value is too large" }
        require(!element.hasAttr("disabled") && !element.hasAttr("readonly")) { "This form control cannot be changed" }
        val attribute = element.attr("type").lowercase()
        return when {
            element.tagName() == "select" -> {
                val values = selected ?: listOf(value)
                val options = element.select("option")
                require(
                    values.size <= 32 && (values.size == 1 || element.hasAttr("multiple")) &&
                        values.all { target -> options.any { optionValue(it) == target && !it.hasAttr("disabled") } },
                ) {
                    "Unknown select option"
                }
                val action: () -> Unit = { options.forEach { it.attr("selected", optionValue(it) in values) } }
                action
            }
            selected != null -> error("Expected a select field")
            element.tagName() == "textarea" -> ({ element.empty().appendText(value) })
            attribute == "checkbox" -> {
                require(value == "true" || value == "false") { "Expected a checkbox value" }
                val action: () -> Unit = { element.attr("checked", value == "true") }
                action
            }
            attribute in inputTypes -> ({ element.attr("value", value) })
            else -> error("This form control cannot be changed")
        }
    }

    private fun expectedFields(page: Page, args: JsonObject, op: String) = buildJsonObject {
        val fields = if (op == "fillForm") {
            requireNotNull(args["fields"] as? JsonArray).map {
                page.field(requireNotNull(it as? JsonObject))
            }
        } else {
            listOf(page.field(args))
        }
        put(
            "fields",
            buildJsonArray {
                fields.distinct().forEach { element ->
                    add(
                        buildJsonObject {
                            put("ref", element.attr("data-mulin-ref"))
                            when {
                                element.tagName() == "select" -> put(
                                    "selected",
                                    buildJsonArray {
                                        element.select("option[selected]").forEach { add(JsonPrimitive(optionValue(it))) }
                                    },
                                )
                                element.tagName() == "textarea" -> put("value", element.wholeText())
                                element.attr("type").equals("checkbox", true) -> put("checked", element.hasAttr("checked"))
                                else -> put("value", element.attr("value"))
                            }
                        },
                    )
                }
            },
        )
    }

    private fun optionValue(option: Element) = if (option.hasAttr("value")) option.attr("value") else option.text()

    companion object {
        private const val MAX_SESSIONS = 4
        const val MAX_ASSET_BYTES = 256 * 1024L
        private const val MAX_TABS = 4
        private const val MAX_HISTORY = 6
        private const val MAX_PAGE_CHARS = 96_000
        private const val MAX_REFS = 48
        private const val MAX_SNAPSHOT_DEPTH = 64
        private const val MAX_SEARCH_CHARS = 1024
        private const val MAX_WAIT_MS = 5_000L
        private const val RENDER_TIMEOUT_MS = 3_000L
        private const val POLL_MS = 40L
        private val waitConditions = setOf("time", "text", "textGone")
        private val formActions = setOf("type", "click", "selectOption", "fillForm")
        private val pageActions = setOf("start", "navigate", "back", "forward", "tabs")
        private val renderedActions = setOf("hover", "pressKey", "resize", "takeScreenshot", "consoleMessages")
        private val fieldTags = setOf("input", "textarea", "select")
        private val idSelector = Regex("#[\\p{L}\\p{N}_-]{1,80}")
        private val inputTypes = setOf("", "text", "search", "email", "url", "tel", "number", "checkbox")
        private val safeTags = Safelist.none().addTags(
            "h1", "h2", "h3", "h4", "p", "div", "span", "pre", "code", "br", "hr",
            "em", "strong", "ul", "ol", "li", "table", "thead", "tbody", "tr", "td", "th", "label", "input", "textarea", "select", "option",
        )
            .addAttributes(":all", "id", "aria-label")
            .addAttributes("label", "for")
            .addAttributes("input", "name", "type", "value", "checked", "placeholder", "disabled", "readonly")
            .addAttributes("textarea", "name", "placeholder", "disabled", "readonly")
            .addAttributes("select", "name", "multiple", "disabled")
            .addAttributes("option", "value", "selected", "disabled")
    }
}
