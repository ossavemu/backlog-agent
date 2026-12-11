package dev.ossavemu.backlog.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.alloc
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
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

/** The device's private IPv4 addresses, from getifaddrs (the simulator sees the Mac's own). */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
actual fun localIpv4Addresses(): List<String> = kotlinx.cinterop.memScoped {
    val head = alloc<kotlinx.cinterop.CPointerVar<platform.darwin.ifaddrs>>()
    if (platform.darwin.getifaddrs(head.ptr) != 0) return@memScoped emptyList()
    val out = mutableListOf<String>()
    try {
        var cur = head.value
        while (cur != null) {
            val entry = cur.pointed
            val addr = entry.ifa_addr
            if (addr != null && addr.pointed.sa_family.toInt() == platform.posix.AF_INET) {
                // s_addr is in network order: on a little-endian CPU its low byte is the first octet.
                val raw = addr.reinterpret<platform.posix.sockaddr_in>().pointed.sin_addr.s_addr.toInt()
                val octets = listOf(raw and 0xff, (raw shr 8) and 0xff, (raw shr 16) and 0xff, (raw shr 24) and 0xff)
                if (isPrivate(octets)) out += octets.joinToString(".")
            }
            cur = entry.ifa_next
        }
    } finally {
        platform.darwin.freeifaddrs(head.value)
    }
    out
}

private fun isPrivate(o: List<Int>) = o[0] == 10 || (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168)
