package io.zer0.muse.data.plugin

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

internal data class ToolPkgMemoryScope(
    val pluginId: String,
    val packageId: String,
    val publisher: String,
    val assistantId: String,
    val spaceId: String,
)

@Serializable
internal data class ToolPkgMemoryNode(
    val id: String,
    val title: String,
    val content: String,
    val contentType: String,
    val source: String,
    val folderPath: String,
    val tags: List<String>,
    val createdAt: Long,
    val credibility: Double? = null,
    val importance: Double? = null,
) {
    fun preview(): JsonObject = buildJsonObject {
        put("title", title)
        put("content", content)
        put("contentType", contentType)
        put("source", source)
        put("folderPath", folderPath)
        put("tags", JsonArray(tags.map(::JsonPrimitive)))
        credibility?.let { put("credibility", it) }
        importance?.let { put("importance", it) }
    }
}

@Serializable
internal data class ToolPkgMemoryLink(
    val id: Long,
    val sourceId: String,
    val targetId: String,
    val type: String,
    val weight: Double,
    val description: String,
)

@Serializable
internal data class ToolPkgMemoryRecords(
    val nodes: List<ToolPkgMemoryNode> = emptyList(),
    val links: List<ToolPkgMemoryLink> = emptyList(),
) {
    fun byTitle(title: String): ToolPkgMemoryNode =
        requireNotNull(nodes.singleOrNull { it.title == title }) { "Memory title missing or ambiguous" }

    fun linkResult(link: ToolPkgMemoryLink, includeId: Boolean = false): JsonObject = buildJsonObject {
        if (includeId) put("linkId", link.id)
        put("sourceTitle", nodes.single { it.id == link.sourceId }.title)
        put("targetTitle", nodes.single { it.id == link.targetId }.title)
        put("linkType", link.type)
        put("weight", link.weight)
        put("description", link.description)
    }
}

internal enum class ToolPkgMemoryMethod(val wireName: String, val writes: Boolean = false) {
    QUERY("query"),
    GET("getByTitle"),
    CREATE("create", true),
    UPDATE("update", true),
    DELETE("deleteMemory", true),
    MOVE("move", true),
    LINK("link", true),
    QUERY_LINKS("queryLinks"),
    UPDATE_LINK("updateLink", true),
    DELETE_LINK("deleteLink", true);

    companion object {
        fun from(name: String?) = requireNotNull(entries.find { it.wireName == name }) { "Unknown memory method" }
    }
}

internal class ToolPkgMemoryArgs(private val params: JsonObject) {
    private fun primitive(key: String): JsonPrimitive? = when (val value = params[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> value
        else -> error("Invalid memory argument: $key")
    }

    fun text(key: String, max: Int = MAX_LABEL, allowBlank: Boolean = false): String? =
        primitive(key)?.let {
            require(it.isString) { "Expected text: $key" }
            val value = if (key == "content" || key == "description") it.content else it.content.trim()
            require(value.length <= max && (allowBlank || value.isNotBlank())) { "Invalid memory argument: $key" }
            value
        }

    fun required(key: String, max: Int = MAX_LABEL, allowBlank: Boolean = false): String =
        requireNotNull(text(key, max, allowBlank)) { "Missing memory argument: $key" }

    fun decimal(key: String): Double? = primitive(key)?.let {
        requireNotNull(it.content.toDoubleOrNull()?.takeIf { number -> !it.isString && number.isFinite() }) {
            "Expected number: $key"
        }
    }

    fun integer(key: String): Long? = primitive(key)?.let {
        requireNotNull(it.content.toLongOrNull()?.takeUnless { _ -> it.isString }) { "Expected integer: $key" }
    }

    fun titles(): Set<String> {
        val value = params["titles"]
        val entries = if (value is JsonArray) value.map {
            require(it is JsonPrimitive && it.isString) { "Expected memory titles" }
            it.content
        } else text("titles", MAX_BATCH_TEXT, allowBlank = true)?.split(',', '|', '\n').orEmpty()
        require(entries.size <= MAX_NODES) { "Too many memory titles" }
        return entries.map { it.trim() }.filter(String::isNotEmpty).onEach { require(it.length <= MAX_LABEL) }.toSet()
    }

    fun tags() = text("tags", 512, allowBlank = true)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
    fun folder(key: String) = text(key, allowBlank = true)
    fun content() = text("content", MAX_CONTENT)

    companion object {
        const val MAX_LABEL = 160
        const val MAX_CONTENT = 4_096
        const val MAX_NODES = 96
        const val MAX_LINKS = 192
        const val MAX_LINK_ID = 9_007_199_254_740_991L
        private const val MAX_BATCH_TEXT = 16_384
    }
}

internal data class ToolPkgMemoryChange(
    val records: ToolPkgMemoryRecords,
    val result: JsonElement,
    val before: JsonElement? = null,
    val after: JsonElement? = null,
) {
    val needsLinkId get() = records.links.any { it.id == PENDING_LINK_ID }

    fun finalizeLinkId(id: Long): ToolPkgMemoryRecords =
        records.copy(links = records.links.map { if (it.id == PENDING_LINK_ID) it.copy(id = id) else it })

    companion object {
        const val PENDING_LINK_ID = 0L
    }
}

internal object ToolPkgMemoryLibrary {
    private val date = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
    private val minute = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
    private const val MAX_QUERY_RESULT_CHARS = 64 * 1024

    fun get(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): JsonPrimitive =
        JsonPrimitive(records.byTitle(args.required("title")).content)

    fun query(
        records: ToolPkgMemoryRecords,
        args: ToolPkgMemoryArgs,
        zone: ZoneId,
        snapshots: ToolPkgMemorySnapshots,
        scope: ToolPkgMemoryScope,
    ): JsonObject {
        val term = args.required("query", 512)
        val all = term == "*"
        val folder = args.folder("folderPath")
        val start = boundary(args.text("startTime"), zone, end = false)
        val end = boundary(args.text("endTime"), zone, end = true)
        require(start == null || end == null || start < end) { "Invalid memory time range" }
        val threshold = args.decimal("threshold") ?: 0.0
        require(threshold >= 0) { "Invalid memory threshold" }
        val patterns = if (all) emptyList() else termPatterns(term)
        val matches = records.nodes.asSequence()
            .filter { folder == null || inFolder(it.folderPath, folder) }
            .filter { (start == null || it.createdAt >= start) && (end == null || it.createdAt < end) }
            .map { node -> node to relevance(node, all, patterns) }
            .filter { (_, score) -> score > 0 && score >= threshold }
            .sortedWith(compareByDescending<Pair<ToolPkgMemoryNode, Double>> { it.second }.thenByDescending { it.first.createdAt })
            .map { it.first }.toList()

        val page = snapshots.page(scope, args.text("snapshotId", allowBlank = true).orEmpty(), records.nodes, matches,
            limit(args, if (all) ToolPkgMemoryArgs.MAX_NODES else 20, ToolPkgMemoryArgs.MAX_NODES)) { node ->
            buildJsonObject {
                put("title", node.title)
                put("content", if (all && node.content.length > 10) node.content.take(10) + "..." else node.content)
                put("source", node.source)
                put("tags", JsonArray(node.tags.map(::JsonPrimitive)))
                put("createdAt", minute.format(Instant.ofEpochMilli(node.createdAt).atZone(zone)))
            }
        }
        return buildJsonObject {
            put("memories", JsonArray(page.items))
            put("snapshotId", page.id)
            put("snapshotCreated", page.created)
            put("excludedBySnapshotCount", page.excluded)
        }
    }

    private fun termPatterns(query: String): List<List<String>> {
        val parts = if ('|' in query) query.split('|') else query.split(Regex("\\s+"))
        val terms = parts.map(String::trim).filter { it.isNotEmpty() && it.any { char -> char != '*' } }.distinct()
        require(terms.isNotEmpty() && terms.size <= 32) { "Invalid memory search terms" }
        return terms.map { term -> term.lowercase(Locale.ROOT).split('*').filter(String::isNotEmpty) }
    }

    private fun relevance(node: ToolPkgMemoryNode, all: Boolean, patterns: List<List<String>>): Double {
        if (all) return 1.0
        val candidate = "${node.title}\n${node.content}\n${node.tags.joinToString(" ")}".lowercase(Locale.ROOT)
        return patterns.count { matches(candidate, it) }.toDouble() / patterns.size
    }

    private fun matches(candidate: String, segments: List<String>): Boolean {
        var offset = 0
        for (part in segments) {
            val at = candidate.indexOf(part, offset)
            if (at < 0) return false
            offset = at + part.length
        }
        return true
    }

    private fun boundary(value: String?, zone: ZoneId, end: Boolean): Long? = value?.let {
        val local = if (it.length == 10) {
            val day = LocalDate.parse(it, date)
            (if (end) day.plusDays(1) else day).atStartOfDay()
        } else {
            val time = LocalDateTime.parse(it, minute)
            if (end) time.plusMinutes(1) else time
        }
        local.atZone(zone).toInstant().toEpochMilli()
    }

    private fun limit(args: ToolPkgMemoryArgs, default: Int, max: Int): Int =
        (args.integer("limit") ?: default.toLong()).coerceIn(1, max.toLong()).toInt()

    private fun inFolder(path: String, folder: String): Boolean =
        path == folder || (folder.isNotEmpty() && path.startsWith("${folder.trimEnd('/')}/"))

    fun queryLinks(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): JsonObject = buildJsonObject {
        val found = links(records, args).take(limit(args, 20, 200))
        put("totalCount", found.size)
        put("links", JsonArray(found.map { records.linkResult(it, includeId = true) }))
    }

    fun change(
        method: ToolPkgMemoryMethod,
        records: ToolPkgMemoryRecords,
        args: ToolPkgMemoryArgs,
        now: Long,
    ): ToolPkgMemoryChange = when (method) {
        ToolPkgMemoryMethod.CREATE -> create(records, args, now)
        ToolPkgMemoryMethod.UPDATE -> update(records, args)
        ToolPkgMemoryMethod.DELETE -> delete(records, args)
        ToolPkgMemoryMethod.MOVE -> move(records, args)
        ToolPkgMemoryMethod.LINK -> createLink(records, args)
        ToolPkgMemoryMethod.UPDATE_LINK -> updateLink(records, args)
        ToolPkgMemoryMethod.DELETE_LINK -> deleteLink(records, args)
        ToolPkgMemoryMethod.GET, ToolPkgMemoryMethod.QUERY, ToolPkgMemoryMethod.QUERY_LINKS ->
            error("Memory method cannot write")
    }

    private fun contentType(args: ToolPkgMemoryArgs): String? = args.text("contentType")?.also {
        require(it.equals("text/plain", true) || it.equals("text/markdown", true)) {
            "Only plain text and Markdown memories are supported"
        }
    }

    private fun create(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs, now: Long): ToolPkgMemoryChange {
        require(records.nodes.size < ToolPkgMemoryArgs.MAX_NODES) { "Memory library is full" }
        val title = args.required("title")
        check(records.nodes.none { it.title == title }) { "Memory title already exists" }
        val node = ToolPkgMemoryNode(
            UUID.randomUUID().toString(), title, requireNotNull(args.content()) { "Memory content required" },
            contentType(args) ?: "text/plain", args.text("source") ?: "ai_created", args.folder("folderPath").orEmpty(),
            args.tags().orEmpty().distinct(), now,
        )
        return ToolPkgMemoryChange(records.copy(nodes = records.nodes + node),
            JsonPrimitive("Created memory \"${node.title}\" (${node.id})"), after = node.preview())
    }

    private fun update(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): ToolPkgMemoryChange {
        val old = records.byTitle(args.required("oldTitle"))
        val title = args.text("newTitle") ?: old.title
        check(records.nodes.none { it.id != old.id && it.title == title }) { "Memory title already exists" }
        val node = old.copy(
            title = title,
            content = args.content() ?: old.content,
            contentType = contentType(args) ?: old.contentType,
            source = args.text("source") ?: old.source,
            credibility = args.decimal("credibility") ?: old.credibility,
            importance = args.decimal("importance") ?: old.importance,
            folderPath = args.folder("folderPath") ?: old.folderPath,
            tags = args.tags() ?: old.tags,
        )
        return ToolPkgMemoryChange(records.copy(nodes = records.nodes.map { if (it.id == old.id) node else it }),
            JsonPrimitive("Updated memory \"${node.title}\""), before = old.preview(), after = node.preview())
    }

    private fun delete(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): ToolPkgMemoryChange {
        val node = records.byTitle(args.required("title"))
        val removed = records.links.filter { it.sourceId == node.id || it.targetId == node.id }
        val preview = JsonObject(node.preview() + ("links" to JsonArray(removed.map { records.linkResult(it, true) })))
        return ToolPkgMemoryChange(
            records.copy(nodes = records.nodes - node, links = records.links - removed.toSet()),
            JsonPrimitive("Deleted memory \"${node.title}\""), before = preview,
        )
    }

    private fun move(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): ToolPkgMemoryChange {
        val target = args.required("targetFolderPath", allowBlank = true)
        val source = args.folder("sourceFolderPath")
        val titles = args.titles()
        require(titles.isNotEmpty() || source != null) { "Provide memory titles or a source folder" }
        val selected = records.nodes.filter { (titles.isEmpty() || it.title in titles) && (source == null || inFolder(it.folderPath, source)) }
        check(selected.isNotEmpty()) { "No memories match the move" }
        val ids = selected.map { it.id }.toSet()
        val preview = buildJsonArray {
            selected.forEach { add(buildJsonObject { put("title", it.title); put("folderPath", it.folderPath) }) }
        }
        return ToolPkgMemoryChange(
            records.copy(nodes = records.nodes.map { if (it.id in ids) it.copy(folderPath = target) else it }),
            JsonPrimitive("Moved ${selected.size} memories to \"$target\""),
            before = preview, after = buildJsonObject { put("targetFolderPath", target) },
        )
    }

    private fun links(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs, forWrite: Boolean = false): List<ToolPkgMemoryLink> {
        val id = args.integer("linkId")
        require(id == null || id in 1..ToolPkgMemoryArgs.MAX_LINK_ID) { "Invalid memory link ID" }
        if (forWrite && id != null) return records.links.filter { it.id == id }
        val source = args.text("sourceTitle")?.let(records::byTitle)?.id
        val target = args.text("targetTitle")?.let(records::byTitle)?.id
        val type = args.text("linkType")
        require(!forWrite || source != null && target != null) { "Provide link ID or both memory titles" }
        return records.links.filter {
            (id == null || it.id == id) && (source == null || it.sourceId == source) &&
                (target == null || it.targetId == target) && (type == null || it.type == type)
        }.sortedByDescending { it.id }
    }

    private fun createLink(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): ToolPkgMemoryChange {
        require(records.links.size < ToolPkgMemoryArgs.MAX_LINKS) { "Memory link library is full" }
        val source = records.byTitle(args.required("sourceTitle"))
        val target = records.byTitle(args.required("targetTitle"))
        val link = ToolPkgMemoryLink(ToolPkgMemoryChange.PENDING_LINK_ID, source.id, target.id,
            args.text("linkType") ?: "related", weight(args) ?: 0.7,
            args.text("description", max = 512, allowBlank = true).orEmpty())
        checkUniqueLink(records, link)
        val result = records.linkResult(link)
        return ToolPkgMemoryChange(records.copy(links = records.links + link), result, after = result)
    }

    private fun updateLink(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): ToolPkgMemoryChange {
        val old = requireNotNull(links(records, args, forWrite = true).singleOrNull()) { "Memory link missing or ambiguous" }
        val type = args.text("newLinkType")
        val weight = weight(args)
        val description = args.text("description", max = 512, allowBlank = true)
        require(type != null || weight != null || description != null) { "Provide a link update" }
        val link = old.copy(type = type ?: old.type, weight = weight ?: old.weight, description = description ?: old.description)
        checkUniqueLink(records, link)
        return ToolPkgMemoryChange(records.copy(links = records.links.map { if (it.id == old.id) link else it }),
            records.linkResult(link), before = records.linkResult(old, true), after = records.linkResult(link, true))
    }

    private fun deleteLink(records: ToolPkgMemoryRecords, args: ToolPkgMemoryArgs): ToolPkgMemoryChange {
        val link = requireNotNull(links(records, args, forWrite = true).singleOrNull()) { "Memory link missing or ambiguous" }
        return ToolPkgMemoryChange(records.copy(links = records.links - link),
            JsonPrimitive("Deleted memory link ${link.id}"), before = records.linkResult(link, true))
    }

    private fun weight(args: ToolPkgMemoryArgs) = args.decimal("weight")?.coerceIn(0.0, 1.0)

    private fun checkUniqueLink(records: ToolPkgMemoryRecords, link: ToolPkgMemoryLink) {
        check(records.links.none { it.id != link.id && it.sourceId == link.sourceId && it.targetId == link.targetId && it.type == link.type }) {
            "Memory link already exists"
        }
    }

    internal class ToolPkgMemorySnapshots {
        private data class Key(val scope: ToolPkgMemoryScope, val id: String)
        private val seen = LinkedHashMap<Key, MutableSet<String>>(32, 0.75f, true)

        data class Page(val id: String, val created: Boolean, val excluded: Int, val items: List<JsonObject>)

        @Synchronized
        fun page(
            scope: ToolPkgMemoryScope,
            requested: String,
            live: List<ToolPkgMemoryNode>,
            matches: List<ToolPkgMemoryNode>,
            limit: Int,
            render: (ToolPkgMemoryNode) -> JsonObject,
        ): Page {
            val key = Key(scope, requested.ifEmpty { UUID.randomUUID().toString() })
            val created = key !in seen
            val ids = seen.getOrPut(key) { linkedSetOf() }
            ids.retainAll(live.map { it.id }.toSet())
            val exhausted = matches.count { it.id in ids }
            var size = 0
            val items = buildList {
                for (node in matches) {
                    if (this.size >= limit) break
                    if (node.id in ids) continue
                    val item = render(node)
                    size += item.toString().length
                    if (size > MAX_QUERY_RESULT_CHARS) break
                    add(item)
                    ids.add(node.id)
                }
            }
            val stale = seen.keys.filter { it.scope == scope }.dropLast(32)
            stale.forEach(seen::remove)
            while (seen.size > 256) seen.remove(seen.keys.first())
            return Page(key.id, created, exhausted, items)
        }

        @Synchronized
        fun clear(pluginId: String) {
            seen.keys.removeAll { it.scope.pluginId == pluginId }
        }
    }
}
