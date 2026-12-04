package org.hisn.core.data.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import org.hisn.recovery.domain.companion.CompanionPairingSecret

interface CompanionSecretStore {
    fun loadSecret(): CompanionPairingSecret?
    fun saveSecret(secret: CompanionPairingSecret)
    fun clearSecret()
}

/**
 * Persists the 256-bit Silent Companion pairing secret inside Keystore-backed
 * [EncryptedSharedPreferences] (never in plaintext Room columns or logs).
 */
class EncryptedPrefsCompanionSecretStore(
    context: Context,
    prefsName: String = DEFAULT_PREFS_NAME,
) : CompanionSecretStore {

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

    @Synchronized
    override fun loadSecret(): CompanionPairingSecret? {
        val encoded = encryptedPrefs.getString(KEY_PAIRING_SECRET, null) ?: return null
        if (encoded.isBlank()) return null
        val bytes = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull() ?: return null
        return runCatching { CompanionPairingSecret(bytes) }.getOrNull()
    }

    @Synchronized
    override fun saveSecret(secret: CompanionPairingSecret) {
        val raw = secret.secretBytes()
        try {
            val encoded = Base64.encodeToString(raw, Base64.NO_WRAP)
            val committed = encryptedPrefs.edit()
                .putString(KEY_PAIRING_SECRET, encoded)
                .commit()
            check(committed) { "Failed to persist companion pairing secret" }
        } finally {
            raw.wipe()
        }
    }

    @Synchronized
    override fun clearSecret() {
        encryptedPrefs.edit().remove(KEY_PAIRING_SECRET).commit()
    }

    companion object {
        const val DEFAULT_PREFS_NAME = "hisn_companion_secret_prefs"
        private const val KEY_PAIRING_SECRET = "companion_pairing_secret_v1"
    }
}
