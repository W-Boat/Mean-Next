package io.github.wboat.mean.next.ai

import org.jsoup.Jsoup
import org.jsoup.nodes.Entities

internal class HtmlCard(val page: String, val text: String)

// Never concatenate untrusted markup into the host document. The inner document gets an
// opaque origin, scripts but no same-origin access, forms, popups, downloads or top navigation.
private const val POLICY = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; media-src data:; connect-src 'none'; object-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'"
private const val BASE = """<meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="no-referrer">"""
private const val STYLE = """<style>:root{color-scheme:light dark}*{box-sizing:border-box}body{margin:0;padding:14px;font:16px/1.65 system-ui;overflow-wrap:anywhere}button,input,select,textarea{font:inherit;max-width:100%;min-height:44px}button,summary{cursor:pointer}canvas,svg,img{max-width:100%}pre{white-space:pre-wrap}table{border-collapse:collapse;width:100%}td,th{padding:6px;border-bottom:1px solid #8885}@media(prefers-reduced-motion:reduce){*{animation:none!important;transition:none!important}}</style>"""

internal fun parseHtmlCard(raw: String): HtmlCard? {
    if (raw.length > MAX_REPLY || raw.count { it == '<' } > 2048) return null
    var source = raw.trim()
    if (source.startsWith("```")) {
        if (!source.substringBefore('\n').trimEnd().equals("```html", true) || source.substringAfterLast('\n').trim() != "```") return null
        source = source.substringAfter('\n').substringBeforeLast('\n').trim()
    }
    if (!source.startsWith('<') || !source.endsWith('>') || !Charsets.UTF_8.newEncoder().canEncode(source)) return null
    return try {
        val doc = Jsoup.parse(source)
        require(doc.getAllElements().size <= 1024 && doc.body().childrenSize() > 0)
        require(doc.select("iframe,frame,frameset,object,embed,base,link,meta[http-equiv],script[src],input[type=file],input[type=password],a[href],form[action]").isEmpty())
        require(doc.select("[src]").all { it.attr("src").startsWith("data:image/", true) })
        // Only static reading text may be adopted or quoted. Never query the live JS environment.
        val body = doc.body().clone()
        body.select("script,style,template,noscript,button,input,textarea,select,[hidden]").remove()
        body.select("h1,h2,h3,h4,p,section,li,article,tr,blockquote,summary").append("<br>")
        val text = body.wholeText().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.joinToString("\n")
            .ifBlank { doc.title().trim() }
        require(text.isNotBlank() && text.length <= MAX_REPLY)
        val disablePeers = """<script>for(const x of ['RTCPeerConnection','webkitRTCPeerConnection','RTCIceGatherer'])Object.defineProperty(window,x,{value:undefined,configurable:false,writable:false})</script>"""
        val inner = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="$POLICY; frame-src 'none'">$BASE$STYLE$disablePeers""" + source
        val encoded = Entities.escape(inner).replace("\"", "&quot;")
        val page = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="$POLICY; frame-src about:">$BASE<style>body{margin:0}iframe{display:block;border:0;width:100%;height:100vh}</style><iframe title="互动卡片" sandbox="allow-scripts" allow="camera 'none'; microphone 'none'; geolocation 'none'; clipboard-read 'none'; clipboard-write 'none'; payment 'none'" srcdoc="$encoded"></iframe>"""
        HtmlCard(page, text)
    } catch (_: Exception) { null }
}
