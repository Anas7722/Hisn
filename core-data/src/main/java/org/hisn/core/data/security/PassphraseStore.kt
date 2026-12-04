package org.hisn.core.data.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.security.SecureRandom

/**
 * Provides and persists the 256-bit passphrase used to unlock SQLCipher.
 * Implementations must store key material exclusively on-device via Android Keystore.
 */
interface PassphraseStore {
    fun getOrCreatePassphrase(): ByteArray
    fun hasPassphrase(): Boolean
}

/**
 * Persists a 32-byte random SQLCipher passphrase inside Keystore-backed
 * [EncryptedSharedPreferences] (compatible with API 26-35).
 */
class EncryptedPrefsPassphraseStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : PassphraseStore {

    private val appContext = context.applicationContext

    private val encryptedPrefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            prefsName,
            masterKeyAlias,
            appContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun hasPassphrase(): Boolean =
        !encryptedPrefs.getString(KEY_DB_PASSPHRASE, null).isNullOrBlank()

    @Synchronized
    override fun getOrCreatePassphrase(): ByteArray {
        val existingEncoded = encryptedPrefs.getString(KEY_DB_PASSPHRASE, null)
        if (!existingEncoded.isNullOrBlank()) {
            return Base64.decode(existingEncoded, Base64.NO_WRAP)
        }

        val generated = ByteArray(PASSPHRASE_BYTE_LENGTH)
        SecureRandom().nextBytes(generated)
        val encoded = Base64.encodeToString(generated, Base64.NO_WRAP)
        val committed = encryptedPrefs.edit()
            .putString(KEY_DB_PASSPHRASE, encoded)
            .commit()
        check(committed) { "Failed to persist encrypted SQLCipher passphrase" }
        return generated
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_encrypted_keystore_prefs"
        const val PASSPHRASE_BYTE_LENGTH = 32
        private const val KEY_DB_PASSPHRASE = "db_passphrase_v1"
    }
}

/**
 * Zeroes out sensitive key material in memory immediately after use.
 */
fun ByteArray.wipe() {
    fill(0.toByte())
}
