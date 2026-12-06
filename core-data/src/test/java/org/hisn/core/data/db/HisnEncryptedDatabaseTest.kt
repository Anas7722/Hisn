package org.hisn.core.data.db

import android.os.Build
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.hisn.core.data.security.wipe
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O, Build.VERSION_CODES.Q, Build.VERSION_CODES.TIRAMISU, 35])
class HisnEncryptedDatabaseTest {

    private lateinit var db: HisnDatabase

    @Before
    fun setUp() {
        db = HisnDatabaseFactory.createInMemoryForTesting(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `production open helper factory is SQLCipher SupportOpenHelperFactory`() {
        val passphrase = ByteArray(32) { idx -> (idx + 1).toByte() }
        val factory = HisnDatabaseFactory.buildProductionOpenHelperFactory(passphrase)
        assertTrue(factory is SupportOpenHelperFactory)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `production open helper factory rejects empty passphrase`() {
        HisnDatabaseFactory.buildProductionOpenHelperFactory(ByteArray(0))
    }

    @Test
    fun `wipe clears sensitive passphrase bytes in memory`() {
        val secret = byteArrayOf(10, 20, 30, 40)
        secret.wipe()
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), secret)
    }

    @Test
    fun `all five DAOs persist and emit local recovery records accurately`() = runTest {
        // 1. Daily purity
        val purityDao = db.dailyPurityDao()
        purityDao.upsert(
            DailyPurityEntity(
                epochDay = 20050L,
                isClean = true,
                slipCount = 0,
                urgesOvercome = 2,
                updatedEpochDay = 20050L,
            ),
        )
        assertEquals(1, purityDao.observeAll().first().size)
        assertEquals(2, purityDao.getByEpochDay(20050L)?.urgesOvercome)

        // 2. Trigger events
        val triggerDao = db.triggerEventDao()
        val triggerId = triggerDao.insert(
            TriggerEventEntity(
                epochDay = 20050L,
                hourOfDay = 23,
                emotionCode = "LONELINESS",
                sourceAppCode = "SHORT_VIDEO_FEED",
                outcomeCode = "URGE_OVERCOME",
            ),
        )
        assertTrue(triggerId > 0L)
        assertEquals(1, triggerDao.observeAll().first().size)
        triggerDao.deleteById(triggerId)
        assertEquals(0, triggerDao.observeAll().first().size)

        // 3. Dopamine alternatives
        val dopamineDao = db.dopamineAlternativeDao()
        val presetId = dopamineDao.insert(
            DopamineAlternativeEntity(
                presetCode = "QURAN_RECITATION",
                customTitle = null,
                categoryCode = "SPIRITUAL",
                isCustom = false,
                sortOrder = 1,
                usageCount = 0,
                isActive = true,
            ),
        )
        val customId = dopamineDao.insert(
            DopamineAlternativeEntity(
                presetCode = null,
                customTitle = "قراءة ورد المساء",
                categoryCode = "CUSTOM",
                isCustom = true,
                sortOrder = 2,
                usageCount = 0,
                isActive = true,
            ),
        )
        dopamineDao.incrementUsage(customId)
        dopamineDao.setActive(presetId, false)
        val alternatives = dopamineDao.observeAll().first()
        assertEquals(2, alternatives.size)
        assertEquals(false, dopamineDao.getById(presetId)?.isActive)
        assertEquals(1, dopamineDao.getById(customId)?.usageCount)
        dopamineDao.deleteCustomById(presetId) // non-custom must not be deleted
        assertNotNull(dopamineDao.getById(presetId))
        dopamineDao.deleteCustomById(customId)
        assertNull(dopamineDao.getById(customId))

        // 4. Tawbah journal
        val tawbahDao = db.tawbahJournalDao()
        tawbahDao.insert(
            TawbahJournalEntity(
                epochDay = 20050L,
                prayedTwoRakaat = true,
                identifiedGapCode = "LATE_NIGHT_SOLITUDE",
                closureActionCode = "ENABLE_DARK_HOURS_LOCKDOWN",
            ),
        )
        assertEquals(1, tawbahDao.observeAll().first().size)

        // 5. Companion config
        val companionDao = db.companionConfigDao()
        companionDao.upsert(
            CompanionConfigEntity(
                pairFingerprintHex = "A1B2C3D4E5F60708",
                isPaired = true,
                requireApprovalForUnlock = true,
                relayEndpointUrl = null,
                lastOutboundSequence = 3,
                lastInboundSequence = 1,
            ),
        )
        assertEquals("A1B2C3D4E5F60708", companionDao.observeConfig().first()?.pairFingerprintHex)
        companionDao.clear()
        assertNull(companionDao.getConfig())
    }
}
