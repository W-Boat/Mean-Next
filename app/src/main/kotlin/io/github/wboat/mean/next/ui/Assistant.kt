package io.github.wboat.mean.next.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun PartnerPen(active: Boolean) {
    val pulse = if (active && ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "伙伴").animateFloat(.36f, 1f,
            infiniteRepeatable(tween(780, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "呼吸")
    } else null
    Box(Modifier.size(3.dp, 18.dp).graphicsLayer { alpha = pulse?.value ?: 1f }
        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
}

@Composable internal fun Assistant(s: Studio, q: Question, onAdopt: () -> Unit, close: () -> Unit, collapse: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val p = s.prefs
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    val scroll = rememberScrollState()
    var showSource by remember { mutableStateOf(false) }
    fun unfocus() { focus.clearFocus(); keyboard?.hide() }
    val source = q.target.text
    val canEdit = !q.stale && !q.running && !q.complete
    val ime = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val tight = maxHeight < 260.dp
    val portion = when { tight -> 1f; maxHeight < 380.dp -> .86f; ime -> .76f; else -> .52f }
    Column(Modifier.fillMaxWidth().fillMaxHeight(portion).testTag("partner")) {
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            PartnerPen(q.running && p.breathe && p.motion)
            Text(when { q.running -> "正在回答"; q.rewrite -> "改写选文"; else -> "问伙伴" },
                Modifier.weight(1f).padding(start = 10.dp).semantics { heading() }, fontSize = 17.sp)
            TextButton(onClick = collapse) { Text("收起") }
            IconAction(Mark.CLOSE, "结束并放弃这次提问", onClick = close)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 22.dp)
            .padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (q.stale) {
                Text("正文已改变，这次回答不会替换原文。", color = colors.onSurfaceVariant, fontSize = 14.sp)
                TextButton(onClick = { s.ask(s.hasSelection && q.rewrite) }) { Text("按当前光标重新提问") }
            }
            if (source.isNotEmpty() && (!canEdit || !tight)) {
                Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(14.dp)).padding(12.dp)) {
                    Text(source, fontSize = 15.sp, lineHeight = 24.sp, maxLines = if (showSource) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    if (source.length > 24 || '\n' in source) TextButton(onClick = { showSource = !showSource }) {
                        Text(if (showSource) "收起原文" else "查看全部选文")
                    }
                }
            }
            if (canEdit) {
                Field(q.input, if (q.rewrite) "改写要求（可留空）" else "想问什么？",
                    Modifier.focusRequester(requester).testTag("instruction"), singleLine = false) {
                    if (it.length <= 4096) { q.input = it; q.error = "" } else q.error = "要求不能超过 4,096 个字符。"
                }
                LaunchedEffect(requester, p.connected) {
                    if (p.connected && q.error.isEmpty()) requester.requestFocus()
                }
                Text(when {
                    p.offline -> "已开启完全离线。关闭后才可发送。"
                    !p.connected -> "首次提问需要连接模型。配置后回到这里，点发送才会联网。"
                    source.isEmpty() -> "仅向 ${p.model} 发送问题，不附带正文。"
                    q.rewrite && q.input.isBlank() -> "仅发送选文和默认要求「保留原意，改写得更自然」。"
                    else -> "仅向 ${p.model} 发送选文和本次要求。"
                }, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 20.sp)
                if (tight && source.isNotEmpty()) Text(source, fontSize = 14.sp, color = colors.onSurfaceVariant)
            } else if (q.input.isNotBlank()) Text(q.input, color = colors.onSurfaceVariant, fontSize = 14.sp)
            if (q.answer.isNotBlank()) SelectionContainer {
                Text(q.answer, fontSize = 17.sp, lineHeight = 29.sp, color = colors.primary)
            }
            if (q.error.isNotEmpty() && !q.stale) Text(q.error, color = colors.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 14.sp)
            if (canEdit && p.connected && q.error.isNotEmpty()) {
                TextButton(onClick = { unfocus(); s.settings(true) }) { Text("检查模型连接") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            when {
                q.stale -> TextButton(onClick = close) { Text("回到正文") }
                q.running -> OutlinedButton(onClick = q::stop) { Text("停止回答") }
                q.complete -> {
                    TextButton(onClick = { q.complete = false; q.answer = ""; q.error = "" }) { Text("再改改") }
                    Button(onClick = onAdopt, modifier = Modifier.testTag("adopt")) {
                        Text(if (q.rewrite) "替换原句" else if (source.isEmpty()) "插入正文" else "插到选文后")
                    }
                }
                !p.connected -> Button(onClick = { unfocus(); s.settings(true) }) {
                    Text(if (p.offline) "联网设置" else "连接模型")
                }
                else -> Button(onClick = { unfocus(); s.send(q) }, enabled = q.rewrite || q.input.isNotBlank(),
                    modifier = Modifier.testTag("send")) {
                    Text(if (q.rewrite) "生成建议" else "发送")
                }
            }
        }
    }
    }
}
