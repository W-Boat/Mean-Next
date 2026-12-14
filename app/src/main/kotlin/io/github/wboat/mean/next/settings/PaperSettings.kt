package io.github.wboat.mean.next.settings

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.ui.NextTheme
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.ToggleRow

private val sizes = listOf(16f, 18f, 20f, 22f)
private val spacings = listOf(1.5f, 1.75f, 2f)
private const val sample = "雨停了，檐下还在滴水。隔着半扇窗，我听见巷口有人收伞。\n我把窗推开了**一些**。"

@Composable
internal fun PaperPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    SectionTitle("纸样")
    NextTheme(dark = p.dark, warm = p.warm) {
        val colors = MaterialTheme.colorScheme
        AndroidView(
            modifier = Modifier.fillMaxWidth().background(colors.surface).padding(vertical = 16.dp)
                .semantics { contentDescription = "排版预览，$sample" },
            factory = { context ->
                PaperEdit(context).apply {
                    load(sample, 0, 0)
                    showSoftInputOnFocus = false
                    isFocusable = false
                    isClickable = false
                    isLongClickable = false
                    isEnabled = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            },
            onReset = null,
            onRelease = { it.clearFocus() },
            update = { view ->
                view.appearance(
                    colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(),
                    p.size, p.spacing, false, false, p.serif,
                )
                view.paragraphGap(p.gap)
                view.renderStyle(p.markdown, emptyList(), colors.primary.toArgb(), colors.onSurfaceVariant.toArgb())
            },
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Options("字号", sizes, p.size, enabled, { it.toInt().toString() }) { form.update(p.copy(size = it)) }
    Options("行高", spacings, p.spacing, enabled, { "${it.toString().removeSuffix(".0")} 倍" }) {
        form.update(p.copy(spacing = it))
    }
    Options("段间距", listOf(0, 8), p.gap, enabled, { "$it dp" }) { form.update(p.copy(gap = it)) }
    ToggleRow("宋体", p.serif, enabled = enabled) { form.update(p.copy(serif = it)) }
    ToggleRow("Markdown 即时排版", p.markdown, "写作时显示标题、粗体等样式，原有标记保留在正文中。", enabled) {
        form.update(p.copy(markdown = it))
    }
    ToggleRow("深色模式", p.dark, enabled = enabled) { form.update(p.copy(dark = it)) }
    if (!p.dark) ToggleRow("暖纸", p.warm, enabled = enabled) { form.update(p.copy(warm = it)) }
}

@Composable
internal fun InputPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    SectionTitle("符号")
    ToggleRow("键盘快捷栏", p.strip, "在键盘上方显示标点和编辑工具。", enabled) {
        form.update(p.copy(strip = it))
    }
    ToggleRow("把 @ 当普通字符", p.literalAt, "开启后，键入 @ 只写入正文。", enabled) {
        form.update(p.copy(literalAt = it))
    }
    ToggleRow("把 # 当普通字符", p.literalHash, if (p.literalHash) "键入 # 或 ＃ 只写入正文。" else
        "单独键入 # 或 ＃ 即发送选文。没有选文时，发送光标前紧邻的句子或最后一段短语，无需句末标点。请求可能产生费用。", enabled) {
        form.update(p.copy(literalHash = it))
    }
    if (!p.literalAt) {
        Note("在行首输入 @ 提问，输入 \\@ 保留符号。邮箱和粘贴的文字不会唤出伙伴。")
        SectionTitle("提问速记")
        Text("@+ 续写　@@ 仿写　@! 反驳　@~ 陪伴")
        Note("@? 和 @/ 目前不能联网查证或执行任务，可改为讨论。")
    }
    SectionTitle("蓝字与连聊")
    Note("轻触蓝字开启连聊。写完下一段，停笔后自动发送。继续输入会重新计时，也可以暂停倒计时。")
    Options("连聊停笔多久后发送", listOf(3, 8, 15), p.chatDelay, enabled, { "$it 秒" }) {
        form.update(p.copy(chatDelay = it))
    }
    Note("向右滑动蓝字，保留为正文。向左滑动，略过这段。独处或本篇私密时，只能逐次确认发送。")
    SectionTitle("动效")
    ToggleRow("开启动效", p.motion, "控制页面切换、按压和光标动画。系统关闭动画时也会停用。", enabled) {
        form.update(p.copy(motion = it))
    }
    if (p.motion) ToggleRow("光标呼吸", p.breathe, "停笔时，光标缓缓明灭。", enabled) {
        form.update(p.copy(breathe = it))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Options(
    title: String, choices: List<T>, value: T, enabled: Boolean, label: (T) -> String, select: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Text(title, Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.bodyLarge)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (choice in choices) {
            val selected = value == choice
            val text = label(choice)
            Box(
                Modifier.selectable(selected, enabled, Role.RadioButton) { select(choice) }
                    .semantics { contentDescription = "$title $text" }
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .padding(vertical = 6.dp)
                    .then(if (selected) Modifier.background(colors.onSurface, RoundedCornerShape(12.dp)) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = if (selected) colors.surface else colors.onSurfaceVariant)
            }
        }
    }
}
