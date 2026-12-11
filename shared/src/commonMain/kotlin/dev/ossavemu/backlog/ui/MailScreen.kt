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

@Composable
private fun MailChatView(container: BacklogContainer) {
    val p = LocalPalette.current
    val chat by container.mailChat.state.collectAsState()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var files by remember { mutableStateOf(listOf<MailFile>()) }
    var pickNote by remember { mutableStateOf<String?>(null) }
    val pickDocuments = rememberDocumentPicker { picked ->
        files = files + picked.files
        pickNote = picked.tooBig.takeIf { it.isNotEmpty() }?.let { "No cargué ${it.joinToString(", ")}: pesa más de ${sizeLabel(PICK_MAX_BYTES)}." }
    }
    var styleOpen by remember { mutableStateOf(false) }
    val style by container.mailStyle.collectAsState()
    // First unlock: learn the style from the sent mail in the background; quietly retried next time if the mailbox is not readable yet.
    LaunchedEffect(Unit) {
        if (style.isBlank() && !container.learningStyle.value) {
            try {
                container.learnMailStyle()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Shown in the Estilo sheet when the user opens it; the chat works without a style.
            }
        }
    }
    val macOk by container.macMailbox.collectAsState()
    LaunchedEffect(Unit) { container.checkMac() }
    val list = rememberLazyListState()
    LaunchedEffect(chat.entries.size, chat.thinking) {
        val last = chat.entries.size + (if (chat.thinking) 1 else 0)
        if (last > 0) list.animateScrollToItem(last - 1)
    }
    // The composer rides the keyboard; without it, it sits above the floating tab bar.
    val density = LocalDensity.current
    val ime = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val nav = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val bottom = maxOf(ime, nav) + 8.dp

    Column(Modifier.fillMaxSize().padding(bottom = bottom)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            HeaderText("Estilo") { styleOpen = true }
            HeaderText("Nuevo") { scope.launch { container.mailChat.reset() } }
            HeaderText("Bloquear") { container.lockMail() }
        }
        if (macOk == false) {
            Text(
                "Mac desconectado: no puedo revisar tus correos. Busco personas solo en el directorio.",
                style = Type.footnote, color = p.onInverse,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(p.inverse).padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (chat.entries.isEmpty()) {
                item { Hint() }
            }
            items(chat.entries, key = { it.id }) { e ->
                Bubble(
                    e,
                    onSend = { scope.launch { container.mailChat.send(e.id) } },
                    onDiscard = { scope.launch { container.mailChat.discard(e.id) } },
                    onRemoveAttachment = { fileId -> scope.launch { container.mailChat.removeAttachment(e.id, fileId) } },
                )
            }
            if (chat.thinking) item { Typing(chat.activity) }
        }
        pickNote?.let { Text(it, style = Type.footnote, color = p.destructive, modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)) }
        if (files.isNotEmpty()) {
            FileTray(
                files,
                onChange = { changed -> files = files.map { if (it.id == changed.id) changed else it } },
                onRemove = { gone -> files = files.filterNot { it.id == gone.id } },
            )
        }
        Composer(
            input,
            onChange = { input = it },
            enabled = !chat.thinking,
            hasFiles = files.isNotEmpty(),
            filesReady = files.all { fileProblem(it) == null },
            onAttach = pickDocuments?.let { pick -> { pickNote = null; pick() } },
            onSend = {
                val text = input
                val sending = files
                input = ""
                files = emptyList()
                pickNote = null
                scope.launch { container.mailChat.say(text, sending) }
            },
        )
    }
    if (styleOpen) StyleSheet(container, onDismiss = { styleOpen = false })
}

@Composable
private fun HeaderText(text: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Text(text, style = Type.body, color = p.accentText, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp))
}

@Composable
private fun Hint() {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("¿A quién le escribimos?", style = Type.headline, color = p.label)
        Text(
            "Ejemplo: «escríbele a ana@ejemplo.com que el informe sale el viernes, tono formal». Haiku aprende los contactos de los correos que envías.",
            style = Type.footnote, color = p.label2, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun Typing(activity: String?) {
    val p = LocalPalette.current
    Text(activity ?: "Haiku está escribiendo…", style = Type.footnote, color = p.label2, modifier = Modifier.padding(start = 8.dp))
}

@Composable
private fun Bubble(e: ChatEntry, onSend: () -> Unit, onDiscard: () -> Unit, onRemoveAttachment: (String) -> Unit) {
    val p = LocalPalette.current
    when (e.role) {
        ChatRole.NOTE -> Text(e.text, style = Type.footnote, color = p.destructive, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        ChatRole.ME -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Column(
                Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(p.accent).padding(horizontal = 14.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (e.text.isNotEmpty()) Text(e.text, style = Type.body, color = Color.White)
                e.files.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Paperclip, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
                        Text(
                            "${f.name} · " + listOfNotNull("analizar".takeIf { f.analyze }, "adjuntar".takeIf { f.attach }).joinToString(" y "),
                            style = Type.footnote, color = Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }
        ChatRole.HAIKU -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
            Text(
                e.text, style = Type.body, color = p.label,
                modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)).background(p.cell).padding(horizontal = 14.dp, vertical = 9.dp),
            )
            e.draft?.let { d ->
                Spacer(Modifier.height(6.dp))
                DraftCard(d, e.attachments, e.draftState ?: DraftState.PROPOSED, e.draftError, onSend, onDiscard, onRemoveAttachment)
            }
        }
    }
}

private fun List<Recipient>.label() = joinToString(", ") { if (it.name.isBlank()) it.email else "${it.name} <${it.email}>" }

/** The email as it will go out, with the only button that sends it. */
@Composable
private fun DraftCard(
    d: MailDraft,
    attachments: List<MailFile>,
    state: DraftState,
    error: String?,
    onSend: () -> Unit,
    onDiscard: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
) {
    val p = LocalPalette.current
    val faded = state == DraftState.REPLACED || state == DraftState.DISCARDED
    Column(
        Modifier.fillMaxWidth().animateContentSize().clip(RoundedCornerShape(16.dp)).background(p.cell)
            .semantics { contentDescription = "Borrador de correo para ${d.to.label()}" }
            .padding(14.dp),
    ) {
        DraftLine("Para", d.to.label(), faded)
        if (d.cc.isNotEmpty()) DraftLine("CC", d.cc.label(), faded)
        DraftLine("Asunto", d.subject, faded)
        Spacer(Modifier.height(8.dp))
        Text(d.body, style = Type.subhead, color = if (faded) p.label2 else p.label)
        if (attachments.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            attachments.forEach { f ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp)).background(p.fill).padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    Icon(Paperclip, contentDescription = null, tint = p.label2, modifier = Modifier.size(14.dp))
                    Text(f.label(), style = Type.footnote, color = if (faded) p.label2 else p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(start = 6.dp))
                    if (state == DraftState.PROPOSED) {
                        Text(
                            "Quitar", style = Type.footnote, color = p.label2,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Quitar ${f.name} del correo") { onRemoveAttachment(f.id) }.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
        error?.let { Text(it, style = Type.footnote, color = p.destructive, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(10.dp))
        when (state) {
            DraftState.PROPOSED -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Enviar", style = Type.headline, color = Color.White,
                    modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(p.accent).clickable(onClick = onSend).padding(horizontal = 22.dp, vertical = 9.dp),
                )
                Text("Descartar", style = Type.body, color = p.label2, modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onDiscard).padding(horizontal = 12.dp, vertical = 9.dp))
            }
            DraftState.SENDING -> Text("Enviando…", style = Type.headline, color = p.label2)
            DraftState.SENT -> Text("Enviado", style = Type.headline.copy(fontWeight = FontWeight.Bold), color = p.success)
            DraftState.DISCARDED -> Text("Descartado", style = Type.footnote, color = p.label2)
            DraftState.REPLACED -> Text("Reemplazado por el borrador nuevo", style = Type.footnote, color = p.label2)
        }
    }
}

@Composable
private fun DraftLine(label: String, value: String, faded: Boolean) {
    val p = LocalPalette.current
    Row(Modifier.padding(vertical = 2.dp)) {
        Text("$label:", style = Type.footnote, color = p.label2, modifier = Modifier.widthIn(min = 52.dp))
        Text(value, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = if (faded) p.label2 else p.label)
    }
}

@Composable
private fun Composer(
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    hasFiles: Boolean,
    filesReady: Boolean,
    onAttach: (() -> Unit)?,
    onSend: () -> Unit,
) {
    val p = LocalPalette.current
    val ready = enabled && (value.isNotBlank() || hasFiles) && filesReady
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
        if (onAttach != null) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).clickable(enabled = enabled, onClickLabel = "Adjuntar documentos", onClick = onAttach),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Paperclip, contentDescription = "Adjuntar documentos", tint = p.label, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.size(4.dp))
        }
        TextField(
            value = value,
            onValueChange = onChange,
            placeholder = { Text("Escríbele a…", style = Type.body, color = p.label2) },
            textStyle = Type.body.copy(color = p.label),
            maxLines = 5,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = p.cell,
                unfocusedContainerColor = p.cell,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = p.accent,
            ),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.size(8.dp))
        Box(
            Modifier.size(46.dp).clip(CircleShape).background(if (ready) p.accent else p.fill)
                .clickable(enabled = ready, onClick = onSend)
                .semantics { contentDescription = "Enviar mensaje a Haiku" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = if (ready) Color.White else p.label2, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * The files picked for the next message. Each says, with two toggles, whether Haiku reads it, the
 * email carries it, or both; a file that cannot go as chosen says why and holds the send button.
 */
@Composable
private fun FileTray(files: List<MailFile>, onChange: (MailFile) -> Unit, onRemove: (MailFile) -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        files.forEach { f ->
            val problem = fileProblem(f)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.cell).padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Paperclip, contentDescription = null, tint = p.label2, modifier = Modifier.size(16.dp))
                    Text(f.name, style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 6.dp))
                    Text(sizeLabel(f.size), style = Type.footnote, color = p.label2)
                    Text(
                        "Quitar", style = Type.footnote, color = p.label2,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Quitar ${f.name}") { onRemove(f) }.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Toggle("Analizar", f.analyze, enabled = f.kind != null) { onChange(f.with(analyze = it)) }
                    Toggle("Adjuntar", f.attach, enabled = true) { onChange(f.with(attach = it)) }
                }
                problem?.let { Text(it, style = Type.footnote, color = p.destructive, modifier = Modifier.padding(top = 4.dp, end = 8.dp)) }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Text(
        label,
        style = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
        color = when {
            !enabled -> p.label2.copy(alpha = 0.5f)
            on -> Color.White
            else -> p.label
        },
        modifier = Modifier
            .clip(CircleShape)
            .background(if (on && enabled) p.label else Color.Transparent)
            .border(1.dp, if (on && enabled) p.label else p.separator, CircleShape)
            .toggleable(value = on, enabled = enabled, role = Role.Checkbox, onValueChange = onToggle)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

/** Material's attach_file glyph. */
private val Paperclip: ImageVector by lazy {
    ImageVector.Builder("Paperclip", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(
            addPathNodes("M16.5,6v11.5c0,2.21 -1.79,4 -4,4s-4,-1.79 -4,-4V5c0,-1.38 1.12,-2.5 2.5,-2.5s2.5,1.12 2.5,2.5v10.5c0,0.55 -0.45,1 -1,1s-1,-0.45 -1,-1V6H10v9.5c0,1.38 1.12,2.5 2.5,2.5s2.5,-1.12 2.5,-2.5V5c0,-2.21 -1.79,-4 -4,-4S7,2.79 7,5v12.5c0,3.04 2.46,5.5 5.5,5.5s5.5,-2.46 5.5,-5.5V6h-1.5z"),
            fill = SolidColor(Color.Black),
        )
    }.build()
}

/** The style guide the agent writes with, learned from the user's sent mail, and the way to relearn it. */
@Composable
private fun StyleSheet(container: BacklogContainer, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val style by container.mailStyle.collectAsState()
    val learning by container.learningStyle.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    Sheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Text("Tu estilo", style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                "Haiku lo aprende de tus últimos correos enviados y escribe así. Solo guarda el estilo, nunca el contenido ni a quién escribiste.",
                style = Type.subhead, color = p.label2, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            )
            SectionHeader("Guía")
            GroupCard {
                Text(
                    style.ifBlank { "Aún no lo conoce. Necesita poder leer tus correos enviados (el permiso de lectura de tu buzón)." },
                    style = Type.subhead, color = if (style.isBlank()) p.label2 else p.label, modifier = Modifier.padding(16.dp),
                )
            }
            error?.let { Text(it, style = Type.footnote, color = p.destructive, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp)) }
            Spacer(Modifier.height(18.dp))
            PrimaryButton(if (learning) "Leyendo tus correos…" else if (style.isBlank()) "Aprender mi estilo" else "Volver a aprender", enabled = !learning, modifier = Modifier.padding(horizontal = 16.dp)) {
                scope.launch {
                    error = null
                    try {
                        container.learnMailStyle()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: e.toString()
                    }
                }
            }
        }
    }
}
