package org.hisn.core.data

import android.content.Context
import androidx.room.withTransaction
import org.hisn.core.data.db.HisnDatabase
import org.hisn.core.data.db.HisnDatabaseFactory
import org.hisn.core.data.repository.CompanionRepository
import org.hisn.core.data.repository.DopamineTawbahRepository
import org.hisn.core.data.repository.PurityAndTriggerRepository
import org.hisn.core.data.security.CompanionSecretStore
import org.hisn.core.data.security.EncryptedPrefsCompanionSecretStore
import java.io.Closeable

/**
 * Encapsulates the SQLCipher-encrypted Room database and repositories so `:app`
 * never depends directly on Room or SQLCipher types.
 */
class HisnRecoveryVault private constructor(
    private val database: HisnDatabase,
    val purityAndTriggerRepository: PurityAndTriggerRepository,
    val dopamineTawbahRepository: DopamineTawbahRepository,
    val companionRepository: CompanionRepository,
) : Closeable {

    override fun close() {
        database.close()
    }

    companion object {
        suspend fun openEncrypted(
            context: Context,
            config: LocalStorageConfig = LocalStorageConfig(),
        ): HisnRecoveryVault {
            val appContext = context.applicationContext
            val db = HisnDatabaseFactory.createEncrypted(appContext, config)
            return buildVault(db, EncryptedPrefsCompanionSecretStore(appContext))
        }

        suspend fun openInMemoryForTesting(
            context: Context,
            secretStore: CompanionSecretStore,
        ): HisnRecoveryVault {
            val db = HisnDatabaseFactory.createInMemoryForTesting(context.applicationContext)
            return buildVault(db, secretStore)
        }

        private suspend fun buildVault(
            db: HisnDatabase,
            secretStore: CompanionSecretStore,
        ): HisnRecoveryVault {
            val txRunner: suspend (suspend () -> Unit) -> Unit = { block ->
                db.withTransaction { block() }
            }
            val purityRepo = PurityAndTriggerRepository(
                dailyPurityDao = db.dailyPurityDao(),
                triggerEventDao = db.triggerEventDao(),
                runInTransaction = txRunner,
            )
            val dopamineTawbahRepo = DopamineTawbahRepository(
                dopamineAlternativeDao = db.dopamineAlternativeDao(),
                tawbahJournalDao = db.tawbahJournalDao(),
                purityRepository = purityRepo,
                runInTransaction = txRunner,
            )
            dopamineTawbahRepo.ensureDefaultPresetsSeeded()
            val companionRepo = CompanionRepository(
                companionConfigDao = db.companionConfigDao(),
                secretStore = secretStore,
                runInTransaction = txRunner,
            )
            return HisnRecoveryVault(
                database = db,
                purityAndTriggerRepository = purityRepo,
                dopamineTawbahRepository = dopamineTawbahRepo,
                companionRepository = companionRepo,
            )
        }
    }
}
