package org.hisn.core.data

/**
 * Enforces the Zero-Cloud / Local-First storage contract (ADR-003).
 * All user recovery and shield data remains encrypted on-device only.
 */
data class LocalStorageConfig(
    val databaseName: String = "hisn_encrypted.db",
    val cloudSyncEnabled: Boolean = false,
    val analyticsEnabled: Boolean = false,
) {
    init {
        require(!cloudSyncEnabled) { "Cloud sync is prohibited by Zero-Cloud invariant (ADR-003)" }
        require(!analyticsEnabled) { "Analytics/tracking is prohibited by AGENTS.md" }
    }
}
