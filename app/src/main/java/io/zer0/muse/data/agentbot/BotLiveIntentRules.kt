package io.zer0.muse.data.agentbot

internal sealed interface BotLiveTaskReference {
    data class Id(val value: String) : BotLiveTaskReference
    data class Title(val value: String) : BotLiveTaskReference
}

internal object BotLiveIntentRules {
    private val task = """(?:(?:this|that|the|current) (?:task|job)|(?:task|job))"""
    private val please = """(?:please\s+)?"""
    private val chineseTask = """(?:这个任务|這個任務|当前任务|當前任務|该任务|該任務|任务|任務)"""
    private val no = """(?:先)?(?:不要|別|别|不用|先不|不必|不许|不許|不准|停止|暂停|暫停)(?:再|继续|繼續)?"""
    private val not = """(?:please )?(?:(?:do not|don't|never) |(?:stop|hold off on|pause) )"""

    val status = rule(
        """(?:请|請)?(?:${chineseTask}(?:的)?)?(?:进度|進度|进展|進展|状态|狀態)(?:呢|怎么样|怎麼樣|如何|到哪了)?|现在(?:怎么样|如何)(?:了)?|現在(?:怎麼樣|如何)(?:了)?|(?:已经|已經)?(?:做到|办到|辦到|进行到|進行到)(?:哪一步|哪里|哪裡|哪了)(?:了|呢)?|(?:看|查)(?:一下|下)?(?:${chineseTask}(?:的)?)?(?:进度|進度|进展|進展|状态|狀態)|${please}(?:(?:show|check|give me) (?:the )?)?(?:task )?(?:status|progress)(?: (?:of|on|for) $task)?|(?:what(?:'s| is) (?:the )?(?:(?:task )?(?:status|progress)|update)|how(?:'s| is) (?:it|$task) going|where are we up to)|進捗(?:は|どうですか|を教えて)?|진행\s*상황(?:은|이 어때)?|(?:quel est l['’])?(?:état|avancement)(?: de la tâche)?|(?:wie ist der )?(?:status|fortschritt)(?: der aufgabe)?|(?:cuál es el )?(?:estado|progreso)(?: de la tarea)?|(?:qual é o )?(?:status|progresso)(?: da tarefa)?|(?:какой )?(?:статус|прогресс)(?: задачи)?""",
    )

    val commands = listOf(
        BotLiveIntentKind.PAUSE to rule(
            """(?:请|請)?(?:等一等|等等|等一下|等下|先等等|稍等(?:一下)?|停一下|暂停(?:一下)?(?:$chineseTask)?|暫停(?:一下)?(?:$chineseTask)?|先停|先停下|先停一下|先暂停|先暫停|先别继续|先別繼續|别继续(?:了)?|別繼續(?:了)?)|${please}(?:pause(?: $task)?|hold on|wait(?: a (?:second|moment))?|stop for now|don't continue|do not continue)|一時停止(?:して|してください)?|잠시\s*멈춰(?: 주세요)?|(?:mets? (?:la tâche )?en )?pause(?: la tâche)?|(?:bitte )?(?:pausieren|warte kurz)|(?:por favor )?(?:pausa(?: la tarea)?|espera|pausar|aguarde)|(?:пауза|подожди)""",
        ),
        BotLiveIntentKind.CANCEL to rule(
            """(?:请|請)?(?:算了|不用了|不要做了|别做了|別做了|停止$chineseTask|取消(?:$chineseTask)?|终止$chineseTask|終止$chineseTask)|${please}(?:cancel(?: (?:it|$task))?|abort (?:it|$task)|never ?mind)|(?:タスクを)?(?:中止|キャンセル)(?:して|してください)?|(?:작업\s*)?취소(?:해 줘|해 주세요)?|annule(?:r|z)?(?: la tâche)?|(?:aufgabe )?abbrechen|cancela(?:r)?(?: la tarea)?|cancelar(?: a tarefa)?|отмени(?:ть)?(?: задачу)?""",
        ),
        BotLiveIntentKind.RESUME to rule(
            """(?:请|請)?(?:继续$chineseTask|繼續$chineseTask|恢复$chineseTask|恢復$chineseTask|继续吧|繼續吧)|${please}(?:resume(?: $task)?|continue $task)|(?:タスクを)?再開(?:して|してください)?|(?:작업\s*)?재개(?:해 줘|해 주세요)?|repren(?:ds|dre|ez) la tâche|(?:aufgabe )?fortsetzen|reanuda(?:r)? la tarea|retomar a tarefa|продолжи(?:ть)? задачу""",
        ),
        BotLiveIntentKind.TAKEOVER to rule(
            """(?:请|請)?(?:我来登录|我來登入|我来接管|我來接管|接手登录|接手登入|人工接管)|(?:i(?:'ll| will) (?:take over|log in)|let me (?:take over|log in)|${please}hand over (?:the )?(?:browser|page))|ログインを引き継ぐ|로그인은 내가 할게|je prends la main|ich übernehme die anmeldung|yo inicio sesión|eu faço o login|я войду сам(?:а)?""",
        ),
        BotLiveIntentKind.RETURN to rule(
            """(?:请|請)?(?:交还助手|交還助手|交回助手|把(?:网页|页面)交还给助手|把(?:網頁|頁面)交還給助手)|${please}(?:return control to (?:the )?(?:bot|assistant)|hand (?:it|control) back to (?:the )?(?:bot|assistant))|操作をアシスタントに返す|어시스턴트에게 제어권 반환|rends? la main à l['’]assistant|steuerung an den assistenten zurückgeben|devuelve el control al asistente|devolver o controle ao assistente|верни управление помощнику""",
        ),
    )

    val noDownload = rule(
        """$no(?:发起|發起)?(?:下载|下載)(?:(?:这份|這份|任何)?(?:文件|报表|報表|数据|資料)|了)?|${not}download(?:ing)?(?: (?:it|anything|(?:this|the) (?:report|file|data)))?(?: (?:yet|for now))?|ダウンロードしないで(?:ください)?|다운로드하지 마(?:세요)?|ne télécharge(?:z)? pas|nicht herunterladen|no descargues|não baixe|не скачивай""",
    )
    val noSubmission = rule(
        """$no(?:提交|发送|發送|外发|外發|上传|上傳|删除|刪除)(?:(?:这份|這份|任何)?(?:表单|表單|文件|邮件|郵件|报表|報表)|了)?|${not}(?:submit(?:ting)?|send(?:ing)?|upload(?:ing)?|delet(?:e|ing)|publish(?:ing)?)(?: (?:it|anything|(?:this|the) (?:form|report|file|email|data)))?(?: (?:yet|for now))?|(?:送信|提出|アップロード|削除)しないで(?:ください)?|(?:제출|전송|업로드|삭제)하지 마(?:세요)?|n['’]envoie pas|nicht absenden|no envíes|não envie|не отправляй""",
    )
    val actionConfirmation = rule(
        """(?:(?:我)?(?:同意|批准|授权|授權|确认|確認)(?:(?:这次|這次|本次)?(?:下载|下載|提交|外发|外發|发送|發送|上传|上傳|删除|刪除))?|(?:现在|現在)?(?:可以|允许|允許)(?:下载|下載|提交|外发|外發|发送|發送|上传|上傳|删除|刪除)(?:了|吧)?|(?:下载|下載|提交|外发|外發|发送|發送|上传|上傳|删除|刪除)(?:了|吧)?|取消(?:下载|下載|提交|外发|外發)(?:的)?限制)|(?:yes )?(?:(?:i )?(?:approve|authorize|confirm)(?: (?:it|the action|(?:the )?(?:download|submission|upload|deletion)))?|(?:please |go ahead and )?(?:download|submit|send|upload|delete|publish)(?: (?:it|now|the (?:report|form|file|email|data)))?)""",
    )
    val independentQuestion = rule(
        """(?:顺便|順便|另外)(?:请|請|帮我|幫我|先)?\s*(?:问|問|解释|解釋|说明|說明|告诉|告訴|讲讲|講講|回答|[什哪为為怎]).+|(?:(?:also|by the way)\s+)?${please}(?:explain|tell me|clarify|define)\b.+|(?:ついでに|참고로|au fait|übrigens|por cierto|aliás|кстати)\s*.+""",
    )
    val questionStart = rule(
        """^(?:(?:also\s+)?(?:what|why|how|where|when|who|is|are|did|does|has|have|can|could|would|should)\b|.*(?:什么|什麼|哪[些个個里裡]|为什么|為什麼|怎么|怎麼|多少|是否|吗$|嗎$|如何)|(?:pourquoi|comment|quel(?:le)?|was|warum|wie|qué|cómo|por qué|qual|como|что|как|почему)\b|.*(?:ですか|ますか|나요|인가요)$)""",
    )
    val planOnly = rule(
        """^(?:(?:请|請)?(?:先|只|先只)(?:给我|給我)?(?:列出?|做|写|寫|拟|擬|制定|看看|看)?(?:个|個|一份)?(?:计划|計畫|計劃|方案|步骤|步驟)|(?:please )?(?:(?:first|only|just) (?:outline|draft|show me|write|give me)(?: a| the)? plan|(?:outline|draft|show me|write) (?:a|the) plan (?:first|only)|plan only)\b|(?:まず|先に).*(?:計画|手順)|(?:먼저|계획만).*(?:계획|단계|세워)|(?:primero|solo).*\bplan\b|(?:primeiro|só|apenas).*\bplano\b|(?:сначала|только).*\bплан\b)""",
    )
    val deferExecution = rule(
        """(?:[先暂暫]?别|[先暂暫]?別|[先暂暫]?不要|先不|暂不|暫不|不必|不用)(?:开始|開始|执行|執行|动手|動手|启动|啟動|做|查|研究|跑).*$|(?:do not|don't|hold off on|no need to) (?:start|execute|run|begin|research|do\b).*$""",
    )
    val researchInquiry = rule(
        """^(?:(?:请问|請問|你觉得|你覺得)?(?:该|該|要|应该|應該)?(?:怎么|怎麼|如何|怎样|怎樣).*(?:研究|调研|調研|调查|調查)|(?:what is the best way|how (?:should|do|can|would) (?:i|we|you))\b.*\b(?:research|investigate)\b)""",
    )
    val researchRequest = rule(
        """(?:请|請)?(?:帮我|幫我|替我)\s*(?:研究|调研|調研|调查|調查)(?:一下)?\s*.+|(?:please )?(?:help me )?(?:research|investigate) .+""",
    )
    val researchReport = rule(
        """(?:整理|写|寫|制作|製作|生成|汇总|彙總).*(?:报告|報告)|(?:write|create|prepare|compile|produce|organize|summarize)\b.*\breport\b""",
    )
    val workspaceDelivery = rule(
        """(?:保[存留]|存放|放(?:到|进|進)|写入|寫入).*(?:工作区|工作區)|(?:save|store|write|put)\b.*\bworkspace\b""",
    )
    private val researchTopic =
        """(?:离线能力|離線能力|离线功能|離線功能|定价|定價|价格|價格|费用|費用|收费|收費|开源协议|開源協議|支持的模型)"""
    private val researchAmendment = rule(
        """(?:也|再|另外也)(?:帮我|幫我)?(?:比(?:较|較|对|對)?|对比|對比|查|核对|核對|加上|补上|補上)(?:一下)?\s*$researchTopic|(?:改成|改为|改為)只(?:比(?:较|較|对|對)?|对比|對比|查|研究)\s*$researchTopic|(?:also (?:compare|check|include)|(?:switch to|compare) only) (?:offline (?:capabilities|features|support)|pricing|cost|licen[cs]es?|supported models)""",
    )

    fun researchAmendment(text: String): BotLiveScopeChange? =
        text.takeIf(researchAmendment::matches)?.let { BotLiveScopeChange(BotLiveScopeField.RESEARCH, it) }

    val newTask = rule(
        listOf(
            """(?:请|請)?(?:再|另外|另|新)?(?:帮我|幫我|替我|给我|給我)\s*(?:登录|登入|查找|查一下|查询|查詢|搜索|搜尋|找|整理|汇总|彙總|对比|對比|比较|比較|起草|编辑|編輯|分析|收集|生成|下载|下載|安排).+""",
            """(?:新建|另建|另开|另開|开始|開始)(?:一项|一項|一个|一個|独立|獨立)?(?:新)?$chineseTask\s*[:：]?\s*.+""",
            """(?:整理|汇总|彙總|对比|對比|起草|分析|收集|查找)(?:另一份|另一个|另一個|两份|兩份|这些|這些|这份|這份).+""",
            """${please}(?:also |separately )?(?:help me )?(?:find|look up|organize|summarize|compare|draft|analy[sz]e|collect|retrieve|download) .+""",
            """${please}(?:start|create) (?:a )?(?:new|separate|another) task\s*[:：]?\s*.+""",
            """(?:別の|もう一つの)(?:ファイル|文書|レポート)を.+""",
            """(?:다른|새)\s*(?:파일|문서|작업).+""",
            """(?:trouve|résume|analysiere|vergleiche|suche|busca|compara|procure|найди|сравни)\s+.+""",
        ).joinToString("|"),
    )
    val unspecifiedAmendment = rule(
        """(?:请|請)?(?:改那个|改那個|改这个|改這個|改一下|修改|更正|重新筛选|重新篩選|重新筛一下|(?:改成|改为|改為|改用|换成|換成|更正为|更正為|修改为|修改為).+|(?:时间|時間|日期|期间|期間)(?:改成|改为|改為|设为|設為).+)|${please}(?:amend(?: $task)?|change (?:it|that|$task)|change .+ to .+|(?:switch to|use) .+ instead|update $task(?: .+)?|correct (?:it|$task))|(?:修正して|변경해 줘|modifie ça|ändere das|cambia eso|mude isso|измени это)""",
    )

    private val typedId = Regex("""(?:^|\s)#([\p{L}\p{N}][\p{L}\p{N}_.:-]*)(?=$|\s)""")
    private val namedTarget = rule(
        """^(.+?(?:任务|任務|(?<!\p{L})(?:task|job)))\s*(?:"([^"]+)"|「([^」]+)」|『([^』]+)』|“([^”]+)”|«([^»]+)»)$""",
    )
    private val regionName =
        """(?:华东|華東|华南|華南|华北|華北|华中|華中|西南|西北|东北|東北|全国|全國|east china|south china|north china|central china|southwest china|northwest china|northeast china|nationwide)"""
    private val fieldRules = listOf(
        BotLiveScopeField.REGION to rule(
            """(?:只(?:要|查|看|用)|改(?:查|成|用)|(?:把)?(?:区域|區域|地区|地區|范围|範圍)(?:改成|改为|改為|设为|設為|用|[:：]))\s*($regionName)(?:的(?:数据|資料|报表|報表))?|(?:only (?:use |check |show )?|(?:use|switch to|limit (?:it )?to) |(?:change|set) (?:the )?region to )($regionName)(?: only| data| reports?)?""",
        ),
        BotLiveScopeField.REGION to amendmentField("区域|區域|地区|地區", "region"),
        BotLiveScopeField.PERIOD to rule(
            """(?:只(?:要|查|看|用)|(?:改|换|換)?用|改(?:查|成)|(?:时间|時間|日期|月份|期间|期間)(?:改成|改为|改為|设为|設為|[:：]))\s*(${BotLivePeriods.periodPattern})(?:的)?(?:数据|資料|报表|報表)?|(?:only (?:use |check |show )?|(?:use|switch to|limit (?:it )?to) |(?:change|set) (?:the )?(?:date range|period|month|week) to )(${BotLivePeriods.periodPattern})(?:'s)?(?: data| reports?)?(?: instead)?""",
        ),
        BotLiveScopeField.RECIPIENT to amendmentField("收件人|收件方|接收方", "recipient|addressee"),
        BotLiveScopeField.FILE to amendmentField("文件|档案|檔案|附件", "file|attachment"),
        BotLiveScopeField.AMOUNT to amendmentField("金额|金額|总额|總額", "amount|total"),
        BotLiveScopeField.DELIVERY to rule("""(只看汇总|只看彙總|只看摘要|summary only|show only (?:the )?summary)"""),
    )
    private val recognizedTargetNouns = rule("""(?:任务|任務|(?<!\p{L})(?:task|job))$""")

    fun reference(clause: BotLiveClause): Pair<String, BotLiveTaskReference?> {
        if (clause.containsProtectedText) {
            val named = namedTarget.matchEntire(normalizeBotLiveText(clause.original.trimEnd('?', '？')))
            if (named != null && recognizedTargetNouns.containsMatchIn(clause.text)) {
                val title = named.groupValues.drop(2).firstOrNull { it.isNotBlank() }
                if (title != null) return clause.text to BotLiveTaskReference.Title(title.trim())
            }
            // A hidden object can change an otherwise valid verb, as in cancel “pause”.
            return "" to null
        }

        val id = typedId.find(clause.text) ?: return clause.text to null
        if (id.range.first != 0 && id.range.last != clause.text.lastIndex) return clause.text to null
        val body = clause.text.removeRange(id.range).trim()
        return body to BotLiveTaskReference.Id(id.groupValues[1])
    }

    fun scope(text: String): BotLiveScopeChange? {
        for ((field, rule) in fieldRules) {
            val match = rule.matchEntire(text) ?: continue
            val value = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: continue
            if (field == BotLiveScopeField.PERIOD && BotLivePeriods.recognize(value) == null) return null
            return BotLiveScopeChange(field, value.trim())
        }
        return null
    }

    private fun amendmentField(chinese: String, english: String): Regex = rule(
        """(?:把)?(?:$chinese)(?:改成|改为|改為|换成|換成|更正为|更正為)\s*(.{1,160})|(?:change|set|correct|update) (?:the )?(?:$english) to (.{1,160})""",
    )

    private fun rule(pattern: String): Regex = Regex(pattern, RegexOption.IGNORE_CASE)
}
