package io.zer0.muse.data.settings

import io.zer0.muse.R

/** Locale-independent query vocabulary. These phrases are never used as visible labels. */
internal object SettingsSearchTerms {
    val providerNames = listOf("模型", "model", "models", "moxing")
    val taskRoutingNames = listOf("模型", "任务用模", "默认与辅助模型", "task routing")
    val memoryConfigNames = listOf("记忆", "记忆设置")
    val memoryNames = listOf("记忆空间")
    val agentNames = listOf("助手专聊设置", "助手设置", "助手专聊与协作")
    val toolApprovalNames = listOf("工具权限", "工具审批", "工具批准模式", "全局工具审批")
    val notificationListenerNames = listOf("读取通知", "通知监听")
    val permissionWizardNames = listOf("权限配置向导")
    val proactiveNames = listOf("主动提醒")
    val botExecutionDetailsNames = listOf("显示 BOT 执行详情", "显示执行详情")
    val piiGuardNames = listOf("个人信息保护", "PII", "普通聊天文本脱敏", "Personal information protection")
    val proxyNames = listOf("网络代理", "代理", "proxy", "daili")
    val keepAliveNames = listOf("后台运行", "常驻后台")
    val runtimeNames = listOf("本机运行环境", "运行环境与本地模型")
    val skillsNames = listOf("技能", "skills")
    val dataImportNames = listOf("第三方导入", "从其他应用导入", "数据导入")
    val backupNames = listOf("备份", "数据与备份", "完整备份", "备份与恢复", "backup")
    val diagnosticsNames = listOf("开发者", "诊断与实验", "高级设置", "developer")
    val experimentsNames = listOf("实验性", "实验功能", "experiments")
    val mcpNames = listOf("MCP", "已连接的服务器", "MCP 服务器")
    val providerPluginsNames = listOf("插件", "插件管理", "应用插件")
    val ttsNames = listOf("语音播报", "TTS")
    val notification = "通知"
    val pluginAliases = listOf(
        "外部插件", "muse-plugin", "导入插件", "启用扩展", "停用扩展", "已安装扩展",
        "installed extensions", "plugin", "daoruchajian", "cjgl",
    )
    val speechAliases = listOf("朗读", "文字转语音", "TextToSpeech", "langdu", "wenzi", "ld")
    // Former visible group names stay searchable after a language change.
    val groupAliases: Map<Int, List<String>> = mapOf(
        R.string.settings_directory_app to listOf(
            "应用", "App", "アプリ", "앱",
            "Приложение", "Aplicación", "Aplicativo",
        ),
        R.string.settings_directory_agent to listOf(
            "助手与对话", "Assistants and conversations", "アシスタントと会話", "어시스턴트 및 대화",
            "Ассистенты и беседы", "Asistentes y conversaciones", "Assistentes e conversas",
        ),
        R.string.settings_directory_models to listOf(
            "模型与语音", "Models and voice", "モデルと音声", "모델 및 음성",
            "Модели и голос", "Modelos y voz", "Modelos e voz",
        ),
        R.string.settings_directory_integrations to listOf(
            "连接与工作", "Connections and work", "接続と作業", "연결 및 작업",
            "Подключения и работа", "Conexiones y trabajo", "Conexões e trabalho",
        ),
        R.string.settings_nav_tools_automation to listOf(
            "连接与工作", "Connections and work", "接続と作業", "연결 및 작업",
            "Подключения и работа", "Conexiones y trabajo", "Conexões e trabalho",
        ),
        R.string.settings_directory_data to listOf(
            "数据", "Data", "データ", "데이터",
            "Данные", "Datos", "Dados", "我",
            "Me", "自分", "내 정보", "Профиль",
            "Mi perfil", "Meu perfil", "数据与备份", "Data and backup",
        ),
        R.string.settings_directory_support to listOf(
            "关于与帮助", "About and help", "アプリ情報とヘルプ", "앱 정보 및 도움말",
            "О приложении и справка", "Información y ayuda", "Sobre e ajuda",
        ),
        R.string.settings_paper_media to listOf(
            "语音与媒体", "Voice and media", "音声とメディア", "음성 및 미디어",
            "Голос и медиа", "Voz y multimedia", "Voz e mídia",
        ),
        R.string.settings_paper_automation to listOf(
            "自动化", "Automation", "自動化", "자동화",
            "Автоматизация", "Automatización", "Automação",
        ),
        R.string.settings_directory_manage_data to listOf(
            "管理本机数据", "Manage local data", "端末内のデータを管理", "기기 데이터 관리",
            "Управление данными на устройстве", "Gestionar datos locales", "Gerenciar dados locais",
        ),
        R.string.settings_nav_browser_proxy to listOf(
            "网络与服务", "Network and services", "ネットワークとサービス", "네트워크 및 서비스",
            "Сеть и сервисы", "Red y servicios", "Rede e serviços",
        ),
        R.string.settings_nav_connections to listOf(
            "网络与服务", "Network and services", "ネットワークとサービス", "네트워크 및 서비스",
            "Сеть и сервисы", "Red y servicios", "Rede e serviços",
        ),
        R.string.settings_directory_runtime to listOf(
            "本机运行环境", "On-device runtime", "端末内の実行環境", "기기 내 실행 환경",
            "Локальная среда запуска", "Entorno de ejecución local", "Ambiente de execução local",
        ),
        R.string.settings_directory_diagnostics to listOf(
            "诊断与实验", "Diagnostics and experiments", "診断と試験機能", "진단 및 실험실",
            "Диагностика и эксперименты", "Diagnóstico y experimentos", "Diagnóstico e experimentos",
        ),
    )
    val relatedImport = listOf("恢复数据")
    val relatedExperiments = experimentsNames
    val textSize = listOf("字号与字体", "字体大小")
    val colorMode = listOf("深色模式", "夜间模式", "shensemoshi", "dark mode", "night mode")
    val wallpaper = listOf("聊天壁纸", "聊天背景", "壁纸", "chat wallpaper", "chat background", "liaotianbizhi")
}
