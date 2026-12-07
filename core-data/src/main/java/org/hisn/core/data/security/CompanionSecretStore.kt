package org.hisn.core.data.security

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import org.hisn.recovery.domain.companion.CompanionPairingSecret
import java.io.File
import java.security.GeneralSecurityException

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
    private val prefsName: String = DEFAULT_PREFS_NAME,
) : CompanionSecretStore {

    private val appContext = context.applicationContext

    private val encryptedPrefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            createEncryptedPrefs()
        } catch (_: GeneralSecurityException) {
            deleteCorruptedPrefsFile()
            createEncryptedPrefs()
        }
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            prefsName,
            masterKeyAlias,
            appContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun deleteCorruptedPrefsFile() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            appContext.deleteSharedPreferences(prefsName)
        } else {
            val prefsFile = File(appContext.applicationInfo.dataDir, "shared_prefs/$prefsName.xml")
            if (prefsFile.exists()) {
                prefsFile.delete()
            }
        }
    }

    @Synchronized
    override fun loadSecret(): CompanionPairingSecret? {
        val encoded = runCatching { encryptedPrefs.getString(KEY_PAIRING_SECRET, null) }
            .getOrNull() ?: return null
        if (encoded.isBlank()) return null
        val bytes = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull() ?: return null
        return try {
            CompanionPairingSecret(bytes)
        } catch (_: IllegalArgumentException) {
            null
        } finally {
            bytes.wipe()
        }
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
