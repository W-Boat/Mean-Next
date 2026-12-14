package io.github.wboat.mean.next.ai

import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class WriterFailure(message: String) : Exception(message)

internal fun validEndpoint(value: String): Boolean = completionUrl(value) != null

internal fun completionUrl(value: String): HttpUrl? {
    if (value.length > 2048 || !value.startsWith("https://", ignoreCase = true) ||
        value.any { it.isWhitespace() || it.isISOControl() || it in "\\?#" }
    ) return null
    val authority = value.substring(8).substringBefore('/')
    if (authority.isEmpty() || '@' in authority || authority.endsWith(':')) return null
    val base = value.toHttpUrlOrNull() ?: return null
    if (!base.isHttps || base.encodedPath.trimEnd('/').endsWith("/chat/completions")) return null
    return base.newBuilder().addPathSegments("chat/completions").build()
}

internal class WriterClient {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.MINUTES)
        .build()

    // One explicit send owns one collection. Re-subscribing must never resend the text.
    fun stream(
        endpoint: String,
        model: String,
        apiKey: String,
        selected: String,
        instruction: String,
        rewrite: Boolean,
    ): Flow<String> {
        val started = AtomicBoolean()
        return channelFlow<String> {
            if (!started.compareAndSet(false, true)) throw WriterFailure("请重新确认发送。")
            val url = completionUrl(endpoint) ?: throw WriterFailure("请填写有效的 HTTPS 服务基址。")
            if (model.isBlank() || model.length > 256 || model.any { it.isISOControl() }) {
                throw WriterFailure("请检查模型名称。")
            }
            if (apiKey.length !in 1..4096 || apiKey.any { it !in '!'..'~' }) {
                throw WriterFailure("请检查 API 密钥。")
            }
            if (selected.length > 16384 || (rewrite && selected.isBlank())) {
                throw WriterFailure("请选择 1 至 16384 个字符。")
            }
            if (instruction.length !in 1..4096 || instruction.isBlank()) {
                throw WriterFailure("请输入 1 至 4096 个字符的指令。")
            }
            val request = Request.Builder().url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "text/event-stream")
                .post(writerBody(model, selected, instruction, rewrite))
                .build()
            val call = client.newCall(request)
            try {
                // Keep the producer free to cancel a blocked connect or read while it joins.
                launch(Dispatchers.IO) {
                    try {
                        call.execute().use { response ->
                            when (response.code) {
                                401, 403 -> throw WriterFailure("请检查 API 密钥与模型权限。")
                                429 -> throw WriterFailure("请求受限，请稍后再试。")
                            }
                            if (!response.isSuccessful) throw WriterFailure("服务请求失败，请检查服务设置。")
                            val type = response.body.contentType()
                            if (type?.type != "text" || type.subtype != "event-stream") {
                                throw WriterFailure("服务没有返回流式文本。")
                            }
                            readWriterStream(response.body.byteStream()) { send(it) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: WriterFailure) {
                        throw e
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        throw WriterFailure("连接中断或超时，请检查网络和服务设置。")
                    }
                }.join()
            } finally {
                call.cancel()
            }
        }.buffer(0)
    }
}

internal fun writerBody(model: String, selected: String, instruction: String, rewrite: Boolean): RequestBody {
    val rule = if (rewrite) "只输出可直接替换选文的改写正文。" else "直接用纯文本回答用户的问题。"
    val user = if (selected.isBlank()) instruction else "指令：\n$instruction\n\n选文：\n$selected"
    val messages = JSONArray()
        .put(JSONObject().put("role", "system").put("content", rule))
        .put(JSONObject().put("role", "user").put("content", user))
    val bytes = JSONObject().put("model", model).put("stream", true).put("messages", messages)
        .toString().toByteArray(Charsets.UTF_8)
    return object : RequestBody() {
        override fun contentType() = "application/json; charset=utf-8".toMediaType()
        override fun contentLength() = bytes.size.toLong()
        // Also forbid HTTP follow-ups that would replay a POST, e.g. 503 with Retry-After: 0.
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
    }
}

private const val MAX_EVENT = 256 * 1024
private const val BAD_STREAM = "服务返回的流式内容无效。"

internal suspend fun readWriterStream(input: InputStream, emit: suspend (String) -> Unit) {
    val reader = input.reader(Charsets.UTF_8).buffered()
    val line = StringBuilder()
    val data = StringBuilder()
    var received = 0
    var output = 0
    var hasText = false
    var previousCR = false

    suspend fun dispatch(): Boolean {
        if (data.isEmpty()) return false
        val payload = data.toString().trim()
        data.setLength(0)
        if (payload.isEmpty()) return false
        if (payload == "[DONE]") return true
        val chunk = try {
            JSONObject(payload)
        } catch (_: JSONException) {
            throw WriterFailure(BAD_STREAM)
        }
        if (!chunk.isNull("error")) throw WriterFailure("服务未能完成请求。")
        val choices = chunk.optJSONArray("choices") ?: throw WriterFailure(BAD_STREAM)
        if (choices.length() == 0) return false // Usage only.
        val choice = choices.optJSONObject(0) ?: throw WriterFailure(BAD_STREAM)
        if (choice.optInt("index", 0) != 0) return false
        val delta = choice.optJSONObject("delta")
        if (delta != null && !delta.isNull("content")) {
            val text = delta.opt("content") as? String ?: throw WriterFailure(BAD_STREAM)
            output += text.length
            if (output > 65536) throw WriterFailure("回复过长，请缩小选文范围。")
            if (text.isNotBlank()) hasText = true
            if (text.isNotEmpty()) emit(text)
        }
        if (choice.isNull("finish_reason")) return false
        if (choice.opt("finish_reason") != "stop") throw WriterFailure("服务未能完整返回正文。")
        return true
    }

    while (true) {
        currentCoroutineContext().ensureActive()
        var c = reader.read()
        if (received == 0 && c == 0xfeff) c = reader.read()
        if (previousCR && c == 10) c = reader.read()
        while (c != -1 && c != 10 && c != 13) {
            if (line.length >= MAX_EVENT) throw WriterFailure(BAD_STREAM)
            line.append(c.toChar())
            c = reader.read()
        }
        previousCR = c == 13
        received += line.length + 1
        if (received > 8 * 1024 * 1024) throw WriterFailure("回复数据过长。")
        val field = line.toString()
        line.setLength(0)
        if (field.isEmpty()) {
            if (dispatch()) break
        } else if (field.startsWith("data:")) {
            if (data.length + field.length > MAX_EVENT) throw WriterFailure(BAD_STREAM)
            data.append(field.substring(5).removePrefix(" ")).append('\n')
        } else if (field.startsWith("event:") && field.substring(6).trim() == "error") {
            throw WriterFailure("服务未能完成请求。")
        }
        if (c == -1) {
            if (dispatch()) break
            throw WriterFailure("连接提前结束，回复可能不完整。")
        }
    }
    if (!hasText) throw WriterFailure("服务没有返回正文。")
}
