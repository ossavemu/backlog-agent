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
