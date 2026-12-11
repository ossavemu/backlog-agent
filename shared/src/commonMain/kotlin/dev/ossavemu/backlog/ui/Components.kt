package dev.ossavemu.backlog.ui

import androidx.compose.material.icons.filled.Notifications
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ossavemu.backlog.core.Notice
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.Stage
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The signature element: four capsules that say where a task sits in its flow. Each step deepens
 * the sepia; done turns the whole rail ink-black. A change in flight makes the leading capsule breathe.
 */
@Composable
fun StatusRail(stage: Stage, pending: Boolean, modifier: Modifier = Modifier, segment: Dp = 11.dp, thickness: Dp = 4.dp) {
    val p = LocalPalette.current
    val filled = stage.ordinal + 1
    val shades = listOf(p.sepiaSoft, androidx.compose.ui.graphics.lerp(p.sepiaSoft, p.sepia, 0.55f), p.sepia, p.sepiaDeep)
    // Read in the draw phase only, so the breathing redraws one capsule instead of recomposing the row.
    val pulse: () -> Float = if (pending) {
        val t = rememberInfiniteTransition(label = "rail")
        val a = t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "pulse")
        ({ a.value })
    } else {
        { 1f }
    }
    val label = stage.label()
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier.semantics { contentDescription = "Etapa: $label" + if (pending) ", guardando" else "" },
    ) {
        repeat(Stage.entries.size) { i ->
            Box(
                Modifier
                    .width(segment)
                    .height(thickness)
                    .clip(CircleShape)
                    .graphicsLayer { if (pending && i == filled - 1) alpha = pulse() }
                    .background(
                        when {
                            stage == Stage.DONE -> p.label
                            i < filled -> shades[i]
                            else -> p.fill
                        },
                    ),
            )
        }
    }
}

@Composable
fun SourceGlyph(kind: SourceKind, size: Dp = 28.dp) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(kind.tint()),
    ) {
        Text(kind.monogram(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.5f).sp)
    }
}

/** iOS inset-grouped card: rows separated by hairlines indented past the leading glyph. */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(CardRadius))
            .background(p.cell),
        content = content,
    )
}

/**
 * One row's slice of a grouped card, for lazy lists: round corners only at the group's ends and a
 * divider above every row but the first. Looks like [GroupCard] but lets each row be its own item.
 */
@Composable
fun CardSlice(first: Boolean, last: Boolean, modifier: Modifier = Modifier, divider: Dp = 56.dp, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    val top = if (first) CardRadius else 0.dp
    val bottom = if (last) CardRadius else 0.dp
    Column(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
            .background(p.cell),
    ) {
        if (!first) InsetDivider(divider)
        content()
    }
}

private val CardRadius = 14.dp

@Composable
fun InsetDivider(start: Dp = 56.dp) {
    HorizontalDivider(Modifier.padding(start = start), thickness = 0.5.dp, color = LocalPalette.current.separator)
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = Type.sectionHeader,
        color = LocalPalette.current.label2,
        modifier = modifier.padding(start = 32.dp, end = 32.dp, top = 22.dp, bottom = 7.dp),
    )
}

private const val AUDIT_HOLD_MILLIS = 5_000L

/** Tap opens Settings; holding for 5 seconds opens the local audit log. */
@Composable
fun SettingsButton(onTap: () -> Unit, onHold: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val up = withTimeoutOrNull(AUDIT_HOLD_MILLIS) { waitForUpOrCancellation() }
                    if (up == null) onHold() else onTap()
                }
            },
    ) {
        Icon(Icons.Default.Settings, "Ajustes", tint = LocalPalette.current.accentText)
    }
}

/** Eventos, beside the gear: a bell with the unread count in sepia. */
@Composable
fun EventsButton(unread: Int, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = "Abrir Eventos", onClick = onClick)
            .semantics { contentDescription = if (unread > 0) "Eventos, $unread sin leer" else "Eventos" },
    ) {
        Icon(Icons.Default.Notifications, contentDescription = null, tint = p.accentText)
        if (unread > 0) {
            Text(
                if (unread > 99) "99+" else "$unread",
                style = Type.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 2.dp).clip(CircleShape).background(p.sepia).padding(horizontal = 5.dp),
            )
        }
    }
}

/** A small toast capsule at the bottom left, beside the + button. Undo notices offer the action; errors stay longer. */
@Composable
fun NoticeBar(notice: Notice?, onUndo: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    LaunchedEffect(notice?.id) {
        if (notice != null) {
            delay(if (notice.isError) 7_000 else 5_000)
            onDismiss()
        }
    }
    AnimatedVisibility(
        visible = notice != null,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = modifier,
    ) {
        val n = notice ?: return@AnimatedVisibility
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(p.inverse)
                .clickable(onClick = onDismiss)
                .padding(start = 14.dp, end = if (n.canUndo) 6.dp else 14.dp, top = 8.dp, bottom = 8.dp),
        ) {
            if (n.isError) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(p.destructive))
                Spacer(Modifier.width(8.dp))
            }
            Text(n.message, style = Type.footnote, color = p.onInverse, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (n.canUndo) {
                Text(
                    "Deshacer",
                    style = Type.footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    color = p.inverseAccent,
                    modifier = Modifier.padding(start = 8.dp).clip(CircleShape).clickable(onClick = onUndo).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** Primary filled button with an iOS-like capsule shape and a 50 dp height. */
@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) p.accent else p.fill)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(text, style = Type.headline, color = if (enabled) Color.White else p.label2, textAlign = TextAlign.Center)
    }
}

/** A tappable row inside a [GroupCard], 44 dp minimum. */
@Composable
fun ActionRow(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text,
        style = Type.body,
        color = color,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp),
    )
}

fun ago(at: Long, now: Long): String {
    val s = ((now - at) / 1000).coerceAtLeast(0)
    return when {
        s < 10 -> "ahora"
        s < 60 -> "hace ${s}s"
        s < 3600 -> "hace ${s / 60} min"
        s < 86_400 -> "hace ${s / 3600} h"
        else -> "hace ${s / 86_400} d"
    }
}

/** iOS-proportioned switch (51 x 31): green track when on, gray when off, white thumb. */
@Composable
fun AppSwitch(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val p = LocalPalette.current
    val offset by animateDpAsState(if (checked) 22.dp else 2.dp, label = "thumb")
    val track by animateColorAsState(if (checked) p.success else p.fill, label = "track")
    Box(
        Modifier
            .padding(start = 12.dp)
            .width(51.dp)
            .height(31.dp)
            .clip(CircleShape)
            .background(track)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled) { onChange(!checked) }
            .semantics {
                contentDescription = if (checked) "Activa" else "Pausada"
                role = Role.Switch
            },
    ) {
        Box(
            Modifier
                .padding(start = offset, top = 2.dp)
                .size(27.dp)
                .shadow(2.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

fun Stage.label() = when (this) {
    Stage.TODO -> "Por hacer"
    Stage.DOING -> "En curso"
    Stage.REVIEW -> "En revisión"
    Stage.DONE -> "Finalizado"
}

/** Text color for a status word, so "En revisión" reads differently from "En curso" at a glance. */
fun Stage.color(p: Palette) = when (this) {
    Stage.TODO -> p.label2
    Stage.DOING -> p.sepia
    Stage.REVIEW -> p.sepiaDeep
    Stage.DONE -> p.label
}
