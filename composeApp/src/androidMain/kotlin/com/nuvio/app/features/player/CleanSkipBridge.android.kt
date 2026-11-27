package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.nuvio.app.contentskip.CleanSkipCategory
import com.nuvio.app.contentskip.CleanSkipMediaRequest
import com.nuvio.app.contentskip.SkipController
import com.nuvio.app.contentskip.SkipEngine

internal actual fun createCleanSkipSession(): CleanSkipSession = AndroidCleanSkipSession()

private class AndroidCleanSkipSession : CleanSkipSession {
    private val log = Logger.withTag("CleanSkipSession")
    private val controller = SkipController()

    override suspend fun loadForMedia(
        title: String,
        imdbId: String?,
        contentType: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        sourceUrl: String,
    ) {
        controller.reset()
        if (!SkipEngine.isStreamingSource(sourceUrl)) return
        val skipFile = SkipEngine.loadSkipFile(
            CleanSkipMediaRequest(
                title = title,
                imdbId = imdbId,
                contentType = contentType,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                sourceUrl = sourceUrl,
            ),
        )
        controller.setSkipFile(skipFile)
        log.d {
            "CleanSkip loaded ${skipFile?.scenes?.size ?: 0} scenes for " +
                "imdb=$imdbId contentType=$contentType s=$seasonNumber e=$episodeNumber"
        }
    }

    override fun onManualSeek(fromMs: Long, toMs: Long) {
        controller.onManualSeek(fromMs = fromMs, toMs = toMs)
    }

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
    ): Long? {
        val categories = enabledCategoryKeys
            .mapNotNull(CleanSkipCategory::fromStoredValue)
            .toSet()
        return controller.evaluate(
            positionMs = positionMs,
            durationMs = durationMs,
            isPlaying = isPlaying,
            isLoading = isLoading,
            isEnded = isEnded,
            isScrubbing = isScrubbing,
            initialSeekApplied = initialSeekApplied,
            enabled = enabled,
            enabledCategories = categories,
        )?.seekToMs
    }

    override fun reset() {
        controller.reset()
    }
}
