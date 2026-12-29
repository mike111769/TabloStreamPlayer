package com.tablostream.player

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ProgramAiring(
    val path: String,
    val channelId: String,
    val startMs: Long,
    val durationMs: Long,
    val title: String,
    val subtitle: String,
    val description: String
) {
    val endMs: Long get() = startMs + durationMs
}

data class TabloRecording(
    val path: String,
    val title: String,
    val subtitle: String,
    val description: String,
    val recordedAtMs: Long,
    val durationMs: Long,
    val channelName: String,
    val episodeInfo: String,
    val ready: Boolean
)

object TabloGuideDataParser {
    fun airing(path: String, json: JSONObject): ProgramAiring? {
        return try {
        val details = json.optJSONObject("airing_details") ?: json
        val start = parseInstant(details.optString("datetime")) ?: return null
        val channelPath = details.optString("channel_path")
        val channelId = channelPath.substringAfterLast('/').takeIf(String::isNotBlank)
            ?: return null
        val episode = json.optJSONObject("episode")
        val title = details.optString("show_title").ifBlank {
            json.optJSONObject("program")?.optString("title").orEmpty().ifBlank {
                json.optJSONObject("movie")?.optString("title").orEmpty().ifBlank {
                    json.optJSONObject("sport")?.optString("title").orEmpty().ifBlank {
                        episode?.optString("title").orEmpty()
                    }
                }
            }
        }
        if (title.isBlank()) return null
        val subtype = listOfNotNull(
            episode?.optString("title")?.takeIf(String::isNotBlank),
            episode?.let { e ->
                val season = e.optInt("season_number", -1)
                val number = e.optInt("number", -1)
                if (season >= 0 && number >= 0) "S${season}E${number}" else null
            }
        ).joinToString(" · ")
        ProgramAiring(
            path = path,
            channelId = channelId,
            startMs = start,
            durationMs = details.optLong("duration", 0L).coerceAtLeast(0L) * 1000L,
            title = title,
            subtitle = subtype,
            description = episode?.optString("description")
                ?.takeIf(String::isNotBlank)
                ?: json.optJSONObject("program")?.optString("description").orEmpty()
        )
    } catch (_: Exception) {
        null
    }
    }

    fun recording(path: String, json: JSONObject): TabloRecording? {
        return try {
        val details = json.optJSONObject("airing_details") ?: json
        val episode = json.optJSONObject("episode")
        val movie = json.optJSONObject("movie")
        val sport = json.optJSONObject("sport")
        val program = json.optJSONObject("program")
        val title = details.optString("show_title").ifBlank {
            episode?.optString("series_title").orEmpty().ifBlank {
                movie?.optString("title").orEmpty().ifBlank {
                    sport?.optString("title").orEmpty().ifBlank {
                        program?.optString("title").orEmpty().ifBlank {
                            episode?.optString("title").orEmpty()
                        }
                    }
                }
            }
        }
        if (title.isBlank()) return null
        val video = json.optJSONObject("video_details")
        val channel = details.optJSONObject("channel")
            ?.optJSONObject("channel")
        val dateMs = parseInstant(details.optString("datetime")) ?: 0L
        val episodeInfo = listOfNotNull(
            episode?.optInt("season_number", -1)?.takeIf { it >= 0 }?.let { "Season $it" },
            episode?.optInt("number", -1)?.takeIf { it >= 0 }?.let { "Episode $it" },
            episode?.optString("title")?.takeIf(String::isNotBlank)
        ).joinToString(" · ")
        val sub = episodeInfo.ifBlank {
            movie?.optInt("release_year", -1)?.takeIf { it > 0 }?.toString().orEmpty()
        }
        TabloRecording(
            path = path,
            title = title,
            subtitle = sub,
            description = episode?.optString("description")
                ?.takeIf(String::isNotBlank)
                ?: movie?.optString("plot").orEmpty(),
            recordedAtMs = dateMs,
            durationMs = video?.optLong("duration", 0L)?.takeIf { it > 0L }?.times(1000L)
                ?: details.optLong("duration", 0L).coerceAtLeast(0L) * 1000L,
            channelName = channel?.optString("call_sign").orEmpty(),
            episodeInfo = episodeInfo,
            ready = video?.optString("state").orEmpty() == "finished"
        )
    } catch (_: Exception) {
        null
    }
    }

    private fun parseInstant(value: String): Long? {
        if (value.isBlank()) return null
        value.toLongOrNull()?.let { numeric ->
            return if (numeric in 1_000_000_000L..99_999_999_999L) numeric * 1000L else numeric
        }
        return try {
            Instant.parse(value).toEpochMilli()
        } catch (_: Exception) {
            try {
                OffsetDateTime.parse(value, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: Exception) {
                try {
                    LocalDateTime.parse(value, DateTimeFormatter.ISO_DATE_TIME)
                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}

/** Atomic, identity-scoped local cache of real Tablo airing records. */
class GuideScheduleCache(context: Context) {
    private val file = File(context.filesDir, "guide-schedule-v1.json")
    private val atomicFile = AtomicFile(file)

    @Synchronized
    fun read(identity: GuideCacheIdentity): Pair<Long, List<ProgramAiring>>? {
        return try {
        if (!file.isFile || file.length() !in 1..MAX_CACHE_BYTES) return null
        val input = atomicFile.openRead()
        val text = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(text)
        if (root.optInt("schema") != SCHEMA_VERSION ||
            root.optString("fingerprint") != identity.fingerprint()) return null
        val savedAt = root.optLong("savedAtMs", 0L)
        if (savedAt <= 0L) return null
        val array = root.optJSONArray("airings") ?: return null
        val entries = ArrayList<ProgramAiring>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val path = item.optString("path")
            val channel = item.optString("channelId")
            val start = item.optLong("startMs", 0L)
            val duration = item.optLong("durationMs", 0L)
            val title = item.optString("title")
            if (path.isBlank() || channel.isBlank() || start <= 0L || duration <= 0L || title.isBlank()) continue
            entries += ProgramAiring(
                path,
                channel,
                start,
                duration,
                title,
                item.optString("subtitle"),
                item.optString("description")
            )
        }
        savedAt to entries
    } catch (_: Exception) {
        null
    }
    }

    @Synchronized
    fun write(identity: GuideCacheIdentity, airings: List<ProgramAiring>, savedAtMs: Long) {
        val array = JSONArray()
        airings.forEach { airing ->
            array.put(JSONObject()
                .put("path", airing.path)
                .put("channelId", airing.channelId)
                .put("startMs", airing.startMs)
                .put("durationMs", airing.durationMs)
                .put("title", airing.title)
                .put("subtitle", airing.subtitle)
                .put("description", airing.description))
        }
        val payload = JSONObject()
            .put("schema", SCHEMA_VERSION)
            .put("fingerprint", identity.fingerprint())
            .put("savedAtMs", savedAtMs)
            .put("airings", array)
            .toString()
        require(payload.toByteArray(Charsets.UTF_8).size <= MAX_CACHE_BYTES) {
            "Tablo schedule cache exceeds the safe size limit."
        }
        val output = atomicFile.startWrite()
        try {
            output.write(payload.toByteArray(Charsets.UTF_8))
            output.fd.sync()
            atomicFile.finishWrite(output)
        } catch (e: Exception) {
            atomicFile.failWrite(output)
            throw e
        }
    }

    companion object {
        private const val SCHEMA_VERSION = 1
        private const val MAX_CACHE_BYTES = 16L * 1024L * 1024L
    }
}
