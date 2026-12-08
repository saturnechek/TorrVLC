package com.torr.vlc.data

import android.net.Uri
import java.util.Locale

/**
 * Разбор ссылки, которую присылает Lampa.
 *
 * Основной вид:  http://host:8090/stream/<файл>?link=<hash>&index=<n>&play
 * HLS-режим:     http://host:8090/gst/<hash>/master.m3u8
 */
data class StreamInfo(
    val raw: String,
    val host: String,
    val hash: String?,
    val index: Int?,
    val fileName: String,
    val isHls: Boolean,
    val userInfo: String?,
    val headers: Map<String, String>
) {
    /** Ключ для истории и позиций. */
    val key: String
        get() = when {
            hash != null && index != null -> "t:$hash:$index"
            hash != null -> "t:$hash"
            else -> "u:" + raw.hashCode().toUInt().toString(16)
        }

    companion object {
        fun parse(
            raw: String,
            extras: Map<String, String> = emptyMap()
        ): StreamInfo {
            val uri = runCatching { Uri.parse(raw) }.getOrNull()
            val scheme = uri?.scheme?.lowercase(Locale.US).orEmpty()
            val host = uri?.host.orEmpty()
            val segs = uri?.pathSegments.orEmpty()
            var hash: String? = null
            var index: Int? = null
            var fileName = ""
            var hls = false

            if (segs.isNotEmpty()) {
                val streamAt = segs.indexOfFirst { it == "stream" }
                val gstAt = segs.indexOfFirst { it == "gst" }
                if (streamAt >= 0 && streamAt + 1 < segs.size) {
                    fileName = Uri.decode(segs[streamAt + 1])
                } else if (gstAt >= 0 && gstAt + 1 < segs.size) {
                    hash = segs[gstAt + 1]
                    hls = true
                    fileName = segs.lastOrNull().orEmpty()
                } else {
                    fileName = segs.lastOrNull().orEmpty()
                    hls = fileName.endsWith(".m3u8", true)
                }
            }

            uri?.getQueryParameter("link")?.let { hash = it }
            uri?.getQueryParameter("hash")?.let { hash = it }
            uri?.getQueryParameter("index")?.toIntOrNull()?.let { index = it }
            uri?.getQueryParameter("magnet")?.let { magnet ->
                val m = Regex("btih:([a-zA-Z0-9]+)").find(magnet)
                if (hash == null && m != null) hash = m.groupValues[1]
            }
            if (hash == null) {
                val m = Regex("/stream/([a-zA-Z0-9]{32,40})/").find(raw)
                if (m != null) hash = m.groupValues[1]
            }
            if (fileName.isEmpty()) {
                fileName = uri?.lastPathSegment?.let { Uri.decode(it) }.orEmpty()
            }
            if (fileName.endsWith(".m3u8", true)) hls = true

            val userInfo = uri?.userInfo

            return StreamInfo(
                raw = raw,
                host = host,
                hash = hash,
                index = index,
                fileName = fileName,
                isHls = hls,
                userInfo = userInfo,
                headers = extras
            )
        }
    }

    /** Ссылка на другой файл того же торрента. */
    fun withIndex(newIndex: Int): String {
        if (hash == null) return raw
        return try {
            val re = Regex("([?&])index=\\d+")
            if (re.containsMatchIn(raw)) {
                re.replace(raw, "${'$'}1index=$newIndex")
            } else {
                raw + (if (raw.contains('?')) "&" else "?") + "index=$newIndex"
            }
        } catch (_: Exception) {
            raw
        }
    }

    fun baseUrl(): String = try {
        val u = Uri.parse(raw)
        val scheme = u.scheme ?: "http"
        val port = if (u.port > 0) ":${u.port}" else ""
        "$scheme://${u.host}$port"
    } catch (_: Exception) {
        ""
    }
}

/** Название сериала / сезон / серия, вытащенные из имени файла или extras Lampa. */
data class TitleParts(
    val series: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val year: Int? = null
) {
    val short: String
        get() {
            val s = season?.let { String.format(Locale.US, "S%02d", it) }
            val e = episode?.let { String.format(Locale.US, "E%02d", it) }
            return listOfNotNull(s, e).joinToString("")
        }
}

object TitleParser {

    private val quality = Regex(
        "(?i)\\b(2160p|1080p|1080i|720p|576p|480p|4k|uhd|hdr10\\+?|hdr|dv|dolby.?vision|" +
            "web[-_. ]?dl|web[-_. ]?rip|webrip|bluray|blu[-_. ]?ray|bdrip|brrip|hdrip|dvdrip|" +
            "hdtv|x264|x265|h264|h265|hevc|avc|10bit|8bit|aac|ac3|eac3|dts|ddp?5[. ]1|" +
            "atmos|truehd|remux|proper|repack|extended|directors?.cut|rus|eng|sub)\\b"
    )
    private val yearRx = Regex("\\b(19[3-9]\\d|20[0-4]\\d)\\b")
    private val sxxexx = Regex("(?i)\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})\\b")
    private val nxnn = Regex("(?i)\\b(\\d{1,2})x(\\d{1,3})\\b")
    private val seasonWord = Regex("(?i)(\\d{1,2})\\s*(?:сезон|season)")
    private val episodeWord = Regex("(?i)(?:серия|series|episode|ep)[ ._-]*(\\d{1,3})")
    private val bracketYear = Regex("[\\[(]\\s*(19[3-9]\\d|20[0-4]\\d)\\s*[\\])]")

    fun cleanName(fileName: String): String {
        var n = fileName
        n = n.substringBeforeLast('.', n)
        n = n.replace(Regex("[._]+"), " ")
        n = n.replace(bracketYear, " ")
        n = n.replace(yearRx, " ")
        n = sxxexx.replace(n, " ")
        n = nxnn.replace(n, " ")
        n = seasonWord.replace(n, " ")
        n = episodeWord.replace(n, " ")
        n = quality.replace(n, " ")
        n = n.replace(Regex("\\s*[-–—]\\s*$"), "")
        n = n.replace(Regex("\\s{2,}"), " ").trim()
        return n
    }

    fun parse(fileName: String): TitleParts {
        val base = fileName.substringBeforeLast('.', fileName)
        var season: Int? = null
        var episode: Int? = null
        var seriesEnd = base.length
        var epTitle: String? = null

        sxxexx.find(base)?.let { m ->
            season = m.groupValues[1].toIntOrNull()
            episode = m.groupValues[2].toIntOrNull()
            seriesEnd = m.range.first
            epTitle = cleanName(base.substring(m.range.last + 1)).takeIf { it.length > 1 }
        }
        if (episode == null) nxnn.find(base)?.let { m ->
            season = season ?: m.groupValues[1].toIntOrNull()
            episode = m.groupValues[2].toIntOrNull()
            seriesEnd = m.range.first
            epTitle = cleanName(base.substring(m.range.last + 1)).takeIf { it.length > 1 }
        }
        val year = yearRx.find(base)?.groupValues?.get(1)?.toIntOrNull()
        val lower = base.lowercase(Locale.US)
        if (season == null) seasonWord.find(lower)?.let {
            season = it.groupValues[1].toIntOrNull()
            if (seriesEnd == base.length) seriesEnd = it.range.first
        }
        if (episode == null) episodeWord.find(lower)?.let {
            episode = it.groupValues[1].toIntOrNull()
            if (seriesEnd == base.length) seriesEnd = it.range.first
        }
        var series = cleanName(base.substring(0, seriesEnd))
        if (series.isBlank()) series = cleanName(base)
        if (series.isBlank()) series = base
        return TitleParts(
            series = series.takeIf { it.isNotBlank() },
            season = season,
            episode = episode,
            episodeTitle = epTitle,
            year = year
        )
    }

    fun looksLikeEpisode(fileName: String): Boolean {
        val p = parse(fileName)
        return p.episode != null
    }

    fun naturalKey(path: String): String {
        return Regex("\\d+").replace(path.lowercase(Locale.US)) { m ->
            m.value.padStart(8, '0')
        }
    }
}
