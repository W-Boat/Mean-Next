package io.github.wboat.mean.next.ai

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class HtmlCardTest {
    @Test fun interactiveDocumentHasOnlyAnOpaqueFrameAndAStaticTranscript() {
        val content = """<article><style>body{background:#fcfaf4;color:#282f2b;padding:26px}button{color:white;background:#39664d;border:0;border-radius:24px;padding:8px 18px}h1{font-size:24px}output{display:block;margin:24px 0;font-size:30px}</style>
            <h1>雨声练习</h1><p>按一下，记下一滴雨。</p><button id="rain">落雨</button><output>0</output>
            <script>let n=0;const button=document.querySelector('#rain');button.onclick=()=>document.querySelector('output').textContent=++n;
            button.click();button.click();let isolated=false;try{parent.document.body.innerText}catch(e){isolated=true}
            if(isolated && document.querySelector('output').textContent==='2')parent.postMessage('two-drops','*');</script></article>"""
        val card = requireNotNull(parseHtmlCard("```html\n$content\n```"))
        val frame = Jsoup.parse(card.page).selectFirst("iframe")!!
        assertEquals("allow-scripts", frame.attr("sandbox"))
        assertTrue(frame.attr("srcdoc").contains(content))
        assertTrue(frame.attr("srcdoc").contains("connect-src 'none'"))
        assertTrue(card.text.contains("雨声练习\n按一下"))
        assertFalse(card.text.contains("script") || card.text.contains("落雨") || card.text.contains("parent"))
        // Test-only observer for this fixed synthetic page. The app installs no message listener.
        val observer = """<script>addEventListener('message',e=>{if(e.origin==='null' && e.data==='two-drops')document.title='PASS-OPAQUE-INTERACTION'})</script>"""
        File("build/reports/mean-next/interaction.html").apply {
            parentFile.mkdirs()
            writeText(card.page.replace("<iframe ", observer + "<iframe "))
        }
    }

    @Test fun allowsCompletePagesAndPublicStaticResourcesButRejectsBrokenDocuments() {
        val page = """<!doctype html><html lang="zh"><head><title>星空</title><link rel="stylesheet" href="https://example.org/main.css"><script src="https://example.org/chart.js"></script></head><body><canvas></canvas><img src="https://example.org/sky.jpg"><a href="#top">返回</a></body></html>"""
        val card = htmlDocument(page)
        assertTrue(card.external && card.page.contains("chart.js") && card.page.contains("sky.jpg"))
        assertTrue(card.page.contains("connect-src 'none'"))
        assertNotNull(parseHtmlCard("```html\n$page\n```"))
        assertNotNull(parseHtmlCard("<main><canvas></canvas></main><script>let x=2;</script>"))
        assertNull(parseHtmlCard(page.substringBefore("</body>")))
        assertNull(parseHtmlCard("<h1>标题</h1><script>let x='<b>'"))
        assertNull(parseHtmlCard("<main><h1>标题</h1>"))
        assertNotNull(assetUrl("https://example.org/a.js"))
        for (url in listOf("http://example.org", "https://localhost/", "https://a:b@example.org/", "file:///a")) assertNull(assetUrl(url))
        for (literal in listOf("127.0.0.1", "192.168.0.1", "::1", "169.254.169.254", "fc00::1")) {
            assertFalse(publicAssetAddress(java.net.InetAddress.getByName(literal)))
        }
        assertTrue(publicAssetAddress(java.net.InetAddress.getByName("8.8.8.8")))
    }

    @Test fun rejectsExternalEmbeddingCredentialsAndExcessiveMarkup() {
        for (item in listOf("<iframe></iframe>", "<base href='file:///'>",
            "<input type=password>", "<img src='content://a'>", "<a href='intent:go'>a</a>", "<meta http-equiv=refresh>", "<i></i>".repeat(4100))) {
            assertNull(parseHtmlCard("<h1>卡片</h1>$item"))
        }
        assertNull(parseHtmlCard("<script>alert(1)</script>"))
        assertNull(parseHtmlCard("前言<h1>示例</h1>"))
        assertNull(parseHtmlCard("<p>${"x".repeat(MAX_REPLY)}</p>"))
    }
}
