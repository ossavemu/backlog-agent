package dev.ossavemu.backlog.ui

import androidx.compose.ui.graphics.ImageBitmap

/**
 * Decodes PNG, JPEG, GIF or WebP bytes, downsampled so neither side exceeds [maxSide] pixels
 * (a phone photo can be 4000 px; the screen needs far less). Null when the bytes are not an image.
 */
expect fun decodeImage(bytes: ByteArray, maxSide: Int): ImageBitmap?
