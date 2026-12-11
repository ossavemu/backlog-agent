package dev.ossavemu.backlog.ui

import dev.ossavemu.backlog.core.ref
import dev.ossavemu.backlog.core.refs
import dev.ossavemu.backlog.core.latestReportByRef
import dev.ossavemu.backlog.core.Report
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.rotate
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ossavemu.backlog.core.Pending
import dev.ossavemu.backlog.core.SourceKind
import dev.ossavemu.backlog.core.Stage
import dev.ossavemu.backlog.core.StoreState
import dev.ossavemu.backlog.core.TaskItem
import dev.ossavemu.backlog.core.TaskRow
import dev.ossavemu.backlog.core.dueInDays
import dev.ossavemu.backlog.core.dueSoon
import dev.ossavemu.backlog.core.matchesQuery
import dev.ossavemu.backlog.core.stageOf
import dev.ossavemu.backlog.core.staleInProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** A list on the home grid: all sources, or one of them. */
/** "Todas" has no source of its own: a neutral slate that sits with the three source hues. */
private val AllTasksTint = Color(0xFF4F5A70)

private enum class ListFilter(val title: String, val kind: SourceKind?) {
    ALL("Todas", null), JIRA("Jira", SourceKind.JIRA), MAC("Mac", SourceKind.MAC), PHONE("Celular", SourceKind.PHONE), DUE("Vence", null)
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    container: BacklogContainer,
    state: StoreState,
    creating: Boolean,
    onCreating: (Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val store = container.store
    val scope = rememberCoroutineScope()
    val copy = rememberCopyToClipboard()
    val record = LocalRecord.current
    var filter by rememberSaveable { mutableStateOf(ListFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    // Collapsed stages, as names joined by commas so it survives rotation.
    var collapsed by rememberSaveable { mutableStateOf("") }
    // "Todas | Finalizadas": the open work, or what is already finished.
    var showDone by rememberSaveable { mutableStateOf(false) }
    val feed by container.reports.state.collectAsState()
    val claudeByRef = remember(feed.reports) { latestReportByRef(feed.reports) }
    val focus by container.focusRef.collectAsState()
    var detail by remember { mutableStateOf<TaskItem?>(null) }
    var confirmJiraDelete by remember { mutableStateOf<TaskItem?>(null) }
    var now by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); now = Clock.System.now().toEpochMilliseconds() } }

    val kinds = filter.kind?.let { listOf(it) } ?: SourceKind.entries
    // Lists are derived once per change of the data, not on every recomposition.
    // Open work only: a task moved to done leaves this list at once and lives in Finalizadas.
    val rows = remember(state.sources, kinds, query, filter, now) {
        val open = kinds.flatMap { state.sources.getValue(it).rows }
            .filter { stageOf(it.item.status) != Stage.DONE && it.item.matchesQuery(query) }
        if (filter == ListFilter.DUE && !showDone) {
            val dueIds = dueSoon(open.map { it.item }, now).map { it.id }.toSet()
            open.filter { it.item.id in dueIds }.sortedBy { it.item.dueAt ?: Long.MAX_VALUE }
        } else open
    }
    val stale = remember(state.sources, kinds, now) {
        staleInProgress(kinds.flatMap { k -> state.sources.getValue(k).rows.map { it.item } }, now)
    }
    // Finished: what each source reports as done, plus tasks just finished here (the source may lag).
    val doneRows = remember(state.sources, kinds, query) {
        kinds.flatMap { k ->
            val src = state.sources.getValue(k)
            val justDone = src.rows.filter { stageOf(it.item.status) == Stage.DONE }
            justDone + src.done.filter { d -> justDone.none { it.item.id == d.id } }.map { TaskRow(it) }
        }.filter { it.item.matchesQuery(query) }.sortedByDescending { it.item.updatedAt }
    }
    val byStage = remember(rows) {
        rows.groupBy { stageOf(it.item.status) }.mapValues { (_, v) -> v.sortedByDescending { it.item.updatedAt } }
    }
    val refreshing = kinds.any { state.sources.getValue(it).let { s -> if (showDone) s.doneLoading else s.loading } }
    LaunchedEffect(showDone, filter) { if (showDone) kinds.forEach(store::refreshDone) }

    // A tag tapped elsewhere (a report) opens its task here.
    LaunchedEffect(focus, state) {
        val ref = focus ?: return@LaunchedEffect
        val hit = SourceKind.entries.flatMap { state.sources.getValue(it).rows }.firstOrNull { it.item.ref == ref }
        if (hit != null) {
            filter = ListFilter.ALL
            detail = hit.item
            container.focusRef.value = null
        }
    }

    fun requestDelete(item: TaskItem) {
        detail = null
        if (item.source == SourceKind.JIRA) confirmJiraDelete = item else store.delete(item)
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { kinds.forEach(if (showDone) store::refreshDone else store::refresh) },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(contentPadding = PaddingValues(bottom = BottomBarSpace), modifier = Modifier.fillMaxSize()) {
            item("tiles") {
                FilterRow {
                    ListFilter.entries.forEach { f ->
                        val ks = f.kind?.let { listOf(it) } ?: SourceKind.entries
                        val openItems = ks.flatMap { k -> state.sources.getValue(k).rows.map { it.item } }.filter { stageOf(it.status) != Stage.DONE }
                        val open = openItems.map { stageOf(it.status) }
                        val count = if (f == ListFilter.DUE) dueSoon(openItems, now).size else open.size
                        val failed = ks.any { state.sources.getValue(it).error != null }
                        FilterTile(
                            label = f.title,
                            count = if (failed && count == 0) "!" else "$count",
                            moving = if (count == 0) 0f else open.count { it != Stage.TODO }.toFloat() / count,
                            selected = f == filter,
                            tint = f.kind?.tint() ?: AllTasksTint,
                            description = "${f.title}: $count pendientes" + if (failed) ", con error" else "",
                            modifier = Modifier.weight(1f),
                            onClick = { filter = f },
                        )
                    }
                }
            }
            item("search") {
                GroupCard(Modifier.padding(top = 10.dp)) {
                    Field(query, { query = it }, "Buscar en todas las fuentes…")
                }
            }
            item("title") {
                val loadedAt = kinds.mapNotNull { state.sources.getValue(it).loadedAt }.minOrNull()
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ViewWord(filter.title, on = !showDone) { showDone = false }
                        Text("|", style = Type.title2, color = p.separator, modifier = Modifier.padding(horizontal = 10.dp))
                        ViewWord("Finalizadas", on = showDone) { showDone = true }
                    }
                    Text(
                        when {
                            refreshing -> "Actualizando…"
                            showDone -> "Las últimas ${doneRows.size} finalizadas"
                            loadedAt != null -> "Actualizado ${ago(loadedAt, now)} · ${rows.size} tareas"
                            else -> " "
                        },
                        style = Type.footnote,
                        color = p.label2,
                    )
                }
            }
            if (!showDone && query.isBlank() && filter != ListFilter.DUE && stale.isNotEmpty()) {
                item("stale") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        GroupCard {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text(
                                    "Sin tocar hace más de 7 días · ${stale.size}",
                                    style = Type.headline,
                                    color = p.destructive,
                                )
                                stale.take(3).forEach { item ->
                                    Text(
                                        "· ${item.title} (${ago(item.updatedAt, now)})",
                                        style = Type.subhead,
                                        color = p.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { detail = item }
                                            .padding(vertical = 3.dp),
                                    )
                                }
                                if (stale.size > 3) {
                                    Text("y ${stale.size - 3} más en la lista de abajo", style = Type.footnote, color = p.label2)
                                }
                            }
                        }
                    }
                }
            }
            kinds.forEach { k ->
                val src = state.sources.getValue(k)
                (if (showDone) src.doneError else src.error)?.let { error ->
                    item("error-$k") { SourceError(k, error, onRetry = { if (showDone) store.refreshDone(k) else store.refresh(k) }) }
                }
            }
            if (showDone && doneRows.isNotEmpty()) {
                item("done-top") { Spacer(Modifier.height(8.dp)) }
                // One lazy item per task, so scrolling lays out only the rows on screen.
                itemsIndexed(doneRows, key = { _, row -> "done-${row.item.source}-${row.item.id}" }) { i, row ->
                    CardSlice(first = i == 0, last = i == doneRows.lastIndex) {
                        SwipeRow(
                            row = row,
                            claude = claudeByRef[row.item.ref],
                            now = now,
                            onAdvance = {},
                            onDelete = { requestDelete(row.item) },
                            onOpen = { detail = row.item },
                            onCopy = {
                                copy(taskPrompt(row.item))
                                record("copy_task_prompt", row.item.ref.toString())
                            },
                        )
                    }
                }
            }
            if (!showDone && filter == ListFilter.DUE) {
                itemsIndexed(rows, key = { _, row -> "due-${row.item.source}-${row.item.id}" }) { i, row ->
                    CardSlice(first = i == 0, last = i == rows.lastIndex) {
                        SwipeRow(
                            row = row,
                            claude = claudeByRef[row.item.ref],
                            now = now,
                            onAdvance = { scope.launch { store.advance(row.item) } },
                            onDelete = { requestDelete(row.item) },
                            onOpen = { detail = row.item },
                            onCopy = {
                                copy(taskPrompt(row.item))
                                record("copy_task_prompt", row.item.ref.toString())
                            },
                        )
                    }
                }
            }
            // Accordion per stage, active work first; inside each, newest change first.
            if (!showDone && filter != ListFilter.DUE) STAGE_ORDER.forEach { stage ->
                val inStage = byStage[stage].orEmpty()
                if (inStage.isNotEmpty()) {
                    val open = stage.name !in collapsed.split(',')
                    item("h-$stage") {
                        StageHeader(stage, inStage.size, open) {
                            val set = collapsed.split(',').filter { it.isNotEmpty() }.toSet()
                            collapsed = (if (open) set + stage.name else set - stage.name).joinToString(",")
                        }
                    }
                    if (open) {
                        itemsIndexed(inStage, key = { _, row -> "$stage-${row.item.source}-${row.item.id}" }) { i, row ->
                            CardSlice(first = i == 0, last = i == inStage.lastIndex) {
                                SwipeRow(
                                    row = row,
                                    claude = claudeByRef[row.item.ref],
                                    now = now,
                                    onAdvance = { scope.launch { store.advance(row.item) } },
                                    onDelete = { requestDelete(row.item) },
                                    onOpen = { detail = row.item },
                                    onCopy = {
                                        copy(taskPrompt(row.item))
                                        record("copy_task_prompt", row.item.ref.toString())
                                    },
                                )
                            }
                        }
                    }
                }
            }
            val shown = if (showDone) doneRows else rows
            if (shown.isEmpty() && !refreshing && kinds.none { state.sources.getValue(it).let { s -> (if (showDone) s.doneError else s.error) != null } }) {
                item("empty") {
                    Text(
                        when {
                            query.isNotBlank() -> "Sin resultados para «${query.trim()}»."
                            showDone -> "Aún no hay tareas finalizadas aquí."
                            filter == ListFilter.DUE -> "Nada vence en los próximos 7 días."
                            else -> "Nada pendiente aquí."
                        },
                        style = Type.body,
                        color = p.label2,
                        modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }

    }

    detail?.let { item ->
        // Always show the freshest copy of the task (it may have moved optimistically).
        val src = state.sources.getValue(item.source)
        val live = src.rows.firstOrNull { it.item.id == item.id } ?: src.done.firstOrNull { it.id == item.id }?.let { TaskRow(it) }
        TaskDetailSheet(
            row = live ?: TaskRow(item),
            reports = feed.reports.filter { item.ref in it.refs() },
            store = store,
            images = ImageLoader(container::image),
            photos = if (container.acceptsPhotos(item.source)) {
                PhotoActions(attach = { container.attachPhoto(item, it) }, detach = { container.detachPhoto(item, it) })
            } else {
                null
            },
            onDismiss = { detail = null },
            onDelete = { requestDelete(item) },
        )
    }
    confirmJiraDelete?.let { item ->
        ConfirmJiraDelete(item, onDismiss = { confirmJiraDelete = null }, onConfirm = {
            confirmJiraDelete = null
            store.delete(item)
        })
    }
    if (creating) {
        CreateTaskSheet(
            initial = filter.kind ?: SourceKind.PHONE,
            onDismiss = { onCreating(false) },
            onCreate = { kind, task ->
                onCreating(false)
                store.create(kind, task)
            },
        )
    }
}

private val STAGE_ORDER = listOf(Stage.DOING, Stage.REVIEW, Stage.TODO)

/** "vence hoy" / "vencida hace 2 d" / "vence en 5 días" for the row subtitle. */
private fun dueLabel(due: Long, now: Long): String = when (val d = dueInDays(due, now)) {
    0L -> "vence hoy"
    1L -> "vence mañana"
    in 2..30 -> "vence en $d días"
    else -> if (d < 0) "vencida hace ${-d} d" else "vence en ${d / 7} sem"
}

/** Big, tappable accordion header for a stage. */
@Composable
private fun StageHeader(stage: Stage, count: Int, open: Boolean, onToggle: () -> Unit) {
    val p = LocalPalette.current
    val turn by animateFloatAsState(if (open) 0f else -90f, label = "chevron")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .semantics {
                role = Role.Button
                stateDescription = if (open) "abierta" else "cerrada"
            }
            .padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 8.dp),
    ) {
        Text(stage.label(), style = Type.title3, color = p.label)
        Text(
            "$count",
            style = Type.footnote.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            modifier = Modifier
                .padding(start = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (stage == Stage.TODO) p.label2 else stage.color(p))
                .padding(horizontal = 8.dp, vertical = 1.dp),
        )
        Spacer(Modifier.weight(1f))
        Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = p.label2, modifier = Modifier.size(26.dp).rotate(turn))
    }
}

@Composable
private fun SourceError(kind: SourceKind, error: String, onRetry: () -> Unit) {
    val p = LocalPalette.current
    Spacer(Modifier.height(12.dp))
    GroupCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            SourceGlyph(kind, 24.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text("${kind.label} no responde", style = Type.headline, color = p.label)
                Text(error, style = Type.footnote, color = p.label2, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Text("Reintentar", style = Type.headline, color = p.accentText, modifier = Modifier.clickable(onClick = onRetry).padding(8.dp))
        }
    }
}

/** Mail-style row: swipe right to advance, swipe left to delete; it always springs back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeRow(row: TaskRow, claude: Report?, now: Long, onAdvance: () -> Unit, onDelete: () -> Unit, onOpen: () -> Unit, onCopy: () -> Unit) {
    val p = LocalPalette.current
    val state = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    val done = stageOf(row.item.status) == Stage.DONE
    val busy = row.pending == Pending.CREATING
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = !done && !busy,
        enableDismissFromEndToStart = !busy,
        onDismiss = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> onAdvance()
                SwipeToDismissBoxValue.EndToStart -> onDelete()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            scope.launch { state.reset() }
        },
        backgroundContent = {
            val toEnd = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Box(
                Modifier.fillMaxSize().background(if (toEnd) p.accent else p.destructive).padding(horizontal = 20.dp),
                contentAlignment = if (toEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Text(if (toEnd) "Avanzar" else "Eliminar", style = Type.headline, color = Color.White)
            }
        },
    ) {
        TaskRowContent(row, claude, now, onOpen, onCopy)
    }
}

@Composable
private fun TaskRowContent(row: TaskRow, claude: Report?, now: Long, onClick: () -> Unit, onCopy: () -> Unit) {
    val p = LocalPalette.current
    val item = row.item
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(p.cell)
            .clickable(enabled = row.pending != Pending.CREATING, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        SourceGlyph(item.source)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(item.title, style = Type.body, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                RefChip(item.ref)
                val stage = stageOf(item.status)
                Text(
                    listOfNotNull(
                        item.status,
                        item.dueAt?.let { dueLabel(it, now) },
                        if (row.pending == Pending.CREATING) "guardando" else item.updatedAt.takeIf { it > 0 }?.let { ago(it, now) },
                    ).joinToString(" · "),
                    style = Type.footnote,
                    color = stage.color(p),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
            if (claude != null) ClaudeLine(claude, now, Modifier.padding(top = 3.dp))
        }
        StatusRail(stageOf(item.status), pending = row.pending != null)
        CopyForClaudeButton(enabled = row.pending != Pending.CREATING, onCopy = onCopy)
    }
}

/** 44 dp target with the Claude mark; turns into a check for a moment after copying. */
@Composable
private fun CopyForClaudeButton(enabled: Boolean, onCopy: () -> Unit) {
    val p = LocalPalette.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1_500); copied = false } }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(start = 6.dp)
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled) {
                onCopy()
                copied = true
            }
            .semantics { contentDescription = if (copied) "Copiado para Claude" else "Copiar para Claude" },
    ) {
        if (copied) {
            Text("✓", style = Type.headline, color = p.success)
        } else {
            Icon(Sparkle, contentDescription = null, tint = if (enabled) ClaudeOrange else p.label2, modifier = Modifier.size(20.dp))
        }
    }
}

/** One word of "Todas | Finalizadas": ink when it is the view shown, gray otherwise. */
@Composable
private fun ViewWord(text: String, on: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Text(
        text,
        style = Type.title2,
        color = if (on) p.label else p.label2,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .semantics {
                role = Role.Tab
                selected = on
            }
            .padding(vertical = 2.dp),
    )
}
