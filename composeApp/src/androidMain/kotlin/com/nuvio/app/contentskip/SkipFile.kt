package com.nuvio.app.contentskip

enum class CleanSkipCategory(
    val storedValue: String,
    val displayName: String,
) {
    SEX_NUDITY("sex_nudity", "Sex & Nudity"),
    VIOLENCE_GORE("violence_gore", "Violence & Gore"),
    PROFANITY("profanity", "Profanity"),
    DRUGS("drugs", "Drugs"),
    FRIGHTENING_INTENSE("frightening_intense", "Frightening & Intense Scenes");

    companion object {
        fun fromStoredValue(value: String): CleanSkipCategory? =
            entries.firstOrNull { it.storedValue == value }

        fun fromRawLabel(rawLabel: String): CleanSkipCategory? {
            val normalized = rawLabel.trim().lowercase()
            if (normalized.isEmpty()) return null

            // Match the leading category keyword or known synonyms.
            val firstToken = normalized.substringBefore(' ').substringBefore('(').trim()
            return when {
                firstToken in setOf("sex", "nudity", "sexual", "sexuality", "sex_nudity") ||
                    normalized.startsWith("sex & nudity") ||
                    normalized.startsWith("sexual content") -> SEX_NUDITY

                firstToken in setOf("violence", "gore", "blood", "fighting", "violence_gore") ||
                    normalized.startsWith("violence & gore") -> VIOLENCE_GORE

                firstToken in setOf("profanity", "language", "swearing", "cursing", "curse") -> PROFANITY

                firstToken in setOf("drugs", "drug", "alcohol", "substance", "smoking") -> DRUGS

                firstToken in setOf("frightening", "intense", "scary", "horror", "frightening_intense") ||
                    normalized.startsWith("frightening & intense") -> FRIGHTENING_INTENSE

                else -> null
            }
        }
    }
}

data class CleanSkipScene(
    val startMs: Long,
    val endMs: Long,
    val category: CleanSkipCategory,
    val severity: Int? = null,
    val description: String = "",
    val rawLabel: String = "",
) {
    val id: String
        get() = "$startMs:$endMs:${category.storedValue}"
}

data class SkipFile(
    val scenes: List<CleanSkipScene>,
    val referenceTimestampMs: Long? = null,
    val referenceNote: String? = null,
)

object SkipFileParser {
    private val intervalLineRegex = Regex(
        """^\s*([0-9]+(?::[0-9]{1,2}){1,2}(?:[.,][0-9]{1,3})?)\s*-->\s*([0-9]+(?::[0-9]{1,2}){1,2}(?:[.,][0-9]{1,3})?)(?:\s+(.*))?$""",
    )
    private val singleTimestampLineRegex = Regex(
        """^\s*([0-9]+(?::[0-9]{1,2}){1,2}(?:[.,][0-9]{1,3})?)\s*$""",
    )
    private val labelMetadataRegex = Regex(
        """^([a-zA-Z_&\s-]+?)(?:\s+(\d+))?(?:\s*\(([^)]*)\))?\s*$""",
    )

    fun parse(rawContent: String): SkipFile {
        if (rawContent.isBlank()) return SkipFile(emptyList())

        val lines = rawContent.lineSequence().map { it.trimEnd() }.toList()
        val scenes = mutableListOf<CleanSkipScene>()
        var referenceTimestampMs: Long? = null
        var referenceNote: String? = null

        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty() || line.startsWith("data:image", ignoreCase = true) || line.startsWith("{")) {
                i++
                continue
            }

            val intervalMatch = intervalLineRegex.matchEntire(line)
            if (intervalMatch != null) {
                val startMs = parseTimestampMs(intervalMatch.groupValues[1])
                val endMs = parseTimestampMs(intervalMatch.groupValues[2])
                val inlineText = intervalMatch.groupValues[3].trim()

                val labelText = if (inlineText.isNotEmpty()) {
                    inlineText
                } else {
                    // VideoSkip .skp files place the category/note on the line following the timestamps.
                    var nextIndex = i + 1
                    var collected = ""
                    while (nextIndex < lines.size) {
                        val candidate = lines[nextIndex].trim()
                        if (candidate.isEmpty()) break
                        if (intervalLineRegex.matches(candidate) ||
                            candidate.startsWith("data:image", ignoreCase = true) ||
                            candidate.startsWith("{")
                        ) {
                            break
                        }
                        collected = candidate
                        i = nextIndex
                        break
                    }
                    collected
                }

                if (startMs != null && endMs != null && startMs >= 0L && endMs > startMs) {
                    parseSceneLabel(labelText)?.let { parsedLabel ->
                        scenes += CleanSkipScene(
                            startMs = startMs,
                            endMs = endMs,
                            category = parsedLabel.category,
                            severity = parsedLabel.severity,
                            description = parsedLabel.description,
                            rawLabel = labelText,
                        )
                    }
                }
                i++
                continue
            }

            // Capture optional VideoSkip sync reference header (single timestamp + description line).
            if (referenceTimestampMs == null) {
                val refMatch = singleTimestampLineRegex.matchEntire(line)
                if (refMatch != null) {
                    val refMs = parseTimestampMs(refMatch.groupValues[1])
                    if (refMs != null && refMs >= 0L) {
                        referenceTimestampMs = refMs
                        val nextLine = lines.getOrNull(i + 1)?.trim().orEmpty()
                        if (nextLine.isNotEmpty() && !intervalLineRegex.matches(nextLine) && !nextLine.startsWith("{")) {
                            referenceNote = nextLine
                            i += 2
                            continue
                        }
                    }
                }
            }

            i++
        }

        val sorted = scenes.sortedWith(compareBy<CleanSkipScene> { it.startMs }.thenBy { it.endMs })
        return SkipFile(
            scenes = sorted,
            referenceTimestampMs = referenceTimestampMs,
            referenceNote = referenceNote,
        )
    }

    internal fun parseTimestampMs(raw: String): Long? {
        val cleaned = raw.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null

        val parts = cleaned.split(':')
        if (parts.size !in 2..3) return null

        val hours: Long
        val minutes: Long
        val secondsPart: String
        if (parts.size == 3) {
            hours = parts[0].toLongOrNull() ?: return null
            minutes = parts[1].toLongOrNull() ?: return null
            secondsPart = parts[2]
        } else {
            hours = 0L
            minutes = parts[0].toLongOrNull() ?: return null
            secondsPart = parts[1]
        }

        if (hours < 0L || minutes !in 0L..59L) return null

        val secPieces = secondsPart.split('.')
        if (secPieces.size > 2) return null
        val seconds = secPieces[0].toLongOrNull() ?: return null
        if (seconds !in 0L..59L) return null

        val millis = if (secPieces.size == 2) {
            val frac = secPieces[1]
            if (frac.isEmpty() || frac.any { !it.isDigit() }) return null
            when (frac.length) {
                1 -> frac.toLong() * 100L
                2 -> frac.toLong() * 10L
                else -> frac.take(3).toLong()
            }
        } else {
            0L
        }

        return ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L + millis
    }

    private data class ParsedLabel(
        val category: CleanSkipCategory,
        val severity: Int?,
        val description: String,
    )

    private fun parseSceneLabel(rawLabel: String): ParsedLabel? {
        val trimmed = rawLabel.trim()
        if (trimmed.isEmpty()) return null

        val category = CleanSkipCategory.fromRawLabel(trimmed) ?: return null
        val match = labelMetadataRegex.matchEntire(trimmed)
        val severity = match?.groupValues?.getOrNull(2)?.toIntOrNull()
        val description = match?.groupValues?.getOrNull(3)?.trim().orEmpty()
        return ParsedLabel(
            category = category,
            severity = severity,
            description = description,
        )
    }
}
