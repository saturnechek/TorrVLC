package com.torr.vlc.data

import android.content.Intent
import android.os.Bundle
import java.util.Locale

/** Метаданные, которые Lampa кладёт в extras интента. */
object Meta {

    private val seriesKeys = listOf(
        "first_title", "series_title", "show_title", "tv_title", "movie_title",
        "series", "show", "series_name", "content_name"
    )
    private val titleKeys = listOf(
        "title", "android.intent.extra.TITLE", "displayName", "forcename",
        "videoTitle", "display_title", "displayTitle", "filename"
    )
    private val episodeTitleKeys = listOf(
        "episode_title", "episode_name", "ep_name", "subtitle", "part_title", "part"
    )
    private val seasonKeys = listOf("season", "season_number", "seasonNumber")
    private val episodeKeys = listOf("episode", "episode_number", "ep", "episodeNumber")
    private val positionKeys = listOf(
        "position", "precise_position", "pos", "extra_position", "start_position", "time"
    )

    fun all(intent: Intent?): Map<String, String> {
        val b: Bundle = intent?.extras ?: return emptyMap()
        val out = HashMap<String, String>()
        for (key in b.keySet()) {
            when (val v = b.get(key)) {
                is String -> if (v.isNotBlank()) out[key] = v
                is Int, is Long, is Float, is Double, is Boolean -> out[key] = v.toString()
            }
        }
        intent?.dataString?.let { out["__url"] = it }
        return out
    }

    fun series(extras: Map<String, String>): String? =
        seriesKeys.firstNotNullOfOrNull { k ->
            extras[k]?.takeIf { it.isNotBlank() && !it.startsWith("http", true) }
        }

    fun title(extras: Map<String, String>): String? =
        titleKeys.firstNotNullOfOrNull { k ->
            extras[k]?.takeIf { it.isNotBlank() && !it.startsWith("http", true) }
        }

    fun episodeTitle(extras: Map<String, String>): String? =
        episodeTitleKeys.firstNotNullOfOrNull { k ->
            extras[k]?.takeIf { it.isNotBlank() && !it.startsWith("http", true) }
        }

    fun season(extras: Map<String, String>): Int? =
        seasonKeys.firstNotNullOfOrNull { extras[it]?.toIntOrNull() }

    fun episode(extras: Map<String, String>): Int? =
        episodeKeys.firstNotNullOfOrNull { extras[it]?.toIntOrNull() }

    fun positionMs(extras: Map<String, String>): Long {
        // Lampa (Android, generic-ветка) передаёт сразу два поля:
        //   position        — миллисекунды (timeline.time * 1000)
        //   precise_position — секунды (timeline.time)
        // Раньше «position» до 100 с ошибочно считался секундами и умножался на 1000.
        val posRaw = extras["position"]?.toDoubleOrNull()
        val preciseRaw = extras["precise_position"]?.toDoubleOrNull()
        if (posRaw != null && preciseRaw != null && posRaw > 0 && preciseRaw > 0 &&
            kotlin.math.abs(posRaw - preciseRaw * 1000.0) <= 2500.0
        ) {
            return posRaw.toLong()
        }
        for (k in positionKeys) {
            val raw = extras[k] ?: continue
            val v = raw.toDoubleOrNull() ?: continue
            if (v <= 0) continue
            // Остальные источники: обычно секунды, иногда миллисекунды
            return if (v > 100_000) v.toLong() else (v * 1000).toLong()
        }
        return 0L
    }

    fun headers(intent: Intent?): Map<String, String> {
        val b = intent?.extras ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        b.getStringArray("headers")?.let { arr ->
            var i = 0
            while (i + 1 < arr.size) {
                val k = arr[i]?.trim().orEmpty()
                val v = arr[i + 1]?.trim().orEmpty()
                if (k.isNotEmpty()) out[k] = v
                i += 2
            }
        }
        b.getString("headers")?.let { single ->
            single.split("\n").forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) out[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
        return out
    }

    fun subtitles(intent: Intent?): List<String> {
        val b = intent?.extras ?: return emptyList()
        val out = ArrayList<String>()
        val arrays = listOf("subs", "subtitles", "subs_uri", "subtitles_uri", "subtitle_uri")
        for (key in arrays) {
            b.getStringArray(key)?.forEach { if (it.startsWith("http", true)) out.add(it) }
            b.getString(key)?.let { raw ->
                raw.split(",", " ", "\n").forEach {
                    if (it.startsWith("http", true)) out.add(it.trim())
                }
            }
        }
        // одиночная ссылка в "sub"/"subtitle"
        listOf("sub", "subtitle").forEach { key ->
            b.getString(key)?.let { if (it.startsWith("http", true)) out.add(it.trim()) }
        }
        return out.distinct()
    }

    fun cleanSeries(name: String?): String? {
        if (name.isNullOrBlank()) return null
        return name.replace(Regex("\\s*[\\[(]\\d{4}[\\])]\\s*$"), "").trim().ifBlank { null }
    }

    fun seasonEpisodeLabel(season: Int?, episode: Int?): String {
        val s = season?.let { String.format(Locale.US, "S%02d", it) }
        val e = episode?.let { String.format(Locale.US, "E%02d", it) }
        return listOfNotNull(s, e).joinToString("")
    }
}
