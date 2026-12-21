package eu.mrbali83.aiscalper.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import eu.mrbali83.aiscalper.core.model.TradingMode
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** OKX API credentials. toString() never prints secrets, so they can't leak into logs. */
data class ApiCredentials(val apiKey: String, val secret: String, val passphrase: String) {
    val isComplete: Boolean get() = apiKey.isNotBlank() && secret.isNotBlank() && passphrase.isNotBlank()
    val maskedKey: String get() = if (apiKey.length <= 8) "••••" else apiKey.take(4) + "••••" + apiKey.takeLast(4)
    override fun toString(): String = "ApiCredentials(key=$maskedKey)"
}

/**
 * Stores API credentials encrypted with AES-256-GCM using a key that lives in the Android
 * Keystore (hardware-backed where available). Nothing is ever stored in plain text, and
 * backups are disabled in the manifest.
 */
class CredentialStore(context: Context) {
    private val prefs = context.getSharedPreferences("secure_credentials", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(enc: String): String? = try {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val iv = all.copyOfRange(0, 12)
        val ct = all.copyOfRange(12, all.size)
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(c.doFinal(ct), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    fun save(mode: TradingMode, creds: ApiCredentials) {
        require(mode != TradingMode.PAPER) { "Paper trading needs no credentials" }
        prefs.edit()
            .putString("${mode.name}.key", encrypt(creds.apiKey.trim()))
            .putString("${mode.name}.secret", encrypt(creds.secret.trim()))
            .putString("${mode.name}.pass", encrypt(creds.passphrase))
            .apply()
    }

    fun load(mode: TradingMode): ApiCredentials? {
        if (mode == TradingMode.PAPER) return null
        val k = prefs.getString("${mode.name}.key", null)?.let { decrypt(it) } ?: return null
        val s = prefs.getString("${mode.name}.secret", null)?.let { decrypt(it) } ?: return null
        val p = prefs.getString("${mode.name}.pass", null)?.let { decrypt(it) } ?: return null
        return ApiCredentials(k, s, p).takeIf { it.isComplete }
    }

    fun clear(mode: TradingMode) {
        prefs.edit().remove("${mode.name}.key").remove("${mode.name}.secret").remove("${mode.name}.pass").apply()
    }

    fun has(mode: TradingMode): Boolean = load(mode) != null

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "mrbali83_aiscalper_api_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
