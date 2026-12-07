package org.hisn.core.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.hisn.core.data.LocalStorageConfig
import org.hisn.core.data.security.EncryptedPrefsPassphraseStore
import org.hisn.core.data.security.PassphraseStore
import org.hisn.core.data.security.wipe

/**
 * Factory for creating the local-only SQLCipher-encrypted [HisnDatabase]
 * across Android 8.0-15 (API 26-35) per ADR-003 and ROADMAP Phase 2.
 */
object HisnDatabaseFactory {

    @Volatile
    private var nativeLibraryLoaded = false

    fun ensureNativeLibraryLoaded() {
        if (!nativeLibraryLoaded) {
            synchronized(this) {
                if (!nativeLibraryLoaded) {
                    System.loadLibrary("sqlcipher")
                    nativeLibraryLoaded = true
                }
            }
        }
    }

    fun buildProductionOpenHelperFactory(passphrase: ByteArray): SupportSQLiteOpenHelper.Factory {
        require(passphrase.isNotEmpty()) { "SQLCipher passphrase must not be empty" }
        return SupportOpenHelperFactory(passphrase, null, true)
    }

    fun createEncrypted(
        context: Context,
        config: LocalStorageConfig = LocalStorageConfig(),
        passphraseStore: PassphraseStore = EncryptedPrefsPassphraseStore(context),
    ): HisnDatabase {
        ensureNativeLibraryLoaded()
        val appContext = context.applicationContext
        val passphrase = passphraseStore.getOrCreatePassphrase()
        return try {
            val factory = buildProductionOpenHelperFactory(passphrase)
            Room.databaseBuilder(appContext, HisnDatabase::class.java, config.databaseName)
                .openHelperFactory(factory)
                .addMigrations(HisnDatabase.MIGRATION_1_2)
                .build()
        } catch (t: Throwable) {
            passphrase.wipe()
            throw t
        }
    }

    fun createInMemoryForTesting(context: Context): HisnDatabase {
        return Room.inMemoryDatabaseBuilder(
            context.applicationContext,
            HisnDatabase::class.java,
        )
            .allowMainThreadQueries()
            .addMigrations(HisnDatabase.MIGRATION_1_2)
            .build()
    }
}
