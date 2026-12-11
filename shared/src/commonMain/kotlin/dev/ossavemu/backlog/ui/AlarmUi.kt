package dev.ossavemu.backlog.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.Alarm
import dev.ossavemu.backlog.core.NewAlarm
import dev.ossavemu.backlog.core.cronProblem
import dev.ossavemu.backlog.core.describeCron
import kotlinx.coroutines.delay
import kotlin.time.Clock

private fun clockNow() = Clock.System.now().toEpochMilliseconds()

/** Examples offered when the queue is empty: one to hear it now, one to see a weekly reminder. */
val AlarmTryNow = NewAlarm(title = "Prueba de timbre", body = "Este aviso lo programó la app para dentro de 5 segundos.", inSeconds = 5)
val AlarmWeekly = NewAlarm(title = "Actualiza dependencias", body = "Revisa versiones nuevas de las librerías de tus proyectos.", schedule = "0 9 * * 1")

/** "en 12 s", "en 4 min", "en 3 h" or "en 2 d". */
fun untilLabel(at: Long, now: Long): String {
    val s = ((at - now) / 1000).coerceAtLeast(0)
    return when {
        s == 0L -> "ahora"
        s < 60 -> "en $s s"
        s < 3600 -> "en ${(s + 59) / 60} min"
        s < 86_400 -> "en ${s / 3600} h ${(s % 3600) / 60} min"
        else -> "en ${s / 86_400} d"
    }
}

/**
 * The phone's alarm queue: what will ring, when, and the controls to add, remove, test or empty it.
 * Claude fills it through the hub; the phone rings even with the app and the Mac asleep.
 */
@Composable
fun AlarmsSection(container: BacklogContainer) {
    val p = LocalPalette.current
    val board by container.alarms.state.collectAsState()
    var now by remember { mutableLongStateOf(clockNow()) }
    // Tick every second while something is less than an hour away: the countdown is the point.
    val soon = board.alarms.any { a -> container.alarms.nextOf(a)?.let { it - now < 3_600_000 } == true }
    LaunchedEffect(soon, board.alarms) {
        now = clockNow()
        while (soon) {
            delay(1_000)
            now = clockNow()
        }
    }
    LaunchedEffect(Unit) { container.syncAlarms() }
    var creating by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    SectionHeader("Avisos en este celular")
    GroupCard(Modifier.animateContentSize()) {
        if (board.alarms.isEmpty()) {
            AlarmExample(
                loaded = board.loaded,
                onTryNow = { container.createAlarm(AlarmTryNow) },
                onWeekly = { container.createAlarm(AlarmWeekly) },
            )
        } else {
            board.alarms.forEachIndexed { i, a ->
                if (i > 0) InsetDivider(16.dp)
                AlarmRow(a, container.alarms.nextOf(a), now, onDelete = { container.deleteAlarm(a.id) })
            }
        }
        InsetDivider(16.dp)
        ActionRow("Nuevo aviso", p.accentText) { creating = true }
        InsetDivider(16.dp)
        ActionRow("Probar timbre (5 s)", p.accentText) {
            container.alarmHost?.ringTest()
            container.recordAction("ring_test")
        }
        if (board.alarms.isNotEmpty()) {
            InsetDivider(16.dp)
            ActionRow("Vaciar cola (${board.alarms.size})", p.destructive) { confirmClear = true }
        }
    }
    Text(
        board.error ?: "Pídele a Claude «avísame en 5 segundos» o «avísame cuando termines»: el aviso llega aquí y el celular timbra 5 segundos.",
        style = Type.footnote,
        color = if (board.error != null) p.destructive else p.label2,
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
    )

    if (creating) {
        NewAlarmSheet(onDismiss = { creating = false }, onCreate = {
            creating = false
            container.createAlarm(it)
        })
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("¿Vaciar la cola de avisos?") },
            text = { Text("Se borran los ${board.alarms.size} avisos pendientes, también los semanales. No timbrará ninguno.") },
            confirmButton = {
                Text("Vaciar", color = p.destructive, style = Type.headline, modifier = Modifier.clickable {
                    confirmClear = false
                    container.clearAlarms()
                }.padding(12.dp))
            },
            dismissButton = {
                Text("Cancelar", color = p.accentText, style = Type.body, modifier = Modifier.clickable { confirmClear = false }.padding(12.dp))
            },
            containerColor = p.elevated,
        )
    }
}

@Composable
private fun AlarmRow(a: Alarm, next: Long?, now: Long, onDelete: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Default.Notifications, contentDescription = if (a.ring) "Timbra" else "Sin timbre",
            tint = if (a.ring) p.warning else p.label2,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(a.title, style = Type.body, color = p.label, maxLines = 2)
            val schedule = a.schedule
            val whenText = when {
                next == null -> "Ya sonó"
                next <= now -> "Sonando…"
                else -> "${untilLabel(next, now)} · ${localTimeLabel(next, now)}"
            }
            Text(
                if (schedule != null) "$whenText · ${describeCron(schedule)}" else whenText,
                style = Type.footnote, color = if (next != null && next - now < 60_000) p.warning else p.label2,
            )
            Text(
                listOfNotNull(
                    if (a.createdBy == "agent") "Lo programó Claude" else "Desde la app",
                    if (a.firedCount > 0) "sonó ${a.firedCount} ${if (a.firedCount == 1L) "vez" else "veces"}" else null,
                ).joinToString(" · "),
                style = Type.caption, color = p.label2,
            )
        }
        Icon(
            Icons.Default.Close, contentDescription = "Borrar «${a.title}»", tint = p.label2,
            modifier = Modifier.clip(CircleShape).clickable(onClick = onDelete).padding(12.dp).size(18.dp),
        )
    }
}

@Composable
private fun AlarmExample(loaded: Boolean, onTryNow: () -> Unit, onWeekly: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.padding(16.dp)) {
        Text(
            if (loaded) "No hay avisos en cola. Un aviso timbra el celular 5 segundos a la hora que digas, una vez o cada semana. Prueba uno:" else "Cargando avisos…",
            style = Type.subhead, color = p.label2,
        )
        if (loaded) {
            Spacer(Modifier.height(12.dp))
            ExampleCard(AlarmTryNow.title, "Dentro de 5 segundos · timbra", onTryNow, "Probar ahora")
            Spacer(Modifier.height(10.dp))
            ExampleCard(AlarmWeekly.title, "${describeCron(AlarmWeekly.schedule.orEmpty())} · ${AlarmWeekly.schedule}", onWeekly, "Crear semanal")
        }
    }
}

@Composable
private fun ExampleCard(title: String, subtitle: String, onClick: () -> Unit, action: String) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, p.separator, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.headline, color = p.label)
            Text(subtitle, style = Type.footnote, color = p.label2)
        }
        Text(
            action, style = Type.subhead, color = p.accentText,
            modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(p.fill).padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

/** When a new alarm goes off. */
private enum class When(val label: String) {
    IN5("En 5 s"),
    IN60("En 1 min"),
    IN600("En 10 min"),
    AT("A una hora"),
    WEEKLY("Cada semana"),
    CRON("Cron"),
}

private val DAYS = listOf("lun" to 1, "mar" to 2, "mié" to 3, "jue" to 4, "vie" to 5, "sáb" to 6, "dom" to 0)
private val HHMM = Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""")

@Composable
fun NewAlarmSheet(onDismiss: () -> Unit, onCreate: (NewAlarm) -> Unit) {
    val p = LocalPalette.current
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(When.IN5) }
    var time by remember { mutableStateOf("09:00") }
    var day by remember { mutableStateOf(1) }
    var cron by remember { mutableStateOf("") }
    var ring by remember { mutableStateOf(true) }

    val hm = HHMM.matchEntire(time.trim())?.destructured?.let { (h, m) -> h.toInt() to m.toInt() }
    val schedule = when (mode) {
        When.WEEKLY -> hm?.let { (h, m) -> "$m $h * * $day" }
        When.CRON -> cron.trim().ifBlank { null }
        else -> null
    }
    val problem = when (mode) {
        When.AT, When.WEEKLY -> if (hm == null) "La hora va en formato 24 h, p. ej. 09:00" else null
        When.CRON -> schedule?.let(::cronProblem)
        else -> null
    }
    val ready = title.isNotBlank() && problem == null && (mode != When.CRON || schedule != null)

    Sheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Text("Nuevo aviso", style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                "El celular lo hace sonar por su cuenta, aunque la app esté cerrada o el Mac dormido.",
                style = Type.subhead, color = p.label2, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            )

            SectionHeader("Qué te recuerdo")
            GroupCard {
                Field(title, { title = it }, "Recuerda actualizar dependencias")
                InsetDivider(16.dp)
                Field(body, { body = it }, "Detalle (opcional)", singleLine = false, minLines = 2)
            }

            SectionHeader("Cuándo")
            Chips(When.entries, mode, { it.label }) { mode = it }
            if (mode == When.WEEKLY) {
                Spacer(Modifier.height(10.dp))
                Chips(DAYS.map { it.second }, day, { d -> DAYS.first { it.second == d }.first }) { day = it }
            }
            if (mode == When.AT || mode == When.WEEKLY) {
                Spacer(Modifier.height(10.dp))
                GroupCard { Field(time, { time = it }, "09:00") }
            }
            if (mode == When.CRON) {
                Spacer(Modifier.height(10.dp))
                GroupCard { Field(cron, { cron = it }, "minuto hora día mes día-semana, p. ej. 0 18 * * 5") }
            }
            Text(
                problem ?: when (mode) {
                    When.IN5 -> "Suena 5 segundos después de crearlo"
                    When.IN60 -> "Suena en 1 minuto"
                    When.IN600 -> "Suena en 10 minutos"
                    When.AT -> hm?.let { (h, m) -> "Suena ${localTimeLabel(nextLocalTime(h, m, clockNow()), clockNow())}" }.orEmpty()
                    else -> schedule?.let { "${describeCron(it)} · hora del Mac · $it" } ?: "Escribe el cron"
                },
                style = Type.footnote, color = if (problem != null) p.destructive else p.label2,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            )

            SectionHeader("Sonido")
            GroupCard {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Timbrar 5 segundos", style = Type.body, color = p.label)
                        Text(if (ring) "Con el sonido de alarma y vibración" else "Solo la notificación", style = Type.footnote, color = p.label2)
                    }
                    AppSwitch(ring, onChange = { ring = it })
                }
            }

            Spacer(Modifier.height(22.dp))
            PrimaryButton("Programar aviso", enabled = ready, modifier = Modifier.padding(horizontal = 16.dp)) {
                val t = title.trim()
                val b = body.trim()
                onCreate(
                    when (mode) {
                        When.IN5 -> NewAlarm(t, b, inSeconds = 5, ring = ring)
                        When.IN60 -> NewAlarm(t, b, inSeconds = 60, ring = ring)
                        When.IN600 -> NewAlarm(t, b, inSeconds = 600, ring = ring)
                        When.AT -> NewAlarm(t, b, at = hm?.let { (h, m) -> nextLocalTime(h, m, clockNow()) }, ring = ring)
                        When.WEEKLY, When.CRON -> NewAlarm(t, b, schedule = schedule, ring = ring)
                    },
                )
            }
        }
    }
}

@Composable
private fun <T> Chips(items: List<T>, current: T, label: (T) -> String, onPick: (T) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { item ->
            val on = item == current
            Text(
                label(item),
                style = Type.subhead,
                color = if (on) p.label else p.label2,
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (on) p.elevated else p.cell)
                    .clickable { onPick(item) }
                    .semantics {
                        role = Role.RadioButton
                        selected = on
                        contentDescription = label(item)
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }
}
