package dev.ossavemu.backlog.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.AuditEntry
import dev.ossavemu.backlog.core.AuditLog
import dev.ossavemu.backlog.core.NewTask
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskSource
import kotlin.time.Clock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun App(container: BacklogContainer) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        BacklogScreen(container)
    }
}

private sealed interface Load {
    data object Loading : Load
    data class Ready(val tasks: List<TaskItem>) : Load
    data class Failed(val message: String) : Load
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BacklogScreen(app: BacklogContainer) {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var sources by remember { mutableStateOf(app.sources()) }
    var tab by remember { mutableStateOf(SourceKind.JIRA) }
    var state by remember { mutableStateOf<Load>(Load.Loading) }
    var reloadKey by remember { mutableStateOf(0) }
    var showCreate by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showAudit by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<TaskItem?>(null) }
    var selected by remember { mutableStateOf<TaskItem?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    val source: TaskSource = sources.getValue(tab)

    LaunchedEffect(tab, reloadKey, sources) {
        state = Load.Loading
        state = runCatching { source.list() }
            .fold({ Load.Ready(it) }, { Load.Failed(it.message ?: it.toString()) })
    }

    fun run(block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }.onFailure { notice = it.message ?: it.toString() }
            reloadKey++
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Backlog") },
                    actions = {
                        IconButton(onClick = { reloadKey++ }) { Icon(Icons.Default.Refresh, "Recargar") }
                        SettingsButton(onTap = { showSettings = true }, onHold = { showAudit = true })
                    },
                )
                PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                    SourceKind.entries.forEach { kind ->
                        Tab(selected = tab == kind, onClick = { tab = kind }, text = { Text(kind.label) })
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreate = true }) { Icon(Icons.Default.Add, "Nueva tarea") }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                Load.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is Load.Failed -> Text(
                    s.message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
                is Load.Ready -> if (s.tasks.isEmpty()) {
                    Text("Sin tareas", Modifier.align(Alignment.Center))
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(s.tasks, key = { it.id }) { task ->
                            TaskRow(task, onClick = { selected = task })
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        CreateDialog(
            target = tab,
            onDismiss = { showCreate = false },
            onCreate = { task ->
                showCreate = false
                run { source.create(task) }
            },
        )
    }

    selected?.let { task ->
        StatusDialog(
            task = task,
            source = source,
            onDismiss = { selected = null },
            onOpen = task.url?.let { url -> { uriHandler.openUri(url) } },
            onPick = { status ->
                selected = null
                run { source.setStatus(task.id, status) }
            },
            onDelete = {
                selected = null
                toDelete = task
            },
        )
    }

    toDelete?.let { task ->
        ConfirmDeleteDialog(
            task = task,
            onDismiss = { toDelete = null },
            onConfirm = {
                toDelete = null
                run { source.delete(task.id) }
            },
        )
    }

    if (showAudit) {
        AuditDialog(app.audit, onDismiss = { showAudit = false })
    }

    if (showSettings) {
        SettingsDialog(
            initial = app.settings.load(),
            onDismiss = { showSettings = false },
            onSave = { new ->
                showSettings = false
                scope.launch {
                    app.saveSettings(new)
                    sources = app.sources()
                }
            },
        )
    }

    notice?.let {
        AlertDialog(
            onDismissRequest = { notice = null },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("OK") } },
            title = { Text("Error") },
            text = { Text(it) },
        )
    }
}

@Composable
private fun TaskRow(task: TaskItem, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (task.source == SourceKind.JIRA) {
                    Text(task.id, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp))
                }
                AssistChip(onClick = onClick, label = { Text(task.status) })
            }
            Text(task.title, style = MaterialTheme.typography.bodyLarge)
            if (task.description.isNotBlank()) {
                Text(task.description, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
        }
    }
}

@Composable
private fun CreateDialog(target: SourceKind, onDismiss: () -> Unit, onCreate: (NewTask) -> Unit) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nueva tarea en ${target.label}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Título") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Descripción") }, minLines = 3)
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = { onCreate(NewTask(title, description)) }) { Text("Crear") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun StatusDialog(
    task: TaskItem,
    source: TaskSource,
    onDismiss: () -> Unit,
    onOpen: (() -> Unit)?,
    onPick: (String) -> Unit,
    onDelete: () -> Unit,
) {
    var options by remember { mutableStateOf<Load>(Load.Loading) }
    var statuses by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(task.id) {
        options = runCatching { source.statuses(task.id) }
            .fold({ statuses = it; Load.Ready(emptyList()) }, { Load.Failed(it.message ?: it.toString()) })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(task.title) },
        text = {
            Column {
                Text("Estado actual: ${task.status}", style = MaterialTheme.typography.labelLarge)
                when (val o = options) {
                    Load.Loading -> CircularProgressIndicator()
                    is Load.Failed -> Text(o.message, color = MaterialTheme.colorScheme.error)
                    is Load.Ready -> statuses.filter { it != task.status }.forEach { status ->
                        TextButton(onClick = { onPick(status) }) { Text("Mover a: $status") }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row {
                    onOpen?.let { open -> TextButton(onClick = open) { Text("Abrir en Jira") } }
                    TextButton(onClick = onDelete) {
                        Text("Eliminar", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
    )
}

@Composable
private fun ConfirmDeleteDialog(task: TaskItem, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val where = when (task.source) {
        SourceKind.JIRA -> "Se eliminará ${task.id} en Jira para todo el equipo, con sus comentarios y adjuntos."
        SourceKind.MAC -> "Se eliminará de la base de datos del Mac."
        SourceKind.PHONE -> "Se eliminará de este celular."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("¿Eliminar tarea?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(task.title, style = MaterialTheme.typography.bodyLarge)
                Text("$where No se puede deshacer.")
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Eliminar", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun SettingsDialog(initial: AppSettings, onDismiss: () -> Unit, onSave: (AppSettings) -> Unit) {
    var s by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajustes") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Jira", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(s.jiraBaseUrl, { s = s.copy(jiraBaseUrl = it) }, label = { Text("URL del sitio") }, singleLine = true)
                OutlinedTextField(s.jiraEmail, { s = s.copy(jiraEmail = it) }, label = { Text("Correo") }, singleLine = true)
                OutlinedTextField(
                    s.jiraToken, { s = s.copy(jiraToken = it) }, label = { Text("API token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                OutlinedTextField(s.jiraProject, { s = s.copy(jiraProject = it) }, label = { Text("Proyecto") }, singleLine = true)
                OutlinedTextField(s.jiraJql, { s = s.copy(jiraJql = it) }, label = { Text("JQL") })
                Text("Mac", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(s.macUrl, { s = s.copy(macUrl = it) }, label = { Text("URL (http://IP:8790)") }, singleLine = true)
                OutlinedTextField(
                    s.macToken, { s = s.copy(macToken = it) }, label = { Text("Token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(s) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

private const val AUDIT_HOLD_MILLIS = 5_000L

/** Tap opens Settings; holding for 5 seconds opens the local audit log. */
@Composable
private fun SettingsButton(onTap: () -> Unit, onHold: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val up = withTimeoutOrNull(AUDIT_HOLD_MILLIS) { waitForUpOrCancellation() }
                    when {
                        up == null -> onHold() // still pressed after 5 s
                        else -> onTap()
                    }
                }
            },
    ) {
        Icon(Icons.Default.Settings, "Ajustes")
    }
}

@Composable
private fun AuditDialog(audit: AuditLog, onDismiss: () -> Unit) {
    var entries by remember { mutableStateOf<List<AuditEntry>?>(null) }
    LaunchedEffect(Unit) {
        audit.record("APP", "audit_viewed")
        entries = audit.latest(500)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auditoría del celular") },
        text = {
            val list = entries
            if (list == null) {
                CircularProgressIndicator()
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(list, key = { it.id }) { e ->
                        Column {
                            Text(
                                "${ago(e.at)} · ${e.source} · ${e.action} · ${e.outcome}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (e.outcome == "ok") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                            )
                            listOfNotNull(e.target, e.detail, e.error).forEach {
                                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                            }
                            HorizontalDivider(Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
    )
}

private fun ago(at: Long): String {
    val s = (Clock.System.now().toEpochMilliseconds() - at) / 1000
    return when {
        s < 60 -> "hace ${s}s"
        s < 3600 -> "hace ${s / 60} min"
        s < 86_400 -> "hace ${s / 3600} h"
        else -> "hace ${s / 86_400} d"
    }
}
