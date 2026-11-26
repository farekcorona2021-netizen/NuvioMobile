package com.nuvio.app.contentskip

data class CleanSkipEvaluation(
    val seekToMs: Long,
    val skippedScene: CleanSkipScene,
)

class SkipController(
    private val entryMarginMs: Long = DEFAULT_ENTRY_MARGIN_MS,
    private val seekCooldownMs: Long = DEFAULT_SEEK_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private var scenes: List<CleanSkipScene> = emptyList()
    private val skippedSceneIds = mutableSetOf<String>()
    private var lastAutoSeekWallTimeMs: Long = Long.MIN_VALUE
    private var pendingTargetMs: Long? = null

    fun setSkipFile(skipFile: SkipFile?) {
        scenes = skipFile?.scenes.orEmpty()
        skippedSceneIds.clear()
        lastAutoSeekWallTimeMs = Long.MIN_VALUE
        pendingTargetMs = null
    }

    fun reset() {
        scenes = emptyList()
        skippedSceneIds.clear()
        lastAutoSeekWallTimeMs = Long.MIN_VALUE
        pendingTargetMs = null
    }

    fun onManualSeek(fromMs: Long, toMs: Long) {
        pendingTargetMs = null
        lastAutoSeekWallTimeMs = Long.MIN_VALUE

        if (scenes.isEmpty()) return

        // If the user manually seeks into a scene, mark it as handled so CleanSkip doesn't fight them.
        scenes.forEach { scene ->
            if (toMs in scene.startMs until scene.endMs) {
                skippedSceneIds += scene.id
            } else if (toMs < fromMs && toMs < scene.startMs) {
                // Allow re-skipping scenes after the user rewinds past them.
                skippedSceneIds -= scene.id
            }
        }
    }

    fun evaluate(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isLoading: Boolean,
        isEnded: Boolean,
        isScrubbing: Boolean,
        initialSeekApplied: Boolean,
        enabled: Boolean,
        enabledCategories: Set<CleanSkipCategory>,
    ): CleanSkipEvaluation? {
        if (!enabled || enabledCategories.isEmpty() || scenes.isEmpty()) return null
        if (!isPlaying || isLoading || isEnded || isScrubbing || !initialSeekApplied) return null
        if (positionMs < 0L) return null

        val nowMs = clockMs()
        val pending = pendingTargetMs
        if (pending != null) {
            if (positionMs >= pending - POSITION_SETTLE_TOLERANCE_MS) {
                pendingTargetMs = null
            } else if (nowMs - lastAutoSeekWallTimeMs < seekCooldownMs) {
                return null
            }
        }

        val matchingScene = scenes.firstOrNull { scene ->
            scene.category in enabledCategories &&
                scene.id !in skippedSceneIds &&
                (durationMs <= 0L || scene.startMs < durationMs) &&
                positionMs >= (scene.startMs + entryMarginMs) &&
                positionMs < scene.endMs
        } ?: return null

        val targetMs = if (durationMs > 0L) {
            matchingScene.endMs.coerceAtMost((durationMs - 1L).coerceAtLeast(0L))
        } else {
            matchingScene.endMs
        }
        if (targetMs <= positionMs) {
            skippedSceneIds += matchingScene.id
            return null
        }

        skippedSceneIds += matchingScene.id
        lastAutoSeekWallTimeMs = nowMs
        pendingTargetMs = targetMs
        return CleanSkipEvaluation(seekToMs = targetMs, skippedScene = matchingScene)
    }

    companion object {
        const val DEFAULT_ENTRY_MARGIN_MS = 100L
        const val DEFAULT_SEEK_COOLDOWN_MS = 800L
        private const val POSITION_SETTLE_TOLERANCE_MS = 250L
    }
}
