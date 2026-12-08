package com.torr.vlc.net

import com.torr.vlc.data.StreamInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.max

data class TorrentFile(
    val index: Int,
    val path: String,
    val length: Long
) {
    val name: String
        get() = path.substringAfterLast('/').substringAfterLast('\\')

    val isVideo: Boolean
        get() {
            val n = name.lowercase(Locale.US)
            return listOf(".mkv", ".mp4", ".avi", ".ts", ".m2ts", ".mov", ".wmv", ".flv", ".webm", ".mpg", ".mpeg")
                .any { n.endsWith(it) }
        }
}

data class TorrStat(
    val downloadSpeed: Long,
    val uploadSpeed: Long,
    val peers: Int,
    val seeders: Int,
    val totalPeers: Int,
    val percent: Int
)

data class TorrentInfo(
    val hash: String,
    val title: String,
    val size: Long,
    val percent: Int,
    val speed: Long,
    val peers: Int
)

/**
 * Минимальный клиент HTTP API TorrServer (MatriX и старые 1.1.x).
 * Работает без сторонних библиотек.
 */
class TorrApi(
    baseUrl: String,
    userInfo: String? = null,
    private val headers: Map<String, String> = emptyMap(),
    private val hash: String? = null
) {

    constructor(stream: StreamInfo) : this(
        stream.baseUrl(), stream.userInfo, stream.headers, stream.hash
    )

    private val base: String = baseUrl.trimEnd('/')

    private val authHeader: String? = userInfo?.takeIf { it.isNotBlank() }?.let {
        "Basic " + android.util.Base64.encodeToString(
            it.toByteArray(), android.util.Base64.NO_WRAP
        )
    }

    fun files(): List<TorrentFile> {
        val h = hash ?: return emptyList()
        return files(h)
    }

    fun files(h: String): List<TorrentFile> {
        val json = requestTorrent(h) ?: return emptyList()
        return parseFiles(json)
    }

    /** Список торрентов, уже добавленных на TorrServer. */
    fun torrents(): List<TorrentInfo> {
        val raws = ArrayList<String?>()
        raws.add(postRaw("$base/torrents", JSONObject().put("action", "list").toString()))
        raws.add(getRaw("$base/torrents"))
        raws.add(getRaw("$base/torrents?action=list"))
        for (raw in raws) {
            if (raw.isNullOrBlank()) continue
            val items = extractTorrents(raw)
            if (items.isNotEmpty()) {
                return items.mapNotNull { parseTorrentInfo(it) }
                    .distinctBy { it.hash }
                    .sortedBy { it.title.lowercase(Locale.US) }
            }
        }
        return emptyList()
    }

    private fun extractTorrents(raw: String): List<JSONObject> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()
        if (text.startsWith("[")) {
            return runCatching {
                val arr = JSONArray(text)
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            }.getOrDefault(emptyList())
        }
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val arr = obj.optJSONArray("torrents") ?: obj.optJSONArray("Torrents")
            ?: obj.optJSONArray("result") ?: obj.optJSONArray("Result")
            ?: obj.optJSONArray("data") ?: obj.optJSONArray("Data")
        if (arr != null) {
            return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        }
        if (obj.has("hash") || obj.has("Hash")) return listOf(obj)
        return emptyList()
    }

    private fun parseTorrentInfo(o: JSONObject): TorrentInfo? {
        var h = pickString(o, "hash", "Hash", "info_hash", "InfoHash")
        if (h == null) {
            val magnet = pickString(o, "magnet", "Magnet", "link", "Link")
            h = magnet?.let { Regex("btih:([a-zA-Z0-9]+)").find(it)?.groupValues?.get(1) }
        }
        val hashVal = h ?: return null

        val nested = o.optJSONObject("torrent") ?: o.optJSONObject("Torrent")
        val st = o.optJSONObject("stat") ?: o.optJSONObject("Stat")
            ?: nested?.optJSONObject("stat") ?: nested?.optJSONObject("Stat")
            ?: nested ?: o

        val title = pickString(o, "title", "Title", "name", "Name", "display_name", "DisplayName")
            ?: hashVal
        val size = pickLong(st, "total_size", "TotalSize", "size", "Size")
            ?: pickLong(o, "size", "Size") ?: 0L
        val rawPct = pickDouble(st, "progress", "percent", "Progress", "Percent")
            ?: pickDouble(o, "progress", "percent") ?: 0.0
        val pct = if (rawPct > 0 && rawPct <= 1.0 && rawPct % 1.0 != 0.0) {
            (rawPct * 100).toInt()
        } else rawPct.toInt()
        val speed = pickLong(st, "download_speed", "downloadSpeed", "DownloadSpeed") ?: 0L
        val peers = pickInt(st, "peers", "Peers", "total_peers", "TotalPeers") ?: 0
        return TorrentInfo(
            hash = hashVal,
            title = title,
            size = size,
            percent = pct.coerceIn(0, 100),
            speed = max(0, speed),
            peers = max(0, peers)
        )
    }

    fun stat(): TorrStat? {
        val h = hash ?: return null
        requestTorrent(h)?.let { json ->
            val st = parseStat(json)
            if (st != null && (st.downloadSpeed > 0 || st.uploadSpeed > 0 || st.peers > 0 || st.percent > 0)) {
                return st
            }
        }
        // Некоторые версии TorrServer не отдают stat по get — ищем торрент в общем списке
        torrents().firstOrNull { it.hash.equals(h, true) }?.let {
            return TorrStat(
                downloadSpeed = it.speed,
                uploadSpeed = 0,
                peers = it.peers,
                seeders = 0,
                totalPeers = it.peers,
                percent = it.percent
            )
        }
        return null
    }

    private fun requestTorrent(h: String): JSONObject? {
        // 1) современный POST
        val body = JSONObject()
            .put("action", "get")
            .put("hash", h)
            .toString()
        post("$base/torrents", body)?.let { return it }
        // 2) старый GET
        return get("$base/torrents?action=get&hash=$h")
    }

    private fun post(url: String, body: String): JSONObject? =
        postRaw(url, body)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun get(url: String): JSONObject? =
        getRaw(url)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun postRaw(url: String, body: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                authHeader?.let { setRequestProperty("Authorization", it) }
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
            if (conn.responseCode !in 200..299) return null
            readText(conn)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun getRaw(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 7000
                setRequestProperty("Accept", "application/json")
                authHeader?.let { setRequestProperty("Authorization", it) }
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            if (conn.responseCode !in 200..299) return null
            readText(conn)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun readText(conn: HttpURLConnection): String =
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }

    private fun parseFiles(root: JSONObject): List<TorrentFile> {
        val arr = pickArray(root, "file_stats", "FileStats", "files", "Files") ?: return emptyList()
        val out = ArrayList<TorrentFile>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val idx = pickInt(o, "id", "index", "Id") ?: i
            val path = pickString(o, "path", "Path", "name") ?: continue
            val len = pickLong(o, "length", "Length", "size") ?: 0L
            out.add(TorrentFile(idx, path, len))
        }
        return out.sortedBy { it.index }
    }

    private fun parseStat(root: JSONObject): TorrStat? {
        val nested = root.optJSONObject("torrent") ?: root.optJSONObject("Torrent")
        val st = root.optJSONObject("stat") ?: root.optJSONObject("Stat")
            ?: nested?.optJSONObject("stat") ?: nested?.optJSONObject("Stat")
            ?: nested ?: root

        val pctRaw = pickDouble(st, "progress", "percent", "Progress", "Percent")
            ?: pickDouble(root, "progress", "percent", "Progress", "Percent")
            ?: 0.0
        // 0..1 и 0..100 встречаются в разных версиях API
        val pct = if (pctRaw > 0.0 && pctRaw <= 1.0 && pctRaw % 1.0 != 0.0) {
            (pctRaw * 100).toInt()
        } else {
            pctRaw.toInt()
        }.coerceIn(0, 100)

        val down = pickLong(st, "download_speed", "downloadSpeed", "DownloadSpeed", "speed_down", "SpeedDown", "dlspeed") ?: 0L
        val up = pickLong(st, "upload_speed", "uploadSpeed", "UploadSpeed", "speed_up", "SpeedUp", "ulspeed") ?: 0L
        val peers = pickInt(st, "peers", "Peers", "total_peers", "TotalPeers") ?: 0
        val seeders = pickInt(st, "connected_seeders", "ConnectedSeeders", "seeders", "Seeders") ?: 0
        val total = pickInt(st, "total_peers", "TotalPeers", "peers", "Peers") ?: 0
        return TorrStat(
            downloadSpeed = max(0, down),
            uploadSpeed = max(0, up),
            peers = max(0, peers),
            seeders = max(0, seeders),
            totalPeers = max(0, total),
            percent = pct
        )
    }

    private fun pickDouble(o: JSONObject, vararg keys: String): Double? {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                return runCatching { o.get(k).toString().toDouble() }.getOrNull()
            }
        }
        return null
    }

    private fun pickArray(o: JSONObject, vararg keys: String): JSONArray? {
        for (k in keys) {
            o.optJSONArray(k)?.let { return it }
        }
        // иногда file_stats вложен в "torrent"
        val t = o.optJSONObject("torrent") ?: o.optJSONObject("Torrent")
        if (t != null) {
            for (k in keys) t.optJSONArray(k)?.let { return it }
        }
        return null
    }

    private fun pickInt(o: JSONObject, vararg keys: String): Int? {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                return runCatching { o.get(k).toString().toDouble().toInt() }.getOrNull()
            }
        }
        return null
    }

    private fun pickLong(o: JSONObject, vararg keys: String): Long? {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                return runCatching { o.get(k).toString().toDouble().toLong() }.getOrNull()
            }
        }
        return null
    }

    private fun pickString(o: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                val v = o.optString(k, "")
                if (v.isNotBlank()) return v
            }
        }
        return null
    }
}


