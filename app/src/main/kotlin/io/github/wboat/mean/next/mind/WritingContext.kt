package io.github.wboat.mean.next.mind

internal data class Cue(
    val intent: String,
    val reason: String,
    val mood: String,
    val prompt: String,
    val confident: Boolean,
)

internal enum class Scene(val reason: String) {
    QUESTION("写完了一个独立的问题"),
    THOUGHT("有一处还想推敲的想法"),
    STORY("叙事在一个动作后停下"),
    FEELING("这句话像是在说自己的感受"),
}

internal enum class Response(val intent: String, val prompt: String) {
    ASK("一起想想", "换我问你？"),
    LISTEN("倾听", "听你说说？"),
    CONTINUE("续写", "接一句？"),
}

/** Used transiently. The feedback log only needs the scene, never the words or the mood. */
internal data class WritingContext(val scene: Scene, val mood: String) {
    fun cue(description: String, preference: Response?, learned: Boolean): Cue? {
        val instructions = description.filterNot(Char::isWhitespace)
        if (silence.containsMatchIn(instructions)) return null
        val default = when (scene) {
            Scene.QUESTION, Scene.THOUGHT -> Response.ASK
            Scene.FEELING -> Response.LISTEN
            Scene.STORY -> Response.CONTINUE
        }
        val explicit = when {
            onlyListen.containsMatchIn(instructions) -> Response.LISTEN
            onlyAsk.containsMatchIn(instructions) -> Response.ASK
            onlyContinue.containsMatchIn(instructions) -> Response.CONTINUE
            else -> null
        }
        // Never turn a disclosure into unsolicited prose on the strength of a writing preference.
        val response = explicit ?: when {
            scene == Scene.FEELING || preference == Response.CONTINUE && scene != Scene.STORY -> default
            else -> preference ?: default
        }
        if (response == Response.CONTINUE && scene != Scene.STORY) return null
        if (response == Response.ASK && noAsk.containsMatchIn(instructions) ||
            response == Response.CONTINUE && noContinue.containsMatchIn(instructions) ||
            response == Response.LISTEN && noListen.containsMatchIn(instructions)
        ) return null
        val reason = when {
            explicit != null -> "${scene.reason}，按你的设置提示"
            learned -> "${scene.reason}，参考了同类停笔的反馈"
            else -> scene.reason
        }
        return Cue(response.intent, reason, mood, response.prompt,
            confident = response == default && (scene == Scene.QUESTION || learned && scene == Scene.STORY))
    }
}

private val silence = Regex("别打扰|不要打扰|不要主动|不主动|仅手动|只在.{0,6}(叫你|唤醒|唤出|召唤)|保持安静|不要回应")
private val onlyListen = Regex("只(?:需|要|想让你)?(?:安静地?|静静地?)?(?:听|倾听|陪伴)")
private val onlyAsk = Regex("只(?:需|要|想让你)?(?:问|提问|反问|追问)")
private val onlyContinue = Regex("只(?:需|要|想让你)?(?:续写|接一句)")
private val noAsk = Regex("(?:别|不|不要|禁止)(?:再|主动)?(?:问|提问|反问|追问)")
private val noContinue = Regex("(?:别|不|不要|禁止)(?:再|主动)?(?:续写|接写|接一句|代写)")
private val noListen = Regex("(?:别|不|不要|禁止)(?:再|主动)?(?:倾听|陪伴)")

private val markup = Regex(
    "^[>＞#|*+~—-]|[“”‘’「」『』〝〞\"`@＠{}<>]|(^|\\s)'|'(\\s|$)|://|www\\.|\\]\\(|《[^》]*$|" +
        "(?:^|\\s)(?:val|var|fun|def|class|return|import|const|let|function)\\s|=>|==|[a-zA-Z_]\\w*\\(|^\\d+[.、)]\\s*",
    RegexOption.IGNORE_CASE,
)
private val dialogue = Regex(
    "(?:问|说|喊|笑道|叹道|答|叫|写|回复|回答|对白|台词|原文|引用|转述|摘录|旁白|对话)[道着了声]?\\s*[:：,，]|" +
        "^(?:[^，。！？?！:：]{1,12}[:：]|(?:他|她|他们|她们)(?:又|曾|轻声|低声|忽然|笑着)?(?:问|说|喊|回答))",
)
private val execution = Regex(
    "提醒|定时|闹钟|倒计时|通知|发.{0,6}(?:消息|短信|邮件|微信)|发送|发给|打电话|拨号|联系|转账|转钱|付钱|付款|支付|下单|订票|买票|" +
        "删除|删掉|清空|移除文件|卸载|安装|下载|上传|运行命令|执行|打开|关闭|系统设置|设置.{0,6}(?:音量|亮度|密码)|创建任务|添加日程|" +
        "(?:请|帮我|替我|给我|麻烦你).{0,12}(?:发|删|订|买|联系|设置|安排|改成|查一下|查找|搜索)|" +
        "\\b(?:send|remind|delete|schedule|pay|call|execute|download|install|transfer|purchase|run)\\b",
    RegexOption.IGNORE_CASE,
)
private val record = Regex("^(?:记录|日志|日记|会议纪要|待办|备忘|清单|TODO|\\d{1,4}[-/.年月:]\\d{1,2})", RegexOption.IGNORE_CASE)
private val rhetorical = Regex("难道|岂(?:不|能|会|有)|何必|何尝|何苦|谁(?:会|不|能不|还|又)|不就是|不是吗|有什么(?:用|意义)|又能怎样|怎么可能|还用问|怎能|哪有|何须")
private val narrative = Regex("(?:他|她|少年|女孩|老人|孩子|男孩|小猫|小狗|母亲|父亲).{0,12}(?:把|将|推开|走|转身|回头|望|看|伸手|放下|放回|拿起|停下|站|坐|抬起|抬头|低头|笑|离开|跑|握|掏|拉开|合上|敲|听见|发现|没有回头)")
private val thought = Regex("我(?:还在|在|一直在)想|我想知道|我不(?:知道|确定|明白|理解)|想不通|想不明白|让我困惑|我(?:有些|有点)?犹豫|写不下去|卡住了|接下来该怎么")
private val question = Regex("为什么|怎么办|怎么|如何|什么|哪[里儿种个一]|多少|多久|几时|谁|能否|是否|会不会|是不是|[吗呢嘛]|\\b(?:why|what|how|where|when|who|can|could|would|should|is|are|do|does)\\b", RegexOption.IGNORE_CASE)
private val personal = Regex("我|^今天|^真的|^好|^太|^有点|^感觉|^最近|^突然|^终于|^心里")
private val feelings = listOf(
    Regex("难过|伤心|孤独|失落|想哭|委屈|沮丧|心痛|寂寞|好想念|撑不住|很丧|无助|不开心|好烦|好痛苦") to "低落",
    Regex("焦虑|紧张|担心|害怕|不安|忐忑|慌张|心慌|压力好大") to "不安",
    Regex("好累|太累|很累|累了|疲惫|精疲力尽|睡不着") to "疲惫",
    Regex("开心|高兴|好快乐|兴奋|激动|好幸福|松了口气") to "欣喜",
)
private val speechEnd = Regex("(?:说|问|回答|喊|低语|开口|说道|问道|写道|答道|笑道|补充道)[：:]?$")
private val titleEnd = Regex("(?:这本书|那本书|一本书|这篇文章|书名|篇名|读完了?|正在读|正在看|这部电影|小说)[：:]?$")

private fun eligible(text: String): Boolean = text.isNotBlank() &&
    !markup.containsMatchIn(text) && !execution.containsMatchIn(text) && !record.containsMatchIn(text)

internal fun suggestSymbols(line: String): List<String> {
    val text = line.takeLast(400).trim()
    if (!eligible(text)) return emptyList()
    return when {
        titleEnd.containsMatchIn(text) -> listOf("《》")
        speechEnd.containsMatchIn(text) -> listOf("“”")
        else -> emptyList()
    }
}

private fun completeSentence(line: String): String? {
    val text = line.takeLast(400).trim()
    if (!eligible(text) || dialogue.containsMatchIn(text) || text.last() !in "。！？?!." ||
        text.endsWith("..") || text.any { it in "\n\r" }
    ) return null
    val body = text.dropLast(1)
    val sentence = body.substring(body.indexOfLast { it in "。！？?!." } + 1).trim()
    if (sentence.count(Char::isLetter) < 2 || rhetorical.containsMatchIn(sentence) ||
        sentence.last() in "，、；：,:;…—" || sentence.endsWith("因为") || sentence.endsWith("但是")
    ) return null
    return sentence
}

internal enum class Rhythm(val label: String) {
    SHORT("偏爱短句"), LONG("常用长句"), PAUSES("常用逗号分隔短语"), MEDIUM("句子长度适中"),
}

internal fun rhythmFor(line: String): Rhythm? {
    val sentence = completeSentence(line) ?: return null
    return when {
        sentence.count { it in "，,、；;" } >= 2 -> Rhythm.PAUSES
        sentence.length <= 14 -> Rhythm.SHORT
        sentence.length >= 32 -> Rhythm.LONG
        else -> Rhythm.MEDIUM
    }
}

internal fun contextFor(line: String): WritingContext? {
    val sentence = completeSentence(line) ?: return null
    val questionMark = line.trimEnd().last() in "？?"
    if (personal.containsMatchIn(sentence)) {
        val mood = feelings.firstOrNull { it.first.containsMatchIn(sentence) }?.second
        if (mood != null) return WritingContext(Scene.FEELING, mood)
    }
    return when {
        questionMark && (question.containsMatchIn(sentence) || thought.containsMatchIn(sentence)) ->
            WritingContext(Scene.QUESTION, if (thought.containsMatchIn(sentence)) "犹豫" else "好奇")
        questionMark -> null
        thought.containsMatchIn(sentence) -> WritingContext(Scene.THOUGHT, "犹豫")
        narrative.containsMatchIn(sentence) -> WritingContext(Scene.STORY, "平静")
        else -> null
    }
}
