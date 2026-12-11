package dev.ossavemu.backlog.ui

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import dev.ossavemu.backlog.core.ImageUpload
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.border
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.ossavemu.backlog.core.TaskAttachment

/** Fetches an attachment as an image, at most [maxSide] px on its longest side. */
fun interface ImageLoader {
    suspend fun load(url: String, maxSide: Int): ImageBitmap?
}

private const val THUMB_SIDE = 400
private const val FULL_SIDE = 2048

/** Where an image download stands; drives the placeholder. */
private sealed interface Loaded {
    data object Loading : Loaded
    data object Failed : Loaded
    data class Ready(val bitmap: ImageBitmap) : Loaded
}

@Composable
private fun RemoteImage(url: String, maxSide: Int, loader: ImageLoader, description: String, scale: ContentScale, modifier: Modifier) {
    val p = LocalPalette.current
    val state by produceState<Loaded>(Loaded.Loading, url, maxSide) {
        value = loader.load(url, maxSide)?.let(Loaded::Ready) ?: Loaded.Failed
    }
    when (val s = state) {
        is Loaded.Ready -> Image(s.bitmap, contentDescription = description, contentScale = scale, modifier = modifier)
        Loaded.Loading -> Box(modifier.background(p.fill))
        Loaded.Failed -> Box(modifier.background(p.fill), contentAlignment = Alignment.Center) {
            Text("No se pudo cargar", style = Type.caption, color = p.label2)
        }
    }
}

/** What the sheet can do with photos on a task; null when its source keeps none (Jira, for now). */
class PhotoActions(
    val attach: suspend (ImageUpload) -> TaskAttachment,
    val detach: suspend (TaskAttachment) -> Unit,
)

/** How long the gallery waits for a stored photo to show up in the task before giving up the spinner. */
private const val APPEAR_TIMEOUT_MILLIS = 10_000L

/**
 * Images as a swipeable gallery, other files as a list. Tapping an image opens it full screen.
 * With [photos], the gallery ends in an "Añadir foto" tile and the viewer can delete.
 */
@Composable
fun AttachmentsSection(attachments: List<TaskAttachment>, loader: ImageLoader, onOpenFile: (() -> Unit)?, photos: PhotoActions?) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val images = attachments.filter { it.isImage }
    val files = attachments.filterNot { it.isImage }
    var open by remember { mutableStateOf<TaskAttachment?>(null) }
    var busy by remember { mutableStateOf(false) }
    var waitingFor by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberPhotoPicker { upload ->
        val actions = photos ?: return@rememberPhotoPicker
        scope.launch {
            busy = true
            error = null
            try {
                waitingFor = actions.attach(upload).id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "No se pudo guardar la foto"
                busy = false
            }
        }
    }
    // The spinner stays until the stored photo is in the task (the source reloads after saving).
    LaunchedEffect(waitingFor, attachments) {
        val id = waitingFor ?: return@LaunchedEffect
        if (attachments.none { it.id == id }) delay(APPEAR_TIMEOUT_MILLIS)
        waitingFor = null
        busy = false
    }

    val add = pick?.takeIf { photos != null }
    if (images.isNotEmpty() || add != null) {
        SectionHeader(if (photos != null) "Fotos (${images.size})" else "Imágenes (${images.size})")
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            images.forEach { a ->
                RemoteImage(
                    a.thumbnailUrl ?: a.url, THUMB_SIDE, loader, a.filename, ContentScale.Crop,
                    Modifier
                        .size(width = 150.dp, height = 112.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { open = a },
                )
            }
            if (busy) {
                Tile {
                    CircularProgressIndicator(Modifier.size(22.dp), color = p.accentText, strokeWidth = 2.5.dp)
                    Text("Procesando…", style = Type.caption, color = p.label2, modifier = Modifier.padding(top = 8.dp))
                }
            } else if (add != null) {
                Tile(Modifier.clickable(onClick = add).semantics { contentDescription = "Añadir foto" }) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = p.accentText, modifier = Modifier.size(26.dp))
                    Text("Añadir foto", style = Type.caption, color = p.accentText, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        error?.let { Text(it, style = Type.footnote, color = p.destructive, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp)) }
    }
    if (files.isNotEmpty()) {
        SectionHeader("Adjuntos (${files.size})")
        GroupCard {
            files.forEachIndexed { i, f ->
                if (i > 0) InsetDivider(16.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (onOpenFile != null) Modifier.clickable(onClick = onOpenFile) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(f.filename, style = Type.body, color = p.label, maxLines = 1, modifier = Modifier.weight(1f))
                    Text(sizeLabel(f.size), style = Type.footnote, color = p.label2, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
    open?.let { a ->
        ImageViewer(
            a, loader,
            onDismiss = { open = null },
            onDelete = photos?.let { actions ->
                {
                    open = null
                    scope.launch {
                        try {
                            actions.detach(a)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "No se pudo borrar la foto"
                        }
                    }
                }
            },
        )
    }
}

/** A gallery-sized placeholder card (add, processing). */
@Composable
private fun Tile(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .size(width = 112.dp, height = 112.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.cell)
            .border(1.dp, p.separator, RoundedCornerShape(14.dp))
            .then(modifier),
    ) { content() }
}

/** "820 B", "34 KB", "1,2 MB". */
fun sizeLabel(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> {
        val tenths = bytes * 10 / (1024 * 1024)
        "${tenths / 10},${tenths % 10} MB"
    }
}

/** Full-screen viewer: pinch to zoom, drag to pan, double tap to zoom in or back, tap X to close. */
@Composable
private fun ImageViewer(a: TaskAttachment, loader: ImageLoader, onDismiss: () -> Unit, onDelete: (() -> Unit)?) {
    var confirmDelete by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val shown by animateFloatAsState(zoom, label = "zoom")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            RemoteImage(
                a.url, FULL_SIDE, loader, a.filename, ContentScale.Fit,
                Modifier
                    .fillMaxSize()
                    .pointerInput(a.id) {
                        detectTransformGestures { _, move, factor, _ ->
                            zoom = (zoom * factor).coerceIn(1f, 5f)
                            pan = if (zoom == 1f) Offset.Zero else pan + move
                        }
                    }
                    .pointerInput(a.id) {
                        detectTapGestures(onDoubleTap = {
                            if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.5f
                        })
                    }
                    .graphicsLayer {
                        scaleX = shown
                        scaleY = shown
                        translationX = pan.x
                        translationY = pan.y
                    },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(a.filename, style = Type.headline, color = Color.White, maxLines = 1)
                    Text(sizeLabel(a.size), style = Type.footnote, color = Color.White.copy(alpha = 0.7f))
                }
                onDelete?.let { ViewerButton(Icons.Default.Delete, "Borrar foto") { confirmDelete = true } }
                ViewerButton(Icons.Default.Close, "Cerrar", onDismiss)
            }
        }
        if (confirmDelete && onDelete != null) {
            val p = LocalPalette.current
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                containerColor = p.cell,
                title = { Text("¿Borrar esta foto?", style = Type.headline, color = p.label) },
                text = { Text("Se borra de la tarea y de la base de datos. No se puede deshacer.", style = Type.subhead, color = p.label) },
                confirmButton = { TextButton(onClick = onDelete) { Text("Borrar", style = Type.headline, color = p.destructive) } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar", style = Type.body, color = p.accentText) } },
            )
        }
    }
}

@Composable
private fun ViewerButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(start = 10.dp)
            .size(36.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.18f))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}
