package dev.ossavemu.backlog.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ossavemu.backlog.core.RefScheme
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.ReportKind
import dev.ossavemu.backlog.core.TaskRef

/** A tag takes the shade of the place it points to; the reserved second computer is near-black. */
fun RefScheme.color(): Color = kind?.tint() ?: Color(0xFF2C2C2E)

/** [jira:k2x7] as a tinted monospace capsule: the same mark in the list, in reports and in Claude's text. */
@Composable
fun RefChip(ref: TaskRef, modifier: Modifier = Modifier) {
    val c = ref.scheme.color()
    Text(
        ref.toString(),
        style = Type.caption.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
        color = c,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(c.copy(alpha = 0.12f))
            .padding(horizontal = 5.dp, vertical = 1.dp)
            .semantics { contentDescription = "Tag ${ref.scheme.key} ${ref.code.toList().joinToString(" ")}" },
    )
}

/** Text with every tag painted as in [RefChip]; tapping a tag calls [onTag]. */
fun taggedText(text: String, onTag: ((TaskRef) -> Unit)?): AnnotatedString = buildAnnotatedString {
    var at = 0
    for ((range, ref) in TaskRef.findAll(text)) {
        append(text.substring(at, range.first))
        val c = ref.scheme.color()
        val style = SpanStyle(color = c, background = c.copy(alpha = 0.12f), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
        if (onTag != null) {
            withLink(LinkAnnotation.Clickable("ref:$ref", TextLinkStyles(style)) { onTag(ref) }) { append(ref.toString()) }
        } else {
            pushStyle(style)
            append(ref.toString())
            pop()
        }
        at = range.last + 1
    }
    append(text.substring(at))
}

/** What Claude is doing on a task, from its newest report about it. */
data class ClaudeState(val label: String, val color: Color)

fun Report.claudeState(p: Palette) = when (kind) {
    ReportKind.PROGRESS -> ClaudeState("Claude trabajando", p.accentText)
    ReportKind.QUESTION -> ClaudeState("Claude te pregunta", p.warning)
    ReportKind.BLOCKED -> ClaudeState("Claude bloqueado", p.destructive)
    ReportKind.DONE -> ClaudeState("Claude terminó", p.success)
}

/** One line under a task: Claude's mark, its state and the latest report title. */
@Composable
fun ClaudeLine(report: Report, now: Long, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val state = report.claudeState(p)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Icon(Sparkle, contentDescription = null, tint = ClaudeOrange, modifier = Modifier.size(12.dp))
        Text(
            "${state.label} · ${ago(report.at, now)}",
            style = Type.caption.copy(fontWeight = FontWeight.SemiBold),
            color = state.color,
            maxLines = 1,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/**
 * A quiet filter tile: the count large and light, the label in small caps underneath. Selected,
 * it turns to ink with white type; otherwise it is a translucent card with a hairline edge.
 */
@Composable
fun FilterTile(
    label: String,
    count: String,
    /** Share of these tasks already moving (in progress or review): a thin sepia line under the label. */
    moving: Float,
    selected: Boolean,
    /** The colour of the tasks behind this tile; selected, the tile fills with it a shade darker. */
    tint: Color,
    modifier: Modifier = Modifier,
    description: String = "$label: $count",
    onClick: () -> Unit,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    val bg by androidx.compose.animation.animateColorAsState(if (selected) androidx.compose.ui.graphics.lerp(tint, Color.Black, 0.22f) else p.cell.copy(alpha = 0.72f), label = "tile")
    val fg = if (selected) Color.White else p.label
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .height(72.dp)
            .clip(shape)
            .background(bg)
            .then(if (selected) Modifier else Modifier.border(0.5.dp, p.separator, shape))
            .semantics {
                role = Role.Tab
                this.selected = selected
                contentDescription = description
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(count, color = fg, fontSize = 26.sp, lineHeight = 28.sp, fontWeight = FontWeight.Light)
        // Shrinks to fit instead of cutting the word: fonts are wider on some platforms (iOS).
        androidx.compose.foundation.text.BasicText(
            label.uppercase(),
            style = Type.caption.copy(
                color = if (selected) Color.White.copy(alpha = 0.78f) else p.label2,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp,
            ),
            maxLines = 1,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = Type.caption.fontSize),
        )
        Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)).background(if (selected) Color.White.copy(alpha = 0.22f) else p.fill)) {
            Box(Modifier.fillMaxWidth(moving.coerceIn(0f, 1f)).height(2.dp).background(if (selected) Color.White.copy(alpha = 0.85f) else p.sepia))
        }
    }
}

/** One line of [FilterTile]s with even spacing. */
@Composable
fun FilterRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}
