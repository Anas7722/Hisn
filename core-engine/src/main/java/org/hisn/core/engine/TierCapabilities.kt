package org.hisn.core.engine

/**
 * Exposes capabilities available in the active Build Flavor (`standard` vs `fortress`).
 */
data class TierCapabilities(
    val flavorName: String,
    val deviceOwnerSupported: Boolean,
)
