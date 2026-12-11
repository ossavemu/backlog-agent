package dev.ossavemu.backlog.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.NewRoutine
import dev.ossavemu.backlog.core.Routine
import dev.ossavemu.backlog.core.cronProblem
import dev.ossavemu.backlog.core.describeCron
import kotlinx.coroutines.delay

/** The frequencies offered as one tap; [CUSTOM] takes a raw five-field cron. */
private enum class Frequency(val label: String, val needsTime: Boolean) {
    QUARTER("Cada 15 min", false),
    HOURLY("Cada hora", false),
    DAILY("Diaria", true),
    WEEKDAYS("Lun a vie", true),
    MONDAYS("Los lunes", true),
    CUSTOM("Cron", false),
}

private val TIME = Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""")

private fun cronFor(f: Frequency, time: String, custom: String): String {
    val m = TIME.matchEntire(time.trim())
    val (hh, mm) = m?.destructured?.let { (h, mi) -> h.toInt() to mi.toInt() } ?: (9 to 0)
    return when (f) {
        Frequency.QUARTER -> "*/15 * * * *"
        Frequency.HOURLY -> "0 * * * *"
        Frequency.DAILY -> "$mm $hh * * *"
        Frequency.WEEKDAYS -> "$mm $hh * * 1-5"
        Frequency.MONDAYS -> "$mm $hh * * 1"
        Frequency.CUSTOM -> custom.trim()
    }
}

/** One-tap morning briefing: due dates, stale work, failed routines and today's alarms, in one report. */
val ExampleRoutine = NewRoutine(
    name = "Resumen de la mañana",
    schedule = "0 8 * * 1-5",
    prompt = "Prepárame el resumen de mi día, corto, en este orden y con una línea por punto:\n" +
        "1. Vencidas y que vencen hoy o esta semana (Jira, Mac y Celular), con la fecha.\n" +
        "2. En curso que llevan más de 3 días sin moverse y qué sugieres hacer con cada una.\n" +
        "3. Rutinas cuya última ejecución falló.\n" +
        "4. Alarmas programadas para hoy.\n" +
        "Si una sección está vacía, dilo en una palabra. Nada de texto fuera de la lista.",
)

@Composable
fun NewRoutineSheet(onDismiss: () -> Unit, onCreate: (NewRoutine) -> Unit) {
    val p = LocalPalette.current
    var name by remember { mutableStateOf("") }
    var freq by remember { mutableStateOf(Frequency.WEEKDAYS) }
    var time by remember { mutableStateOf("08:30") }
    var custom by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }

    val timeOk = !freq.needsTime || TIME.matches(time.trim())
    val cron = cronFor(freq, time, custom)
    val cronError = if (freq == Frequency.CUSTOM && custom.isBlank()) null else cronProblem(cron)
    val ready = name.isNotBlank() && prompt.isNotBlank() && timeOk && cronError == null && cron.isNotBlank()

    Sheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Text("Nueva rutina", style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                "Un cron que corre en tu sesión de Claude. La sesión la toma en menos de 5 minutos y cada ejecución te llega como avance.",
                style = Type.subhead, color = p.label2, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            )

            SectionHeader("Plantilla")
            Row(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    "Resumen de la mañana · 8:00 lun–vie",
                    style = Type.subhead,
                    color = p.label,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(p.elevated)
                        .clickable {
                            name = ExampleRoutine.name
                            freq = Frequency.WEEKDAYS
                            time = "08:00"
                            prompt = ExampleRoutine.prompt
                        }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
            Spacer(Modifier.height(6.dp))

            SectionHeader("Nombre")
            GroupCard { Field(name, { name = it }, "Resumen de la mañana") }

            SectionHeader("Frecuencia")
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Frequency.entries.forEach { f ->
                    val on = f == freq
                    Text(
                        f.label,
                        style = Type.subhead,
                        color = if (on) p.label else p.label2,
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (on) p.elevated else p.cell)
                            .clickable { freq = f }
                            .semantics {
                                role = Role.RadioButton
                                selected = on
                            }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
            if (freq.needsTime) {
                Spacer(Modifier.height(10.dp))
                GroupCard { Field(time, { time = it }, "08:30") }
            }
            if (freq == Frequency.CUSTOM) {
                Spacer(Modifier.height(10.dp))
                GroupCard { Field(custom, { custom = it }, "minuto hora día mes día-semana, p. ej. 0 18 * * 5") }
            }
            Text(
                when {
                    !timeOk -> "La hora va en formato 24 h, p. ej. 08:30"
                    cronError != null -> cronError
                    cron.isBlank() -> "Escribe el cron"
                    else -> "${describeCron(cron)} · hora del Mac · $cron"
                },
                style = Type.footnote,
                color = if (!timeOk || cronError != null) p.destructive else p.label2,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
            )

            SectionHeader("Qué debe hacer Claude")
            GroupCard { Field(prompt, { prompt = it }, ExampleRoutine.prompt, singleLine = false, minLines = 4) }

            Spacer(Modifier.height(22.dp))
            PrimaryButton("Crear rutina", enabled = ready, modifier = Modifier.padding(horizontal = 16.dp)) {
                onCreate(NewRoutine(name.trim(), cron, prompt.trim()))
            }
        }
    }
}

@Composable
fun RoutineDetailSheet(routine: Routine, saving: Boolean, onDismiss: () -> Unit, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    val p = LocalPalette.current
    val copy = rememberCopyToClipboard()
    val record = LocalRecord.current
    var copied by remember(routine.id) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    Sheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            Text(routine.name, style = Type.title2, color = p.label, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                "${describeCron(routine.schedule)} · ${routine.schedule}",
                style = Type.subhead, color = p.label2, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            )

            SectionHeader("Estado")
            GroupCard {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(if (routine.enabled) "Activa" else "Pausada", style = Type.body, color = p.label)
                        Text(routineStatus(routine, saving), style = Type.footnote, color = p.label2)
                    }
                    AppSwitch(routine.enabled, enabled = !saving, onChange = onToggle)
                }
                routine.lastRunAt?.let { at ->
                    InsetDivider(16.dp)
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "Última ejecución ${ago(at, kotlin.time.Clock.System.now().toEpochMilliseconds())}: " + if (routine.lastRunOk == true) "bien" else "falló",
                            style = Type.headline, color = if (routine.lastRunOk == true) p.success else p.destructive,
                        )
                        routine.lastRunSummary?.let { Text(it, style = Type.subhead, color = p.label2, modifier = Modifier.padding(top = 4.dp)) }
                    }
                }
            }

            SectionHeader("Instrucción")
            GroupCard { Text(routine.prompt, style = Type.body, color = p.label, modifier = Modifier.padding(16.dp)) }

            Spacer(Modifier.height(22.dp))
            PrimaryButton(if (copied) "Copiado: pégalo en Remote Control" else "Ejecutar ahora en Claude", modifier = Modifier.padding(horizontal = 16.dp)) {
                copy(routineRunPrompt(routine))
                record("copy_routine_prompt", routine.id)
                copied = true
            }
            Spacer(Modifier.height(14.dp))
            GroupCard { ActionRow("Eliminar rutina", p.destructive, onDelete) }
        }
    }
}

/** One line on where the routine stands between the app, the hub and the session. */
fun routineStatus(r: Routine, saving: Boolean, sessionLive: Boolean = true): String = when {
    saving -> "Guardando…"
    !sessionLive -> if (r.enabled) "Sin sesión: corre cuando abras una" else "Pausada"
    !r.inSession -> "Esperando a que la sesión la tome"
    r.enabled -> "En la sesión de Claude"
    else -> "Pausada en la sesión"
}

/** Pasted into Remote Control to run a routine once, now, and report it like a scheduled run. */
fun routineRunPrompt(r: Routine): String = """
Ejecuta ahora, una vez, la rutina «${r.name}» del backlog-hub (id ${r.id}):

${r.prompt}

Al terminar, registra la ejecución con POST /v1/routines/${r.id}/runs ({"ok": true|false, "summary": "..."}) como dice el skill backlog-hub.
""".trim()
