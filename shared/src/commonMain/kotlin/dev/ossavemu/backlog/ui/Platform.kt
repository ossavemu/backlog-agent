package dev.ossavemu.backlog.ui

import androidx.compose.runtime.Composable

/** Copies plain text to the system clipboard. */
@Composable
expect fun rememberCopyToClipboard(): (String) -> Unit

/**
 * Opens the system photo picker and hands back the chosen photo; null where this platform has
 * none yet (iOS), so the UI hides "Añadir foto".
 */
@Composable
expect fun rememberPhotoPicker(onPicked: (dev.ossavemu.backlog.core.ImageUpload) -> Unit): (() -> Unit)?

/** Documents picked in one go: the ones loaded, and the names of those too big to load. */
class PickedDocuments(val files: List<dev.ossavemu.backlog.core.MailFile>, val tooBig: List<String>)

/** Opens the system document picker (any type, several at once); null where this platform has none yet. */
@Composable
expect fun rememberDocumentPicker(onPicked: (PickedDocuments) -> Unit): (() -> Unit)?

/** Handles the system back gesture while [enabled]; a no-op where the platform has none. */
@Composable
expect fun SystemBack(enabled: Boolean, onBack: () -> Unit)

/** Records a UI action in the phone's audit log (provided by the app root; a no-op in previews). */
val LocalRecord = androidx.compose.runtime.staticCompositionLocalOf<(action: String, target: String?) -> Unit> { { _, _ -> } }

/** This device's IPv4 addresses on its local networks (Wi-Fi), where the Mac hub is looked for. */
expect fun localIpv4Addresses(): List<String>
