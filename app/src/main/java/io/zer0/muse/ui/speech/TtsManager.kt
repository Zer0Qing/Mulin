package io.zer0.muse.ui.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.ResolvedSpeechEndpoint
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 8.7: 文本转语音管理器(Android 系统 TextToSpeech)。
 *
 * 设计选择: 用 Android 框架自带的 TextToSpeech 引擎,0 APK 体积,
 * 与现有 [SpeechInput](系统 Intent ASR)对称 — 系统服务负责输入/输出。
 *
 * v1.4 改造:
 *  - 不再用 TextToSpeech.speak() 实时播放(无暂停/进度),
 *    改用 synthesizeToFile 写临时 wav 文件 → MediaPlayer 播放
 *  - 用 [TextChunker] 按标点分片,串行合成 + 播放,支持暂停/恢复/快进/速度
 *  - 暴露 [playbackState] StateFlow 给 UI(双圆环进度:片进度 + 片内音频进度)
 *  - 保留单例 TextToSpeech(muse 已有设计,避免每次新建)
 *  - 保留 [speakStream] 流式朗读 + [stripMarkdown] + [applyConfig] 媒体配置
 *
 * 调用关系:
 *  - ChatViewModel.toggleTts → [speak] (utteranceId 跟踪消息高亮)
 *  - TtsControllerWidget → [playbackState] / [pause] / [resume] / [stop] / [seekBy] / [setSpeed]
 *
 * @param context 应用 Context(用于创建 TextToSpeech 实例 + 访问 cacheDir)
 */
class TtsManager(
    context: Context,
    /** v1.97: 云端 TTS 服务(当 ttsEngine != "system" 时使用)。 */
    private val cloudTtsService: CloudTtsService,
) {

    companion object {
        // M-SP2 修复: 将 speakStream / stripMarkdown 中每次调用都新建的 Regex 提升为 companion object 常量,
        // 避免 Regex 模式编译开销(13 个 Regex × 每条消息 = 显著 GC 压力)
        private val SENTENCE_END_REGEX = Regex("[。！？.!?]")
        private val HEADING_PREFIX_REGEX = Regex("^#+\\s*")
        private val UNORDERED_LIST_REGEX = Regex("^[-*+]\\s+")
        private val ORDERED_LIST_REGEX = Regex("^\\d+\\.\\s+")
        private val QUOTE_PREFIX_REGEX = Regex("^>\\s*")
        private val IMAGE_REGEX = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
        private val LINK_REGEX = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
        private val INLINE_CODE_REGEX = Regex("`([^`]*)`")
        private val BOLD_ASTERISK_REGEX = Regex("\\*\\*([^*]*)\\*\\*")
        private val BOLD_UNDERSCORE_REGEX = Regex("__([^_]*)__")
        private val ITALIC_ASTERISK_REGEX = Regex("\\*([^*]*)\\*")
        private val ITALIC_UNDERSCORE_REGEX = Regex("_([^_]*)_")
        private val HORIZONTAL_RULE_REGEX = Regex("---+")

        /**
         * 通用 HTML 标签。模型偶尔会用 `<b>`、`<br>`、`<span style=…>` 这类标记排版，
         * 朗读时会被逐字念出来（「小于 b 大于」）。这里把它们整段剥掉；
         * 保留标签之间的文字，只去掉标记本身。
         */
        private val HTML_TAG_REGEX = Regex("""<\s*/?\s*[a-zA-Z][^>]*>""")

        /**
         * v1.97: 支持的云端 TTS 引擎列表(engineId → 显示名字符串资源)。
         *
         * "system" 不在此列表中(由 SettingsRepository 默认值表示,UI 单独处理)。
         * 顺序决定设置页的展示顺序。
         */
        val CLOUD_TTS_ENGINES: List<Pair<String, Int>> = listOf(
            "openai" to R.string.settings_media_tts_engine_openai,
            "minimax" to R.string.settings_media_tts_engine_minimax,
            "edge" to R.string.settings_media_tts_engine_edge,
            "gemini" to R.string.settings_media_tts_engine_gemini,
            "dashscope" to R.string.settings_media_tts_engine_dashscope,
            "fish" to R.string.settings_media_tts_engine_fish,
            "elevenlabs" to R.string.settings_media_tts_engine_elevenlabs,
            "groq" to R.string.settings_media_tts_engine_groq,
            "qwen" to R.string.settings_media_tts_engine_qwen,
            "step" to R.string.settings_media_tts_engine_step,
            "xai" to R.string.settings_media_tts_engine_xai,
        )

        /**
         * 把一段回复正文清成「适合念出来」的样子。
         *
         * 代码块与公式不念；链接只留文字；Markdown 标记与 HTML 标签都剥掉。
         * 拆成两层是为了让主循环只做「这一行该不该念」的判断，
         * 逐条替换规则放到 [stripInlineMarks] 里 —— 一个循环里塞进十几条替换会难以维护。
         */
        internal fun stripMarkdown(text: String): String {
            val sb = StringBuilder()
            var inCodeBlock = false
            var inFormula = false
            for (raw in text.split("\n")) {
                val trimmed = raw.trim()
                // 三种「整行不念」的情况（代码块围栏、代码块内容、公式块）先判掉；
                // 判断本身抽成 [isUnspokenLine]，循环里只留一处 continue。
                val decision = lineDecision(trimmed, inCodeBlock, inFormula)
                inCodeBlock = decision.inCodeBlock
                inFormula = decision.inFormula
                if (decision.skip) continue
                val cleaned = stripInlineMarks(trimmed)
                if (cleaned.isNotBlank()) sb.appendLine(cleaned)
            }
            return sb.toString().trim()
        }

        /** 一行的处置结果：跳过与否，以及进出代码块/公式块后的状态。 */
        private data class LineDecision(val skip: Boolean, val inCodeBlock: Boolean, val inFormula: Boolean)

        private fun lineDecision(line: String, inCodeBlock: Boolean, inFormula: Boolean): LineDecision = when {
            line.startsWith("```") -> LineDecision(skip = true, inCodeBlock = !inCodeBlock, inFormula = inFormula)
            inCodeBlock -> LineDecision(skip = true, inCodeBlock = inCodeBlock, inFormula = inFormula)
            line.startsWith("$$") && line.endsWith("$$") && line.length > 2 ->
                LineDecision(skip = true, inCodeBlock = inCodeBlock, inFormula = inFormula)
            line.startsWith("$$") -> LineDecision(skip = true, inCodeBlock = inCodeBlock, inFormula = !inFormula)
            inFormula -> LineDecision(skip = true, inCodeBlock = inCodeBlock, inFormula = inFormula)
            else -> LineDecision(skip = false, inCodeBlock = inCodeBlock, inFormula = inFormula)
        }

        /** 逐条剥掉行内标记。正则均为 companion 常量，不在每次调用时重新编译。 */
        private fun stripInlineMarks(line: String): String = line
            .replace(HEADING_PREFIX_REGEX, "")
            .replace(UNORDERED_LIST_REGEX, "")
            .replace(ORDERED_LIST_REGEX, "")
            .replace(QUOTE_PREFIX_REGEX, "")
            .replace(IMAGE_REGEX, "")
            .replace(LINK_REGEX, "$1")
            .replace(INLINE_CODE_REGEX, "$1")
            .replace(BOLD_ASTERISK_REGEX, "$1")
            .replace(BOLD_UNDERSCORE_REGEX, "$1")
            .replace(ITALIC_ASTERISK_REGEX, "$1")
            .replace(ITALIC_UNDERSCORE_REGEX, "$1")
            .replace(HORIZONTAL_RULE_REGEX, "")
            // 模型偶尔用 <b>/<br>/<span style=…> 排版，朗读时会被逐字念成「小于 b 大于」
            .replace(HTML_TAG_REGEX, "")
    }

    /** 合成到文件用的 utteranceId 前缀(区分 speakStream 的真实 id)。 */
    private val SYNTH_PREFIX = "syn_"

    private val appContext = context.applicationContext
    private val cacheDir: File = appContext.cacheDir
    private val ready = AtomicBoolean(false)

    /**
     * v1.0.4 (P2): TTS 初始化就绪状态(暴露给 UI)。
     *
     * 系统 TTS 引擎异步初始化,首次点击朗读时可能尚未就绪。
     * UI 可读取此 Flow 判断是否需要提示"TTS 正在初始化"。
     * (云端 TTS 引擎不需要此判断,直接调 speak 即可)
     */
    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    /**
     * 初始化失败状态。
     *
     * 修此前的坑：init 失败时只记了内部标志，UI 无从得知，于是一直提示
     * “TTS 正在初始化” —— 用户看到的就是“永远在初始化中”。
     * UI 应优先判断此 Flow：失败时提示“语音引擎初始化失败”（并引导装 TTS 引擎），
     * 而不是无限期地“请稍后重试”。
     */
    private val _initFailed = MutableStateFlow(false)
    val initFailedState: StateFlow<Boolean> = _initFailed.asStateFlow()
    private var currentUtteranceId: String? = null

    /**
     * v2.x: 排队追加缓冲 — speak(flush=false) 且正在播放时,新分片段挂到此队列,
     * 当前段播完后按序继续(如"依次朗读多条消息"场景)。停止/打断时清空。
     */
    private data class ReadAloudSegment(
        val chunks: List<String>,
        val utteranceId: String,
        val config: MediaConfig,
        val speedMultiplier: Float,
        val offlineOnly: Boolean = false,
    )

    private val pendingTail = ArrayDeque<ReadAloudSegment>()

    /** v0.52: 流式朗读的句子缓冲(等完整句子再交给 TTS,避免 token 级断句拗口)。 */
    private val sentenceBuffer = StringBuilder()

    /** 朗读状态回调: (utteranceId, isSpeaking) — UI 据此切换图标。 */
    var onStateChange: ((utteranceId: String?, isSpeaking: Boolean) -> Unit)? = null

    /** 开始朗读前互斥回调（用于停掉语音条播放，避免两路同时出声）。 */
    var onBeforePlaybackStart: (() -> Unit)? = null

    /** 系统引擎一次只等待一个文件合成回调。 */
    private val synthMutex = Mutex()

    /** 云端引擎不依赖 Android 系统 TextToSpeech 就绪状态。 */
    fun isEngineAvailable(): Boolean = mediaConfig.ttsEngine != "system" || ready.get()

    /** v0.33: 当前生效的媒体配置(由 MuseApp 订阅 mediaConfigFlow 后调 [applyConfig] 更新)。 */
    @Volatile
    private var mediaConfig: MediaConfig = MediaConfig()

    /**
     * 当前供应商列表(由 MuseApp 订阅 providersFlow 后调 [applyProviders] 更新)。
     *
     * 仅用于「跟随供应商配置」模式解析 baseUrl / apiKey,开关关闭时完全不参与。
     */
    @Volatile
    private var providerConfigs: List<ProviderConfig> = emptyList()

    /** 上一次已记录的回退原因,避免每次合成都重复打同一条 WARN。 */
    @Volatile
    private var lastFallbackReason: String? = null

    /**
     * 应用供应商列表(供「跟随供应商配置」解析凭据)。
     *
     * 由 MuseApp 订阅 [io.zer0.muse.data.SettingsRepository.providersFlow] 后调用。
     */
    fun applyProviders(configs: List<ProviderConfig>) {
        providerConfigs = configs
    }

    /**
     * 解析本次云端 TTS 实际生效的 baseUrl / apiKey / model。
     *
     * 手动模式原样返回 [mediaConfig] 里的手填值;跟随模式在供应商缺失/停用/未选模型时
     * 回退手动配置并在此处打一条 WARN(同一原因只打一次,避免逐句合成刷日志)。
     */
    private fun resolveCloudEndpoint(config: MediaConfig = mediaConfig): ResolvedSpeechEndpoint {
        val resolved = SpeechProviderResolver.resolveMedia(config, providerConfigs)
        if (resolved.isProviderFallback) {
            if (lastFallbackReason != resolved.fallbackReason) {
                lastFallbackReason = resolved.fallbackReason
                Logger.w(
                    "TtsManager",
                    "TTS 跟随供应商配置不可用: ${resolved.fallbackReason}" +
                        "(providerId=${config.ttsProviderId}, modelId=${config.ttsModelId})",
                )
            }
        } else {
            lastFallbackReason = null
        }
        return resolved
    }

    /** 查询系统可用 TTS 声音列表。 */
    fun getAvailableVoices(): List<android.speech.tts.Voice> {
        return if (ready.get()) {
            @Suppress("DEPRECATION")
            tts.voices?.toList() ?: emptyList()
        } else {
            emptyList()
        }
    }

    /**
     * v1.99(4.4): 动态拉取云端 TTS 引擎的音色列表。
     *
     * 供 TTS 设置页音色选择器使用,失败返回空列表。
     */
    internal suspend fun listCloudVoices(engine: String, resolved: io.zer0.muse.data.ResolvedSpeechEndpoint): List<VoiceInfo> {
        val provider = CloudTtsProvider.fromEngine(engine) ?: return emptyList()
        if (provider.voiceListNeedsApiKey && (resolved.requiresReplacement || resolved.apiKey.isBlank())) {
            return emptyList()
        }
        return cloudTtsService.listVoices(provider, resolved.apiKey, resolved.baseUrl)
    }

    /**
     * v1.99(4.8): 由当前 [mediaConfig] 构造 [CloudTtsConfig]。
     *
     * 各引擎按需取用对应字段;留空/默认值由 [CloudTtsService] 各实现兜底。
     */
    private fun buildCloudConfig(emotionOverride: String? = null, config: MediaConfig = mediaConfig): CloudTtsConfig = CloudTtsConfig(
        stability = config.ttsStability,
        similarityBoost = config.ttsSimilarityBoost,
        // 语音消息按参数传情绪：只覆盖本次合成，不改全局（TtsManager 单例，朗读链路可能同时在跑）
        emotion = emotionOverride?.takeIf { it.isNotBlank() } ?: config.ttsEmotion,
        speed = config.ttsCloudSpeed,
        responseFormat = config.ttsResponseFormat.ifBlank { "mp3" },
    )

    internal suspend fun checkCloudConnection(config: MediaConfig, providers: List<ProviderConfig>, sample: String): Boolean =
        withContext(Dispatchers.IO) {
            val resolved = SpeechProviderResolver.resolveMedia(config, providers)
            if (resolved.requiresReplacement) return@withContext false
            val file = File.createTempFile("speech_check_", ".audio", cacheDir)
            try {
                cloudTtsService.synthesizeToFile(
                    text = sample,
                    engine = config.ttsEngine,
                    apiKey = resolved.apiKey,
                    model = resolved.model,
                    voice = config.ttsVoice,
                    endpoint = resolved.baseUrl,
                    outputFile = file,
                    cloudConfig = buildCloudConfig(config = config),
                ) && file.length() > 0L
            } finally {
                if (!file.delete()) Logger.w("TtsManager", "语音检查的临时文件清理失败")
            }
        }

    /** 当前播放速度(由 [setSpeed] 设置,影响 MediaPlayer 播放速率,不影响 TTS 合成)。 */
    private val readingSpeedOptions = listOf(0.8f, 1.0f, 1.2f, 1.5f)
    private val _readingSpeed = MutableStateFlow(1.0f)
    internal val readingSpeed: StateFlow<Float> = _readingSpeed.asStateFlow()

    /** R-UI-07: 系统 TTS 初始化失败状态与一次性提示。 */
    @Volatile
    private var initFailed = false

    @Volatile
    private var initHintShown = false

    private val tts: TextToSpeech = TextToSpeech(appContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            // 默认中文(系统 TTS 不支持时回退默认语言)
            applyLanguage(Locale.CHINESE)
            ready.set(true)
            // v1.0.4 (P2): 同步暴露给 UI
            _isReady.value = true
        } else {
            // v1.0.47: TTS init 失败多为设备无 TTS 引擎,属常见情况,从 Logger.e 降为 Logger.d 减少启动日志噪音
            Logger.d("TtsManager", "TTS init failed: status=$status")
            // v1.98: 移除 Toast 提示,静默处理(朗读功能不可用时用户自然知晓)
            initFailed = true
            // UI 需要知道“是失败”而不是“还在初始化”,否则提示会永远停在“请稍后重试”
            _initFailed.value = true
        }
    }

    private data class SystemSynthesis(val utteranceId: String, val done: CompletableDeferred<Boolean>)

    /** 合成回调必须匹配当前请求，防止停止后迟到的回调结束下一次合成。 */
    @Volatile
    private var systemSynthesis: SystemSynthesis? = null

    /** v1.4: 当前 MediaPlayer 实例(pause/resume/seekBy 操作目标)。 */
    @Volatile
    private var mediaPlayer: MediaPlayer? = null
    private var previewJob: Job? = null

    /** v1.4: 串行播放协程(合成 + 播放 + 进度更新)。 */
    private var playbackJob: Job? = null

    /** v1.4: 位置轮询协程(每 100ms 更新 positionMs)。 */
    private var positionUpdateJob: Job? = null

    // ── v1.99: 云端 TTS 流式管线(4.3 流式朗读支持云端 TTS) ──
    // 双 Channel 串联:句子队列 → 合成协程 → 文件队列 → 播放协程
    // 合成协程跑在前,播放协程消费文件,实现"边合成边播放"的流水线,
    // 第一句合成完成立即播放,同时合成第二句,显著降低首句延迟。
    private var cloudSynthChannel: Channel<String> = Channel(Channel.UNLIMITED)
    private var cloudPlayChannel: Channel<File> = Channel(Channel.UNLIMITED)
    private var cloudSynthJob: Job? = null
    private var cloudPlayJob: Job? = null

    @Volatile
    private var cloudStreamUtteranceId: String? = null

    /** v1.4: 播放协程 scope(Main 线程,MediaPlayer 必须主线程操作)。 */
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)

    /** 当前分片和它的音色设置，跳转分片时复用。 */
    @Volatile
    private var currentSegment: ReadAloudSegment? = null
    private var preparedReadAloudPlayer: MediaPlayer? = null
    private var readAloudGeneration = 0L
    private var userPaused = false
    private var focusPaused = false

    /** v1.4: 播放状态 — 暴露给 UI 驱动悬浮控制器。 */
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    init {
        // 音频焦点信号：服务拿到焦点变化后推给我们，朗读据此暂停或停止。
        // 这条链路单独存在是有意的 —— 服务不该直接操作 MediaPlayer（必须在主线程）。
        playbackScope.launch {
            ReadAloudControl.signals.collect { action ->
                when (action) {
                    ReadAloudAction.PAUSE -> {
                        focusPaused = true
                        syncReadAloudPlayback()
                    }
                    ReadAloudAction.RESUME -> {
                        focusPaused = false
                        syncReadAloudPlayback()
                    }
                    ReadAloudAction.STOP -> stop()
                    ReadAloudAction.CONTINUE -> Unit
                }
            }
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                // speakStream 路径才走 onStateChange;合成路径 synthesize 不触发 UI
                if (utteranceId == null || utteranceId.startsWith(SYNTH_PREFIX) || currentSegment != null) return
                currentUtteranceId = utteranceId
                onStateChange?.invoke(utteranceId, true)
            }

            override fun onDone(utteranceId: String?) {
                val id = utteranceId ?: return
                if (id.startsWith(SYNTH_PREFIX)) {
                    systemSynthesis?.takeIf { it.utteranceId == id }?.done?.complete(true)
                } else if (currentSegment == null && currentUtteranceId == id) {
                    // speakStream 单句播完
                    currentUtteranceId = null
                    onStateChange?.invoke(id, false)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handleSynthOrSpeakError(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                handleSynthOrSpeakError(utteranceId)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                handleSynthOrSpeakError(utteranceId)
            }
        })
    }

    /** 统一处理合成/朗读错误回调。 */
    private fun handleSynthOrSpeakError(utteranceId: String?) {
        val id = utteranceId ?: return
        if (id.startsWith(SYNTH_PREFIX)) {
            systemSynthesis?.takeIf { it.utteranceId == id }?.done?.complete(false)
        } else if (currentSegment == null && currentUtteranceId == id) {
            currentUtteranceId = null
            onStateChange?.invoke(id, false)
        }
    }

    /**
     * v0.33: 应用媒体配置(语速 / 音高 / 语言)。
     *
     * 由 MuseApp 订阅 [io.zer0.muse.data.SettingsRepository.mediaConfigFlow] 后调用,
     * 用户在「设置 → 媒体 → 语音播报」调整后立即生效(下次朗读即应用新参数)。
     *
     * @param config 新的媒体配置
     */
    fun applyConfig(config: MediaConfig) {
        mediaConfig = config
        if (ready.get()) {
            applySystemSpeechConfig(config)
        }
    }

    private fun applySystemSpeechConfig(config: MediaConfig) {
        tts.setSpeechRate(config.ttsSpeechRate.coerceIn(0.5f, 2.0f))
        tts.setPitch(config.ttsPitch.coerceIn(0.5f, 2.0f))
        applyLanguage(config.ttsLanguage?.takeIf(String::isNotBlank)?.let(::parseLocale) ?: Locale.getDefault())
        // Selecting a language can restore its default voice, so apply the chosen voice last.
        if (config.ttsEngine == "system" && config.ttsVoiceName.isNotBlank()) {
            tts.voices?.firstOrNull { it.name == config.ttsVoiceName }?.let(tts::setVoice)
        }
    }

    /** 把 BCP-47 / ISO-639 字符串解析为 Locale。 */
    private fun parseLocale(tag: String): Locale {
        // 简单解析:支持 "zh"/"zh-CN"/"en-US" 等
        return runCatching {
            val parts = tag.replace("_", "-").split("-")
            if (parts.size == 1) {
                Locale(parts[0])
            } else {
                Locale(parts[0], parts[1])
            }
        }.getOrDefault(Locale.getDefault())
    }

    /** 应用语言(不支持时回退默认)。 */
    private fun applyLanguage(locale: Locale) {
        val result = tts.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            Logger.w("TtsManager", "Language $locale not available, fallback to default")
            tts.setLanguage(Locale.getDefault())
        }
    }

    /**
     * 合成文本到指定文件（不走播放）。
     *
     * 给需要把语音落成长期文件的调用方用（语音消息）；朗读链路的
     * `playChunks` / `speakStream` 不受影响，也不经过这里。
     *
     * 内部复用同一套合成实现：云端引擎优先，失败回退系统 TTS，单片 30 秒超时兜底。
     * 合成实现用单个完成回调句柄等结果，**不要并发调用**。
     *
     * @param text 待合成的纯文本（不分片，调用方自己决定长度）
     * @param outputFile 目标文件，父目录不存在时会自动创建
     * @param emotionOverride 本次合成的情绪（空/空白时用全局配置）；只作用于本次调用
     * @return 三种结果之一：首选引擎成功 / 回落系统音色成功 / 彻底失败（见 [TtsSynthResult]）
     */
    suspend fun synthesizeTo(text: String, outputFile: File, emotionOverride: String? = null): TtsSynthResult =
        synthesizeToConfigured(text, outputFile, emotionOverride, mediaConfig)

    private suspend fun synthesizeToConfigured(
        text: String,
        outputFile: File,
        emotionOverride: String?,
        config: MediaConfig,
    ): TtsSynthResult {
        if (text.isBlank()) return TtsSynthResult.Failure("tts_text_empty")
        outputFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                Logger.w("TtsManager", "synthesizeTo: 目标目录创建失败 ${parent.absolutePath}")
                return TtsSynthResult.Failure("tts_output_directory_failed")
            }
        }
        return synthesizeToFile(text, outputFile, emotionOverride, config)
    }

    /**
     * v1.4: 合成单片文本到临时 wav 文件。
     *
     * 用 [TextToSpeech.synthesizeToFile] 异步写入,[UtteranceProgressListener.onDone]
     * 回调唤醒等待的协程。30 秒超时兜底(避免某些 ROM 卡死回调)。
     *
     * @param text 待合成的纯文本(单片,已分片)
     * @param file 目标 wav 文件路径(调用方负责创建/清理)
     * @param emotionOverride 本次合成的情绪覆盖(朗读链路不传,沿用全局配置)
     * @return 三种结果之一,见 [TtsSynthResult]
     */
    private suspend fun synthesizeToFile(
        text: String,
        file: File,
        emotionOverride: String? = null,
        config: MediaConfig = mediaConfig,
    ): TtsSynthResult {
        // v1.97: 云端 TTS 引擎走 CloudTtsService 路径
        if (config.ttsEngine != "system") {
            val resolved = resolveCloudEndpoint(config)
            val cloudOk = !resolved.requiresReplacement && (config.ttsEngine == "edge" || resolved.apiKey.isNotBlank()) &&
                cloudTtsService.synthesizeToFile(
                    text = text,
                    engine = config.ttsEngine,
                    apiKey = resolved.apiKey,
                    model = resolved.model,
                    voice = config.ttsVoice,
                    endpoint = resolved.baseUrl,
                    outputFile = file,
                    cloudConfig = buildCloudConfig(emotionOverride, config),
                )
            // v1.104: 云端 TTS 失败时回退到系统 TTS,避免网络断/额度用尽时朗读静默失败
            val reason = cloudFailureReason(resolved)
            if (!cloudOk) Logger.w("TtsManager", "云端 TTS 未生效: $reason")
            return resolveCloudSynthOutcome(
                cloudOk = cloudOk,
                failureReason = reason,
                systemTtsReady = ready.get(),
            ) { synthesizeWithSystemTts(text, file, config) }
        }

        return if (synthesizeWithSystemTts(text, file, config)) {
            TtsSynthResult.Success
        } else {
            TtsSynthResult.Failure("tts_system_synthesis_failed")
        }
    }

    /**
     * 云端没合成出来时给调用方（以及用户）看的简短原因。
     *
     * 优先用解析层的 fallbackReason（跟随供应商配置失败的具体原因）；没有的话，
     * 空 API Key 是一眼能看出的常见硬伤，单独点出来；最后才是笼统的合成失败。
     */
    private fun cloudFailureReason(resolved: ResolvedSpeechEndpoint): String = resolved.fallbackReason
        ?: if (resolved.apiKey.isBlank()) "tts_api_key_missing" else "tts_cloud_synthesis_failed"

    /**
     * v1.104: 系统 TTS 合成(从 synthesizeToFile 抽出,供云端失败回退复用)。
     */
    private suspend fun synthesizeWithSystemTts(text: String, file: File, config: MediaConfig, offlineOnly: Boolean = false): Boolean =
        synthMutex.withLock {
            if (!ready.get()) {
                Logger.w("TtsManager", "synthesizeToFile: TTS not ready")
                return@withLock false
            }
            val request = SystemSynthesis(SYNTH_PREFIX + System.nanoTime(), CompletableDeferred())
            systemSynthesis = request
            try {
                applySystemSpeechConfig(config)
                if (offlineOnly && tts.voice?.isNetworkConnectionRequired != false) return@withLock false
                val result = tts.synthesizeToFile(text, Bundle(), file, request.utteranceId)
                if (result != TextToSpeech.SUCCESS) {
                    Logger.w("TtsManager", "synthesizeToFile failed: result=$result")
                    return@withLock false
                }
                // 30 秒超时兜底(单片 150 字符通常数秒内完成)
                val outcome = withTimeoutOrNull(30_000) { request.done.await() }
                if (outcome == null) Logger.w("TtsManager", "synthesizeToFile timed out")
                outcome == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Logger.e("TtsManager", "synthesizeToFile error: ${e.message}")
                false
            } finally {
                systemSynthesis = null
                if (config != mediaConfig) {
                    runCatching { applySystemSpeechConfig(mediaConfig) }
                        .onFailure { Logger.w("TtsManager", "Unable to restore system speech settings", it) }
                }
            }
        }

    /**
     * 朗读文本(v1.4 改造:分片 + 合成到文件 + MediaPlayer 串行播放)。
     *
     * 兼容旧调用方:保留 utteranceId 参数(用于 UI 高亮当前播放消息)。
     * 内部用 [TextChunker] 按标点分片,串行合成 + 播放,支持暂停/恢复/快进/速度。
     *
     * @param text 待朗读的纯文本(含 Markdown 会被 [stripMarkdown] 清理)
     * @param utteranceId 跟踪 id(通常传消息 id,用于 UI 切换图标)
     * @param flush true 打断旧请求(默认);false 排队追加(正在播放时当前段播完续播)
     * @return true 已开始播放;false TTS 未就绪或文本为空
     */
    fun speak(text: String, utteranceId: String, flush: Boolean = true): Boolean = speakConfigured(text, utteranceId, flush, mediaConfig)

    internal suspend fun playToolPkgSystemSample(
        text: String,
        expected: MediaConfig,
        rate: Float,
        pitch: Float,
        interrupt: Boolean,
        authorize: suspend () -> Unit,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        authorize()
        check(mediaConfig == expected && expected.ttsEngine == "system") { "Speech settings changed" }
        if (!interrupt && (isSpeaking() || playbackJob?.isActive == true)) return@withContext false
        val id = "toolpkg-sample-" + java.util.UUID.randomUUID()
        val config = expected.withSpeechControls(rate, pitch)
        try {
            if (!speakConfigured(text, id, flush = true, config = config, offlineOnly = true)) return@withContext false
            val end = withTimeoutOrNull(25_000) {
                playbackState.first { state ->
                    state.utteranceId == id && state.status in setOf(PlaybackStatus.Ended, PlaybackStatus.Failed) ||
                        !state.isActive && currentUtteranceId != id
                }
            }
            end?.utteranceId == id && end.status == PlaybackStatus.Ended
        } finally {
            stopUtterance(id)
        }
    }

    private fun speakConfigured(
        text: String,
        utteranceId: String,
        flush: Boolean,
        config: MediaConfig,
        speedMultiplier: Float = 1f,
        offlineOnly: Boolean = false,
    ): Boolean {
        // v1.97: 云端 TTS 不需要等待系统 TTS 就绪
        if (config.ttsEngine == "system" && !ready.get()) {
            Logger.w("TtsManager", "TTS not ready yet")
            if (initFailed && !initHintShown) {
                initHintShown = true
                MuseToast.show(appContext.getString(R.string.speech_tts_no_engine), 2500)
            }
            return false
        }
        // v0.52: 完整朗读时清空流式缓冲,避免残留文本串入
        sentenceBuffer.clear()
        val clean = MoodSkinParser.cleanForExport(stripMarkdown(text)).trim()
        if (clean.isEmpty()) return false
        // 用 TextChunker 按标点分片
        val chunks = TextChunker.chunk(clean)
        if (chunks.isEmpty()) return false
        val segment = ReadAloudSegment(chunks, utteranceId, config, speedMultiplier, offlineOnly)
        // 新请求处理:
        // - flush=true(默认): 打断旧请求,立即播新内容
        // - flush=false: 若正在播放,当前段播完后接着播(排队追加),不打断
        if (flush) {
            stopInternal(resetState = false)
        } else if (playbackJob?.isActive == true) {
            pendingTail.addLast(segment)
            Logger.d("TtsManager", "speak(flush=false): 排队追加 ${chunks.size} 片,队列深度=${pendingTail.size}")
            return true
        }
        stopPreviewPlayback()
        onBeforePlaybackStart?.invoke()
        // 启动串行播放协程
        startPlayback(segment)
        return true
    }

    /**
     * v1.4: 启动串行播放协程(合成一片 → 播放一片 → 下一片)。
     *
     * 协程在 [playbackScope] (Main 线程)执行,MediaPlayer 操作必须主线程。
     * 协程被 cancel 时(stop / 新 speak),MediaPlayer 释放、临时文件清理。
     */
    private var playbackReady: kotlinx.coroutines.Deferred<Boolean>? = null
    private var failedSegment: ReadAloudSegment? = null

    internal fun retryReading(previousId: String, text: String, newId: String, voiceId: String? = null, engine: String? = null): Boolean {
        val failed = failedSegment ?: return false
        val current = mediaConfig
        val expected = if (engine != null && voiceId != null) {
            val key = current.keyForVoiceCloning(engine, providerConfigs)
            if (key.isBlank()) return false
            current.afterVoiceClone(engine, voiceId, key)
        } else {
            current
        }
        val state = playbackState.value
        if (state.status != PlaybackStatus.Failed || state.utteranceId != previousId ||
            failed.utteranceId != previousId || failed.chunks != TextChunker.chunk(MoodSkinParser.cleanForExport(stripMarkdown(text)).trim()) ||
            failed.config != expected
        ) {
            return false
        }
        onBeforePlaybackStart?.invoke()
        startPlayback(failed.copy(utteranceId = newId), state.currentChunkIndex)
        return true
    }

    private fun startPlayback(initial: ReadAloudSegment, startIndex: Int = 0, startService: Boolean = true) {
        playbackJob?.cancel()
        failedSegment = null
        if (startService) playbackReady = ReadAloudPlaybackService.start(appContext)
        val readySignal = playbackReady
        startPositionUpdates()
        playbackJob = playbackScope.launch {
            var segment = initial
            var index = startIndex
            var complete = false
            try {
                while (isActive) {
                    currentSegment = segment
                    currentUtteranceId = segment.utteranceId
                    _playbackState.value = PlaybackState(
                        status = if (userPaused || focusPaused) PlaybackStatus.Paused else PlaybackStatus.Preparing,
                        currentChunkIndex = index,
                        totalChunks = segment.chunks.size,
                        utteranceId = segment.utteranceId,
                        generation = ++readAloudGeneration,
                    )
                    onStateChange?.invoke(segment.utteranceId, true)
                    if (!awaitPlaybackReady(readySignal) || !playChunks(segment, index)) break
                    if (!isActive) return@launch
                    val next = pendingTail.removeFirstOrNull()
                    if (next == null) {
                        complete = true
                        break
                    }
                    segment = next
                    index = 0
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("TtsManager", "Read-aloud interrupted (${error.javaClass.simpleName})")
            } finally {
                if (isActive) finishReadAloud(segment.utteranceId, complete)
            }
        }
    }

    private fun finishReadAloud(utteranceId: String, playedAudio: Boolean) {
        if (currentUtteranceId != utteranceId) return
        positionUpdateJob?.cancel()
        positionUpdateJob = null
        currentUtteranceId = null
        failedSegment = currentSegment.takeUnless { playedAudio }
        currentSegment = null
        userPaused = false
        focusPaused = false
        pendingTail.clear()
        ReadAloudPlaybackService.stop(appContext)
        updateState {
            it.copy(
                status = if (playedAudio) PlaybackStatus.Ended else PlaybackStatus.Failed,
                positionMs = if (playedAudio) it.durationMs else it.positionMs,
            )
        }
        onStateChange?.invoke(utteranceId, false)
        if (!playedAudio) {
            MuseToast.show(
                appContext.getString(
                    R.string.audio_read_failed,
                    playbackState.value.currentChunkIndex + 1,
                ),
            )
        }
    }

    /**
     * v2.x: 播放一段分片(合成一片 → 播一片),供 [startPlayback] 主路径与排队续播共用。
     *
     * L-SP3: 用 try-finally 确保临时 wav 文件在任何路径下都被清理,
     * 合成或播放失败时停在当前片，避免跳段后误报完成。
     * 取消由 suspend 调用链自然传播(synthesizeToFile / playWithMediaPlayer),无需显式检查。
     */
    private suspend fun playChunks(segment: ReadAloudSegment, startIndex: Int): Boolean {
        return playReadingChunks(startIndex, segment.chunks.size) { index ->
            updateState {
                it.copy(
                    status = if (userPaused || focusPaused) PlaybackStatus.Paused else PlaybackStatus.Preparing,
                    currentChunkIndex = index,
                    positionMs = 0L,
                    durationMs = 0L,
                )
            }
            // 合成到临时 wav 文件
            val file = File.createTempFile("tts_chunk_", ".wav", cacheDir)
            try {
                val synthesized = if (segment.offlineOnly) {
                    synthesizeWithSystemTts(segment.chunks[index], file, segment.config, offlineOnly = true)
                } else {
                    synthesizeToFile(segment.chunks[index], file, config = segment.config) !is TtsSynthResult.Failure
                }
                synthesized && file.length() > 0L && playWithMediaPlayer(file, readAloud = true)
            } finally {
                file.delete()
            }
        }
    }

    /**
     * v1.4: 用 MediaPlayer 播放临时 wav 文件(挂起到播放完成)。
     *
     * - prepareAsync 异步准备 → onPrepared 回调里 start
     * - 应用当前朗读倍速
     * - onCompletion 回调 resume 协程,进入下一片
     * - 协程 cancel 时(onCancellation)释放 MediaPlayer
     *
     * @param file 待播放的 wav 文件
     */
    private suspend fun playWithMediaPlayer(file: File, sharedPlayback: Boolean = true, readAloud: Boolean = false): Boolean {
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val mp = MediaPlayer()
            if (sharedPlayback) mediaPlayer = mp
            fun release() {
                runCatching { mp.release() }.onFailure { Logger.w("TtsManager", "MediaPlayer release failed", it) }
                if (mediaPlayer === mp) mediaPlayer = null
                if (preparedReadAloudPlayer === mp) preparedReadAloudPlayer = null
            }
            fun finish(error: Exception? = null) {
                release()
                if (!cont.isActive) return
                if (error == null) {
                    cont.resumeWith(Result.success(true))
                } else {
                    Logger.w("TtsManager", "MediaPlayer playback failed", error)
                    if (sharedPlayback) MuseToast.show(appContext.getString(R.string.speech_tts_play_error), 2500)
                    cont.resumeWith(if (sharedPlayback) Result.success(false) else Result.failure(error))
                }
            }
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                mp.setDataSource(file.absolutePath)
                mp.setOnPreparedListener { player ->
                    if (!cont.isActive) return@setOnPreparedListener
                    try {
                        if (readAloud) {
                            preparedReadAloudPlayer = player
                            updateState { it.copy(durationMs = player.duration.toLong().coerceAtLeast(0L)) }
                            syncReadAloudPlayback()
                        } else {
                            player.start()
                            applyPlaybackSpeed(player, readingSpeed.value)
                        }
                    } catch (error: Exception) {
                        finish(error)
                    }
                }
                mp.setOnCompletionListener { finish() }
                mp.setOnErrorListener { _, what, extra ->
                    finish(java.io.IOException("MediaPlayer error ($what/$extra)"))
                    true
                }
                mp.prepareAsync()
            } catch (e: Exception) {
                finish(e)
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation { release() }
        }
    }

    /** v1.4: 启动位置轮询协程(每 100ms 更新 positionMs,供进度条刷新)。 */
    private fun startPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = playbackScope.launch {
            while (isActive) {
                preparedReadAloudPlayer?.let { mp ->
                    runCatching {
                        val pos = mp.currentPosition.toLong()
                        updateState { it.copy(positionMs = pos) }
                    }.onFailure { Logger.w("TtsManager", "position update failed: ${it.message}", it) }
                }
                delay(100)
            }
        }
    }

    internal fun toggleReadAloud(expected: PlaybackState) {
        if (!isCurrentReadAloud(expected)) return
        userPaused = expected.status != PlaybackStatus.Paused
        syncReadAloudPlayback()
    }

    private fun syncReadAloudPlayback() {
        val state = playbackState.value
        if (!state.isActive) return
        val player = preparedReadAloudPlayer
        runCatching {
            val status = when {
                userPaused || focusPaused -> {
                    if (state.status == PlaybackStatus.Playing) player?.pause()
                    PlaybackStatus.Paused
                }
                player == null -> PlaybackStatus.Preparing
                else -> {
                    if (state.status != PlaybackStatus.Playing) {
                        player.start()
                        applyPlaybackSpeed(player, activeReadingSpeed())
                    }
                    PlaybackStatus.Playing
                }
            }
            updateState { it.copy(status = status) }
        }.onFailure {
            Logger.w("TtsManager", "Unable to update read-aloud playback", it)
            stop()
            MuseToast.show(appContext.getString(R.string.speech_tts_play_error), 2500)
        }
    }

    private fun isCurrentReadAloud(expected: PlaybackState, sameChunk: Boolean = false): Boolean {
        val current = playbackState.value
        return current.isActive && current.generation == expected.generation && current.utteranceId == expected.utteranceId &&
            (!sameChunk || current.currentChunkIndex == expected.currentChunkIndex)
    }

    internal fun stopReadAloud(expected: PlaybackState) {
        if (isCurrentReadAloud(expected)) stop()
    }

    internal fun seekReadAloud(expected: PlaybackState, ms: Long, relative: Boolean = false) {
        if (!isCurrentReadAloud(expected, sameChunk = true)) return
        val player = preparedReadAloudPlayer ?: return
        runCatching {
            val duration = player.duration.toLong().coerceAtLeast(0L)
            val absolute = if (relative) player.currentPosition.toLong() + ms else ms
            val target = absolute.coerceIn(0L, duration)
            player.seekTo(target.toInt())
            updateState { it.copy(positionMs = target) }
        }.onFailure { Logger.w("TtsManager", "Unable to seek read-aloud audio", it) }
    }

    internal fun seekReadAloudChunk(expected: PlaybackState, offset: Int) {
        if (!isCurrentReadAloud(expected, sameChunk = true)) return
        val segment = currentSegment ?: return
        val index = expected.currentChunkIndex + offset
        if (index !in segment.chunks.indices) return
        stopPlayback()
        startPlayback(segment, startIndex = index, startService = false)
    }

    internal fun cycleReadingSpeed(expected: PlaybackState) {
        if (!isCurrentReadAloud(expected)) return
        _readingSpeed.value = readingSpeedOptions.firstOrNull { it > _readingSpeed.value } ?: readingSpeedOptions.first()
        if (playbackState.value.status == PlaybackStatus.Playing) {
            preparedReadAloudPlayer?.let { applyPlaybackSpeed(it, activeReadingSpeed()) }
        }
    }

    private fun activeReadingSpeed(): Float = (_readingSpeed.value * (currentSegment?.speedMultiplier ?: 1f)).coerceIn(0.5f, 2f)

    private fun applyPlaybackSpeed(player: MediaPlayer, speed: Float) {
        // Applying a nonzero speed can start the player, so only call this while playing.
        runCatching { player.playbackParams = player.playbackParams.setSpeed(speed) }
            .onFailure { Logger.w("TtsManager", "Unable to apply read-aloud speed", it) }
    }

    /**
     * v0.52: 流式追加文本并按句朗读。
     *
     * 把增量 chunk 追加到缓冲区,遇到完整句子(以 。！？.!? 结尾)就切出交给 TTS,
     * 用 QUEUE_ADD 顺序排队,避免 token 级碎片化朗读(听起来更自然)。
     *
     * v1.99(4.3): 云端 TTS 引擎走双 Channel 流水线(合成协程 → 播放协程),
     * 第一句合成完成立即播放,同时合成第二句,显著降低首句延迟。系统 TTS 仍走
     * TextToSpeech.speak() 队列路径。
     *
     * 注意:流式朗读与 [speak] 的新实现互斥 — 调用 [speak] 会 stop 流式缓冲,
     * 调用 [speakStream] 会 stop 新播放。
     *
     * @param chunk 流式增量文本(可能含 Markdown,按句切出后会剥离)
     * @param utteranceId 跟踪 id(用于 UI 切换图标)
     */
    fun speakStream(chunk: String, utteranceId: String) {
        if (chunk.isEmpty()) return
        if (currentSegment != null) stop()
        stopPreviewPlayback()
        onBeforePlaybackStart?.invoke()
        // 云端 TTS 路径:双 Channel 流水线
        if (mediaConfig.ttsEngine != "system") {
            // 新消息打断旧流(不同 utteranceId 视为新一段流式朗读)
            if (cloudStreamUtteranceId != null && cloudStreamUtteranceId != utteranceId) {
                stopCloudStream()
            }
            // 切到流式朗读前先停掉分片播放(MediaPlayer)
            stopPlayback()
            ensureCloudPipeline(utteranceId)
            sentenceBuffer.append(chunk)
            // 按句切分,送入合成 Channel
            while (true) {
                val match = SENTENCE_END_REGEX.find(sentenceBuffer) ?: break
                val end = match.range.last + 1
                val sentence = sentenceBuffer.substring(0, end)
                sentenceBuffer.delete(0, end)
                val clean = MoodSkinParser.cleanForExport(stripMarkdown(sentence)).trim()
                if (clean.isNotEmpty() && !cloudSynthChannel.isClosedForSend) {
                    cloudSynthChannel.trySend(clean)
                }
            }
            return
        }
        // 系统 TTS 路径
        if (!ready.get()) {
            Logger.w("TtsManager", "TTS not ready yet (stream)")
            return
        }
        // 切到流式朗读前先停掉分片播放(MediaPlayer)
        stopPlayback()
        sentenceBuffer.append(chunk)
        // M-SP2: 句子结尾正则已提升为 companion object 常量 SENTENCE_END_REGEX
        while (true) {
            val match = SENTENCE_END_REGEX.find(sentenceBuffer) ?: break
            val end = match.range.last + 1
            val sentence = sentenceBuffer.substring(0, end)
            sentenceBuffer.delete(0, end)
            val clean = MoodSkinParser.cleanForExport(stripMarkdown(sentence)).trim()
            if (clean.isNotEmpty()) {
                // 首句打断旧请求,后续用 QUEUE_ADD 顺序排队
                val mode = if (currentUtteranceId == null) {
                    TextToSpeech.QUEUE_FLUSH
                } else {
                    TextToSpeech.QUEUE_ADD
                }
                currentUtteranceId = utteranceId
                tts.speak(clean, mode, null, utteranceId)
            }
        }
    }

    /**
     * v1.99(4.3): 确保云端流式管线运行。
     *
     * 双 Channel 串联:
     *  - 合成协程:从 [cloudSynthChannel] 取句子 → [synthesizeToFile] → 文件送入 [cloudPlayChannel]
     *  - 播放协程:从 [cloudPlayChannel] 取文件 → [playWithMediaPlayer] → 删除文件
     *
     * 合成协程跑在前(UNLIMITED 容量 Channel 背压不阻塞),播放协程消费,
     * 自然实现"边合成边播放"流水线。flushStream 关闭 [cloudSynthChannel]
     * 触发合成协程退出 → 关闭 [cloudPlayChannel] → 播放协程退出 → 触发 onStateChange(false)。
     */
    private fun ensureCloudPipeline(utteranceId: String) {
        if (cloudSynthJob?.isActive == true && !cloudSynthChannel.isClosedForSend) {
            // 管线运行中,仅更新 utterance id(追加模式)
            cloudStreamUtteranceId = utteranceId
            return
        }
        // 取消残留的旧协程(可能处于 close 后的收尾阶段)
        cloudSynthJob?.cancel()
        cloudPlayJob?.cancel()
        // 重建 Channel(旧的已 close)
        cloudSynthChannel = Channel(Channel.UNLIMITED)
        cloudPlayChannel = Channel(Channel.UNLIMITED)
        cloudStreamUtteranceId = utteranceId
        currentUtteranceId = utteranceId
        onStateChange?.invoke(utteranceId, true)
        startPositionUpdates()
        val uid = utteranceId
        cloudSynthJob = playbackScope.launch {
            try {
                for (sentence in cloudSynthChannel) {
                    if (!isActive) break
                    val file = File(cacheDir, "tts_stream_${uid}_${System.nanoTime()}.mp3")
                    val outcome = try {
                        synthesizeToFile(sentence, file)
                    } catch (e: Exception) {
                        Logger.w("TtsManager", "cloud stream synth failed: ${e.message}")
                        TtsSynthResult.Failure(e.message ?: "tts_cloud_stream_failed")
                    }
                    if (outcome !is TtsSynthResult.Failure) {
                        cloudPlayChannel.send(file)
                    } else {
                        file.delete()
                        // v1.140: 合成失败(云端 + 单片系统 TTS 兜底均已失败)→
                        // 收集剩余未播放文本,降级到系统 TTS 直播,避免半句后静默中断。
                        // synthesizeToFile 已对单片做过 cloud→system 兜底,这里走 tts.speak()
                        // 直播路径(不经文件 / MediaPlayer),即便文件合成回调卡住仍可能成功。
                        val remaining = collectRemainingStreamText(sentence)
                        if (remaining.isNotEmpty()) {
                            streamFallbackToSystemTts(remaining, uid)
                        }
                        break
                    }
                }
            } finally {
                // 合成协程结束(Channel close 或取消)→ 关闭播放 Channel,触发播放协程收尾
                cloudPlayChannel.close()
            }
        }
        cloudPlayJob = playbackScope.launch {
            for (file in cloudPlayChannel) {
                if (!isActive) break
                try {
                    playWithMediaPlayer(file)
                } catch (e: Exception) {
                    Logger.w("TtsManager", "cloud stream play failed: ${e.message}")
                } finally {
                    file.delete()
                }
            }
            // 全部播完,触发 UI 收起高亮
            // v1.140: 若已切换到系统 TTS 兜底, currentUtteranceId 仍为 uid,
            //         由 UtteranceProgressListener.onDone 负责清理;此处跳过避免提前清状态。
            if (cloudStreamUtteranceId == uid && currentUtteranceId == uid) {
                currentUtteranceId = null
                cloudStreamUtteranceId = null
                onStateChange?.invoke(uid, false)
            }
        }
    }

    /**
     * v1.140: 收集流式朗读中尚未播放的剩余文本。
     *
     * 调用时机:[ensureCloudPipeline] 合成协程某片失败后,需要把:
     *  - 当前失败的句子 [failedSentence]
     *  - 仍在 [cloudSynthChannel] 中排队未合成的句子
     *  - 缓冲区 [sentenceBuffer] 中尚未切句的残余文本
     * 全部收集起来,交给系统 TTS 一次性播报,避免半句中断。
     */
    private fun collectRemainingStreamText(failedSentence: String): String {
        val collected = StringBuilder(failedSentence)
        // 1. 抽干 synth Channel 中排队的句子
        while (true) {
            val next = cloudSynthChannel.tryReceive().getOrNull() ?: break
            collected.append(next)
        }
        // 2. 把缓冲区残余文本也带上(可能含未到句号的尾部)
        if (sentenceBuffer.isNotEmpty()) {
            collected.append(sentenceBuffer)
            sentenceBuffer.clear()
        }
        return collected.toString().trim()
    }

    /**
     * v1.140: 流式合成失败后,降级到系统 TextToSpeech 直播剩余文本。
     *
     * 与 [synthesizeWithSystemTts] 的区别:
     *  - synthesizeWithSystemTts 走 tts.synthesizeToFile → 写 wav → MediaPlayer 播放,
     *    某些 ROM 上合成回调可能卡住导致 30s 超时。
     *  - 本方法直接调 tts.speak(),由系统 TTS 引擎自行播报,绕过文件路径,
     *    在 synthesizeToFile 失败时仍可能成功。
     *
     * 时序处理:
     *  - 若系统 TTS 未就绪,日志告警并放弃(无法降级)。
     *  - 若已就绪,先停掉云端管线与 MediaPlayer,再用 tts.speak 直播。
     *  - UtteranceProgressListener.onDone 会触发 onStateChange(uid, false),无需在此处清理。
     *
     * @param remainingText 剩余待播报的纯文本(已剥离 Markdown)
     * @param utteranceId 跟踪 id,用于 UI 高亮与 onDone 回调
     */
    private fun streamFallbackToSystemTts(remainingText: String, utteranceId: String) {
        if (remainingText.isBlank()) return
        if (!ready.get()) {
            Logger.w("TtsManager", "stream fallback: 系统 TTS 未就绪,放弃降级")
            // 仍清掉云端管线状态,避免悬挂
            stopCloudStream()
            stopPlayback()
            currentUtteranceId = null
            cloudStreamUtteranceId = null
            onStateChange?.invoke(utteranceId, false)
            return
        }
        Logger.i("TtsManager", "stream fallback to system TTS: ${remainingText.length} chars")
        // 1. 停掉云端管线(关闭 Channel + 取消协程)
        stopCloudStream()
        // 2. 停掉 MediaPlayer 播放,避免与系统 TTS 直播重叠
        stopPlayback()
        // 3. 应用语言(系统 TTS 默认中文,fallback 也走中文)
        applyLanguage(Locale.CHINESE)
        // 4. 标记朗读状态(复用 utteranceId,UI 高亮保持不变)
        currentUtteranceId = utteranceId
        cloudStreamUtteranceId = utteranceId
        onStateChange?.invoke(utteranceId, true)
        // 5. 直播剩余文本(QUEUE_FLUSH 打断残留队列)
        val result = tts.speak(remainingText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            Logger.w("TtsManager", "stream fallback tts.speak failed: result=$result")
            currentUtteranceId = null
            cloudStreamUtteranceId = null
            onStateChange?.invoke(utteranceId, false)
            return
        }
        // 6. UI 提示用户已切换系统语音
        MuseToast.show(appContext.getString(R.string.speech_tts_fallback_to_system), 2500)
        // 注: onDone / onError 由 UtteranceProgressListener 触发,
        //     走 handleSynthOrSpeakError 或 speakStream 单句播完路径清理 currentUtteranceId。
    }

    /** v1.99(4.3): 停止云端流式管线(取消协程 + 关闭 Channel)。 */
    private fun stopCloudStream() {
        cloudSynthJob?.cancel()
        cloudPlayJob?.cancel()
        cloudSynthJob = null
        cloudPlayJob = null
        runCatching { cloudSynthChannel.close() }
        runCatching { cloudPlayChannel.close() }
        cloudStreamUtteranceId = null
    }

    /**
     * v0.52: 冲刷流式缓冲区剩余文本(流式朗读结束后调用)。
     *
     * 把缓冲区里未到句号的残余文本交给 TTS 读完。
     */
    fun flushStream() {
        // 云端 TTS:把残余文本送入管线后关闭合成 Channel,触发自然收尾
        if (mediaConfig.ttsEngine != "system") {
            if (sentenceBuffer.isNotEmpty()) {
                val clean = MoodSkinParser.cleanForExport(stripMarkdown(sentenceBuffer.toString())).trim()
                sentenceBuffer.clear()
                if (clean.isNotEmpty()) {
                    if (cloudSynthJob?.isActive != true || cloudSynthChannel.isClosedForSend) {
                        // 管线未启动(仅 flushStream 被调用),临时启动一个
                        val uid = currentUtteranceId ?: "flush"
                        ensureCloudPipeline(uid)
                    }
                    if (!cloudSynthChannel.isClosedForSend) {
                        cloudSynthChannel.trySend(clean)
                    }
                }
            }
            // 关闭合成 Channel,让管线在消费完最后一句后自然结束
            runCatching { cloudSynthChannel.close() }
            return
        }
        // 系统 TTS 路径
        if (sentenceBuffer.isEmpty()) return
        val clean = MoodSkinParser.cleanForExport(stripMarkdown(sentenceBuffer.toString())).trim()
        sentenceBuffer.clear()
        if (clean.isNotEmpty() && ready.get()) {
            val mode = if (currentUtteranceId == null) {
                TextToSpeech.QUEUE_FLUSH
            } else {
                TextToSpeech.QUEUE_ADD
            }
            tts.speak(clean, mode, null, currentUtteranceId ?: "flush")
        }
    }

    /**
     * v1.99(4.7): 朗读 SSML 标记文本。
     *
     * 解析 SSML 标签(<break>、<prosody rate="slow">、<emphasis> 等):
     *  - <break time="Xs"/> → 转为对应标点停顿(≥1s 句号,否则逗号)
     *  - <prosody rate="slow|fast|1.5"> → 应用本次朗读的速率与音高
     *  - <emphasis> → 提升音高(系统 TTS)
     *  - 其他标签(<speak>、<s>、<phoneme> 等)剥离为纯文本
     *
     * 不支持 SSML 的云端引擎降级为纯文本播放。
     *
     * @param ssml SSML 文本
     * @param utteranceId 跟踪 id
     * @param flush true 打断旧请求(默认)
     * @return true 已开始播放;false 文本为空
     */
    fun speakSsml(ssml: String, utteranceId: String, flush: Boolean = true): Boolean {
        val parsed = parseSsml(ssml)
        if (parsed.plainText.isEmpty()) return false
        val config = mediaConfig
        val rate = parsed.rate ?: 1f
        val systemEngine = config.ttsEngine == "system"
        val speech = if (systemEngine) {
            config.copy(ttsSpeechRate = config.ttsSpeechRate * rate, ttsPitch = config.ttsPitch * (parsed.pitch ?: 1f))
        } else {
            config
        }
        return speakConfigured(parsed.plainText, utteranceId, flush, speech, speedMultiplier = if (systemEngine) 1f else rate)
    }

    /**
     * v1.99(4.7): SSML 解析结果。
     *
     * @property plainText 剥离标签后的纯文本(break 已转为标点)
     * @property rate prosody rate 倍率(null 表示未指定)
     * @property pitch prosody pitch 倍率(null 表示未指定)
     */
    private data class SsmlParsed(
        val plainText: String,
        val rate: Float? = null,
        val pitch: Float? = null,
    )

    /**
     * v1.99(4.7): 简易 SSML 解析器。
     *
     * 仅处理常见标签(break / prosody rate|pitch / emphasis),其余标签直接剥离。
     * 不依赖 XML 解析器,正则实现,容错性强(对不规范 SSML 也能降级为纯文本)。
     */
    private fun parseSsml(ssml: String): SsmlParsed {
        var text = ssml
            .replace(Regex("<\\?xml[^>]*\\?>"), "")
            .replace(Regex("</?speak[^>]*>"), "")
        var rate: Float? = null
        var pitch: Float? = null
        // prosody rate="..."
        val prosodyRateRegex = Regex(
            "<prosody[^>]*rate=[\"']([^\"']+)[\"'][^>]*>(.*?)</prosody>",
            RegexOption.DOT_MATCHES_ALL,
        )
        text = prosodyRateRegex.replace(text) { m ->
            rate = parseProsodyValue(m.groupValues[1])
            m.groupValues[2]
        }
        // prosody pitch="..."
        val prosodyPitchRegex = Regex(
            "<prosody[^>]*pitch=[\"']([^\"']+)[\"'][^>]*>(.*?)</prosody>",
            RegexOption.DOT_MATCHES_ALL,
        )
        text = prosodyPitchRegex.replace(text) { m ->
            pitch = parseProsodyValue(m.groupValues[1])
            m.groupValues[2]
        }
        // 剩余 prosody(无 rate/pitch)直接保留内容
        text = text.replace(Regex("<prosody[^>]*>(.*?)</prosody>", RegexOption.DOT_MATCHES_ALL), "$1")
        // emphasis → 保留内容(系统 TTS 通过音高提升体现,这里不重复施加)
        text = text.replace(Regex("<emphasis[^>]*>(.*?)</emphasis>", RegexOption.DOT_MATCHES_ALL), "$1")
        // break → 转为标点停顿(≥1s 用句号,否则逗号;无 time 用逗号)
        text = text.replace(Regex("<break[^>]*/?>")) { m ->
            val timeMatch = Regex("time=[\"']([\\d.]+)\\s*(s|ms)[\"']").find(m.value)
            if (timeMatch != null) {
                val amt = timeMatch.groupValues[1].toFloatOrNull() ?: 0f
                val unit = timeMatch.groupValues[2]
                val secs = if (unit == "ms") amt / 1000f else amt
                if (secs >= 1f) "。" else "，"
            } else {
                "，"
            }
        }
        // 剥离其余未知标签
        text = text.replace(Regex("<[^>]+>"), "")
        // 解码基本 XML 实体
        text = text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
        return SsmlParsed(text.trim(), rate, pitch)
    }

    /** 解析 prosody rate/pitch 值(slow/medium/fast/百分比/小数)。 */
    private fun parseProsodyValue(raw: String): Float? = when {
        raw.equals("slow", true) -> 0.7f
        raw.equals("medium", true) -> 1.0f
        raw.equals("fast", true) -> 1.5f
        raw.equals("low", true) -> 0.8f
        raw.equals("high", true) -> 1.3f
        raw.endsWith("%") -> (raw.dropLast(1).toFloatOrNull() ?: 100f) / 100f
        else -> raw.toFloatOrNull()
    }

    /** 使用单次朗读的音色，避免覆盖全局设置或影响下一条消息。 */
    fun speakWithClonedVoice(text: String, utteranceId: String, voiceId: String, providerId: String = "elevenlabs"): Boolean {
        if (voiceId.isBlank()) return false
        val original = mediaConfig
        val apiKey = original.keyForVoiceCloning(providerId, providerConfigs)
        if (apiKey.isBlank()) return false
        return speakConfigured(text, utteranceId, flush = true, config = original.afterVoiceClone(providerId, voiceId, apiKey))
    }

    /**
     * 10: 用克隆音色把文本合成为语音**文件**（供 send_voice 落盘成语音消息）。
     *
     * 每次合成独立捕获配置，避免音色串到同时进行的播报。系统音色回退单独持有合成锁，
     * 调用此方法的外层不能再持有同一把锁。
     */
    suspend fun synthesizeToWithClonedVoice(
        text: String,
        outputFile: File,
        emotionOverride: String?,
        voiceId: String,
        providerId: String? = null,
    ): TtsSynthResult {
        if (voiceId.isBlank()) return synthesizeTo(text, outputFile, emotionOverride)
        val original = mediaConfig
        val engine = providerId ?: original.ttsEngine
        val apiKey = original.keyForVoiceCloning(engine, providerConfigs)
        if (apiKey.isBlank()) return TtsSynthResult.Failure("tts_clone_account_unavailable")
        val isolated = original.afterVoiceClone(engine, voiceId, apiKey)
        return synthesizeToConfigured(text, outputFile, emotionOverride, isolated)
    }

    internal suspend fun previewClonedVoice(text: String, config: MediaConfig): Boolean = withContext(Dispatchers.Main.immediate) {
        coroutineScope {
            stop()
            onBeforePlaybackStart?.invoke()
            val preview = async(start = CoroutineStart.LAZY) { playClonedVoicePreview(text, config) }
            previewJob = preview
            try {
                preview.await()
            } finally {
                if (previewJob === preview) previewJob = null
            }
        }
    }

    private suspend fun playClonedVoicePreview(text: String, config: MediaConfig): Boolean = resultOf {
        val file = File.createTempFile("voice_preview_", ".wav", cacheDir)
        val focus = VoiceAudioFocus(appContext)
        val owner = currentCoroutineContext()[Job]
        try {
            if (!cloudTtsService.synthesizeToFile(
                    text = text,
                    engine = config.ttsEngine,
                    apiKey = config.ttsApiKey,
                    model = config.ttsModel,
                    voice = config.ttsVoice,
                    endpoint = config.ttsEndpoint,
                    outputFile = file,
                    cloudConfig = buildCloudConfig(config = config),
                ) ||
                file.length() == 0L
            ) {
                return@resultOf false
            }
            currentCoroutineContext().ensureActive()
            if (!focus.acquire { owner?.cancel() }) return@resultOf false
            playWithMediaPlayer(file, sharedPlayback = false)
        } finally {
            focus.release()
            file.delete()
        }
    }.onError { _, error -> Logger.w("TtsManager", "试听克隆音色失败", error) }.getOrNull() == true

    private fun stopPreviewPlayback() {
        previewJob?.cancel()
        previewJob = null
    }

    /** 停止当前朗读(同时停分片播放 + 流式朗读)。 */
    internal fun stopUtterance(utteranceId: String) {
        if (failedSegment?.utteranceId == utteranceId) failedSegment = null
        if (currentUtteranceId == utteranceId) stop()
    }

    fun stop() {
        stopInternal(resetState = true)
    }

    /** v1.4: 内部停止 — resetState=true 时把 playbackState 重置为 Idle(对外停止)。 */
    private fun stopInternal(resetState: Boolean) {
        stopPreviewPlayback()
        // v2.x: 停止即清空排队追加缓冲(不再续播)
        pendingTail.clear()
        currentSegment = null
        failedSegment = null
        playbackReady = null
        userPaused = false
        focusPaused = false
        stopPlayback()
        stopCloudStream()
        // 停流式朗读
        if (currentUtteranceId != null) {
            tts.stop()
            onStateChange?.invoke(null, false)
        }
        currentUtteranceId = null
        sentenceBuffer.clear()
        // 朗读结束/被停止：撤掉前台服务，避免通知栏一直挂着
        ReadAloudPlaybackService.stop(appContext)
        if (resetState) {
            updateState { PlaybackState() }
        }
    }

    /** v1.4: 停止分片播放(取消协程 + 释放 MediaPlayer)。 */
    private fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        positionUpdateJob?.cancel()
        positionUpdateJob = null
        mediaPlayer?.let { mp ->
            runCatching { mp.release() }
        }
        mediaPlayer = null
        preparedReadAloudPlayer = null
    }

    /** 当前是否正在朗读。 */
    fun isSpeaking(): Boolean = currentUtteranceId != null

    /** 当前朗读的 utterance id(用于 UI 高亮正在播放的消息)。 */
    fun currentUtterance(): String? = currentUtteranceId

    /** v1.4: 更新播放状态(线程安全 update)。 */
    private fun updateState(block: (PlaybackState) -> PlaybackState) {
        _playbackState.update(block)
    }

    /**
     * 剥离 Markdown 标记,生成适合朗读的纯文本。
     * - 去掉围栏代码块 ```...```(代码不朗读)
     * - 去掉行内代码 `...` 反引号
     * - 去掉粗体 **...** / 斜体 *...* 标记符
     * - 去掉标题 # 前缀
     * - 去掉列表 - / 1. 前缀
     * - 去掉链接 [text](url) 只保留 text
     * - 去掉引用 > 前缀
     * - 去掉图片 ![]() / 公式 $$...$$
     */

    /** 释放资源(应用退出时调用)。 */
    fun shutdown() {
        stopInternal(resetState = true)
        // H-SP1 修复: 取消 playbackScope 自身(SupervisorJob),而非仅取消其子 Job。
        // 原先只 stopInternal 取消 playbackJob/positionUpdateJob,playbackScope 的 SupervisorJob
        // 仍存活,造成协程 scope 泄漏(其 Dispatchers.Main.immediate 上下文不会被回收)。
        playbackScope.cancel()
        tts.stop()
        tts.shutdown()
        currentUtteranceId = null
        sentenceBuffer.clear() // v0.52: 清空流式缓冲
        ready.set(false)
        // v1.0.4 (P2): 同步暴露给 UI
        _isReady.value = false
    }
}

/**
 * v1.4: 播放状态(暴露给 UI 驱动悬浮控制器)。
 *
 * @property status current lifecycle of the read-aloud request
 * @property currentChunkIndex 当前分片索引(0-based)
 * @property totalChunks 总分片数
 * @property positionMs 当前片内音频位置(ms)
 * @property durationMs 当前片音频时长(ms)
 */
data class PlaybackState(
    val status: PlaybackStatus = PlaybackStatus.Idle,
    val currentChunkIndex: Int = 0,
    val totalChunks: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val utteranceId: String? = null,
    val generation: Long = 0L,
) {
    val isActive: Boolean get() = status == PlaybackStatus.Preparing || status == PlaybackStatus.Playing || status == PlaybackStatus.Paused
    val progress: Float get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/** v1.4: 播放状态枚举。 */
enum class PlaybackStatus { Idle, Preparing, Playing, Paused, Ended, Failed }

internal suspend fun awaitPlaybackReady(signal: kotlinx.coroutines.Deferred<Boolean>?): Boolean =
    kotlinx.coroutines.withTimeoutOrNull(5_000L) { signal?.await() } == true

internal suspend fun playReadingChunks(start: Int, total: Int, play: suspend (Int) -> Boolean): Boolean {
    if (start !in 0 until total) return false
    for (index in start until total) if (!play(index)) return false
    return true
}
