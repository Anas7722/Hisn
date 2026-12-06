package org.hisn.core.data

import android.content.Context
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.KeyStoreException

@RunWith(RobolectricTestRunner::class)
class LocalStorageConfigTest {

    @Test
    fun `default config is strictly local-first with zero cloud and zero analytics`() {
        val config = LocalStorageConfig()
        assertEquals("hisn_encrypted.db", config.databaseName)
        assertFalse(config.cloudSyncEnabled)
        assertFalse(config.analyticsEnabled)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `enabling cloud sync throws to protect Zero-Cloud invariant`() {
        LocalStorageConfig(cloudSyncEnabled = true)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `enabling analytics throws to protect privacy invariant`() {
        LocalStorageConfig(analyticsEnabled = true)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, 35])
    fun `EncryptedLocalStore encrypts at rest and detects tampering across API 26-35`() {
        val context = RuntimeEnvironment.getApplication()
        val store = EncryptedLocalStore(context = context, prefsName = "test_encrypted_store")
        val secretPayload = """{"token":"hisn_secret_value","streak":42}"""

        assertTrue(store.putEncryptedString("payload", secretPayload))

        // Verify raw SharedPreferences file never stores plaintext and uses randomized IVs.
        val rawPrefs = context.getSharedPreferences("test_encrypted_store", Context.MODE_PRIVATE)
        val rawStored = rawPrefs.getString("payload", null)
        assertNotNull(rawStored)
        assertFalse(rawStored!!.contains("hisn_secret_value"))
        assertTrue(rawStored.startsWith("v1:"))

        val readBack = store.readEncryptedString("payload")
        assertEquals(EncryptedReadResult.Value(secretPayload), readBack)

        // Second write of identical plaintext must produce distinct ciphertext (fresh IV).
        assertTrue(store.putEncryptedString("payload_copy", secretPayload))
        assertNotEquals(rawStored, rawPrefs.getString("payload_copy", null))

        // Tampering with stored ciphertext must fail GCM authentication.
        rawPrefs.edit().putString("payload", "v1:tampered_ciphertext_data").commit()
        assertEquals(EncryptedReadResult.CorruptedOrTampered, store.readEncryptedString("payload"))
    }

    @Test(expected = KeyStoreException::class)
    fun `AndroidKeystorePrefsCipher never silently falls back to ephemeral RAM key on KeyStore failure`() {
        val failingCipher = AndroidKeystorePrefsCipher(
            keyProvider = { throw KeyStoreException("Simulated keystore failure") },
        )
        failingCipher.encrypt("sensitive")
    }

    @Test
    fun `createEphemeralForTest rejects truncated or mismatched ciphertext`() {
        val cipherA = AndroidKeystorePrefsCipher.createEphemeralForTest()
        val cipherB = AndroidKeystorePrefsCipher.createEphemeralForTest()
        val encrypted = cipherA.encrypt("secret")
        assertEquals("secret", cipherA.decrypt(encrypted))
        assertNull(cipherB.decrypt(encrypted))
        assertNull(cipherA.decrypt("invalid_prefix"))
    }
}
