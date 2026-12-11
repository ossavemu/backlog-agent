package dev.ossavemu.backlog.ui

import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.ossavemu.backlog.core.TaskSourceException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

private const val KEY_ALIAS = "backlog_mail_v1"
private const val STORE = "AndroidKeyStore"
private const val IV_BYTES = 12
private const val TAG_BITS = 128

/** How long one fingerprint unlocks the key: enough to read or store the mail keys, not to linger. */
private const val AUTH_SECONDS = 30

actual fun platformCipher(): SecretCipher? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) KeystoreCipher else null

/** AES-256-GCM with a hardware key that needs a strong biometric in the last [AUTH_SECONDS]. */
private object KeystoreCipher : SecretCipher {
    private fun keyStore() = KeyStore.getInstance(STORE).apply { load(null) }

    private fun key(): SecretKey {
        (keyStore().getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(AUTH_SECONDS, KeyProperties.AUTH_BIOMETRIC_STRONG)
            // A new fingerprint enrolled on the phone kills the key: the keys must be fetched again.
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private fun cipher(mode: Int, iv: ByteArray?): Cipher = try {
        Cipher.getInstance("AES/GCM/NoPadding").apply { if (iv == null) init(mode, key()) else init(mode, key(), GCMParameterSpec(TAG_BITS, iv)) }
    } catch (e: UserNotAuthenticatedException) {
        throw TaskSourceException("Pon tu huella otra vez", e)
    } catch (e: KeyPermanentlyInvalidatedException) {
        destroy()
        throw TaskSourceException("Cambiaron las huellas del teléfono: trae las llaves del Mac de nuevo", e)
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val c = cipher(Cipher.ENCRYPT_MODE, null)
        return c.iv + c.doFinal(plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        if (sealed.size <= IV_BYTES) throw TaskSourceException("Las llaves guardadas están dañadas")
        return cipher(Cipher.DECRYPT_MODE, sealed.copyOfRange(0, IV_BYTES)).doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    override fun destroy() {
        runCatching { keyStore().deleteEntry(KEY_ALIAS) }
    }
}

@Composable
actual fun rememberFingerprint(): (suspend (title: String) -> FingerprintResult)? {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    return remember(context) {
        { title ->
            suspendCancellableCoroutine { cont ->
                val cancel = CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                val prompt = BiometricPrompt.Builder(context)
                    .setTitle(title)
                    .setSubtitle("Solo tu huella abre las llaves de correo")
                    .setAllowedAuthenticators(BIOMETRIC_STRONG)
                    .setNegativeButton("Cancelar", context.mainExecutor) { _, _ -> if (cont.isActive) cont.resume(FingerprintResult.CANCELLED) }
                    .build()
                prompt.authenticate(
                    cancel,
                    context.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (cont.isActive) cont.resume(FingerprintResult.OK)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (!cont.isActive) return
                            val none = errorCode == BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS || errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT ||
                                errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE
                            cont.resume(if (none) FingerprintResult.UNAVAILABLE else FingerprintResult.CANCELLED)
                        }
                        // A finger that does not match just lets the prompt ask again.
                    },
                )
            }
        }
    }
}
