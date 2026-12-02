package org.hisn.vision.shield

/**
 * Target gender selection for on-device visual blur filtering (ADR-004).
 */
enum class GenderTarget {
    FEMALE,
    MALE,
    BOTH,
}

/**
 * Independent visual filtering strategies supported offline across any installed or system app.
 */
sealed interface VisionFilterStrategy {
    data object Off : VisionFilterStrategy
    data object Grayscale : VisionFilterStrategy
    data class GenderBlur(val target: GenderTarget) : VisionFilterStrategy
}

/**
 * Universal app scope for the Vision Shield (never restricted to a hardcoded app allowlist).
 */
sealed interface VisionAppScope {
    fun shouldFilter(packageName: String): Boolean

    data object AllApps : VisionAppScope {
        override fun shouldFilter(packageName: String): Boolean = packageName.isNotBlank()
    }

    data class ExcludePackages(val excluded: Set<String>) : VisionAppScope {
        override fun shouldFilter(packageName: String): Boolean =
            packageName.isNotBlank() && packageName !in excluded
    }
}
