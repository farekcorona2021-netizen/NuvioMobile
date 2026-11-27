package com.nuvio.app.contentskip

import android.content.Context
import co.touchlab.kermit.Logger
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder

data class CleanSkipMediaRequest(
    val title: String,
    val imdbId: String?,
    val contentType: String?,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val sourceUrl: String,
)

internal fun interface CleanSkipHttpFetcher {
    suspend fun get(url: String): String?
}

object SkipEngine {
    private const val TAG = "CleanSkipEngine"
    private const val BASE_URL = "https://videoskip.herokuapp.com"
    private const val CACHE_DIR_NAME = "cleanskip"
    private const val POSITIVE_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    private const val NEGATIVE_CACHE_TTL_MS = 6L * 60L * 60L * 1000L

    private val log = Logger.withTag(TAG)
    private val imdbPattern = Regex("""tt\d+""")
    private val videoLinkPattern = Regex("""href=["'](/exchange/videos/\d+/)["'][^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
    private val seriesLinkPattern = Regex("""href=["'](/exchange/series/\d+/)["']""", RegexOption.IGNORE_CASE)
    private val skipDownloadPattern = Regex("""action=["'](/exchange/skip/\d+/download/)["']""", RegexOption.IGNORE_CASE)
    private val seasonEpisodePattern = Regex("""S0*(\d+)\s*E0*(\d+)""", RegexOption.IGNORE_CASE)

    private var appContext: Context? = null
    private val cacheMutex = Mutex()
    private val memoryCache = mutableMapOf<String, CachedSkipEntry>()

    private data class CachedSkipEntry(
        val skipFile: SkipFile?,
        val fetchedAtMs: Long,
    )

    private val defaultFetcher = CleanSkipHttpFetcher { url ->
        val response = httpRequestRaw(
            method = "GET",
            url = url,
            headers = mapOf(
                "Accept" to "text/html,text/plain,*/*",
                "User-Agent" to "NuvioMobile/CleanSkip",
            ),
            body = "",
            followRedirects = true,
        )
        if (response.status in 200..299 && response.body.isNotBlank()) response.body else null
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun isStreamingSource(sourceUrl: String): Boolean {
        val trimmed = sourceUrl.trim().lowercase()
        return trimmed.startsWith("http://") || trimmed.startsWith("https://")
    }

    internal fun buildCacheKey(request: CleanSkipMediaRequest): String? {
        if (!isStreamingSource(request.sourceUrl)) return null
        val normalizedImdb = extractImdbId(request.imdbId) ?: return null
        val isSeries = request.contentType.equals("series", ignoreCase = true) ||
            (request.seasonNumber != null && request.episodeNumber != null)
        return if (isSeries) {
            val season = request.seasonNumber ?: return null
            val episode = request.episodeNumber ?: return null
            "series:${normalizedImdb}:s${season}e${episode}"
        } else {
            "movie:$normalizedImdb"
        }
    }

    suspend fun loadSkipFile(request: CleanSkipMediaRequest): SkipFile? =
        loadSkipFile(request, defaultFetcher)

    internal suspend fun loadSkipFile(
        request: CleanSkipMediaRequest,
        fetcher: CleanSkipHttpFetcher,
        nowMs: Long = System.currentTimeMillis(),
    ): SkipFile? {
        val cacheKey = buildCacheKey(request) ?: return null

        cacheMutex.withLock {
            val cached = memoryCache[cacheKey]
            if (cached != null) {
                val ttl = if (cached.skipFile != null) POSITIVE_CACHE_TTL_MS else NEGATIVE_CACHE_TTL_MS
                if (nowMs - cached.fetchedAtMs < ttl) {
                    return cached.skipFile
                }
            }
        }

        readFromDiskCache(cacheKey, nowMs)?.let { diskEntry ->
            cacheMutex.withLock {
                memoryCache[cacheKey] = diskEntry
            }
            return diskEntry.skipFile
        }

        val fetchedResult = runCatching {
            fetchMatchingSkipFile(request, fetcher)
        }.onFailure { error ->
            log.w(error) { "CleanSkip lookup failed for $cacheKey" }
        }

        if (fetchedResult.isFailure) {
            return null
        }

        val skipFile = fetchedResult.getOrNull()
        if (skipFile != null && skipFile.parsed.scenes.isNotEmpty()) {
            writeToDiskCache(cacheKey, skipFile.rawOriginalText)
            cacheMutex.withLock {
                memoryCache[cacheKey] = CachedSkipEntry(skipFile.parsed, nowMs)
            }
            return skipFile.parsed
        }

        // Cache confirmed misses in memory briefly so we don't spam VideoSkip on replay.
        cacheMutex.withLock {
            memoryCache[cacheKey] = CachedSkipEntry(null, nowMs)
        }
        return null
    }

    suspend fun clearCache() {
        cacheMutex.withLock {
            memoryCache.clear()
        }
        withContext(Dispatchers.IO) {
            cacheDir()?.deleteRecursively()
        }
    }

    private data class FetchedSkipPayload(
        val parsed: SkipFile,
        val rawOriginalText: String,
    )

    private suspend fun fetchMatchingSkipFile(
        request: CleanSkipMediaRequest,
        fetcher: CleanSkipHttpFetcher,
    ): FetchedSkipPayload? {
        val normalizedImdb = extractImdbId(request.imdbId) ?: return null
        val isSeries = request.contentType.equals("series", ignoreCase = true) ||
            (request.seasonNumber != null && request.episodeNumber != null)

        val cleanTitle = request.title.trim()
        if (cleanTitle.isEmpty()) return null

        val encodedQuery = withContext(Dispatchers.IO) {
            URLEncoder.encode(cleanTitle, "UTF-8")
        }
        val searchUrl = "$BASE_URL/exchange/search/?q=$encodedQuery"
        val searchHtml = fetcher.get(searchUrl) ?: return null

        val candidateVideos = extractCandidateVideoPaths(
            searchHtml = searchHtml,
            isSeries = isSeries,
            season = request.seasonNumber,
            episode = request.episodeNumber,
        )

        for (videoPath in candidateVideos.take(5)) {
            val videoHtml = fetcher.get("$BASE_URL$videoPath") ?: continue
            if (isSeries && !videoPageMatchesEpisode(videoHtml, request.seasonNumber, request.episodeNumber)) {
                continue
            }

            // Movie pages carry the movie IMDb ID; episode pages carry the episode IMDb ID
            // while linking to the series page that carries the series IMDb ID.
            var imdbMatched = videoPageMatchesImdb(videoHtml, normalizedImdb)
            if (!imdbMatched && isSeries) {
                val seriesPath = seriesLinkPattern.find(videoHtml)?.groupValues?.getOrNull(1)
                if (seriesPath != null) {
                    val seriesHtml = fetcher.get("$BASE_URL$seriesPath")
                    if (seriesHtml != null && videoPageMatchesImdb(seriesHtml, normalizedImdb)) {
                        imdbMatched = true
                    }
                }
            }
            if (!imdbMatched) continue

            val downloadPaths = skipDownloadPattern.findAll(videoHtml)
                .mapNotNull { it.groupValues.getOrNull(1) }
                .distinct()
                .toList()
            for (downloadPath in downloadPaths) {
                val rawSkp = fetcher.get("$BASE_URL$downloadPath") ?: continue
                val parsed = SkipFileParser.parse(rawSkp)
                if (parsed.scenes.isNotEmpty()) {
                    return FetchedSkipPayload(parsed = parsed, rawOriginalText = rawSkp)
                }
            }
        }

        return null
    }

    internal fun extractCandidateVideoPaths(
        searchHtml: String,
        isSeries: Boolean,
        season: Int?,
        episode: Int?,
    ): List<String> {
        val matches = videoLinkPattern.findAll(searchHtml).toList()
        if (matches.isEmpty()) return emptyList()

        val ordered = LinkedHashSet<String>()
        for (match in matches) {
            val path = match.groupValues[1]
            val linkText = match.groupValues[2]
            if (isSeries) {
                val seMatch = seasonEpisodePattern.find(linkText)
                if (seMatch != null) {
                    val s = seMatch.groupValues[1].toIntOrNull()
                    val e = seMatch.groupValues[2].toIntOrNull()
                    if (s == season && e == episode) {
                        ordered += path
                    }
                }
            } else {
                if (!seasonEpisodePattern.containsMatchIn(linkText)) {
                    ordered += path
                }
            }
        }
        return ordered.toList()
    }

    internal fun videoPageMatchesImdb(videoHtml: String, expectedImdbId: String): Boolean =
        videoHtml.contains("imdb.com/title/$expectedImdbId", ignoreCase = true)

    internal fun videoPageMatchesEpisode(videoHtml: String, season: Int?, episode: Int?): Boolean {
        if (season == null || episode == null) return false
        val seMatch = seasonEpisodePattern.find(videoHtml) ?: return false
        return seMatch.groupValues[1].toIntOrNull() == season &&
            seMatch.groupValues[2].toIntOrNull() == episode
    }

    internal fun extractImdbId(raw: String?): String? =
        raw?.let { imdbPattern.find(it)?.value }

    private fun cacheDir(): File? =
        appContext?.let { File(it.cacheDir, CACHE_DIR_NAME).apply { mkdirs() } }

    private fun cacheFileFor(cacheKey: String): File? {
        val dir = cacheDir() ?: return null
        val safeName = cacheKey.replace(Regex("""[^a-zA-Z0-9._-]"""), "_") + ".skp"
        return File(dir, safeName)
    }

    private suspend fun readFromDiskCache(cacheKey: String, nowMs: Long): CachedSkipEntry? =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = cacheFileFor(cacheKey) ?: return@runCatching null
                if (!file.exists()) return@runCatching null
                val fetchedAtMs = file.lastModified()
                if (nowMs - fetchedAtMs >= POSITIVE_CACHE_TTL_MS) {
                    file.delete()
                    return@runCatching null
                }
                val parsed = SkipFileParser.parse(file.readText())
                if (parsed.scenes.isEmpty()) {
                    null
                } else {
                    CachedSkipEntry(skipFile = parsed, fetchedAtMs = fetchedAtMs)
                }
            }.onFailure { error ->
                log.w(error) { "CleanSkip disk cache read failed for $cacheKey" }
            }.getOrNull()
        }

    private suspend fun writeToDiskCache(cacheKey: String, rawSkp: String) {
        withContext(Dispatchers.IO) {
            val file = cacheFileFor(cacheKey) ?: return@withContext
            runCatching { file.writeText(rawSkp) }
        }
    }
}
