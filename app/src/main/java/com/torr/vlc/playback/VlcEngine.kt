package com.torr.vlc.playback

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia

/**
 * Обёртка над libVLC 3.6: открытие потока, дорожки, задержки, скорость, статистика.
 * Вся работа с MediaPlayer — только с главного потока.
 */
class VlcEngine(context: Context) {

    data class Track(val id: Int, val name: String, val selected: Boolean)

    data class Stats(
        val speedBps: Long,
        val bitrate: Long,
        val corrupted: Int,
        val droppedPictures: Int,
        val droppedAudio: Int
    )

    private val appContext = context.applicationContext
    private val libVlc: LibVLC
    private var player: MediaPlayer? = null
    private var current: Media? = null

    private var lastReadBytes = 0L
    private var lastReadAt = 0L

    var onEvent: ((Int, Float) -> Unit)? = null

    var hwEnabled = true

    init {
        LibVLC.loadLibraries()
        val options = ArrayList<String>().apply {
            add("--no-video-title-show")
            add("--audio-time-stretch")
            add("--no-sub-autodetect-file")
        }
        libVlc = LibVLC(appContext, options)
        libVlc.setUserAgent("TorrVLC/1.0", "TorrVLC/1.0")
        player = MediaPlayer(libVlc).also { p ->
            p.setEventListener { ev -> onEvent?.invoke(ev.type, ev.buffering) }
        }
    }

    fun attach(surface: SurfaceTexture, viewWidth: Int, viewHeight: Int) {
        val p = player ?: return
        runCatching {
            p.vlcVout.setVideoSurface(surface)
            if (!p.vlcVout.areViewsAttached()) p.vlcVout.attachViews()
            if (viewWidth > 1 && viewHeight > 1) p.vlcVout.setWindowSize(viewWidth, viewHeight)
        }
    }

    fun updateWindowSize(w: Int, h: Int) {
        runCatching { player?.vlcVout?.setWindowSize(w, h) }
    }

    fun open(
        url: String,
        startMs: Long = 0L,
        headers: Map<String, String> = emptyMap(),
        externalSubs: List<String> = emptyList(),
        bufferSec: Int = 4,
        hwDecode: Boolean = true,
        rate: Float = 1f,
        scale: MediaPlayer.ScaleType = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    ) {
        val p = player ?: return
        hwEnabled = hwDecode
        runCatching { p.stop() }
        current?.release()
        current = null
        val m = Media(libVlc, Uri.parse(url))
        runCatching { m.setHWDecoderEnabled(hwDecode, false) }
        val cache = (bufferSec.coerceIn(1, 30) * 1000).toString()
        m.addOption(":network-caching=$cache")
        m.addOption(":file-caching=$cache")
        m.addOption(":live-caching=$cache")
        if (!hwDecode) m.addOption(":avcodec-hw=none")
        headers.forEach { (k, v) ->
            when {
                k.equals("User-Agent", true) -> m.addOption(":http-user-agent=$v")
                k.equals("Referer", true) -> m.addOption(":http-referrer=$v")
                k.equals("Cookie", true) -> m.addOption(":http-cookie=$v")
            }
        }
        externalSubs.forEachIndexed { i, sub ->
            runCatching {
                m.addSlave(IMedia.Slave(IMedia.Slave.Type.Subtitle, 4 - i, sub))
            }
        }
        p.media = m
        current = m
        if (rate != 1f) p.setRate(rate)
        p.setVideoScale(scale)
        p.play()
        if (startMs > 0) {
            p.postDelayedStart(startMs)
        }
        lastReadBytes = 0
        lastReadAt = 0
    }

    /** VLC принимает seek только после начала воспроизведения. */
    private fun MediaPlayer.postDelayedStart(ms: Long) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var tries = 0
        val run = object : Runnable {
            override fun run() {
                if (isReleased) return
                if (getLength() > 0 || isPlaying) {
                    setTime(ms)
                } else if (tries < 20) {
                    tries++
                    handler.postDelayed(this, 250)
                }
            }
        }
        handler.postDelayed(run, 300)
    }

    val isPlaying: Boolean
        get() = runCatching { player?.isPlaying == true }.getOrDefault(false)

    val lengthMs: Long
        get() = runCatching { player?.length ?: 0L }.getOrDefault(0L)

    val timeMs: Long
        get() = runCatching { player?.time ?: 0L }.getOrDefault(0L)

    fun play() {
        runCatching { player?.play() }
    }

    fun pause() {
        runCatching { player?.pause() }
    }

    fun toggle() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    fun seekTo(ms: Long) {
        runCatching { player?.setTime(ms) }
    }

    fun seekBy(deltaMs: Long) {
        val t = (timeMs + deltaMs).coerceAtLeast(0)
        seekTo(t)
    }

    fun setRate(rate: Float, force: Boolean = false) {
        runCatching {
            val p = player ?: return
            // Не дёргаем аудиовыход, если скорость не изменилась
            if (!force && Math.abs(p.rate - rate) < 0.02f) return
            p.setRate(rate)
        }
    }

    fun rate(): Float = runCatching { player?.rate ?: 1f }.getOrDefault(1f)

    fun setScale(scale: MediaPlayer.ScaleType) {
        runCatching { player?.setVideoScale(scale) }
    }

    fun setVolume(v: Int) {
        runCatching { player?.setVolume(v) }
    }

    // ---------- дорожки ----------

    fun audioTracks(): List<Track> {
        val p = player ?: return emptyList()
        val cur = p.audioTrack
        return (p.audioTracks ?: emptyArray<MediaPlayer.TrackDescription>()).map {
            Track(it.id, cleanName(it.name), it.id == cur)
        }
    }

    fun subTracks(): List<Track> {
        val p = player ?: return emptyList()
        val cur = p.spuTrack
        return (p.spuTracks ?: emptyArray<MediaPlayer.TrackDescription>()).map {
            Track(it.id, cleanName(it.name), it.id == cur)
        }
    }

    fun selectAudio(id: Int) {
        runCatching { player?.setAudioTrack(id) }
    }

    fun selectSub(id: Int) {
        runCatching { player?.setSpuTrack(id) }
    }

    fun currentAudioId(): Int = runCatching { player?.audioTrack ?: -1 }.getOrDefault(-1)

    fun currentSubId(): Int = runCatching { player?.spuTrack ?: -1 }.getOrDefault(-1)

    private fun cleanName(name: String?): String {
        val n = name?.trim().orEmpty()
        return n.ifBlank { "Дорожка" }
    }

    // ---------- задержки ----------

    fun setAudioDelayMs(ms: Int) {
        runCatching { player?.setAudioDelay(ms * 1000L) }
    }

    fun audioDelayMs(): Int = runCatching { ((player?.audioDelay ?: 0L) / 1000L).toInt() }.getOrDefault(0)

    fun setSubDelayMs(ms: Int) {
        runCatching { player?.setSpuDelay(ms * 1000L) }
    }

    fun subDelayMs(): Int = runCatching { ((player?.spuDelay ?: 0L) / 1000L).toInt() }.getOrDefault(0)

    // ---------- статистика и видео ----------

    fun stats(): Stats {
        val p = player ?: return Stats(0, 0, 0, 0, 0)
        val st = runCatching { (p.media as? Media)?.stats }.getOrNull()
            ?: return Stats(0, 0, 0, 0, 0)
        val now = System.currentTimeMillis()
        val read = st.readBytes.toLong() and 0xFFFFFFFFL
        var speed = 0L
        if (lastReadAt > 0 && now > lastReadAt) {
            var delta = read - lastReadBytes
            if (delta < 0) delta += 0x1_0000_0000L
            speed = (delta * 1000.0 / (now - lastReadAt)).toLong()
        }
        lastReadBytes = read
        lastReadAt = now
        val bitrate = (st.inputBitrate.toLong()).coerceAtLeast(0) * 8
        return Stats(
            speedBps = speed.coerceAtLeast(0),
            bitrate = bitrate,
            corrupted = st.demuxCorrupted,
            droppedPictures = st.lostPictures,
            droppedAudio = st.lostAbuffers
        )
    }

    fun videoSize(): Pair<Int, Int> {
        val track = runCatching { player?.currentVideoTrack }.getOrNull()
        val w = track?.width ?: 0
        val h = track?.height ?: 0
        return w to h
    }

    fun videoInfo(): String {
        val t = runCatching { player?.currentVideoTrack }.getOrNull() ?: return ""
        val fps = if (t.frameRateDen > 0) t.frameRateNum.toFloat() / t.frameRateDen else 0f
        val sb = StringBuilder()
        if (t.width > 0) sb.append("${t.width}×${t.height}")
        if (fps > 0) sb.append(" · ${"%.2f".format(fps)} fps")
        if (!t.codec.isNullOrBlank()) sb.append(" · ${t.codec}")
        return sb.toString()
    }

    fun audioInfo(): String {
        val p = player ?: return ""
        val id = runCatching { p.audioTrack }.getOrDefault(-1)
        val arr = runCatching { p.audioTracks }.getOrNull().orEmpty()
        val name = arr.firstOrNull { it.id == id }?.name ?: return ""
        return name
    }

    fun release() {
        runCatching { player?.stop() }
        runCatching { player?.vlcVout?.detachViews() }
        runCatching { player?.release() }
        runCatching { current?.release() }
        runCatching { libVlc.release() }
        player = null
        current = null
    }
}
