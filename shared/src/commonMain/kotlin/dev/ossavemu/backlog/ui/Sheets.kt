package dev.ossavemu.backlog.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.Icons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.AuditEntry
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.Pending
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.ref
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskRow
import dev.ossavemu.backlog.core.TaskStore
import dev.ossavemu.backlog.core.stageOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Clock

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.grouped,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    ) { content() }
}

@Composable
fun TaskDetailSheet(row: TaskRow, reports: List<Report>, store: TaskStore, images: ImageLoader, photos: PhotoActions?, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val p = LocalPalette.current
    val item = row.item
    val uri = LocalUriHandler.current
    val copy = rememberCopyToClipboard()
    val record = LocalRecord.current
    var copied by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    var statuses by remember(item.id) { mutableStateOf<List<String>?>(null) }
    var statusError by remember(item.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(item.id) {
        runCatching { store.statuses(item) }
            .onSuccess { statuses = it }
            .onFailure { statusError = it.message }
    }
    val canCopy = row.pending != Pending.CREATING
    val onCopy = {
        copy(taskPrompt(item))
        record("copy_task_prompt", item.ref.toString())
        copied = true
    }
    val onOpen: (() -> Unit)? = item.url?.let { url -> { uri.openUri(url) } }
    Sheet(onDismiss) {
        Box {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = ActionBarSpace)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 12.dp)) {
                    SourceGlyph(item.source, 22.dp)
                    Spacer(Modifier.padding(4.dp))
                    Text(
                        listOfNotNull(item.source.label, item.id.takeIf { item.source == SourceKind.JIRA }).joinToString(" · "),
                        style = Type.footnote, color = p.label2,
                    )
                    Spacer(Modifier.padding(4.dp))
                    RefChip(item.ref)
                    Spacer(Modifier.weight(1f))
                    // Navigation-bar style buttons: found the moment the sheet opens.
                    HeaderButton(
                        icon = if (copied) Icons.Default.Check else Sparkle,
                        tint = if (copied) p.success else ClaudeOrange,
                        description = if (copied) "Copiado para Claude" else "Copiar para Claude",
                        enabled = canCopy,
                        onClick = onCopy,
                    )
                    onOpen?.let { HeaderButton(icon = OpenOutward, tint = p.accentText, description = "Abrir en Jira", onClick = it) }
                }
                Text(item.title, style = Type.title2, color = p.label, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))

                SectionHeader("Estado")
                GroupCard {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.status, style = Type.headline, color = p.label, modifier = Modifier.weight(1f))
                            StatusRail(stageOf(item.status), pending = row.pending != null, segment = 26.dp, thickness = 6.dp)
                        }
                        Spacer(Modifier.height(12.dp))
                        val loaded = statuses
                        when {
                            statusError != null -> Text("No se pudieron leer los estados: $statusError", style = Type.footnote, color = p.destructive)
                            loaded == null -> Text("Cargando estados…", style = Type.footnote, color = p.label2)
                            else -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                loaded.filter { it != item.status }.forEach { s ->
                                    Text(
                                        s,
                                        style = Type.subhead,
                                        color = p.accentText,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(p.fill)
                                            .clickable { store.move(item, s) }
                                            .padding(horizontal = 14.dp, vertical = 9.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                TaskContent(item, images, onOpen, photos)

                SectionHeader("Claude en esta tarea")
                GroupCard {
                    if (reports.isEmpty()) {
                        Text(
                            "Sin avances todavía. Toca «Copiar para Claude», pégalo en Remote Control y cada avance aparece aquí con el tag ${item.ref}.",
                            style = Type.subhead, color = p.label2, modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                        reports.take(8).forEachIndexed { i, r ->
                            if (i > 0) InsetDivider(16.dp)
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                ClaudeLine(r, now)
                                Text(taggedText(r.title, null), style = Type.body, color = p.label, modifier = Modifier.padding(top = 2.dp))
                                if (r.body.isNotBlank()) Text(r.body, style = Type.subhead, color = p.label2, maxLines = 4)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(22.dp))
                GroupCard { ActionRow("Eliminar tarea", p.destructive, onDelete) }
            }
            // Toolbar pinned over the content, like Mail's: the main action is always under the thumb.
            TaskActionBar(copied, canCopy, item.ref.toString(), onCopy, onOpen, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** Height the pinned [TaskActionBar] covers, so the last row can scroll clear of it. */
private val ActionBarSpace = 120.dp

@Composable
private fun TaskActionBar(copied: Boolean, canCopy: Boolean, tag: String, onCopy: () -> Unit, onOpen: (() -> Unit)?, modifier: Modifier) {
    val p = LocalPalette.current
    Column(
        modifier
            .fillMaxWidth()
            .background(p.grouped.copy(alpha = 0.96f))
            .drawBehind { drawLine(p.separator, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f) }
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
    ) {
        AnimatedVisibility(copied) {
            Text(
                "Pégalo en Remote Control: Claude recibe la tarea con su tag $tag.",
                style = Type.footnote, color = p.success,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActionPill(
                text = if (copied) "Copiado" else "Copiar para Claude",
                icon = if (copied) Icons.Default.Check else Sparkle,
                background = if (copied) p.success else ClaudeOrange,
                content = Color.White,
                enabled = canCopy,
                modifier = Modifier.weight(1f),
                onClick = onCopy,
            )
            onOpen?.let { ActionPill(text = "Jira", icon = OpenOutward, background = p.fill, content = p.accentText, onClick = it) }
        }
    }
}

/** A 36 dp circular icon button for the sheet's top-right corner, as in an iOS sheet. */
@Composable
private fun HeaderButton(icon: ImageVector, tint: Color, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(start = 8.dp)
            .size(36.dp)
            .clip(CircleShape)
            .background(p.fill)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) tint else p.label2, modifier = Modifier.size(18.dp))
    }
}

/** An arrow leaving a box: "opens outside the app". */
private val OpenOutward: ImageVector by lazy {
    ImageVector.Builder("OpenOutward", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f)
            moveTo(20f, 4f); lineTo(11f, 13f)
            moveTo(18f, 14f); lineTo(18f, 19f); quadTo(18f, 20f, 17f, 20f); lineTo(5f, 20f); quadTo(4f, 20f, 4f, 19f)
            lineTo(4f, 7f); quadTo(4f, 6f, 5f, 6f); lineTo(10f, 6f)
        }
    }.build()
}

/** A capsule button for the sheet's header actions: 44 dp tall, icon and label centered. */
@Composable
private fun ActionPill(
    text: String,
    icon: ImageVector?,
    background: Color,
    content: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(if (enabled) background else background.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = content, modifier = Modifier.size(17.dp).padding(end = 1.dp)) }
        if (icon != null) Spacer(Modifier.width(7.dp))
        Text(text, style = Type.headline, color = content, maxLines = 1)
    }
}

/** Description, facts and discussion: everything the source knows about the task, selectable. */
@Composable
private fun TaskContent(item: TaskItem, images: ImageLoader, onOpen: (() -> Unit)?, photos: PhotoActions?) {
    val p = LocalPalette.current
    if (item.description.isNotBlank()) {
        SectionHeader("Descripción")
        GroupCard {
            SelectionContainer { Text(item.description, style = Type.body, color = p.label, modifier = Modifier.padding(16.dp)) }
        }
    }
    AttachmentsSection(item.attachments, images, onOpenFile = onOpen, photos = photos)
    if (item.fields.isNotEmpty()) {
        SectionHeader("Detalles")
        GroupCard {
            item.fields.forEachIndexed { i, f ->
                if (i > 0) InsetDivider(16.dp)
                Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp)) {
                    Text(f.label, style = Type.subhead, color = p.label2, modifier = Modifier.width(104.dp))
                    SelectionContainer(Modifier.weight(1f)) { Text(f.value, style = Type.subhead, color = p.label) }
                }
            }
        }
    }
    if (item.comments.isNotEmpty()) {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        SectionHeader("Comentarios (${item.comments.size})")
        GroupCard {
            // Newest first: the latest word on the task is what matters most.
            item.comments.asReversed().forEachIndexed { i, c ->
                if (i > 0) InsetDivider(16.dp)
                Column(Modifier.padding(horizontal = 16.dp, vertical = 11.dp)) {
                    Text("${c.author} · ${ago(c.at, now)}", style = Type.footnote, color = p.label2)
                    SelectionContainer { Text(c.body, style = Type.subhead, color = p.label, modifier = Modifier.padding(top = 3.dp)) }
                }
            }
        }
    }
}

@Composable
fun ConfirmJiraDelete(item: TaskItem, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.cell,
        title = { Text("¿Eliminar ${item.id} en Jira?", style = Type.headline, color = p.label) },
        text = {
            Text(
                "«${item.title}» se eliminará para todo el equipo, con sus comentarios y adjuntos. No se puede deshacer.",
                style = Type.subhead, color = p.label,
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Eliminar", style = Type.headline, color = p.destructive) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar", style = Type.body, color = p.accentText) } },
    )
}

@Composable
internal fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    secret: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
) {
    val p = LocalPalette.current
    TextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder, style = Type.body, color = p.label2) },
        textStyle = Type.body.copy(color = p.label),
        singleLine = singleLine,
        minLines = minLines,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(capitalization = if (secret) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, imeAction = if (singleLine) ImeAction.Next else ImeAction.Default),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            cursorColor = p.accent,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateTaskSheet(initial: SourceKind, onDismiss: () -> Unit, onCreate: (SourceKind, NewTask) -> Unit) {
    val p = LocalPalette.current
    var title by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var dueOffset by remember { mutableStateOf<Int?>(null) }
    var target by remember { mutableStateOf(initial) }
    Sheet(onDismiss) {
        Column(Modifier.padding(bottom = 28.dp)) {
            Text("Nueva tarea", style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            Spacer(Modifier.height(14.dp))
            GroupCard {
                Field(title, { title = it }, "Título")
                InsetDivider(16.dp)
                Field(notes, { notes = it }, "Notas", singleLine = false, minLines = 3)
            }
            SectionHeader("Vence")
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(null to "Sin fecha", 0 to "Hoy", 1 to "Mañana", 7 to "En 7 días").forEach { (offset, label) ->
                    val on = dueOffset == offset
                    Text(
                        label,
                        style = Type.subhead,
                        color = if (on) p.label else p.label2,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (on) p.elevated else p.cell)
                            .clickable { dueOffset = offset }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            SectionHeader("Guardar en")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                SourceKind.entries.forEachIndexed { i, k ->
                    SegmentedButton(
                        selected = target == k,
                        onClick = { target = k },
                        shape = SegmentedButtonDefaults.itemShape(i, SourceKind.entries.size),
                        icon = {},
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = p.cell,
                            activeContentColor = p.label,
                            inactiveContainerColor = p.fill,
                            inactiveContentColor = p.label2,
                            activeBorderColor = p.separator,
                            inactiveBorderColor = p.separator,
                        ),
                    ) { Text(k.label, style = Type.subhead) }
                }
            }
            if (target == SourceKind.JIRA) {
                Text(
                    "Se creará en Jira, asignada a ti. El equipo la verá.",
                    style = Type.footnote, color = p.label2,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
            PrimaryButton("Agregar", enabled = title.isNotBlank(), modifier = Modifier.padding(horizontal = 16.dp)) {
                val dueAt = dueOffset?.let { Clock.System.now().toEpochMilliseconds() + it * dev.ossavemu.backlog.core.DAY_MILLIS }
                onCreate(target, NewTask(title.trim(), notes.trim(), dueAt))
            }
        }
    }
}

@Composable
fun SettingsSheet(container: BacklogContainer, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf(container.settings.load()) }
    Sheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
            Text("Ajustes", style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            SectionHeader("Jira")
            GroupCard {
                Field(s.jiraBaseUrl, { s = s.copy(jiraBaseUrl = it) }, "https://tu-sitio.atlassian.net")
                InsetDivider(16.dp)
                Field(s.jiraEmail, { s = s.copy(jiraEmail = it) }, "Correo")
                InsetDivider(16.dp)
                Field(s.jiraToken, { s = s.copy(jiraToken = it) }, "API token", secret = true)
                InsetDivider(16.dp)
                Field(s.jiraProject, { s = s.copy(jiraProject = it) }, "Proyecto (SCRUM)")
                InsetDivider(16.dp)
                Field(s.jiraJql, { s = s.copy(jiraJql = it) }, "JQL", singleLine = false)
            }
            SectionHeader("Mac (hub)")
            GroupCard {
                Field(s.macToken, { s = s.copy(macToken = it) }, "Token del celular", secret = true)
            }
            Text(
                "Se guardan solo en este dispositivo. El Mac se encuentra solo en tu Wi-Fi.",
                style = Type.footnote, color = p.label2,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            )
            RemoteSection(
                s, container,
                onToggle = { s = s.copy(remoteOn = it) },
                onPaired = { fresh -> s = s.copy(remoteOn = fresh.remoteOn, remoteUrl = fresh.remoteUrl, remoteKey = fresh.remoteKey) },
            )
            Spacer(Modifier.height(10.dp))
            PrimaryButton("Guardar", modifier = Modifier.padding(horizontal = 16.dp)) {
                scope.launch { container.saveSettings(s) }
                onDismiss()
            }
        }
    }
}

/**
 * Away from home: off by default. Switched on, the user pastes the link the hub wrote
 * (address plus key) and the phone pairs by reaching the Mac through it.
 */
@Composable
private fun RemoteSection(s: AppSettings, container: BacklogContainer, onToggle: (Boolean) -> Unit, onPaired: (AppSettings) -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    SectionHeader("Fuera de casa")
    GroupCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Conectar por Cloudflare", style = Type.body, color = p.label)
                Text(
                    if (s.remoteOn && s.remoteUrl.isNotBlank()) "Emparejado con ${s.remoteUrl.removePrefix("https://")}" else "Si no, solo en tu Wi-Fi",
                    style = Type.footnote, color = p.label2,
                )
            }
            AppSwitch(s.remoteOn, enabled = !busy, onChange = onToggle)
        }
        if (s.remoteOn) {
            InsetDivider(16.dp)
            Field(link, { link = it; problem = null }, "Link del túnel (https://…#k=…)", secret = true)
            InsetDivider(16.dp)
            Text(
                if (busy) "Emparejando…" else "Emparejar",
                style = Type.headline,
                color = if (link.isBlank() || busy) p.label2 else p.accentText,
                modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = link.isNotBlank() && !busy) {
                        busy = true
                        problem = null
                        scope.launch {
                            problem = container.pairRemote(link)
                            busy = false
                            if (problem == null) {
                                link = ""
                                onPaired(container.settings.load())
                            }
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
    problem?.let { Text(it, style = Type.footnote, color = p.destructive, modifier = Modifier.padding(horizontal = 32.dp, vertical = 6.dp)) }
}

/** Asks once whether to connect this phone through the computer's Cloudflare tunnel. */
@Composable
fun RemoteOfferDialog(onYes: () -> Unit, onNo: () -> Unit) {
    val p = LocalPalette.current
    AlertDialog(
        onDismissRequest = onNo,
        containerColor = p.elevated,
        title = { Text("¿Conectar fuera de casa?", style = Type.headline, color = p.label) },
        text = {
            Text(
                "Tu computador ofrece un túnel de Cloudflare para usar la app cuando no estés en tu Wi-Fi. En casa se sigue usando el Wi-Fi.",
                style = Type.subhead, color = p.label2,
            )
        },
        confirmButton = {
            Text(
                "Conectar", style = Type.headline, color = p.accentText,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onYes).padding(horizontal = 12.dp, vertical = 10.dp),
            )
        },
        dismissButton = {
            Text(
                "Ahora no", style = Type.body, color = p.label2,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onNo).padding(horizontal = 12.dp, vertical = 10.dp),
            )
        },
    )
}

@Composable
fun AuditSheet(audit: AuditLog, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    var entries by remember { mutableStateOf<List<AuditEntry>?>(null) }
    LaunchedEffect(Unit) {
        audit.record("APP", "audit_viewed")
        entries = audit.latest(500)
    }
    val now = remember { Clock.System.now().toEpochMilliseconds() }
    Sheet(onDismiss) {
        Column(Modifier.padding(bottom = 20.dp)) {
            Text("Auditoría del celular", style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            Text("Solo lectura. Cada acción de la app queda aquí.", style = Type.footnote, color = p.label2, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            Spacer(Modifier.height(8.dp))
            val list = entries
            if (list == null) {
                Text("Cargando…", style = Type.body, color = p.label2, modifier = Modifier.padding(20.dp))
            } else {
                GroupCard(Modifier.heightIn(max = 560.dp)) {
                    LazyColumn {
                        items(list, key = { it.id }) { e ->
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "${e.action}",
                                        style = Type.headline,
                                        color = if (e.outcome == "ok") p.label else p.destructive,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(ago(e.at, now), style = Type.footnote, color = p.label2)
                                }
                                Text("${e.source} · ${e.actor}", style = Type.footnote, color = p.label2)
                                listOfNotNull(e.target, e.detail, e.error).forEach {
                                    Text(it, style = Type.footnote, color = if (it == e.error) p.destructive else p.label2, maxLines = 3)
                                }
                            }
                            InsetDivider(16.dp)
                        }
                    }
                }
            }
        }
    }
}

/** Outlined capsule used for small secondary actions. */
@Composable
fun Capsule(text: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Text(
        text,
        style = Type.subhead,
        color = p.accentText,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, p.separator, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
