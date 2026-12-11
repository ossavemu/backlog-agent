package dev.ossavemu.backlog.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIPasteboard

@Composable
actual fun rememberCopyToClipboard(): (String) -> Unit = remember {
    { text -> UIPasteboard.generalPasteboard.string = text }
}

@Composable
actual fun rememberPhotoPicker(onPicked: (dev.ossavemu.backlog.core.ImageUpload) -> Unit): (() -> Unit)? = null

@Composable
actual fun rememberDocumentPicker(onPicked: (PickedDocuments) -> Unit): (() -> Unit)? = null

@Composable
actual fun SystemBack(enabled: Boolean, onBack: () -> Unit) = Unit
