package org.hisn.core.data

import android.content.Context
import org.hisn.core.data.db.HisnDatabase
import org.hisn.core.data.db.HisnDatabaseFactory
import org.hisn.core.data.repository.CompanionRepository
import org.hisn.core.data.repository.DopamineTawbahRepository
import org.hisn.core.data.repository.PurityAndTriggerRepository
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
            val purityRepo = PurityAndTriggerRepository(
                dailyPurityDao = db.dailyPurityDao(),
                triggerEventDao = db.triggerEventDao(),
            )
            val dopamineTawbahRepo = DopamineTawbahRepository(
                dopamineAlternativeDao = db.dopamineAlternativeDao(),
                tawbahJournalDao = db.tawbahJournalDao(),
                purityRepository = purityRepo,
            )
            dopamineTawbahRepo.ensureDefaultPresetsSeeded()
            val companionRepo = CompanionRepository(
                companionConfigDao = db.companionConfigDao(),
                secretStore = EncryptedPrefsCompanionSecretStore(appContext),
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
