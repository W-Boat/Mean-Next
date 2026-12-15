package io.github.wboat.mean.next.ai

import org.jsoup.Jsoup
import org.jsoup.nodes.Entities
import org.jsoup.parser.Parser

internal class HtmlCard(val page: String, val text: String, val external: Boolean)

// Never concatenate untrusted markup into the host document. The inner document gets an
// opaque origin, scripts but no same-origin access, forms, popups, downloads or top navigation.
private const val POLICY = "default-src 'none'; script-src 'unsafe-inline' 'wasm-unsafe-eval' https: blob:; style-src 'unsafe-inline' https:; font-src data: https:; img-src data: blob: https:; media-src data: blob: https:; connect-src 'none'; object-src 'none'; worker-src blob:; base-uri 'none'; form-action 'none'"
private const val BASE = """<meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="no-referrer">"""
private const val STYLE = """<style>:root{color-scheme:light dark}*{box-sizing:border-box}body{margin:0;padding:14px;font:16px/1.65 system-ui;overflow-wrap:anywhere}button,input,select,textarea{font:inherit;max-width:100%;min-height:44px}button,summary{cursor:pointer}canvas,svg,img{max-width:100%}pre{white-space:pre-wrap}table{border-collapse:collapse;width:100%}td,th{padding:6px;border-bottom:1px solid #8885}@media(prefers-reduced-motion:reduce){*{animation:none!important;transition:none!important}}</style>"""

internal fun parseHtmlCard(raw: String): HtmlCard? = try { htmlDocument(raw) } catch (_: WriterFailure) { null }

internal fun htmlDocument(raw: String): HtmlCard {
    fun incomplete(): Nothing = throw WriterFailure("页面没有完整结束，已保留要求。请让模型精简代码并补全结束标签后重试。")
    if (raw.length > MAX_REPLY || raw.count { it == '<' } > 8192) throw WriterFailure("页面太大，请分成两次制作。")
    var source = raw.trim().removePrefix("\uFEFF").trimStart()
    if (source.startsWith("```")) {
        if (source.substringBefore('\n').trim().lowercase() !in setOf("```html", "```")) incomplete()
        source = source.substringAfter('\n').trim().removeSuffix("```").trimEnd()
    }
    if (!source.startsWith('<') || !Charsets.UTF_8.newEncoder().canEncode(source)) incomplete()
    val end = source.lastIndexOf("</html>", ignoreCase = true)
    if (end >= 0 && '<' !in source.substring(end + 7)) source = source.take(end + 7)
    if (!source.endsWith('>') || (source.startsWith("<!doctype", true) || source.startsWith("<html", true)) && end < 0) incomplete()
    return try {
        val doc = Jsoup.parse(source, "", Parser.htmlParser().setTrackPosition(true))
        if (doc.getAllElements().size > 4096) throw WriterFailure("页面节点过多，请拆分内容。")
        if (doc.body().childrenSize() == 0 || doc.select("script,style,textarea,title,canvas,svg,article,main,section,div,button,h1").any {
                !it.endSourceRange().isTracked || it.endSourceRange().isImplicit
            }) incomplete()
        if (doc.select("iframe,frame,frameset,object,embed,base,meta[http-equiv=refresh],input[type=file],input[type=password]").isNotEmpty() ||
            doc.select("[src],[href],[action]").any { element -> listOf("src", "href", "action").any {
                element.attr(it).trim().substringBefore(':', "").lowercase() in setOf("file", "content", "intent", "javascript")
            } }) throw WriterFailure("页面请求了嵌套网页、敏感输入或设备访问。请改用普通网页控件。")
        // Only static reading text may be adopted or quoted. Never query the live JS environment.
        val body = doc.body().clone()
        body.select("script,style,template,noscript,button,input,textarea,select,[hidden]").remove()
        body.select("h1,h2,h3,h4,p,section,li,article,tr,blockquote,summary").append("<br>")
        val text = body.wholeText().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.joinToString("\n")
            .ifBlank { doc.title().trim() }.ifBlank { "互动页面" }
        if (text.length > MAX_REPLY) throw WriterFailure("页面文字过长，请精简内容。")
        val disablePeers = """<script>for(const x of ['RTCPeerConnection','webkitRTCPeerConnection','RTCIceGatherer'])Object.defineProperty(window,x,{value:undefined,configurable:false,writable:false})</script>"""
        val inner = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="$POLICY; frame-src 'none'">$BASE$STYLE$disablePeers""" + source
        val encoded = Entities.escape(inner).replace("\"", "&quot;")
        val page = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="$POLICY; frame-src about:">$BASE<style>body{margin:0}iframe{display:block;border:0;width:100%;height:100vh}</style><iframe title="互动卡片" sandbox="allow-scripts" allow="camera 'none'; microphone 'none'; geolocation 'none'; clipboard-read 'none'; clipboard-write 'none'; payment 'none'" srcdoc="$encoded"></iframe>"""
        HtmlCard(page, text, source.contains("https:", ignoreCase = true))
    } catch (failure: WriterFailure) { throw failure }
    catch (_: Exception) { throw WriterFailure("页面解析失败，请让模型重新生成完整 HTML。") }
}
