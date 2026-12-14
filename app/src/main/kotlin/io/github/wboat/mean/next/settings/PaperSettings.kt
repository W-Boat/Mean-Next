package io.github.wboat.mean.next.settings

import android.view.View
import android.view.ViewGroup.LayoutParams
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.wboat.mean.next.R
import io.github.wboat.mean.next.editor.PaperEdit
import io.github.wboat.mean.next.markup.decorate
import io.github.wboat.mean.next.store.Preferences
import io.github.wboat.mean.next.text.InkRange
import io.github.wboat.mean.next.ui.NextTheme
import io.github.wboat.mean.next.ui.SectionTitle
import io.github.wboat.mean.next.ui.TextButton
import io.github.wboat.mean.next.ui.ToggleRow

@Composable
internal fun PaperPreview(p: Preferences) {
    val sample = stringResource(R.string.pref_sample)
    val description = stringResource(R.string.pref_preview, sample.replace("**", ""))
    val ink = remember(sample) { listOf(InkRange(0, sample.substringBefore('\n').length)) }
    NextTheme(dark = p.dark, warm = p.warm) {
        val colors = MaterialTheme.colorScheme
        BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surface)) {
            val margin = when {
                p.margin != 0 -> p.margin.dp
                maxWidth < 360.dp -> 16.dp
                maxWidth > 580.dp -> 44.dp
                else -> 22.dp
            }
            key(sample) {
                AndroidView(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = margin, vertical = 16.dp)
                        .semantics { contentDescription = description },
                    factory = { context ->
                        PaperEdit(context).apply {
                            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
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
                        view.appearance(colors.onSurface.toArgb(), colors.surface.toArgb(), colors.primary.toArgb(),
                            p.size, p.spacing, false, false, p.serif)
                        view.decorate(p, focus = 0, suspendFocus = true)
                        view.paragraphGap(if (p.rules == 0) p.gap else 0)
                        view.renderStyle(p.markdown, ink, colors.primary.toArgb(), colors.onSurfaceVariant.toArgb())
                    },
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun PaperPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    SectionTitle(stringResource(R.string.pref_type))
    Adjust(stringResource(R.string.pref_size), p.size.toInt(), 14..30, R.string.pref_sp, enabled) {
        form.update(p.copy(size = it.toFloat()))
    }
    val lineHeights = stringArrayResource(R.array.pref_line_heights)
    val spacings = listOf(1.5f, 1.75f, 2f)
    Options(stringResource(R.string.pref_spacing), spacings, p.spacing, enabled, { lineHeights[spacings.indexOf(it)] }) {
        form.update(p.copy(spacing = it))
    }
    val unit = stringResource(R.string.pref_dp_unit)
    val auto = stringResource(R.string.pref_auto)
    if (p.rules == 0) {
        Options(stringResource(R.string.pref_gap), listOf(0, 8, 16), p.gap, enabled, { "$it $unit" }) { form.update(p.copy(gap = it)) }
    } else Note(stringResource(R.string.pref_gap_paused, p.gap))
    Options(stringResource(R.string.pref_margin), listOf(0, 16, 22, 28), p.margin, enabled,
        { if (it == 0) auto else "$it $unit" }) { form.update(p.copy(margin = it)) }
    ToggleRow(stringResource(R.string.pref_serif), p.serif, enabled = enabled) { form.update(p.copy(serif = it)) }
    ToggleRow(stringResource(R.string.pref_markdown), p.markdown, stringResource(R.string.pref_markdown_note), enabled) {
        form.update(p.copy(markdown = it))
    }
    SectionTitle(stringResource(R.string.pref_paper_ink))
    ToggleRow(stringResource(R.string.pref_dark), p.dark, enabled = enabled) { form.update(p.copy(dark = it)) }
    if (!p.dark) ToggleRow(stringResource(R.string.pref_warm), p.warm, enabled = enabled) { form.update(p.copy(warm = it)) }
    Choices(R.string.pref_rules, R.array.pref_rule_styles, p.rules, enabled) { form.update(p.copy(rules = it)) }
    if (p.rules != 0) {
        Adjust(stringResource(R.string.pref_rule_alpha), p.ruleAlpha, 0..100, R.string.pref_percent, enabled, step = 5) {
            form.update(p.copy(ruleAlpha = it))
        }
        Adjust(stringResource(R.string.pref_rule_shift), p.ruleShift, -8..8, R.string.pref_dp, enabled) {
            form.update(p.copy(ruleShift = it))
        }
    }
    ToggleRow(stringResource(R.string.pref_spaces), p.spaces, stringResource(R.string.pref_spaces_note), enabled) {
        form.update(p.copy(spaces = it))
    }
    ToggleRow(stringResource(R.string.pref_ai), p.markAi, stringResource(R.string.pref_ai_note), enabled) {
        form.update(p.copy(markAi = it))
    }
}

@Composable
internal fun InputPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    SectionTitle(stringResource(R.string.pref_tools))
    Choices(R.string.pref_rows, R.array.pref_row_choices, p.toolRows, enabled) {
        form.update(p.copy(toolRows = it, strip = it > 0))
    }
    ToggleRow(stringResource(R.string.pref_shortcuts), p.shortcuts,
        stringResource(if (p.toolRows == 0) R.string.pref_shortcuts_off else R.string.pref_shortcuts_note),
        enabled && p.toolRows > 0) { form.update(p.copy(shortcuts = it)) }
    SectionTitle(stringResource(R.string.pref_symbols))
    ToggleRow(stringResource(R.string.pref_pairs), p.pairs, stringResource(R.string.pref_pairs_note), enabled) {
        form.update(p.copy(pairs = it))
    }
    ToggleRow(stringResource(R.string.pref_erase_pairs), p.erasePairs, stringResource(R.string.pref_erase_pairs_note), enabled) {
        form.update(p.copy(erasePairs = it))
    }
    ToggleRow(stringResource(R.string.pref_exit_quotes), p.exitQuotes, stringResource(R.string.pref_exit_quotes_note), enabled) {
        form.update(p.copy(exitQuotes = it))
    }
    SectionTitle(stringResource(R.string.pref_newline))
    Choices(R.string.pref_indent, R.array.pref_indent_choices, p.indent, enabled) { form.update(p.copy(indent = it)) }
    Choices(R.string.pref_comma, R.array.pref_comma_choices, p.comma, enabled) { form.update(p.copy(comma = it)) }
    if (p.comma != 0) Note(stringResource(R.string.pref_comma_note))
    ToggleRow(stringResource(R.string.pref_list), p.autoList, stringResource(R.string.pref_list_note), enabled) {
        form.update(p.copy(autoList = it))
    }
    ToggleRow(stringResource(R.string.pref_blank), p.blankLine, stringResource(R.string.pref_blank_note), enabled) {
        form.update(p.copy(blankLine = it))
    }
    ToggleRow(stringResource(R.string.pref_tap_end), p.tapEnd, stringResource(R.string.pref_tap_end_note), enabled) {
        form.update(p.copy(tapEnd = it))
    }
}

@Composable
internal fun FocusPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    Choices(R.string.pref_focus, R.array.pref_focus_choices, p.focus, enabled) { form.update(p.copy(focus = it)) }
    ToggleRow(stringResource(R.string.pref_centered), p.centered, stringResource(R.string.pref_centered_note), enabled) {
        form.update(p.copy(centered = it))
    }
    SectionTitle(stringResource(R.string.pref_motion_group))
    ToggleRow(stringResource(R.string.pref_motion), p.motion, stringResource(R.string.pref_motion_note), enabled) {
        form.update(p.copy(motion = it))
    }
    if (p.motion) {
        ToggleRow(stringResource(R.string.pref_breathe), p.breathe, stringResource(R.string.pref_breathe_note), enabled) {
            form.update(p.copy(breathe = it))
        }
        ToggleRow(stringResource(R.string.pref_smooth), p.smooth, stringResource(R.string.pref_smooth_note), enabled) {
            form.update(p.copy(smooth = it))
        }
        ToggleRow(stringResource(R.string.pref_elastic), p.elastic, stringResource(R.string.pref_elastic_note), enabled) {
            form.update(p.copy(elastic = it))
        }
    }
}

@Composable
internal fun OutputPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    SectionTitle(stringResource(R.string.pref_statistics))
    ToggleRow(stringResource(R.string.pref_count), p.count, stringResource(R.string.pref_count_note), enabled) {
        form.update(p.copy(count = it))
    }
    ToggleRow(stringResource(R.string.pref_punctuation), p.punctuation, enabled = enabled) { form.update(p.copy(punctuation = it)) }
    ToggleRow(stringResource(R.string.pref_words), p.englishWords, stringResource(R.string.pref_words_note), enabled) {
        form.update(p.copy(englishWords = it))
    }
    SectionTitle(stringResource(R.string.pref_copy))
    ToggleRow(stringResource(R.string.pref_copy_gap), p.copyGap, stringResource(R.string.pref_add_gap_note), enabled) {
        form.update(p.copy(copyGap = it))
    }
    ToggleRow(stringResource(R.string.pref_copy_trim), p.copyTrim, enabled = enabled) { form.update(p.copy(copyTrim = it)) }
    SectionTitle(stringResource(R.string.pref_export))
    ToggleRow(stringResource(R.string.pref_export_gap), p.exportGap, stringResource(R.string.pref_add_gap_note), enabled) {
        form.update(p.copy(exportGap = it))
    }
    ToggleRow(stringResource(R.string.pref_export_trim), p.exportTrim, enabled = enabled) { form.update(p.copy(exportTrim = it)) }
    Note(stringResource(R.string.pref_output_note))
}

@Composable
internal fun QuestionsPage(form: SettingsForm, enabled: Boolean) {
    val p = form.draft
    SectionTitle(stringResource(R.string.pref_question_symbols))
    ToggleRow(stringResource(R.string.pref_at), p.literalAt, stringResource(R.string.pref_at_note), enabled) {
        form.update(p.copy(literalAt = it))
    }
    ToggleRow(stringResource(R.string.pref_hash), p.literalHash,
        stringResource(if (p.literalHash) R.string.pref_hash_plain else R.string.pref_hash_send), enabled) {
        form.update(p.copy(literalHash = it))
    }
    if (!p.literalAt) {
        SectionTitle(stringResource(R.string.pref_question_keys))
        Note(stringResource(R.string.pref_at_help))
        Text(stringResource(R.string.pref_question_examples))
        Note(stringResource(R.string.pref_question_limits))
    }
    SectionTitle(stringResource(R.string.pref_chat))
    Note(stringResource(R.string.pref_chat_note))
    val seconds = stringResource(R.string.pref_seconds)
    Options(stringResource(R.string.pref_delay), listOf(3, 8, 15), p.chatDelay, enabled, { "$it $seconds" }) {
        form.update(p.copy(chatDelay = it))
    }
    Note(stringResource(R.string.pref_chat_actions))
}

@Composable
private fun Adjust(title: String, value: Int, range: IntRange, format: Int, enabled: Boolean, step: Int = 1, select: (Int) -> Unit) {
    val less = stringResource(R.string.pref_decrease, title)
    val more = stringResource(R.string.pref_increase, title)
    val reading = stringResource(format, value)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        TextButton(onClick = { select(maxOf(range.first, value - step)) }, enabled = enabled && value > range.first,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = less }) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        Box(Modifier.widthIn(min = 56.dp), contentAlignment = Alignment.Center) {
            Text(reading, Modifier.semantics { liveRegion = LiveRegionMode.Polite; contentDescription = "$title $reading" },
                style = MaterialTheme.typography.titleMedium)
        }
        TextButton(onClick = { select(minOf(range.last, value + step)) }, enabled = enabled && value < range.last,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = more }) {
            Text("+", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun Choices(title: Int, labels: Int, value: Int, enabled: Boolean, select: (Int) -> Unit) {
    val options = stringArrayResource(labels)
    Options(stringResource(title), options.indices.toList(), value, enabled, { options[it] }, select)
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
                    .then(if (selected) Modifier.background(colors.secondaryContainer, RoundedCornerShape(12.dp)) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}
