package org.hisn.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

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
}
