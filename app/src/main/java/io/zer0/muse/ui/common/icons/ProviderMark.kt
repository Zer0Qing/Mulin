package io.zer0.muse.ui.common.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import io.zer0.muse.ui.theme.MuseIconSizes

/** The contours use one stroke weight so they stay legible next to the standard row icons. */
internal enum class ProviderMark(vararg paths: String) {
    Node(
        "M12 9.4a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 1 0 0-5.2z M12 7v2.4m-2.1 4.1-2.3 1.7m6.5-1.7 2.3 1.7 M12 3a2 2 0 1 0 0 " +
            "4 2 2 0 1 0 0-4z M6 14.5a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 1 0 0-4.4z M18 14.5a2.2 2.2 0 1 0 0 4.4 2.2 2.2 0 1 0 " +
            "0-4.4z",
    ),
    Relay("M3 9h10l-3.5-3.5 M21 15H11l3.5 3.5 M17.5 5.5 21 9h-4 M6.5 18.5 3 15h4"),
    OpenAi(
        "M12.8 6.8c1.3-2.1 4.3-2.5 6.4-.8 1.8 1.4 2 3.9.5 5.8l-3.5 4.4-2.6-2.1",
        "M15.9 14.6c1.1 2.2 0 5-2.6 6-2.1.9-4.4-.2-5.3-2.4L5.9 13l3.1-1.2",
        "M7.6 13.7c-2.5-.1-4.3-2.5-3.9-5.2.3-2.3 2.4-3.7 4.8-3.4l5.6.8-.5 3.3",
    ),
    Anthropic("M12 4v4.3m0 7.4V20 M4 12h4.3m7.4 0H20 M6.3 6.3l3.1 3.1m5.2 5.2 3.1 3.1 M6.3 17.7l3.1-3.1m5.2-5.2 3.1-3.1"),
    Gemini("M12 3c1.1 4.8 4.2 7.9 9 9-4.8 1.1-7.9 4.2-9 9-1.1-4.8-4.2-7.9-9-9 4.8-1.1 7.9-4.2 9-9z"),
    Xai("M5 19 19 5 M5 10a7.6 7.6 0 0 1 11.5-4.1 M19 14a7.6 7.6 0 0 1-11.5 4.1 M15.5 16.5l3 3"),
    Copilot(
        "M3.4 11.3V9.2c0-2.2 3.4-4 8.6-4s8.6 1.8 8.6 4v2.1 M7 11h2.1c1.3 0 2.1.7 2.9 1.5.8-.8 1.6-1.5 2.9-1.5H17c2.5 0 " +
            "4.2 1.3 4.2 3.6s-1.7 3.8-4.2 3.8h-2.1c-1.3 0-2.1-.7-2.9-1.5-.8.8-1.6 1.5-2.9 1.5H7c-2.5 0-4.2-1.5-4.2-3.8S4.5 " +
            "11 7 11z M7.7 14.7h.6m7.4 0h.6",
    ),
    Groq("M14.2 3.5 5.3 13h5.6l-1.1 7.5 8.9-9.5h-5.6z"),
    Mistral("M4 19V5h4v4h4v4h4V9h4v10z M8 19v-4h2m4 0h2v4"),
    Perplexity("M12 3.3v17.4 M4.5 5.6l7.5 4.3 7.5-4.3v11L12 20.7l-7.5-4.1z M7.6 14l4.4-4 4.4 4"),
    Ollama(
        "M7 10 6.5 5.4C6.3 3.2 9 3.6 9.4 5.6l.8 2.7h3.6l.8-2.7c.4-2 3.1-2.4 2.9-.2L17 10c1.1 1.1 1.7 2.7 1.7 4.5 0 " +
            "3.6-2.8 5.5-6.7 5.5s-6.7-1.9-6.7-5.5c0-1.8.6-3.4 1.7-4.5z M9 13.2h.2m5.6 0h.2 M10.5 16.2l1.5.6 1.5-.6",
    ),
    DeepSeek(
        "M3 12.2c2.3.7 4.5-1.3 6.8-2.6 1.7-1 4.1-1.1 6.1.7 1.1-1.4 2.8-2.2 5.1-2.4-.7 2.7-1.7 4.5-3.4 5.5-.4 2.9-2.8 " +
            "4.9-6.3 4.9-4.3 0-7.5-2.3-8.3-6.1z M7.6 13.1h.3 M11.3 18.3l2.3 2.1",
    ),
    Qwen("M12 3.8 15.8 6v4.4l3.8 2.2v4.5l-3.8 2.2-3.8-2.2-3.8 2.2-3.8-2.2v-4.5l3.8-2.2V6z M8.2 10.4l3.8 2.2 3.8-2.2 M12 12.6v4.5"),
    Zhipu("M7 4h10l3 3v10l-3 3H7l-3-3V7z M8 14.5 12 7.8l4 6.7-4 2.2z M12 12.5v4.2"),
    Kimi("M14.1 4.3a8.3 8.3 0 1 0 5.4 11.9c-6.9 1.1-10.9-6.8-5.4-11.9z M17.2 9.2h3.3m-1.65-1.65v3.3"),
    Doubao(
        "M5 17.8c-2.8-2.8-1.9-6.4.6-8.2 2.1-1.6 4.3-1.1 6.1-2.1 2-1.1 2.3-3.2 5-3.4 2.4-.2 4 1.9 4 4.5 0 5.4-3.6 " +
            "10.9-9.4 11.4-2.4.2-4.6-.5-6.3-2.2z M9.4 14.5c2.3.4 4.1-.5 5.4-2.9",
    ),
    Baichuan("M5 5v5.7c0 3.5 2.6 4.3 2.6 8.3 M11 5v5.7c0 3.5 2 4.3 2 8.3 M17 5v5.7c0 3.5 2 4.3 2 8.3"),
    Yi("M3.5 9v6l3.4 2 3.4-2V9L6.9 7z M14 9.2l3.4-2.2v10 M14 17h6.8"),
    StepFun("M3.5 18.5h5.7v-5.7h5.6V7.2h5.7 M17.1 3.8l3.4 3.4-3.4 3.4"),
    Hunyuan(
        "M12 7.7c0-3 4-4.7 6.1-2.3 1.5 1.8.7 4.1-1.5 5.4l-4.6 2.7 M16.6 10.8c2.7-1.5 5.8 1.2 4.5 4.1-.9 2.2-3.4 2.6-5.5 " +
            "1.4L12 14.2 M15.6 16.3c0 3.1-4 4.7-6.1 2.4-1.6-1.8-.8-4.4 1.4-5.7l1.1-.7 M10.9 13c-2.8 1.6-6-1.3-4.7-4.2.9-2 " +
            "3.4-2.5 5.8-1.1",
    ),
    Baidu(
        "M5.4 8.9a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 1 0 0 3.4z M12 7.4a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 1 0 0 3.4z M18.6 " +
            "8.9a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 1 0 0 3.4z M8 19.6c-3.2 0-4.9-3-2.7-5.4l4-3.8a3.8 3.8 0 0 1 5.4 0l4 3.8c2.2 " +
            "2.4.5 5.4-2.7 5.4z",
    ),
    Mimo("M4 9V6a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-3 M3 12h5l1.7-3.2 3.1 6.4 1.7-3.2H17"),
    Agnes("M4 10.5v3m4-5.5v8m4-12v16m4-12v8m4-5.5v3"),
    MiniMax("M3.5 16.5 8.2 7.5l3.8 7.3 3.8-7.3 4.7 9 M5.7 16.5h2.1m8.4 0h2.1"),
    ;

    val vector: ImageVector by lazy {
        ImageVector.Builder(
            name = "provider$name",
            defaultWidth = MuseIconSizes.icon,
            defaultHeight = MuseIconSizes.icon,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            paths.forEach { path ->
                addPath(
                    pathData = addPathNodes(path),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = MuseIconSizes.strokeWidth,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
    }
}
