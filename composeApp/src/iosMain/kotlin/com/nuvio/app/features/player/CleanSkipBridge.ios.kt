package com.nuvio.app.features.player

internal actual fun createCleanSkipSession(): CleanSkipSession = NoOpCleanSkipSession

private object NoOpCleanSkipSession : CleanSkipSession {
    override suspend fun loadForMedia(
        title: String,
        imdbId: String?,
        contentType: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        sourceUrl: String,
    ) = Unit

    override fun onManualSeek(fromMs: Long, toMs: Long) = Unit

    override fun evaluateSeekTargetMs(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isLoading: Boolean,
        isEnded: Boolean,
        isScrubbing: Boolean,
        initialSeekApplied: Boolean,
        enabled: Boolean,
        enabledCategoryKeys: Set<String>,
    ): Long? = null

    override fun reset() = Unit
}
