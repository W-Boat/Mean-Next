package io.github.wboat.mean.next.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.wboat.mean.next.ai.WriterClient
import io.github.wboat.mean.next.ai.WriterFailure
import io.github.wboat.mean.next.ai.validEndpoint
import io.github.wboat.mean.next.store.*
import io.github.wboat.mean.next.text.Manuscript
import io.github.wboat.mean.next.text.Patch
import io.github.wboat.mean.next.text.Target as Passage
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.UUID

internal enum class Route { PAPER, LIBRARY, SETTINGS, CONNECTION }
internal enum class SaveState { BLANK, EDITED, WRITING, SAVED, FAILED }

/** Only the current text selection goes into this session. No document or previous turn is attached. */
internal class Question(val target: Passage, val rewrite: Boolean) {
    var input by mutableStateOf("")
    var answer by mutableStateOf("")
    var error by mutableStateOf("")
    var running by mutableStateOf(false)
    var complete by mutableStateOf(false)
    var stale by mutableStateOf(false)
    var worker: Job? = null
    fun stop() {
        worker?.cancel()
        worker = null
        if (running) error = "已停止。可以修改要求再试。"
        running = false
    }
}

// Serialize all notebook IO, even between activities. Once accepted, a write survives onCleared.
private object Writes {
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    init { scope.launch { for (op in queue) op() } }
    fun <T> submit(block: () -> T): Deferred<T> {
        val result = CompletableDeferred<T>()
        check(queue.trySend {
            try { result.complete(block()) } catch (e: Exception) { result.completeExceptionally(e) }
        }.isSuccess)
        return result
    }
}

internal class Studio @JvmOverloads constructor(app: Application, private val notebook: Notebook = Notebook(app)) : AndroidViewModel(app) {
    private val client by lazy { WriterClient() }
    var route by mutableStateOf(Route.PAPER)
        private set
    var prefs by mutableStateOf(Preferences())
        private set
    var book by mutableStateOf<Manuscript?>(null)
        private set
    var heads by mutableStateOf<List<Head>>(emptyList())
        private set
    var saving by mutableStateOf(SaveState.BLANK)
        private set
    var blocked by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var canUndo by mutableStateOf(false)
        private set
    var hasSelection by mutableStateOf(false)
        private set
    var question by mutableStateOf<Question?>(null)
        private set
    var expanded by mutableStateOf(false)
        private set
    private var changedAt = 0L
    private var savedRevision = -1L
    private var savedPosition: Pair<Int, Int>? = null
    private var linked = false
    private var rememberLast = true
    private var composing = false
    private var timer: Job? = null
    private var firstEditAt: Long? = null
    private var writeId = 0L
    private var export: String? = null
    var damaged by mutableIntStateOf(0)
        private set

    init { restore() }

    private fun work(failure: String, action: suspend () -> Unit) {
        if (blocked) return
        blocked = true
        message = ""
        viewModelScope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = failure }
            finally {
                blocked = false
                if (saving == SaveState.EDITED && timer == null) schedule()
            }
        }
    }

    fun restore() = work("无法读取本机文稿或设置。原文件已保留，请重试。") {
        val (options, recent, draft) = Writes.submit {
            val settings = runCatching { notebook.preferences() }
            val latest = runCatching { notebook.lastId() }
            val attempt = runCatching { latest.getOrNull()?.let(notebook::load) }
            Triple(settings, latest, attempt)
        }.await()
        prefs = options.getOrNull() ?: Preferences(offline = true)
        rememberLast = recent.isSuccess
        install(draft.getOrNull())
        message = listOfNotNull(
            if (options.isFailure) "设置不可读，已进入离线模式。" else null,
            if (recent.isFailure) "最近记录不可读，本次无法自动续写。" else null,
            if (draft.isFailure) "上次的文稿打不开，原文件已保留。可从文稿列表打开其他稿件。" else null,
        ).joinToString("")
    }

    private fun install(draft: Draft?) {
        timer?.cancel()
        firstEditAt = null
        writeId++
        dismissQuestion()
        book = if (draft == null) Manuscript(UUID.randomUUID().toString(), "", 0, 0)
            else Manuscript(draft.id, draft.text, draft.start, draft.end)
        composing = false
        savedRevision = 0
        changedAt = draft?.updated ?: 0L
        linked = draft != null
        savedPosition = draft?.let { it.start to it.end }
        saving = if (linked) SaveState.SAVED else SaveState.BLANK
        canUndo = false
        hasSelection = book!!.start != book!!.end
        route = Route.PAPER
    }

    fun select(a: Int, b: Int) {
        val m = book ?: return
        m.select(a, b)
        hasSelection = m.start != m.end
    }

    fun composition(active: Boolean) {
        composing = active
        book?.composition(active)
        if (!active && saving == SaveState.EDITED) schedule()
    }

    fun edit(at: Int, removed: Int, inserted: String) {
        val m = book ?: return
        val before = m.revision
        m.change(at, removed, inserted)
        if (before != m.revision) dirty(m)
    }

    private fun dirty(m: Manuscript) {
        canUndo = m.canUndo
        hasSelection = m.start != m.end
        changedAt = System.currentTimeMillis()
        saving = SaveState.EDITED
        question?.let {
            it.stale = true
            it.stop()
            expanded = false
        }
        schedule()
    }

    private fun schedule() {
        timer?.cancel()
        val now = SystemClock.uptimeMillis()
        val first = firstEditAt ?: now.also { firstEditAt = it }
        if (composing || book?.hasCompleteUtf16 != true) return
        timer = viewModelScope.launch {
            delay((first + 2500L - now).coerceIn(0L, 550L))
            timer = null
            flush()
        }
    }

    fun flush() {
        if (blocked || composing || saving == SaveState.WRITING) return
        enqueue()
    }

    // A background snapshot preserves the visible preedit without forcing the IME to commit it.
    fun background() {
        if (saving == SaveState.EDITED || saving == SaveState.FAILED) enqueue() else flush()
    }

    private fun enqueue(): Deferred<Boolean>? {
        val m = book ?: return null
        if (!m.hasCompleteUtf16) {
            saving = SaveState.FAILED
            return CompletableDeferred(false)
        }
        timer?.cancel()
        timer = null
        firstEditAt = null
        val revision = m.revision
        val position = m.start to m.end
        if (revision == savedRevision && (!linked || position == savedPosition) && saving != SaveState.WRITING) return null
        val draft = Draft(m.id, m.snapshot(), m.start, m.end, changedAt)
        val updateLast = !linked && rememberLast
        val ticket = ++writeId
        saving = SaveState.WRITING
        val io = Writes.submit {
            notebook.save(draft)
            if (updateLast) notebook.setLastId(draft.id)
        }
        return viewModelScope.async {
            try {
                io.await()
                if (ticket == writeId) {
                    linked = true
                    savedRevision = revision
                    savedPosition = position
                    saving = if (m.revision == revision) SaveState.SAVED else SaveState.EDITED
                }
                ticket == writeId && m.revision == revision
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (ticket == writeId) saving = SaveState.FAILED
                false
            }
        }
    }

    fun library() {
        if (composing) { message = "请先完成当前输入。"; return }
        work("文稿列表暂时无法读取，请稍后重试。") {
            val original = book ?: return@work
            val revision = original.revision
            if (enqueue()?.await() == false) return@work
            val (items, broken) = Writes.submit { notebook.index() }.await()
            if (original.revision != revision || composing) return@work
            heads = items
            damaged = broken
            expanded = false
            question?.stop()
            route = Route.LIBRARY
        }
    }

    fun open(id: String?) {
        if (route != Route.LIBRARY) return
        if (id == book?.id) { back(); return }
        work("打开失败，当前文稿已保留。") {
            val draft = id?.let { key -> Writes.submit {
                notebook.load(key).also { if (rememberLast) notebook.setLastId(key) }
            }.await() }
            install(draft)
        }
    }

    fun settings(connection: Boolean) {
        if (blocked) return
        flush()
        question?.stop()
        route = if (connection) Route.CONNECTION else Route.SETTINGS
        message = ""
    }

    fun savePrefs(value: Preferences) = work("设置未保存，请检查本机存储后重试。") {
        Writes.submit { notebook.setPreferences(value) }.await()
        prefs = value
        returnFromSettings()
    }

    private fun returnFromSettings() {
        route = if (route == Route.CONNECTION) Route.PAPER else Route.LIBRARY
    }

    fun back() {
        if (blocked) return
        message = ""
        when (route) {
            Route.PAPER -> expanded = false
            Route.LIBRARY -> route = Route.PAPER
            else -> returnFromSettings()
        }
    }

    fun undo(): Patch? {
        if (composing || blocked) return null
        val m = book ?: return null
        return m.undo()?.also { dirty(m); message = "" }
    }

    fun ask(rewrite: Boolean) {
        val m = book ?: return
        if (blocked || composing) { message = "请先完成当前输入。"; return }
        if (!m.hasCompleteUtf16) { message = "请先完成当前输入。"; return }
        if (kotlin.math.abs(m.end - m.start) > 16384) { message = "选文过长，请缩短至 16,384 字符以内。"; return }
        val target = m.target()
        if (rewrite && target.text.isBlank()) { message = "先选中要改写的句子。"; return }
        dismissQuestion()
        question = Question(target, rewrite)
        expanded = true
        message = ""
    }

    fun reopen() { if (question != null) expanded = true }
    fun dismissQuestion() {
        question?.stop()
        question = null
        expanded = false
    }

    fun send(q: Question) {
        val p = prefs
        if (blocked || q !== question || q.stale || q.running || q.complete || !expanded || route != Route.PAPER || !p.connected) return
        val instruction = q.input.trim().ifEmpty { if (q.rewrite) "保留原意，改写得更自然。" else return }
        q.running = true
        q.complete = false
        q.error = ""
        q.answer = ""
        val task = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val collected = StringBuilder()
            var last = 0L
            try {
                client.stream(p.endpoint, p.model, p.apiKey, q.target.text, instruction, q.rewrite).collect { delta ->
                    ensureActive()
                    collected.append(delta)
                    val now = SystemClock.uptimeMillis()
                    if (last == 0L || now - last >= 32L) {
                        q.answer = collected.toString()
                        last = now
                    }
                }
                ensureActive()
                q.answer = collected.toString()
                q.complete = q.answer.isNotBlank()
                if (!q.complete) q.error = "没有收到文字，请重试。"
            } catch (e: CancellationException) { throw e }
            catch (e: WriterFailure) { q.error = e.message ?: "无法获取回答。" }
            catch (_: Exception) { q.error = "无法连接，请检查设置或稍后再试。" }
            finally {
                if (q.worker === coroutineContext[Job]) { q.running = false; q.worker = null }
            }
        }
        q.worker = task
        task.start()
    }

    fun adopt(q: Question): Patch? {
        val m = book ?: return null
        if (blocked || composing || q !== question || q.stale || !q.complete || q.running || !expanded || route != Route.PAPER) return null
        val t = q.target
        val target = if (q.rewrite) t else t.copy(start = t.end, text = "")
        val value = if (!q.rewrite && t.text.isNotEmpty()) "\n" + q.answer else q.answer
        val before = m.start to m.end
        if (q.rewrite && m.revision == t.revision && m.id == t.id) m.select(t.start, t.end)
        val patch = m.adopt(target, value)
        if (patch == null) {
            m.select(before.first, before.second)
            q.error = if (value == t.text) "建议与原文相同。" else "原文已变化，请重新选取。"
            return null
        }
        dismissQuestion()
        dirty(m)
        return patch
    }

    fun stageExport(): Boolean {
        val m = book ?: return false
        if (composing || m.length == 0) { message = "请先完成正文输入。"; return false }
        export = m.snapshot()
        return true
    }

    fun exportTo(destination: Uri?) {
        val text = export
        export = null
        if (destination == null) return
        if (text == null || destination.scheme != "content") { message = "请重新选择导出位置。"; return }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val out = getApplication<Application>().contentResolver.openOutputStream(destination, "wt")
                    requireNotNull(out).bufferedWriter().use { it.write(text) }
                }
                message = "已导出正文。"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "导出未完成，请检查可用空间。" }
        }
    }
}

internal val Preferences.connected: Boolean
    get() = !offline && model.isNotBlank() && apiKey.isNotBlank() && validEndpoint(endpoint)
