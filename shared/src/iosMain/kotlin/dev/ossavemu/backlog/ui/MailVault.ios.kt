package dev.ossavemu.backlog.ui

import androidx.compose.runtime.Composable

// iOS has no Keychain + Face ID binding yet: the Correo tab says so instead of storing keys unprotected.
actual fun platformCipher(): SecretCipher? = null

@Composable
actual fun rememberFingerprint(): (suspend (title: String) -> FingerprintResult)? = null
