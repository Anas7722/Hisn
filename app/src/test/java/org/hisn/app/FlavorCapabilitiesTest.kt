package org.hisn.app

import org.hisn.core.engine.TierCapabilitiesProvider
import org.junit.Assert.assertEquals
import org.junit.Test

class FlavorCapabilitiesTest {

    @Test
    fun `active tier capabilities match BuildConfig flavor`() {
        val capabilities = TierCapabilitiesProvider.current()
        assertEquals(BuildConfig.FLAVOR, capabilities.flavorName)
        assertEquals(BuildConfig.FLAVOR == "fortress", capabilities.deviceOwnerSupported)
    }
}
