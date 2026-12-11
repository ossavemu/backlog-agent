package dev.ossavemu.backlog.ui

import androidx.compose.animation.animateContentSize
import dev.ossavemu.backlog.core.PICK_MAX_BYTES
import dev.ossavemu.backlog.core.label
import dev.ossavemu.backlog.core.sizeLabel
import dev.ossavemu.backlog.core.fileProblem
import dev.ossavemu.backlog.core.MailFile
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.border
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.ChatEntry
import dev.ossavemu.backlog.core.ChatRole
import dev.ossavemu.backlog.core.DraftState
import dev.ossavemu.backlog.core.MailDraft
import dev.ossavemu.backlog.core.Recipient
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Correo: a chatroom with Haiku that drafts emails; only the Enviar button sends. Opens with the fingerprint. */
@Composable
fun MailScreen(container: BacklogContainer) {
    val unlocked by container.mailUnlocked.collectAsState()
    // Leaving the tab locks it again: the keys leave memory.
    DisposableEffect(Unit) { onDispose { container.lockMail() } }
    if (unlocked) MailChatView(container) else MailLocked(container)
}

/**
 * The locked mail screen is a single fingerprint mark. Tap it to open; while the fingerprint and the
 * keys are being checked a sepia ring runs around it. Long-press offers to forget the keys.
 */
@Composable
private fun MailLocked(container: BacklogContainer) {
    val p = LocalPalette.current
    val fingerprint = rememberFingerprint()?.takeIf { container.mailVault.supported }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var forgetting by remember { mutableStateOf(false) }
    val hasKeys = container.mailVault.hasKeys

    fun open() {
        val f = fingerprint ?: return
        if (busy) return
        scope.launch {
            busy = true
            error = null
            try {
                when (f(if (hasKeys) "Abrir Correo" else "Guardar las llaves de correo")) {
                    FingerprintResult.OK -> if (hasKeys) container.unlockMail() else container.fetchMailKeys()
                    FingerprintResult.CANCELLED -> Unit
                    FingerprintResult.UNAVAILABLE -> error = "No hay huella disponible."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                busy = false
            }
        }
    }

    Box(Modifier.fillMaxSize().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(132.dp).clip(CircleShape)
                    .combinedClickable(
                        enabled = fingerprint != null,
                        onClickLabel = if (hasKeys) "Abrir Correo con huella" else "Traer las llaves del Mac con huella",
                        onLongClickLabel = "Olvidar las llaves",
                        onLongClick = { if (hasKeys) forgetting = true },
                        onClick = ::open,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val ink = if (fingerprint == null) p.label2 else p.label
                val ring = p.sepia
                val track = p.separator
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 1.5.dp.toPx()
                    drawCircle(track, radius = size.minDimension / 2 - stroke, style = Stroke(stroke))
                    drawFingerprint(ink, if (busy) ring else ink)
                }
                // Animates only while checking, so the idle screen costs nothing per frame.
                if (busy) BusyRing(ring)
            }
            Spacer(Modifier.height(18.dp))
            val line = when {
                forgetting -> null
                error != null -> error
                fingerprint == null -> "Necesitas Android 11 y una huella registrada."
                !hasKeys -> "Primera vez: el Mac debe estar encendido."
                else -> null
            }
            Box(Modifier.height(40.dp).padding(horizontal = 40.dp), contentAlignment = Alignment.TopCenter) {
                if (forgetting) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Text("Olvidar llaves", style = Type.footnote, color = p.destructive, modifier = Modifier.clickable { forgetting = false; container.forgetMailKeys() }.padding(6.dp))
                        Text("Cancelar", style = Type.footnote, color = p.label2, modifier = Modifier.clickable { forgetting = false }.padding(6.dp))
                    }
                } else if (line != null) {
                    Text(line, style = Type.footnote, color = if (error != null) p.destructive else p.label2, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun BusyRing(color: Color) {
    val spin = rememberInfiniteTransition(label = "unlock")
    val sweep by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "sweep")
    Canvas(Modifier.fillMaxSize()) {
        val stroke = 1.5.dp.toPx()
        drawArc(color, sweep - 90f, 70f, false, topLeft = Offset(stroke, stroke), size = Size(size.width - 2 * stroke, size.height - 2 * stroke), style = Stroke(stroke * 1.6f, cap = StrokeCap.Round))
    }
}

/** A fingerprint drawn as nested open arcs, centred in the canvas; the inner whorl takes [core]. */
private fun DrawScope.drawFingerprint(ink: Color, core: Color) {
    val stroke = 2.2.dp.toPx()
    val c = center
    val gap = 6.dp.toPx()
    // Each ridge: radius step, start angle and sweep; open at the bottom like a real print.
    val ridges = listOf(
        Triple(1, 200f, 140f),
        Triple(2, 165f, 210f),
        Triple(3, 150f, 240f),
        Triple(4, 140f, 260f),
        Triple(5, 155f, 230f),
        Triple(6, 185f, 170f),
    )
    ridges.forEachIndexed { i, (k, start, sweepDeg) ->
        val r = gap * k
        drawArc(
            if (i < 2) core else ink, start, sweepDeg, false,
            topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2, r * 2),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
    drawLine(core, Offset(c.x, c.y - gap * 0.4f), Offset(c.x, c.y + gap * 1.2f), stroke, cap = StrokeCap.Round)
}

