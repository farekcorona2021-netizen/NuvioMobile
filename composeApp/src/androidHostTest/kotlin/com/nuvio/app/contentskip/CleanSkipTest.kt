package com.nuvio.app.contentskip

import com.nuvio.app.features.player.AndroidPlaybackEngine
import com.nuvio.app.features.player.AudioTrack
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerSettingsUiState
import com.nuvio.app.features.player.SubtitleTrack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CleanSkipTest {

    @Test
    fun parseValidVideoSkipMultilineSkpFile() {
        val raw = """
            0:00:07.87
            Universal title peeks over horizon

            0:23:13.63 --> 0:23:44.84
            sex 2 (intercourse)

            0:24:36.08 --> 0:24:40.58
            nudity 2 (topless woman)

            1:15:41.6 --> 1:16:19.65
            violence 3 (graphic fight)

            {"local":0}

            data:image/jpeg;base64,/9j/4AAQSkZJRg==
        """.trimIndent()

        val parsed = SkipFileParser.parse(raw)
        assertEquals(7_870L, parsed.referenceTimestampMs)
        assertEquals("Universal title peeks over horizon", parsed.referenceNote)
        assertEquals(3, parsed.scenes.size)

        assertEquals(1_393_630L, parsed.scenes[0].startMs)
        assertEquals(1_424_840L, parsed.scenes[0].endMs)
        assertEquals(CleanSkipCategory.SEX_NUDITY, parsed.scenes[0].category)
        assertEquals(2, parsed.scenes[0].severity)
        assertEquals("intercourse", parsed.scenes[0].description)

        assertEquals(CleanSkipCategory.SEX_NUDITY, parsed.scenes[1].category)
        assertEquals(4_541_600L, parsed.scenes[2].startMs)
        assertEquals(4_579_650L, parsed.scenes[2].endMs)
        assertEquals(CleanSkipCategory.VIOLENCE_GORE, parsed.scenes[2].category)
        assertEquals(3, parsed.scenes[2].severity)
    }

    @Test
    fun parseSingleLineSkpAndAllCategories() {
        val raw = """
            00:01:00.00 --> 00:01:10.50 profanity 1 (swearing)
            00:02:00.00 --> 00:02:15.00 drugs 2 (smoking)
            00:03:00.00 --> 00:03:20.00 frightening 2 (jump scare)
        """.trimIndent()

        val parsed = SkipFileParser.parse(raw)
        assertEquals(3, parsed.scenes.size)
        assertEquals(CleanSkipCategory.PROFANITY, parsed.scenes[0].category)
        assertEquals(CleanSkipCategory.DRUGS, parsed.scenes[1].category)
        assertEquals(CleanSkipCategory.FRIGHTENING_INTENSE, parsed.scenes[2].category)
    }

    @Test
    fun handleInvalidTimestampsUnknownCategoriesAndBlankInput() {
        assertEquals(emptyList(), SkipFileParser.parse("").scenes)
        assertEquals(emptyList(), SkipFileParser.parse("   \n  ").scenes)

        val malformed = """
            not-a-timestamp --> 00:01:00.00
            sex 2 (bad start)

            00:05:00.00 --> 00:04:00.00
            sex 2 (reversed)

            00:06:00.00 --> 00:06:30.00
            unknown_category 1 (ignored)

            00:07:00.00 --> 00:07:20.00
            violence 1 (valid)
        """.trimIndent()

        val parsed = SkipFileParser.parse(malformed)
        assertEquals(1, parsed.scenes.size)
        assertEquals(CleanSkipCategory.VIOLENCE_GORE, parsed.scenes[0].category)
    }

    @Test
    fun streamingOnlyAndMovieEpisodeMatching() = runBlocking {
        assertFalse(SkipEngine.isStreamingSource("file:///storage/emulated/0/movie.mp4"))
        assertFalse(SkipEngine.isStreamingSource("content://media/external/video/1"))
        assertTrue(SkipEngine.isStreamingSource("https://example.com/stream.mkv"))

        val searchHtml = """
            <a href="/exchange/videos/805/">Oppenheimer (2023)</a>
            <a href="/exchange/videos/900/">Game of Thrones S1 E1: Winter Is Coming (2011)</a>
            <a href="/exchange/videos/901/">Game of Thrones S1 E2: The Kingsroad (2011)</a>
        """.trimIndent()

        val movieVideoHtml = """
            <h1>Oppenheimer</h1>
            <a href="https://www.imdb.com/title/tt15398776">IMDB Page</a>
            <form action="/exchange/skip/776/download/">
        """.trimIndent()

        val ep1VideoHtml = """
            <h1><a href="/exchange/series/225/">Game of Thrones</a> S1 E1: Winter Is Coming</h1>
            <a href="https://www.imdb.com/title/tt1480055">IMDB Page</a>
            <form action="/exchange/skip/769/download/">
        """.trimIndent()

        val seriesHtml = """
            <h1>Game of Thrones</h1>
            <a href="https://www.imdb.com/title/tt0944947">IMDB Page</a>
        """.trimIndent()

        val sampleSkp = "0:23:13.63 --> 0:23:44.84\nsex 2 (intercourse)"

        val fetcher = CleanSkipHttpFetcher { url ->
            when {
                url.contains("/exchange/search/") -> searchHtml
                url.endsWith("/exchange/videos/805/") -> movieVideoHtml
                url.endsWith("/exchange/videos/900/") -> ep1VideoHtml
                url.endsWith("/exchange/series/225/") -> seriesHtml
                url.endsWith("/exchange/skip/776/download/") -> sampleSkp
                url.endsWith("/exchange/skip/769/download/") -> sampleSkp
                else -> null
            }
        }

        // Local file must not load
        assertNull(
            SkipEngine.loadSkipFile(
                CleanSkipMediaRequest("Oppenheimer", "tt15398776", "movie", null, null, "file:///movie.mkv"),
                fetcher,
            ),
        )

        // Wrong IMDb ID must not match
        assertNull(
            SkipEngine.loadSkipFile(
                CleanSkipMediaRequest("Oppenheimer", "tt0000001", "movie", null, null, "https://cdn.test/opp.mkv"),
                fetcher,
            ),
        )

        // Valid movie match
        val movieResult = SkipEngine.loadSkipFile(
            CleanSkipMediaRequest("Oppenheimer", "tt15398776", "movie", null, null, "https://cdn.test/opp.mkv"),
            fetcher,
        )
        assertNotNull(movieResult)
        assertEquals(1, movieResult.scenes.size)

        // Wrong episode must not match
        assertNull(
            SkipEngine.loadSkipFile(
                CleanSkipMediaRequest("Game of Thrones", "tt0944947", "series", 1, 2, "https://cdn.test/got2.mkv"),
                fetcher,
            ),
        )

        // Valid episode match
        val ep1Result = SkipEngine.loadSkipFile(
            CleanSkipMediaRequest("Game of Thrones", "tt0944947", "series", 1, 1, "https://cdn.test/got1.mkv"),
            fetcher,
        )
        assertNotNull(ep1Result)
        assertEquals(1, ep1Result.scenes.size)
    }

    @Test
    fun controllerRespectsCategoriesPauseCooldownManualSeekAndEngines() {
        var nowMs = 1_000L
        val controller = SkipController(
            entryMarginMs = 100L,
            seekCooldownMs = 800L,
            clockMs = { nowMs },
        )
        val skipFile = SkipFileParser.parse(
            """
            00:00:10.00 --> 00:00:20.00
            sex 2 (scene 1)

            00:00:30.00 --> 00:00:40.00
            violence 2 (scene 2)
            """.trimIndent(),
        )
        controller.setSkipFile(skipFile)

        // Paused playback must not skip
        assertNull(
            controller.evaluate(
                positionMs = 10_500L,
                durationMs = 120_000L,
                isPlaying = false,
                isLoading = false,
                isEnded = false,
                isScrubbing = false,
                initialSeekApplied = true,
                enabled = true,
                enabledCategories = setOf(CleanSkipCategory.SEX_NUDITY),
            ),
        )

        // Disabled category must not skip
        assertNull(
            controller.evaluate(
                positionMs = 30_500L,
                durationMs = 120_000L,
                isPlaying = true,
                isLoading = false,
                isEnded = false,
                isScrubbing = false,
                initialSeekApplied = true,
                enabled = true,
                enabledCategories = setOf(CleanSkipCategory.SEX_NUDITY),
            ),
        )

        // Enabled category skips cleanly (works with both ExoPlayer and Libmpv controllers)
        val exoFake = FakeEngineController(AndroidPlaybackEngine.ExoPlayer)
        val mpvFake = FakeEngineController(AndroidPlaybackEngine.Libmpv)

        val eval1 = controller.evaluate(
            positionMs = 10_500L,
            durationMs = 120_000L,
            isPlaying = true,
            isLoading = false,
            isEnded = false,
            isScrubbing = false,
            initialSeekApplied = true,
            enabled = true,
            enabledCategories = setOf(CleanSkipCategory.SEX_NUDITY),
        )
        assertNotNull(eval1)
        assertEquals(20_000L, eval1.seekToMs)
        exoFake.seekTo(eval1.seekToMs)
        mpvFake.seekTo(eval1.seekToMs)
        assertEquals(listOf(20_000L), exoFake.seeks)
        assertEquals(listOf(20_000L), mpvFake.seeks)

        // Same scene must not skip repeatedly
        nowMs += 200L
        assertNull(
            controller.evaluate(
                positionMs = 11_000L,
                durationMs = 120_000L,
                isPlaying = true,
                isLoading = false,
                isEnded = false,
                isScrubbing = false,
                initialSeekApplied = true,
                enabled = true,
                enabledCategories = setOf(CleanSkipCategory.SEX_NUDITY),
            ),
        )

        // Manual seek into scene 2 suppresses auto-skip for scene 2
        controller.onManualSeek(fromMs = 20_000L, toMs = 31_000L)
        assertNull(
            controller.evaluate(
                positionMs = 31_500L,
                durationMs = 120_000L,
                isPlaying = true,
                isLoading = false,
                isEnded = false,
                isScrubbing = false,
                initialSeekApplied = true,
                enabled = true,
                enabledCategories = setOf(CleanSkipCategory.SEX_NUDITY, CleanSkipCategory.VIOLENCE_GORE),
            ),
        )

        // Backward seek before scene 2 allows skipping scene 2 again
        controller.onManualSeek(fromMs = 32_000L, toMs = 25_000L)
        val eval2 = controller.evaluate(
            positionMs = 30_500L,
            durationMs = 120_000L,
            isPlaying = true,
            isLoading = false,
            isEnded = false,
            isScrubbing = false,
            initialSeekApplied = true,
            enabled = true,
            enabledCategories = setOf(CleanSkipCategory.SEX_NUDITY, CleanSkipCategory.VIOLENCE_GORE),
        )
        assertNotNull(eval2)
        assertEquals(40_000L, eval2.seekToMs)
    }

    @Test
    fun parseRealVideoSkipFileWithoutParenthesesOrDescriptions() {
        // Captured from https://videoskip.herokuapp.com/exchange/skip/777/download/
        val raw = """
            0:00:15.5

            0:23:12.67 --> 0:24:47.8
            Nudity 3

            1:14:48.57 --> 1:15:13.63
            Nudity 3

            1:15:29.15 --> 1:17:00.29
            Nudity 3

            {"amazon":0}
        """.trimIndent()

        val parsed = SkipFileParser.parse(raw)
        assertEquals(15_500L, parsed.referenceTimestampMs)
        assertEquals(3, parsed.scenes.size)
        assertTrue(parsed.scenes.all { it.category == CleanSkipCategory.SEX_NUDITY })
        assertEquals(3, parsed.scenes.first().severity)
        assertEquals(1_392_670L, parsed.scenes.first().startMs)
        assertEquals(1_487_800L, parsed.scenes.first().endMs)
    }

    @Test
    fun realVideoSkipSearchHtmlPicksExactEpisodeAndDeduplicatesMovieLinks() {
        // Captured structure from VideoSkip's search page. The same movie link appears in both
        // the "skip files" and "requests" tables, and the series page is listed separately.
        val movieSearchHtml = """
            <h3 class="mt-4">Videos with skip files </h3>
            <table class="table table-striped">
                <tr><td><a href="/exchange/videos/805/">Oppenheimer (2023)</a></td></tr>
            </table>
            <h3 class="mt-4">Videos with requests </h3>
            <table class="table table-striped">
                <tr><td><a href="/exchange/videos/805/">Oppenheimer (2023)</a></td></tr>
            </table>
        """.trimIndent()

        assertEquals(
            listOf("/exchange/videos/805/"),
            SkipEngine.extractCandidateVideoPaths(movieSearchHtml, isSeries = false, season = null, episode = null),
        )

        val seriesSearchHtml = """
            <a href="/exchange/series/225/">Game of Thrones</a>
            <a href="/exchange/videos/437/">Game of Thrones S1 E10: Fire and Blood (2011)</a>
            <a href="/exchange/videos/435/">Game of Thrones S1 E1: Winter Is Coming (2011)</a>
            <a href="/exchange/videos/438/">Game of Thrones S1 E2: The Kingsroad (2011)</a>
        """.trimIndent()

        assertEquals(
            listOf("/exchange/videos/435/"),
            SkipEngine.extractCandidateVideoPaths(seriesSearchHtml, isSeries = true, season = 1, episode = 1),
        )
        assertEquals(
            listOf("/exchange/videos/437/"),
            SkipEngine.extractCandidateVideoPaths(seriesSearchHtml, isSeries = true, season = 1, episode = 10),
        )
        assertEquals(
            emptyList(),
            SkipEngine.extractCandidateVideoPaths(seriesSearchHtml, isSeries = true, season = 2, episode = 1),
        )
    }

    @Test
    fun durationClampingAndRewindReEnableSkipping() {
        val controller = SkipController(entryMarginMs = 100L, seekCooldownMs = 0L)
        controller.setSkipFile(
            SkipFileParser.parse(
                """
                00:00:10.00 --> 00:00:20.00
                violence 2 (long scene)
                """.trimIndent(),
            ),
        )

        // Scene ends after the media duration: clamp to the last valid millisecond.
        val clamped = controller.evaluate(
            positionMs = 10_500L,
            durationMs = 15_000L,
            isPlaying = true,
            isLoading = false,
            isEnded = false,
            isScrubbing = false,
            initialSeekApplied = true,
            enabled = true,
            enabledCategories = setOf(CleanSkipCategory.VIOLENCE_GORE),
        )
        assertNotNull(clamped)
        assertEquals(14_999L, clamped.seekToMs)

        // Rewinding before a handled scene makes it eligible again.
        controller.onManualSeek(fromMs = 30_000L, toMs = 5_000L)
        val replay = controller.evaluate(
            positionMs = 10_500L,
            durationMs = 15_000L,
            isPlaying = true,
            isLoading = false,
            isEnded = false,
            isScrubbing = false,
            initialSeekApplied = true,
            enabled = true,
            enabledCategories = setOf(CleanSkipCategory.VIOLENCE_GORE),
        )
        assertNotNull(replay)
        assertEquals(14_999L, replay.seekToMs)
    }

    private class FakeEngineController(
        override val playbackEngine: AndroidPlaybackEngine,
    ) : PlayerEngineController {
        val seeks = mutableListOf<Long>()
        override fun play() = Unit
        override fun pause() = Unit
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        override fun seekBy(offsetMs: Long) = Unit
        override fun retry() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun getAudioTracks(): List<AudioTrack> = emptyList()
        override fun getSubtitleTracks(): List<SubtitleTrack> = emptyList()
        override fun applyAudioLanguagePreferences(languages: List<String>) = Unit
        override fun selectAudioTrack(index: Int) = Unit
        override fun selectSubtitleTrack(index: Int) = Unit
        override fun setSubtitleUri(url: String) = Unit
        override fun clearExternalSubtitle() = Unit
        override fun clearExternalSubtitleAndSelect(trackIndex: Int) = Unit
        override fun configureIosVideoOutput(settings: PlayerSettingsUiState) = Unit
    }
}
