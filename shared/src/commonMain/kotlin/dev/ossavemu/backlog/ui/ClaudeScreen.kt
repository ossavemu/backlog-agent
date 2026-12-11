package dev.ossavemu.backlog.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.Report
import dev.ossavemu.backlog.core.ReportKind
import dev.ossavemu.backlog.core.Routine
import dev.ossavemu.backlog.core.SESSION_STALE_MILLIS
import dev.ossavemu.backlog.core.SourceInfo
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.TaskRef
import dev.ossavemu.backlog.core.refs
import dev.ossavemu.backlog.core.describeCron
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

private sealed interface HubState {
    data object Loading : HubState
    data class Ready(val sources: List<SourceInfo>) : HubState
    data class Down(val message: String) : HubState
}

@Composable
private fun ScreenTitle(title: String, subtitle: String) {
    val p = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)) {
        Text(title, style = Type.largeTitle, color = p.label, modifier = Modifier.weight(1f))
        Icon(Sparkle, contentDescription = null, tint = ClaudeOrange, modifier = Modifier.size(28.dp))
    }
    Text(subtitle, style = Type.subhead, color = p.label2, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

/**
 * Everything that happens: Claude's notifications first, then alarms, the session and its routines.
 * A lazy list, one notification per item, so a long feed scrolls without laying out all of it.
 */
@Composable
fun EventsScreen(container: BacklogContainer, onBack: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val feed by container.reports.state.collectAsState()
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(feed.checkedAt) { now = Clock.System.now().toEpochMilliseconds() }
    var confirmClear by remember { mutableStateOf(false) }
    var clearError by remember { mutableStateOf<String?>(null) }
    val reports = feed.reports

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomBarSpace)) {
        item("back") {
            Text(
                "‹ Tareas", style = Type.body, color = p.label2,
                modifier = Modifier.padding(start = 12.dp, top = 4.dp).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Volver a Tareas", onClick = onBack).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        item("title") { ScreenTitle("Eventos", "Lo que Claude te reporta, los avisos que timbran en este celular y las rutinas de tu sesión.") }
        item("reports-header") { SectionHeader(if (reports.isEmpty()) "Notificaciones" else "Notificaciones · ${reports.size}") }
        if (reports.isEmpty()) {
            item("reports-empty") { GroupCard { FeedExample(feed.error) } }
        } else {
            itemsIndexed(reports, key = { _, r -> "report-${r.id}" }) { i, r ->
                CardSlice(first = i == 0, last = false, divider = 52.dp) {
                    ReportRow(r, now, onTag = { container.focusRef.value = it })
                }
            }
            item("reports-clear") {
                CardSlice(first = false, last = true, divider = 16.dp) {
                    ActionRow("Borrar avances", p.destructive) { confirmClear = true }
                }
            }
        }
        item("reports-notes") {
            Column {
                clearError?.let { Footnote(it, p.destructive) }
                if (reports.isNotEmpty() && feed.error != null) Footnote("Sin conexión con el hub; muestro lo último que llegó.", p.destructive)
            }
        }
        item("routines") { RoutinesSection(container) }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = p.elevated,
            title = { Text("¿Borrar ${reports.size} avances?", style = Type.headline, color = p.label) },
            text = { Text("Se borran del hub del Mac, así que desaparecen en todos tus dispositivos. Las rutinas no cambian.", style = Type.subhead, color = p.label2) },
            confirmButton = {
                Text(
                    "Borrar", style = Type.headline, color = p.destructive,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                        confirmClear = false
                        clearError = null
                        scope.launch {
                            try {
                                container.clearReports()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                clearError = "No se borraron los avances: ${e.message}"
                            }
                        }
                    }.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            },
            dismissButton = {
                Text(
                    "Cancelar", style = Type.body, color = p.accentText,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { confirmClear = false }.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            },
        )
    }
}

/** The crons of the remote Claude session, whether a session is there to run them, and how to connect one. */
@Composable
private fun RoutinesSection(container: BacklogContainer) {
    val p = LocalPalette.current
    val board by container.routines.state.collectAsState()
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(board.sessionSeenAt, board.routines) { now = Clock.System.now().toEpochMilliseconds() }
    LaunchedEffect(Unit) { container.routines.refresh() }
    var creating by remember { mutableStateOf(false) }
    var openRoutine by remember { mutableStateOf<String?>(null) }

    Column {

        AlarmsSection(container)

        val live = board.sessionSeenAt?.let { now - it < SESSION_STALE_MILLIS } == true
        SectionHeader("Sesión")
        GroupCard { SessionLine(board.sessionSeenAt, live, now) }

        SectionHeader("Rutinas de Claude")
        GroupCard(Modifier.animateContentSize()) {
            if (board.routines.isEmpty()) {
                RoutineExample(loaded = board.loaded, onCreate = { container.routines.create(ExampleRoutine) })
            } else {
                board.routines.forEachIndexed { i, r ->
                    if (i > 0) InsetDivider(16.dp)
                    RoutineRow(
                        r, saving = r.id in board.saving, live = live,
                        onOpen = { openRoutine = r.id },
                        onToggle = { container.routines.setEnabled(r.id, it) },
                    )
                }
            }
            InsetDivider(16.dp)
            ActionRow("Nueva rutina", p.accentText) { creating = true }
        }
        board.error?.let { Footnote(it, p.destructive) }

        // Setup goes last: it is needed once.
        Connection(container)
    }

    if (creating) {
        NewRoutineSheet(onDismiss = { creating = false }, onCreate = {
            creating = false
            container.routines.create(it)
        })
    }
    openRoutine?.let { id ->
        val r = board.routines.firstOrNull { it.id == id }
        if (r == null) {
            openRoutine = null
        } else {
            RoutineDetailSheet(
                r, saving = id in board.saving,
                onDismiss = { openRoutine = null },
                onToggle = { container.routines.setEnabled(id, it) },
                onDelete = {
                    openRoutine = null
                    container.routines.delete(id)
                },
            )
        }
    }
}

@Composable
private fun RoutineRow(r: Routine, saving: Boolean, live: Boolean, onOpen: () -> Unit, onToggle: (Boolean) -> Unit) {
    val p = LocalPalette.current
    val temp = r.id.startsWith("tmp-")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(enabled = !temp, onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(r.name, style = Type.body, color = if (r.enabled) p.label else p.label2)
            Text(describeCron(r.schedule), style = Type.footnote, color = p.label2)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                val color = when {
                    !live -> p.label2
                    saving || !r.inSession -> p.warning
                    r.enabled -> p.success
                    else -> p.label2
                }
                Box(Modifier.size(6.dp).clip(CircleShape).background(color))
                Text(routineStatus(r, saving, live), style = Type.caption, color = p.label2, modifier = Modifier.padding(start = 6.dp))
            }
        }
        AppSwitch(r.enabled, enabled = !saving && !temp, onChange = onToggle)
    }
}

/** Whether a Claude session is there to run the routines, from its poller's last check-in. */
@Composable
private fun SessionLine(seenAt: Long?, live: Boolean, now: Long) {
    val p = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Dot(if (live) p.success else p.label2)
        Column(Modifier.padding(start = 12.dp)) {
            Text(if (live) "Sesión de Claude activa" else "Sin sesión de Claude", style = Type.headline, color = p.label)
            Text(
                when {
                    live && seenAt != null -> "Su vigía revisó tus rutinas ${ago(seenAt, now)}"
                    seenAt != null -> "Última señal ${ago(seenAt, now)}. Abre Remote Control y pega el prompt de abajo."
                    else -> "Abre Remote Control y pega el prompt de abajo; la sesión toma tus rutinas sola."
                },
                style = Type.footnote, color = p.label2,
            )
        }
    }
}

/** Empty state that teaches by example: one tap creates a real, useful routine. */
@Composable
private fun RoutineExample(loaded: Boolean, onCreate: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.padding(16.dp)) {
        Text(
            if (loaded) "Aún no hay rutinas. Una rutina es un cron que corre en tu sesión de Claude; por ejemplo:" else "Cargando rutinas…",
            style = Type.subhead, color = p.label2,
        )
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, p.separator, RoundedCornerShape(12.dp))
                .padding(14.dp),
        ) {
            Text(ExampleRoutine.name, style = Type.headline, color = p.label)
            Text("${describeCron(ExampleRoutine.schedule)} · ${ExampleRoutine.schedule}", style = Type.footnote, color = p.label2)
            Text("«${ExampleRoutine.prompt}»", style = Type.subhead, color = p.label2, modifier = Modifier.padding(top = 8.dp))
        }
        if (loaded) {
            Spacer(Modifier.height(12.dp))
            PrimaryButton("Crear este ejemplo", onClick = onCreate)
        }
    }
}

/** Empty state for the feed: a faded sample of what a report looks like and how to ask for one. */
@Composable
private fun FeedExample(error: String?) {
    val p = LocalPalette.current
    Column(Modifier.padding(16.dp)) {
        Text(
            error?.let { "No pude leer los avances: $it" }
                ?: "Aún no hay avances. Cuando Claude trabaja con el skill backlog-hub, cada avance aparece aquí al momento y te llega una notificación. Así se ve:",
            style = Type.subhead, color = if (error != null) p.destructive else p.label2,
        )
        if (error == null) {
            Box(Modifier.alpha(0.55f).padding(top = 6.dp)) {
                ReportRow(
                    Report(0, 0, "agent", ReportKind.DONE, "${TaskRef.of(SourceKind.JIRA, "SCRUM-12")} listo para revisión", "Tests en verde y PR abierta.", "jira", "SCRUM-12"),
                    now = 0, sample = true,
                )
            }
            Text(
                "Pídeselo así: «trabaja SCRUM-12 y repórtame con backlog-hub cada avance».",
                style = Type.footnote, color = p.label2, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun ReportRow(r: Report, now: Long, sample: Boolean = false, onTag: ((TaskRef) -> Unit)? = null) {
    val p = LocalPalette.current
    var open by remember(r.id) { mutableStateOf(false) }
    val style = r.kind.style(p)
    Row(
        Modifier
            .clickable(enabled = !sample && r.body.isNotBlank()) { open = !open }
            .animateContentSize()
            .padding(horizontal = if (sample) 0.dp else 16.dp, vertical = 12.dp),
    ) {
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(style.color.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(style.mark, style = Type.footnote, color = style.color)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(taggedText(r.title, onTag), style = Type.headline, color = p.label)
            if (r.body.isNotBlank()) {
                Text(taggedText(r.body, onTag), style = Type.subhead, color = p.label2, maxLines = if (open) Int.MAX_VALUE else 3, modifier = Modifier.padding(top = 2.dp))
            }
            // Linked task: shown as its tag, unless the title already carries it.
            val named = r.refs().firstOrNull { it.toString() !in r.title }
            val ref = if (r.source == "routine") "rutina" else named?.toString()
            Text(
                listOfNotNull(style.label, if (sample) "hace 2 min" else ago(r.at, now), ref).joinToString(" · "),
                style = Type.footnote, color = style.color, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun Footnote(text: String, color: Color) {
    Text(text, style = Type.footnote, color = color, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
}

/** Hub status, the steps to connect a session, and the starter prompt. */
@Composable
private fun Connection(container: BacklogContainer) {
    val p = LocalPalette.current
    val copy = rememberCopyToClipboard()
    val record = LocalRecord.current
    val settings = remember { container.settings.load() }
    val prompt = remember(settings) { claudePrompt(settings) }
    var copied by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var hub by remember { mutableStateOf<HubState>(HubState.Loading) }
    LaunchedEffect(reload) {
        hub = HubState.Loading
        hub = runCatching { container.hub().sources() }.fold({ HubState.Ready(it) }, { HubState.Down(it.message ?: it.toString()) })
    }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }

    SectionHeader("Conexión")
    GroupCard {
        when (val h = hub) {
            HubState.Loading -> Text("Comprobando…", style = Type.body, color = p.label2, modifier = Modifier.padding(16.dp))
            is HubState.Down -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
                Dot(p.destructive)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("El hub del Mac no responde", style = Type.headline, color = p.label)
                    Text(h.message, style = Type.footnote, color = p.label2, maxLines = 3)
                }
            }
            is HubState.Ready -> h.sources.forEachIndexed { i, s ->
                if (i > 0) InsetDivider()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    SourceGlyph(s.kind)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(s.label, style = Type.body, color = p.label)
                        Text(s.note, style = Type.footnote, color = p.label2)
                    }
                    Dot(if (s.available) p.success else p.label2)
                }
            }
        }
        InsetDivider(16.dp)
        ActionRow("Comprobar de nuevo", p.accentText) { reload++ }
    }

    SectionHeader("Conectar una sesión")
    GroupCard {
        listOf(
            "En el Mac, deja corriendo el hub del repo backlog-agent: MAC_SERVER_PORT=8790 ./gradlew :macServer:run",
            "Instala el skill una vez en Claude Code: /plugin install backlog-hub --marketplace ossavemu/backlog-agent",
            "Abre una sesión con Remote Control, entra desde la app de Claude y pega el prompt. La sesión crea su propio cron que vigila tus rutinas.",
        ).forEachIndexed { i, step ->
            if (i > 0) InsetDivider(52.dp)
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Box(Modifier.size(24.dp).clip(CircleShape).background(p.fill), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = Type.footnote, color = p.label)
                }
                Text(step, style = Type.subhead, color = p.label, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }

    SectionHeader("Prompt de inicio")
    GroupCard {
        SelectionContainer {
            Text(
                prompt,
                style = Type.mono,
                color = p.label,
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(16.dp),
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    PrimaryButton(if (copied) "Copiado" else "Copiar prompt", modifier = Modifier.padding(horizontal = 16.dp)) {
        copy(prompt)
        record("copy_session_prompt", null)
        copied = true
    }
    Footnote("Todo lo que haga Claude queda auditado como «agent».", p.label2)
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
}

private data class ReportStyle(val color: Color, val mark: String, val label: String)

private fun ReportKind.style(p: Palette) = when (this) {
    ReportKind.PROGRESS -> ReportStyle(p.accentText, "›", "Avance")
    ReportKind.DONE -> ReportStyle(p.success, "✓", "Hecho")
    ReportKind.BLOCKED -> ReportStyle(p.destructive, "!", "Bloqueado")
    ReportKind.QUESTION -> ReportStyle(p.warning, "?", "Pregunta")
}
