package dev.ossavemu.backlog.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import java.io.ByteArrayOutputStream
import dev.ossavemu.backlog.core.ImageUpload
import dev.ossavemu.backlog.core.MailFile
import dev.ossavemu.backlog.core.PICK_MAX_BYTES
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import android.provider.OpenableColumns
import android.net.Uri
import android.graphics.ImageDecoder
import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun rememberCopyToClipboard(): (String) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { text ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Prompt para Claude", text))
        }
    }
}

/** Formats the hub reads as they come; anything else (HEIC, AVIF...) is converted here first. */
private val HUB_READABLE = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/bmp")

/** JPEG quality for that conversion: near-lossless, the hub compiles it again anyway. */
private const val HANDOFF_QUALITY = 95

@Composable
actual fun rememberPhotoPicker(onPicked: (ImageUpload) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { readUpload(context, uri)?.let(onPicked) }
    }
    return remember(launcher) { { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }
}

private suspend fun readUpload(context: Context, uri: Uri): ImageUpload? = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri) ?: "image/jpeg"
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "foto"
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext null
    if (mime in HUB_READABLE) return@withContext ImageUpload(name, mime, bytes)
    // ImageDecoder applies the EXIF rotation, so the JPEG handed over is already upright.
    val bitmap = runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) }.getOrNull() ?: return@withContext null
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, HANDOFF_QUALITY, out)
    ImageUpload(name.substringBeforeLast('.') + ".jpg", "image/jpeg", out.toByteArray())
}

@Composable
actual fun rememberDocumentPicker(onPicked: (PickedDocuments) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { onPicked(readDocuments(context, uris)) }
    }
    return remember(launcher) { { launcher.launch(arrayOf("*/*")) } }
}

private suspend fun readDocuments(context: Context, uris: List<Uri>): PickedDocuments = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val files = mutableListOf<MailFile>()
    val tooBig = mutableListOf<String>()
    uris.forEach { uri ->
        var name = "documento"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size > PICK_MAX_BYTES) {
            tooBig += name
            return@forEach
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@forEach
        if (bytes.size > PICK_MAX_BYTES) tooBig += name else files += MailFile.picked(name, resolver.getType(uri) ?: "application/octet-stream", bytes)
    }
    PickedDocuments(files, tooBig)
}

@Composable
actual fun SystemBack(enabled: Boolean, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

actual fun localIpv4Addresses(): List<String> = try {
    java.net.NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<java.net.Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
} catch (e: java.net.SocketException) {
    emptyList()
}
