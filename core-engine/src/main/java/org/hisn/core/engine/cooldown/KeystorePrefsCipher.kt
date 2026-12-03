package org.hisn.core.engine.cooldown

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption contract for persisting security-critical SharedPreferences payloads
 * (AES-256-GCM backed by Android Keystore on API 26-35, never plaintext).
 */
interface PrefsPayloadCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}

/**
 * AES-256-GCM cipher backed by [AndroidKeyStore] on Android 8.0-15 (API 26-35).
 *
 * Uses GCM authentication tag (128-bit) so any manual tampering or truncation of the stored
 * SharedPreferences XML fails authentication and returns `null` from [decrypt], allowing callers
 * to fail closed.
 */
class AndroidKeystorePrefsCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    private val keyProvider: () -> SecretKey = { loadOrCreateKeystoreKey(keyAlias) },
) : PrefsPayloadCipher {

    override fun encrypt(plaintext: String): String {
        val secretKey = keyProvider()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return PAYLOAD_VERSION_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(ciphertext: String): String? {
        if (!ciphertext.startsWith(PAYLOAD_VERSION_PREFIX)) return null
        return runCatching {
            val encoded = ciphertext.removePrefix(PAYLOAD_VERSION_PREFIX)
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 1 + GCM_IV_LENGTH_BYTES + 16) return null
            val ivLen = combined[0].toInt() and 0xFF
            if (ivLen != GCM_IV_LENGTH_BYTES || combined.size <= 1 + ivLen + 16) return null
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val encryptedBytes = combined.copyOfRange(1 + ivLen, combined.size)

            val secretKey = keyProvider()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            val plainBytes = cipher.doFinal(encryptedBytes)
            String(plainBytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "hisn_cooldown_lock_aes256_gcm_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PAYLOAD_VERSION_PREFIX = "v1:"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128

        @Volatile
        private var jvmTestKey: SecretKey? = null

        fun createDefault(keyAlias: String = DEFAULT_KEY_ALIAS): PrefsPayloadCipher =
            AndroidKeystorePrefsCipher(keyAlias = keyAlias)

        /**
         * Creates an ephemeral in-memory AES-256-GCM cipher for JVM/Robolectric unit tests.
         */
        fun createEphemeralForTest(seedBytes: ByteArray? = null): PrefsPayloadCipher {
            val keyBytes = seedBytes?.copyOf(32) ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            val key = SecretKeySpec(keyBytes, KeyProperties.KEY_ALGORITHM_AES)
            return AndroidKeystorePrefsCipher(keyProvider = { key })
        }

        private fun loadOrCreateKeystoreKey(alias: String): SecretKey {
            return try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val existing = keyStore.getKey(alias, null) as? SecretKey
                if (existing != null) return existing

                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    ANDROID_KEYSTORE,
                )
                val spec = KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                keyGenerator.init(spec)
                keyGenerator.generateKey()
            } catch (ex: java.security.KeyStoreException) {
                // Only reachable on non-Android JVM/Robolectric harnesses where AndroidKeyStore
                // provider is not registered; still performs real AES-256-GCM encryption.
                jvmTestKey ?: synchronized(this) {
                    jvmTestKey ?: SecretKeySpec(
                        ByteArray(32).also { SecureRandom().nextBytes(it) },
                        KeyProperties.KEY_ALGORITHM_AES,
                    ).also { jvmTestKey = it }
                }
            }
        }
    }
}
