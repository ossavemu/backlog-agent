package dev.ossavemu.backlog.ui

import androidx.compose.runtime.Composable
import dev.ossavemu.backlog.core.AppJson
import dev.ossavemu.backlog.core.MailSecrets
import dev.ossavemu.backlog.core.TaskSourceException
import kotlin.io.encoding.Base64

/**
 * Encrypts with a key the OS keeps in hardware and releases only for a short while after a strong
 * fingerprint. Calls outside that window fail, so the mail keys cannot be read without the finger.
 */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(sealed: ByteArray): ByteArray
    /** Destroys the hardware key; whatever it sealed becomes unreadable. */
    fun destroy()
}

/** The platform's fingerprint-bound cipher; null where there is none (iOS for now, old Android). */
expect fun platformCipher(): SecretCipher?

enum class FingerprintResult { OK, CANCELLED, UNAVAILABLE }

/** Shows the system fingerprint prompt; null where this platform cannot (the Correo tab then explains why). */
@Composable
expect fun rememberFingerprint(): (suspend (title: String) -> FingerprintResult)?

private const val VAULT_KEY = "mail_vault_v1"

/** The mail keys, sealed in the app's storage. Reading and writing both need a fresh fingerprint. */
class MailVault(private val kv: KeyValueStore, private val cipher: SecretCipher?) {
    val supported: Boolean get() = cipher != null
    val hasKeys: Boolean get() = !kv.get(VAULT_KEY).isNullOrEmpty()

    fun store(s: MailSecrets) {
        val c = cipher ?: throw TaskSourceException("Este teléfono no tiene huella segura")
        kv.putAll(mapOf(VAULT_KEY to Base64.encode(c.encrypt(AppJson.encodeToString(MailSecrets.serializer(), s).encodeToByteArray()))))
    }

    fun read(): MailSecrets {
        val c = cipher ?: throw TaskSourceException("Este teléfono no tiene huella segura")
        val sealed = kv.get(VAULT_KEY)?.takeIf { it.isNotEmpty() } ?: throw TaskSourceException("Aún no hay llaves de correo en el teléfono")
        return AppJson.decodeFromString(MailSecrets.serializer(), c.decrypt(Base64.decode(sealed)).decodeToString())
    }

    fun forget() {
        kv.putAll(mapOf(VAULT_KEY to ""))
        cipher?.destroy()
    }
}
