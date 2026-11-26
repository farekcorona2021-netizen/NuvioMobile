package com.nuvio.app.features.player

internal interface CleanSkipSession {
    suspend fun loadForMedia(
        title: String,
        imdbId: String?,
        contentType: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        sourceUrl: String,
    )

    fun onManualSeek(fromMs: Long, toMs: Long)

    fun evaluateSeekTargetMs(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isLoading: Boolean,
        isEnded: Boolean,
        isScrubbing: Boolean,
        initialSeekApplied: Boolean,
        enabled: Boolean,
        enabledCategoryKeys: Set<String>,
    ): Long?

    fun reset()
}

internal expect fun createCleanSkipSession(): CleanSkipSession
