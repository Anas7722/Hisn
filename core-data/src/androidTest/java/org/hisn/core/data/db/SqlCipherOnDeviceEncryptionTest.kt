package org.hisn.core.data.db

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.data.security.EncryptedPrefsPassphraseStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.charset.StandardCharsets

@RunWith(AndroidJUnit4::class)
class SqlCipherOnDeviceEncryptionTest {

    private val dbName = "hisn_sqlcipher_instrumentation_test.db"
    private val prefsName = "hisn_test_keystore_prefs"
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun encryptedDatabaseCannotBeReadAsPlaintextSqliteAndFailsWithWrongPassphrase() = runTest {
        val sensitiveArabic = "المحتوى المحرم - ثغرة السهر الليلي"
        val sensitiveGap = "LATE_NIGHT_SOLITUDE_SECRET_MARKER"

        val passphraseStore = EncryptedPrefsPassphraseStore(context, prefsName = prefsName)
        val db = HisnDatabaseFactory.createEncrypted(
            context = context,
            config = LocalStorageConfig(databaseName = dbName),
            passphraseStore = passphraseStore,
        )

        db.dopamineAlternativeDao().insert(
            DopamineAlternativeEntity(
                presetCode = null,
                customTitle = sensitiveArabic,
                categoryCode = "CUSTOM",
                isCustom = true,
                sortOrder = 1,
                usageCount = 1,
                isActive = true,
            ),
        )
        db.tawbahJournalDao().insert(
            TawbahJournalEntity(
                epochDay = 20055L,
                prayedTwoRakaat = true,
                identifiedGapCode = sensitiveGap,
                closureActionCode = "ENABLE_DARK_HOURS_LOCKDOWN",
            ),
        )
        db.close()

        val dbFile = context.getDatabasePath(dbName)
        assertTrue("Database file must exist on disk", dbFile.exists())
        val rawBytes = dbFile.readBytes()
        assertTrue("Encrypted database must be non-empty", rawBytes.size > 16)

        val headerAscii = String(rawBytes.copyOfRange(0, 16), StandardCharsets.US_ASCII)
        assertFalse(
            "SQLCipher database must NOT have plaintext SQLite 3 header",
            headerAscii.startsWith("SQLite format 3"),
        )

        val rawUtf8Lossy = String(rawBytes, StandardCharsets.UTF_8)
        assertFalse(
            "Raw database file must not contain plaintext Arabic payload",
            rawUtf8Lossy.contains(sensitiveArabic),
        )
        assertFalse(
            "Raw database file must not contain plaintext ASCII marker",
            rawUtf8Lossy.contains(sensitiveGap),
        )

        // Re-opening with the same Keystore-backed passphrase succeeds
        val reopenedDb = HisnDatabaseFactory.createEncrypted(
            context = context,
            config = LocalStorageConfig(databaseName = dbName),
            passphraseStore = EncryptedPrefsPassphraseStore(context, prefsName = prefsName),
        )
        val storedAlternatives = reopenedDb.dopamineAlternativeDao().observeAll().first()
        assertEquals(1, storedAlternatives.size)
        assertEquals(sensitiveArabic, storedAlternatives.first().customTitle)
        reopenedDb.close()

        // Opening with a wrong passphrase fails
        HisnDatabaseFactory.ensureNativeLibraryLoaded()
        val wrongPassphrase = ByteArray(32) { 0x5A }
        val wrongDb = Room.databaseBuilder(context, HisnDatabase::class.java, dbName)
            .openHelperFactory(SupportOpenHelperFactory(wrongPassphrase, null, true))
            .build()
        var failedWithWrongKey = false
        try {
            wrongDb.openHelper.readableDatabase
        } catch (_: SQLiteException) {
            failedWithWrongKey = true
        } finally {
            wrongDb.close()
        }
        assertTrue("Opening SQLCipher DB with wrong passphrase must fail", failedWithWrongKey)
    }
}
