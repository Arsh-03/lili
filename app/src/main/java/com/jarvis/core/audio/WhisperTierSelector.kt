package com.jarvis.core.audio

enum class WhisperTier(val key: String, val label: String) {
    BASE("base", "base"),
    SMALL("small", "small")
}

enum class WhisperTierPolicy(val label: String) {
    AUTO("Auto"),
    SMALL("Small"),
    BASE("Base")
}

data class WhisperTierDecision(
    val tier: WhisperTier?,
    val reason: String
)

/**
 * Pure-Kotlin RAM-aware tier selector switching between `whisper-small` (higher accuracy
 * on Indian English/Hindi) and `whisper-base` (lighter/faster under memory pressure).
 *
 * Uses a 400 MB hysteresis band (promote >= 2200 MB, demote < 1800 MB) to prevent
 * thrashing/reloading models on every utterance.
 */
object WhisperTierSelector {
    const val PROMOTE_SMALL_MIN_MB = 2_200L
    const val DEMOTE_SMALL_BELOW_MB = 1_800L
    const val CRITICAL_MIN_MB = 1_200L

    fun select(
        policy: WhisperTierPolicy,
        currentTier: WhisperTier?,
        hasBase: Boolean,
        hasSmall: Boolean,
        availableSystemMb: Long,
        isLowMemory: Boolean
    ): WhisperTierDecision {
        if (!hasBase && !hasSmall) {
            return WhisperTierDecision(null, "no whisper models")
        }

        return when (policy) {
            WhisperTierPolicy.BASE -> {
                if (hasBase) WhisperTierDecision(WhisperTier.BASE, "manual base")
                else WhisperTierDecision(WhisperTier.SMALL, "base missing -> small")
            }

            WhisperTierPolicy.SMALL -> {
                if (hasSmall) {
                    if (isLowMemory && hasBase) {
                        WhisperTierDecision(WhisperTier.BASE, "lowMemory safety -> base")
                    } else if (isLowMemory && availableSystemMb < CRITICAL_MIN_MB) {
                        WhisperTierDecision(null, "critical RAM -> whistle")
                    } else {
                        WhisperTierDecision(WhisperTier.SMALL, "manual small")
                    }
                } else {
                    WhisperTierDecision(WhisperTier.BASE, "small missing -> base")
                }
            }

            WhisperTierPolicy.AUTO -> {
                if (hasSmall && hasBase) {
                    if (isLowMemory) {
                        return WhisperTierDecision(WhisperTier.BASE, "lowMemory -> base")
                    }
                    val useSmall = if (currentTier == WhisperTier.SMALL) {
                        availableSystemMb >= DEMOTE_SMALL_BELOW_MB
                    } else {
                        availableSystemMb >= PROMOTE_SMALL_MIN_MB
                    }
                    if (useSmall) {
                        WhisperTierDecision(WhisperTier.SMALL, "auto small (${availableSystemMb} MB free)")
                    } else {
                        WhisperTierDecision(WhisperTier.BASE, "auto base (${availableSystemMb} MB free)")
                    }
                } else if (hasSmall) {
                    if (isLowMemory || availableSystemMb < CRITICAL_MIN_MB) {
                        WhisperTierDecision(null, "critical RAM -> whistle (${availableSystemMb} MB free)")
                    } else {
                        WhisperTierDecision(WhisperTier.SMALL, "only small (${availableSystemMb} MB free)")
                    }
                } else {
                    WhisperTierDecision(WhisperTier.BASE, "only base")
                }
            }
        }
    }
}
