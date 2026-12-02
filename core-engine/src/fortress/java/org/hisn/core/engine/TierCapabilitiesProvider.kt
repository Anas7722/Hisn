package org.hisn.core.engine

object TierCapabilitiesProvider {
    fun current(): TierCapabilities = TierCapabilities(
        flavorName = "fortress",
        deviceOwnerSupported = true,
    )
}
