package dev.ossavemu.backlog.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth

/** Tareas is home; Eventos opens from its header and comes back by gesture. */
private enum class Tab { TASKS, EVENTS }

/** The two halves of the app, switched from the top bar: the backlog itself, and mail. */
private enum class Area { BACKLOG, MAIL }

@Composable
fun App(container: BacklogContainer) {
    AppTheme {
      androidx.compose.runtime.CompositionLocalProvider(LocalRecord provides { action, target -> container.recordAction(action, target) }) {
        val p = LocalPalette.current
        val state by container.store.state.collectAsState()
        var area by rememberSaveable { mutableStateOf(Area.BACKLOG) }
        var creating by rememberSaveable { mutableStateOf(false) }
        var tab by rememberSaveable { mutableStateOf(Tab.TASKS) }
        var settingsOpen by remember { mutableStateOf(false) }
        var auditOpen by remember { mutableStateOf(false) }
        val openFeed by container.openFeed.collectAsState()
        val focus by container.focusRef.collectAsState()
        LaunchedEffect(focus) {
            if (focus != null) {
                area = Area.BACKLOG
                tab = Tab.TASKS
            }
        }
        val feed by container.reports.state.collectAsState()
        val seen by container.seenReportId.collectAsState()
        val unread = feed.reports.count { it.id > seen }
        val onEvents = area == Area.BACKLOG && tab == Tab.EVENTS
        LaunchedEffect(onEvents, feed.reports.firstOrNull()?.id) { if (onEvents) container.markReportsSeen() }
        LaunchedEffect(Unit) { container.store.refreshAll() }
        // If the Mac has a new address on this network, find it and save it.
        LaunchedEffect(Unit) { container.ensureMac() }
        LaunchedEffect(openFeed) {
            if (openFeed) {
                area = Area.BACKLOG
                tab = Tab.EVENTS
                container.openFeed.value = false
            }
        }
        DisposableEffect(onEvents) {
            container.viewingFeed = onEvents
            onDispose { container.viewingFeed = false }
        }

        Column(Modifier.fillMaxSize().frosted()) {
            // The wordmark always leads home: Backlog, on Tareas.
            TopBar(
                area,
                unread = unread,
                onSelect = {
                    area = it
                    if (it == Area.BACKLOG) tab = Tab.TASKS
                },
                onEvents = {
                    area = Area.BACKLOG
                    tab = Tab.EVENTS
                },
                onSettings = { settingsOpen = true },
                onAudit = { auditOpen = true },
            )
            // Back, from Correo or Eventos, by the system gesture or a swipe from left to right.
            SystemBack(enabled = area == Area.MAIL || tab == Tab.EVENTS) {
                if (area == Area.MAIL) area = Area.BACKLOG else tab = Tab.TASKS
            }
            Box(
                // Its own layer: scrolling inside redraws this layer, never the backdrop behind it.
                Modifier.weight(1f).fillMaxWidth().graphicsLayer()
                    .then(
                        when {
                            area == Area.MAIL -> Modifier.swipeRight { area = Area.BACKLOG }
                            tab == Tab.EVENTS -> Modifier.swipeRight { tab = Tab.TASKS }
                            else -> Modifier
                        },
                    ),
            ) {
                when (area) {
                    Area.MAIL -> MailScreen(container)
                    Area.BACKLOG -> when (tab) {
                        Tab.TASKS -> TasksScreen(container, state, creating, onCreating = { creating = it })
                        Tab.EVENTS -> EventsScreen(container, onBack = { tab = Tab.TASKS })
                    }
                }
                // One bottom line: the notice on the left, the + for a new task on the right, never on top of each other.
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.weight(1f)) {
                        NoticeBar(
                            notice = state.notice,
                            onUndo = container.store::undo,
                            onDismiss = container.store::dismissNotice,
                        )
                    }
                    AnimatedVisibility(
                        visible = area == Area.BACKLOG && tab == Tab.TASKS,
                        enter = fadeIn() + scaleIn(initialScale = 0.6f),
                        exit = fadeOut() + scaleOut(targetScale = 0.6f),
                    ) { NewTaskButton { creating = true } }
                }
            }
        }
        if (settingsOpen) SettingsSheet(container, onDismiss = { settingsOpen = false })
        // The computer offered to connect this phone away from home: one yes, nothing to copy.
        val offer by container.remoteOffer.collectAsState()
        if (offer != null) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            RemoteOfferDialog(
                onYes = { scope.launch { container.acceptRemoteOffer() } },
                onNo = { scope.launch { container.declineRemoteOffer() } },
            )
        }
        if (auditOpen) AuditSheet(container.audit, onDismiss = { auditOpen = false })
      }
    }
}

/** BACKLOG | Correo, then Eventos and Ajustes at the right end: the wordmark is the way home. */
@Composable
private fun TopBar(
    area: Area,
    unread: Int,
    onSelect: (Area) -> Unit,
    onEvents: () -> Unit,
    onSettings: () -> Unit,
    onAudit: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
    ) {
        TopWord("BACKLOG", area == Area.BACKLOG, wordmark = true) { onSelect(Area.BACKLOG) }
        Text("|", style = Type.title3, color = p.separator, modifier = Modifier.padding(horizontal = 10.dp))
        TopWord("Correo", area == Area.MAIL, wordmark = false) { onSelect(Area.MAIL) }
        Spacer(Modifier.weight(1f))
        EventsButton(unread, onEvents)
        SettingsButton(onTap = onSettings, onHold = onAudit)
    }
}

@Composable
private fun TopWord(text: String, on: Boolean, wordmark: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val style = if (wordmark) Type.title3.copy(fontWeight = FontWeight.Black, letterSpacing = 1.5.sp) else Type.title3.copy(fontWeight = FontWeight.SemiBold)
    Text(
        text,
        style = style,
        color = if (on) p.label else p.label2,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .semantics {
                role = Role.Tab
                selected = on
            }
            .padding(vertical = 4.dp),
    )
}

@Composable
private fun NewTaskButton(onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(NewTaskSize)
            .glass(CircleShape)
            .clickable(onClickLabel = "Nueva tarea", onClick = onClick)
            .semantics { contentDescription = "Nueva tarea" },
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(p.label), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

private val NewTaskSize = 56.dp

/** Four-point spark, drawn here so the Claude tab has its own mark. */
val Sparkle: ImageVector by lazy {
    ImageVector.Builder("Sparkle", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 2f)
            curveTo(12.6f, 7.2f, 16.8f, 11.4f, 22f, 12f)
            curveTo(16.8f, 12.6f, 12.6f, 16.8f, 12f, 22f)
            curveTo(11.4f, 16.8f, 7.2f, 12.6f, 2f, 12f)
            curveTo(7.2f, 11.4f, 11.4f, 7.2f, 12f, 2f)
            close()
        }
    }.build()
}

internal val BottomBarSpace = 96.dp

/** Calls [onSwipe] when a mostly horizontal drag ends at least a fifth of the width to the right. */
private fun Modifier.swipeRight(onSwipe: () -> Unit): Modifier = pointerInput(Unit) {
    var dx = 0f
    detectHorizontalDragGestures(
        onDragStart = { dx = 0f },
        onDragEnd = { if (dx > size.width / 5f) onSwipe() },
        onDragCancel = { dx = 0f },
    ) { _, amount -> dx += amount }
}
