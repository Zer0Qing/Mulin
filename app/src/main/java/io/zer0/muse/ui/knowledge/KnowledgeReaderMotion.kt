package io.zer0.muse.ui.knowledge

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import coil.request.ImageRequest
import io.zer0.muse.data.cover.CoverLibraryRepository
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.storage.KnowledgeDocumentCover
import io.zer0.muse.ui.common.animation.LocalMuseAnimatedVisibilityScope
import io.zer0.muse.ui.common.animation.LocalMuseSharedScope
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File

@Composable
internal fun KnowledgeReaderTransition(showingReader: Boolean, list: @Composable () -> Unit, reader: @Composable () -> Unit) {
    val reducedMotion = MuseMotion.isReducedMotion()
    AnimatedContent(
        targetState = showingReader,
        modifier = Modifier.fillMaxSize(),
        label = "knowledgeReader",
        transitionSpec = {
            if (reducedMotion) {
                (EnterTransition.None togetherWith ExitTransition.None).using(null)
            } else {
                // Keep the exiting page laid out while the incoming shared bounds are established.
                val enterDuration = if (targetState) MuseAnimation.NORMAL_MS else MuseAnimation.FAST_MS
                val enter = MuseMotion.fadeEnter(enterDuration)
                val exit = MuseMotion.fadeExit(MuseAnimation.FAST_MS) + ExitTransition.KeepUntilTransitionsFinished
                (enter togetherWith exit).using(null)
            }
        },
    ) { readerVisible ->
        KnowledgeSharedDestination(if (readerVisible) reader else list)
    }
}

@Composable
private fun AnimatedVisibilityScope.KnowledgeSharedDestination(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMuseAnimatedVisibilityScope provides this, content = content)
}

@Composable
internal fun Modifier.knowledgeReaderBounds(documentId: String, part: String, visible: Boolean = true): Modifier {
    val shared = LocalMuseSharedScope.current ?: return this
    val destination = LocalMuseAnimatedVisibilityScope.current ?: return this
    if (!visible || MuseMotion.isReducedMotion()) return this
    val duration = MuseMotion.tween<androidx.compose.ui.geometry.Rect>(MuseAnimation.NORMAL_MS)
    return with(shared) {
        sharedBounds(
            sharedContentState = rememberSharedContentState("knowledge-$part-$documentId"),
            animatedVisibilityScope = destination,
            enter = MuseMotion.fadeEnter(MuseAnimation.NORMAL_MS),
            exit = MuseMotion.fadeExit(MuseAnimation.NORMAL_MS),
            boundsTransform = BoundsTransform { _, _ -> duration },
            zIndexInOverlay = if (part == "title") 1f else 0f,
        )
    }
}

@Composable
internal fun rememberKnowledgeCover(doc: KnowledgeDocEntity, sharedFile: File?): KnowledgeReaderCover {
    val repository: CoverLibraryRepository = koinInject()
    val name = remember(doc.content, doc.metadataJson) { KnowledgeDocumentCover.fileName(doc) }
    val selected = sharedFile?.takeIf { it.name == name }
    val file by produceState(initialValue = selected, repository, doc.id, name, selected) {
        value = withContext(Dispatchers.IO) { name?.let(repository::getCoverFile) }
    }
    return KnowledgeReaderCover(name, file?.takeIf { it.name == name })
}

internal data class KnowledgeReaderCover(val name: String?, val file: File?)

@Composable
internal fun rememberKnowledgeCoverRequest(file: File): ImageRequest {
    val context = LocalContext.current
    return remember(context, file) {
        val cacheKey = "knowledge-cover:${file.absolutePath}"
        ImageRequest.Builder(context)
            .data(file)
            // Keep the decoded cover visible while Coil loads the destination's larger image.
            .memoryCacheKey(cacheKey)
            .placeholderMemoryCacheKey(cacheKey)
            .build()
    }
}

internal class KnowledgeReaderTitleMotion(
    private val scroll: ScrollState,
    private val reducedMotion: Boolean,
) {
    var coverHeight by mutableIntStateOf(0)
    var titleHeight by mutableIntStateOf(0)

    val progress: Float
        get() {
            if (titleHeight == 0) return 0f
            val fraction = ((scroll.value - coverHeight).toFloat() / titleHeight).coerceIn(0f, 1f)
            return if (reducedMotion) {
                if (fraction >= 1f) 1f else 0f
            } else {
                fraction
            }
        }
}

@Composable
internal fun KnowledgeReaderHeading(doc: KnowledgeDocEntity, motion: KnowledgeReaderTitleMotion) {
    val headingVisible by remember(motion) { derivedStateOf { motion.progress < 0.5f } }
    Text(
        text = doc.title,
        style = MaterialTheme.typography.displayLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier
            .onSizeChanged { motion.titleHeight = it.height }
            .knowledgeReaderBounds(doc.id, "title", visible = headingVisible)
            .graphicsLayer { alpha = 1f - motion.progress }
            .then(readerHeadingSemantics(headingVisible)),
    )
}

@Composable
internal fun knowledgeReaderTopBarTitleModifier(documentId: String, motion: KnowledgeReaderTitleMotion): Modifier {
    val headingVisible by remember(motion) { derivedStateOf { motion.progress >= 0.5f } }
    return Modifier
        .knowledgeReaderBounds(documentId, "title", visible = headingVisible)
        .graphicsLayer { alpha = motion.progress }
        .then(readerHeadingSemantics(headingVisible))
}

@Composable
internal fun Modifier.knowledgeLandingHighlight(
    landingCount: Int,
    offset: Int?,
    color: Color,
    layout: () -> TextLayoutResult?,
): Modifier {
    val reducedMotion = MuseMotion.isReducedMotion()
    val spec = MuseMotion.tween<Float>(MuseAnimation.SLOW_MS, MuseAnimation.EaseOutCubic)
    val pulse = remember { Animatable(0f) }
    var lastLanding by remember { mutableIntStateOf(landingCount) }
    var staticLanding by remember { mutableIntStateOf(0) }
    LaunchedEffect(landingCount, reducedMotion) {
        val arrived = lastLanding != landingCount
        lastLanding = landingCount
        staticLanding = if (arrived && reducedMotion) landingCount else 0
        if (arrived && !reducedMotion && offset != null) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, spec)
        } else {
            pulse.snapTo(0f)
        }
    }
    return drawWithContent {
        val measured = layout()
        val strength = when {
            !reducedMotion -> pulse.value
            staticLanding > 0 && staticLanding == landingCount -> 1f
            else -> 0f
        }
        if (measured != null && offset != null && strength > 0f) {
            val line = measured.getLineForOffset(offset)
            val top = measured.getLineTop(line)
            drawRect(color, Offset(0f, top), Size(size.width, measured.getLineBottom(line) - top), alpha = strength)
        }
        drawContent()
    }
}

private fun readerHeadingSemantics(visible: Boolean): Modifier = if (visible) {
    Modifier.semantics { heading() }
} else {
    Modifier.clearAndSetSemantics { hideFromAccessibility() }
}
