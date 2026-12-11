package io.zer0.muse.data.artifact

import io.zer0.common.AppJson
import kotlinx.serialization.Serializable

internal const val PRESENTATION_ARTIFACT_TYPE = "presentation"

internal fun replyPresentationId(messageId: String): String = "presentation:$messageId"

@Serializable
internal data class PresentationSlide(val title: String, val body: String = "") {
    fun isValid(): Boolean =
        title.isNotBlank() && title.length <= PresentationDeck.TITLE_LIMIT &&
            body.length <= PresentationDeck.BODY_LIMIT
}

@Serializable
internal data class PresentationDeck(val title: String, val slides: List<PresentationSlide>) {
    fun encode(): String = AppJson.encodeToString(serializer(), this)

    fun asReplyArtifact(sessionId: String, messageId: String): ArtifactEntity = ArtifactEntity(
        id = replyPresentationId(messageId),
        sessionId = sessionId,
        messageId = messageId,
        title = title,
        type = PRESENTATION_ARTIFACT_TYPE,
        content = encode(),
    )

    fun isValid(): Boolean =
        title.isNotBlank() && title.length <= TITLE_LIMIT &&
            slides.size in 1..SLIDE_LIMIT && slides.all(PresentationSlide::isValid)

    companion object {
        const val TITLE_LIMIT = 120
        const val BODY_LIMIT = 700
        const val SLIDE_LIMIT = 40
        private const val OUTLINE_LIMIT = 28_000
        private const val JSON_LIMIT = 180_000
        private val heading = Regex("""^\s{0,3}#{1,6}\s+(.+?)\s*$""")
        private val closingHeading = Regex("""\s+#+$""")
        private val fence = Regex("""^\s*([\x60]{3,}|~{3,})(.*)$""")

        fun decode(raw: String): PresentationDeck? {
            return decodeDraft(raw)?.takeIf(PresentationDeck::isValid)
        }

        fun decodeDraft(raw: String): PresentationDeck? {
            if (raw.length > JSON_LIMIT) return null
            return runCatching { AppJson.decodeFromString(serializer(), raw) }.getOrNull()?.takeIf { deck ->
                deck.title.length <= TITLE_LIMIT && deck.slides.size in 1..SLIDE_LIMIT &&
                    deck.slides.all { it.title.length <= TITLE_LIMIT && it.body.length <= BODY_LIMIT }
            }
        }

        fun fromOutline(markdown: String, fallbackTitle: String): PresentationDeck? {
            if (markdown.length > OUTLINE_LIMIT) return null
            var section = limitTitle(fallbackTitle.trim())
            var name = section
            var firstHeading = true
            var sectionHasSlide = false
            var openFence: String? = null
            val slides = mutableListOf<PresentationSlide>()
            val body = StringBuilder()

            fun flush(allowTitleOnly: Boolean = false) {
                if (body.isNotEmpty() || allowTitleOnly) {
                    slides += PresentationSlide(section, body.toString())
                    body.clear()
                    sectionHasSlide = true
                }
            }

            for (line in markdown.lineSequence()) {
                val fenceLine = fence.matchEntire(line)
                val previousFence = openFence
                if (previousFence != null) {
                    if (fenceLine != null) {
                        val marker = fenceLine.groupValues[1]
                        if (marker.first() == previousFence.first() && marker.length >= previousFence.length &&
                            fenceLine.groupValues[2].isBlank()
                        ) {
                            openFence = null
                        }
                    }
                    continue
                }
                if (fenceLine != null) {
                    openFence = fenceLine.groupValues[1]
                    continue
                }
                val header = heading.matchEntire(line)?.groupValues?.get(1)?.replaceFirst(closingHeading, "")?.trim()
                if (!header.isNullOrBlank()) {
                    flush(allowTitleOnly = !firstHeading && !sectionHasSlide)
                    if (slides.size >= SLIDE_LIMIT) return null
                    section = limitTitle(header)
                    sectionHasSlide = false
                    if (firstHeading) name = section
                    firstHeading = false
                    continue
                }
                val content = line.trim().takeIf { it.isNotEmpty() } ?: continue
                val normalized = replyListItem(content)?.let { "• $it" } ?: content
                var remaining = normalized
                while (remaining.isNotEmpty()) {
                    val space = BODY_LIMIT - body.length - if (body.isEmpty()) 0 else 1
                    if (space < remaining.length && body.isNotEmpty()) {
                        flush()
                        continue
                    }
                    var end = minOf(space, remaining.length)
                    if (end < remaining.length && remaining[end - 1].isHighSurrogate()) end--
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(remaining, 0, end)
                    remaining = remaining.substring(end)
                    if (remaining.isNotEmpty()) flush()
                }
                if (slides.size > SLIDE_LIMIT) return null
            }
            flush(allowTitleOnly = !firstHeading && !sectionHasSlide)
            return PresentationDeck(name, slides).takeIf(PresentationDeck::isValid)
        }

        private fun limitTitle(title: String): String {
            val limited = title.take(TITLE_LIMIT)
            return if (limited.lastOrNull()?.isHighSurrogate() == true) limited.dropLast(1) else limited
        }
    }
}
