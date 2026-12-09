package com.torr.vlc.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class RecentItem(
    val url: String,
    val title: String,
    val series: String?,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val key: String
) {
    val badge: String
        get() {
            val s = season
            val e = episode
            return when {
                s != null && e != null -> String.format(Locale.US, "S%02dE%02d", s, e)
                e != null -> String.format(Locale.US, "E%02d", e)
                else -> "▶"
            }
        }

    val displayTitle: String
        get() = series?.takeIf { it.isNotBlank() } ?: title

    val progress: Int
        get() = if (durationMs <= 0) 0 else ((positionMs * 1000) / durationMs).toInt().coerceIn(0, 1000)

    val remaining: Long
        get() = (durationMs - positionMs).coerceAtLeast(0)
}

/** Настройки и история. Всё локально, без сети. */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("torrvlc", Context.MODE_PRIVATE)

    var bufferSec: Int
        get() = sp.getInt("buffer_sec", 4).coerceIn(1, 30)
        set(v) = sp.edit().putInt("buffer_sec", v.coerceIn(1, 30)).apply()

    /** 0 = выкл (билинейный), 1 = bicubic, 2 = Lanczos3, 3 = FSR 1.0, 4 = Anime4K */
    var upscale: Int
        get() = sp.getInt("upscale", 3)
        set(v) = sp.edit().putInt("upscale", v).apply()

    /** 0 = стандартный, 1 = обрезать, 2 = растянуть */
    var frameMode: Int
        get() = sp.getInt("frame_mode", 0)
        set(v) = sp.edit().putInt("frame_mode", v).apply()

    var autoNext: Boolean
        get() = sp.getBoolean("auto_next", true)
        set(v) = sp.edit().putBoolean("auto_next", v).apply()

    var gestures: Boolean
        get() = sp.getBoolean("gestures", true)
        set(v) = sp.edit().putBoolean("gestures", v).apply()

    var hwDecode: Boolean
        get() = sp.getBoolean("hw", true)
        set(v) = sp.edit().putBoolean("hw", v).apply()

    /** "off", "first", "ru" */
    var defaultSubs: String
        get() = sp.getString("subs_default", "off") ?: "off"
        set(v) = sp.edit().putString("subs_default", v).apply()

    var lastUrl: String
        get() = sp.getString("last_url", "") ?: ""
        set(v) = sp.edit().putString("last_url", v).apply()

    /** Адрес TorrServer, например http://192.168.1.10:8090 (может содержать user:pass@) */
    var torrServerUrl: String
        get() = sp.getString("torr_url", "") ?: ""
        set(v) = sp.edit().putString("torr_url", v).apply()

    var brightness: Float
        get() = sp.getFloat("brightness", 1f)
        set(v) = sp.edit().putFloat("brightness", v).apply()

    var autoRotate: Boolean
        get() = sp.getBoolean("auto_rotate", true)
        set(v) = sp.edit().putBoolean("auto_rotate", v).apply()

    var sharpness: Float
        get() = sp.getFloat("sharpness", 0.35f)
        set(v) = sp.edit().putFloat("sharpness", v).apply()

    var saturation: Float
        get() = sp.getFloat("saturation", 1.02f)
        set(v) = sp.edit().putFloat("saturation", v).apply()

    fun positionFor(key: String): Long = sp.getLong("pos:$key", 0)

    fun durationFor(key: String): Long = sp.getLong("dur:$key", 0)

    fun savePosition(key: String, positionMs: Long, durationMs: Long) {
        if (positionMs <= 0) return
        sp.edit()
            .putLong("pos:$key", positionMs)
            .putLong("dur:$key", durationMs)
            .apply()
    }

    fun audioDelayFor(key: String): Int = sp.getInt("adelay:$key", 0)

    fun saveAudioDelay(key: String, ms: Int) {
        sp.edit().putInt("adelay:$key", ms).apply()
    }

    fun subDelayFor(key: String): Int = sp.getInt("sdelay:$key", 0)

    fun saveSubDelay(key: String, ms: Int) {
        sp.edit().putInt("sdelay:$key", ms).apply()
    }

    fun speedFor(key: String): Float = sp.getFloat("speed:$key", 1f)

    fun saveSpeed(key: String, speed: Float) {
        sp.edit().putFloat("speed:$key", speed).apply()
    }

    fun subTrackFor(key: String): Int = sp.getInt("sub:$key", -1)

    fun saveSubTrack(key: String, id: Int) {
        sp.edit().putInt("sub:$key", id).apply()
    }

    fun audioTrackFor(key: String): Int = sp.getInt("aud:$key", -1)

    fun saveAudioTrack(key: String, id: Int) {
        sp.edit().putInt("aud:$key", id).apply()
    }

    // ---------- история ----------

    fun recents(): List<RecentItem> {
        val raw = sp.getString("history", "[]") ?: "[]"
        val out = ArrayList<RecentItem>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    RecentItem(
                        url = o.optString("url"),
                        title = o.optString("title"),
                        series = o.optString("series").ifBlank { null },
                        season = if (o.has("season")) o.optInt("season") else null,
                        episode = if (o.has("episode")) o.optInt("episode") else null,
                        episodeTitle = o.optString("episodeTitle").ifBlank { null },
                        positionMs = o.optLong("pos"),
                        durationMs = o.optLong("dur"),
                        updatedAt = o.optLong("at"),
                        key = o.optString("key")
                    )
                )
            }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    fun upsertRecent(item: RecentItem) {
        val list = recents().filterNot { it.key == item.key }.toMutableList()
        list.add(0, item)
        while (list.size > 60) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("url", r.url)
                put("title", r.title)
                put("series", r.series ?: "")
                r.season?.let { put("season", it) }
                r.episode?.let { put("episode", it) }
                put("episodeTitle", r.episodeTitle ?: "")
                put("pos", r.positionMs)
                put("dur", r.durationMs)
                put("at", r.updatedAt)
                put("key", r.key)
            })
        }
        sp.edit().putString("history", arr.toString()).apply()
    }

    fun removeRecent(key: String) {
        val list = recents().filterNot { it.key == key }
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("url", r.url)
                put("title", r.title)
                put("series", r.series ?: "")
                r.season?.let { put("season", it) }
                r.episode?.let { put("episode", it) }
                put("episodeTitle", r.episodeTitle ?: "")
                put("pos", r.positionMs)
                put("dur", r.durationMs)
                put("at", r.updatedAt)
                put("key", r.key)
            })
        }
        sp.edit().putString("history", arr.toString()).apply()
    }

    fun clearHistory() {
        sp.edit().putString("history", "[]").apply()
    }

    // ---------- статистика ----------

    private fun todayKey(): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return fmt.format(java.util.Date())
    }

    var totalWatchMs: Long
        get() = sp.getLong("watch_total_ms", 0L)
        private set(v) = sp.edit().putLong("watch_total_ms", v).apply()

    val todayWatchMs: Long
        get() {
            return if (sp.getString("watch_day", "") == todayKey()) {
                sp.getLong("watch_today_ms", 0L)
            } else 0L
        }

    var moviesWatched: Int
        get() = sp.getInt("watched_movies", 0)
        private set(v) = sp.edit().putInt("watched_movies", v).apply()

    var episodesWatched: Int
        get() = sp.getInt("watched_episodes", 0)
        private set(v) = sp.edit().putInt("watched_episodes", v).apply()

    fun addWatchTime(ms: Long) {
        if (ms <= 0) return
        val day = todayKey()
        val edit = sp.edit()
        edit.putLong("watch_total_ms", sp.getLong("watch_total_ms", 0L) + ms)
        if (sp.getString("watch_day", "") != day) {
            edit.putString("watch_day", day)
            edit.putLong("watch_today_ms", ms)
        } else {
            edit.putLong("watch_today_ms", sp.getLong("watch_today_ms", 0L) + ms)
        }
        edit.apply()
    }

    /** Возвращает true, если элемент отмечен досмотренным впервые. */
    fun markCompleted(key: String, isEpisode: Boolean): Boolean {
        if (key.isBlank()) return false
        val pref = "done:$key"
        if (sp.getBoolean(pref, false)) return false
        val edit = sp.edit().putBoolean(pref, true)
        if (isEpisode) edit.putInt("watched_episodes", sp.getInt("watched_episodes", 0) + 1)
        else edit.putInt("watched_movies", sp.getInt("watched_movies", 0) + 1)
        edit.apply()
        return true
    }

    fun clearStats() {
        sp.edit()
            .putLong("watch_total_ms", 0L)
            .putLong("watch_today_ms", 0L)
            .putString("watch_day", todayKey())
            .putInt("watched_movies", 0)
            .putInt("watched_episodes", 0)
            .apply()
        // сбрасываем и отметки «досмотрено»
        val all = sp.all
        val edit = sp.edit()
        all.keys.filter { it.startsWith("done:") }.forEach { edit.remove(it) }
        edit.apply()
    }
}
