package com.torr.vlc

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Rational
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import com.torr.vlc.data.Meta
import com.torr.vlc.data.Prefs
import com.torr.vlc.data.RecentItem
import com.torr.vlc.data.StreamInfo
import com.torr.vlc.data.TitleParser
import com.torr.vlc.net.TorrApi
import com.torr.vlc.net.TorrStat
import com.torr.vlc.net.TorrentFile
import com.torr.vlc.playback.GlVideoView
import com.torr.vlc.playback.VlcEngine
import com.torr.vlc.ui.GlassSheet
import com.torr.vlc.ui.PlayerGestures
import com.torr.vlc.ui.SheetGuard
import com.torr.vlc.ui.VerticalLevelView
import com.torr.vlc.ui.color
import com.torr.vlc.ui.dp
import com.torr.vlc.util.Fmt
import com.torr.vlc.util.ImageTools
import org.videolan.libvlc.MediaPlayer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerActivity : AppCompatActivity() {

    internal lateinit var prefs: Prefs
    internal lateinit var engine: VlcEngine

    private lateinit var root: FrameLayout
    internal lateinit var video: GlVideoView
    private lateinit var blurBackdrop: ImageView
    private lateinit var scrim: View
    private lateinit var topBar: LinearLayout
    private lateinit var bottomArea: LinearLayout
    internal lateinit var bottomPanel: LinearLayout
    private lateinit var nextCard: LinearLayout
    internal lateinit var nextTitle: TextView
    internal lateinit var titleText: TextView
    internal lateinit var episodeText: TextView
    internal lateinit var speedText: TextView
    internal lateinit var timeCurrent: TextView
    internal lateinit var timeTotal: TextView
    internal lateinit var seek: SeekBar
    internal lateinit var btnPlay: ImageButton
    private lateinit var btnPrev: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var buffering: ProgressBar
    private lateinit var centerHud: LinearLayout
    private lateinit var hudText: TextView
    private lateinit var hudSub: TextView
    private lateinit var lockBar: LinearLayout
    private lateinit var brightnessPanel: LinearLayout
    private lateinit var volumePanel: LinearLayout
    private lateinit var brightnessLevel: VerticalLevelView
    private lateinit var volumeLevel: VerticalLevelView
    private lateinit var brightnessValue: TextView
    private lateinit var volumeValue: TextView

    private var gestureView: View? = null

    internal var stream: StreamInfo? = null
    internal var files: List<TorrentFile> = emptyList()
    internal var currentIndex: Int? = null
    internal var durationMs = 0L
    internal var positionMs = 0L
    internal var externalSubs: List<String> = emptyList()
    internal var seriesName: String? = null
    internal var season: Int? = null
    internal var episode: Int? = null
    internal var episodeTitle: String? = null
    internal var torrent: TorrStat? = null
    internal var statsView: TextView? = null
    internal var baseRate = 1f

    private var pendingOpen = false
    private var opened = false
    private var dragging = false
    private var uiVisible = true
    private var locked = false
    private var boosting = false
    private var levelHidUi = false
    private var trackPrefsApplied = false
    private var endReached = false
    private var switching = false
    private var lastSavedAt = 0L
    private var streamSpeed = 0L
    private var blurBusy = false
    private var statTicks = 0
    private var retries = 0
    private var resumeHint = 0L
    private var launchUrl: String = ""
    private var launchKey: String = ""
    private var lastBufferingAt = 0L
    private var lastRxBytes = -1L
    private var lastRxAt = 0L
    private var watchAccumMs = 0L
    private var lastTickElapsed = 0L
    private var resumeTarget = 0L
    private var resumeTries = 0
    private var lastVideoW = 0
    private var lastVideoH = 0

    private val handler = Handler(Looper.getMainLooper())
    private val am: AudioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }

    private val hideRunnable = Runnable { if (!locked) hideUi() }

    private val ticker = object : Runnable {
        override fun run() {
            if (!opened) return
            refreshTick()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = (application as App).prefs
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        bindViews()
        applyInsets()
        engine = try {
            VlcEngine(this)
        } catch (t: Throwable) {
            android.widget.Toast.makeText(
                this,
                "Движок VLC не загрузился на этом устройстве",
                android.widget.Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }
        engine.onEvent = { type, pct -> handler.post { onPlayerEvent(type, pct) } }

        video.sharpness = prefs.sharpness
        video.saturation = prefs.saturation
        video.frameMode = prefs.frameMode
        video.upscale = prefs.upscale
        video.setOnSurfaceTextureReady { st ->
            val w = if (video.width > 4) video.width else resources.displayMetrics.widthPixels
            val h = if (video.height > 4) video.height else resources.displayMetrics.heightPixels
            engine.attach(st, w, h)
            if (!opened && pendingOpen) openPending()
        }
        video.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            engine.updateWindowSize(video.width, video.height)
        }

        setupControls()
        setupGestures()
        setupBack()

        baseRate = 1f
        requestedOrientation = if (prefs.autoRotate) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }

        handleIntent(intent)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Не даём тапу после закрытия шторки нажать кнопку, которая была под ней
        if (SystemClock.uptimeMillis() < SheetGuard.blockUntil) return true
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent ?: return
        saveProgress()
        opened = false
        pendingOpen = false
        retries = 0
        torrent = null
        files = emptyList()
        currentIndex = null
        episodeTitle = null
        season = null
        episode = null
        seriesName = null
        endReached = false
        handleIntent(intent)
    }

    private fun bindViews() {
        root = findViewById(R.id.root)
        video = findViewById(R.id.video)
        blurBackdrop = findViewById(R.id.blurBackdrop)
        scrim = findViewById(R.id.scrim)
        topBar = findViewById(R.id.topBar)
        bottomArea = findViewById(R.id.bottomArea)
        bottomPanel = findViewById(R.id.bottomPanel)
        nextCard = findViewById(R.id.nextCard)
        nextTitle = findViewById(R.id.nextTitle)
        titleText = findViewById(R.id.titleText)
        episodeText = findViewById(R.id.episodeText)
        speedText = findViewById(R.id.speedText)
        timeCurrent = findViewById(R.id.timeCurrent)
        timeTotal = findViewById(R.id.timeTotal)
        seek = findViewById(R.id.seek)
        btnPlay = findViewById(R.id.btnPlay)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        buffering = findViewById(R.id.buffering)
        centerHud = findViewById(R.id.centerHud)
        hudText = findViewById(R.id.hudText)
        hudSub = findViewById(R.id.hudSub)
        lockBar = findViewById(R.id.lockBar)
        brightnessPanel = findViewById(R.id.brightnessPanel)
        volumePanel = findViewById(R.id.volumePanel)
        brightnessLevel = findViewById(R.id.brightnessLevel)
        volumeLevel = findViewById(R.id.volumeLevel)
        brightnessValue = findViewById(R.id.brightnessValue)
        volumeValue = findViewById(R.id.volumeValue)
    }

    private fun applyInsets() {
        val top = topBar.paddingTop
        val bottom = bottomArea.paddingBottom
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topBar.updatePadding(top = top + bars.top)
            bottomArea.updatePadding(bottom = bottom + bars.bottom)
            insets
        }
    }

    // ---------------- intent ----------------

    private fun handleIntent(intent: Intent?) {
        val extras = Meta.all(intent)
        val url = intent?.dataString
            ?: intent?.getStringExtra("url")
            ?: extras["__url"]
            ?: extras["link"]
        if (url.isNullOrBlank()) {
            finish()
            return
        }
        val s = StreamInfo.parse(url, Meta.headers(intent))
        stream = s
        launchUrl = url
        launchKey = s.key
        externalSubs = Meta.subtitles(intent)

        val fileParts = TitleParser.parse(s.fileName)
        val rawSeries = Meta.cleanSeries(Meta.series(extras))
        val rawTitle = Meta.title(extras)
        val titleParts = rawTitle?.let { TitleParser.parse(it) }
        seriesName = rawSeries
            ?: titleParts?.series
            ?: fileParts.series
        season = Meta.season(extras) ?: titleParts?.season ?: fileParts.season
        episode = Meta.episode(extras) ?: titleParts?.episode ?: fileParts.episode
        episodeTitle = Meta.episodeTitle(extras) ?: fileParts.episodeTitle
        currentIndex = s.index
        torrent = null
        endReached = false

        val startFromIntent = Meta.positionMs(extras)
        val start = resumeStart(s.key, startFromIntent)
        if (start > 5_000) resumeHint = start

        pendingOpen = true
        openPending(start)
        loadTorrentMeta()
        updateTitle()
        updateNavButtons()
    }

    private fun openPending(startMs: Long = -1) {
        val s = stream ?: return
        if (!opened && video.surfaceTexture() == null) {
            pendingOpen = true
            if (startMs >= 0) resumeHint = startMs
            return
        }
        val start = if (startMs >= 0) startMs else resumeHint
        opened = true
        pendingOpen = false
        trackPrefsApplied = false
        durationMs = 0
        positionMs = 0
        timeCurrent.text = "00:00"
        timeTotal.text = "--:--"
        seek.progress = 0
        buffering.visibility = View.VISIBLE
        engine.open(
            url = s.raw,
            startMs = start,
            headers = s.headers,
            externalSubs = externalSubs,
            bufferSec = prefs.bufferSec,
            hwDecode = prefs.hwDecode,
            rate = baseRate,
            scale = scaleFor(prefs.frameMode)
        )
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        if (start > 5_000) {
            resumeTarget = start
            resumeTries = 0
            showHud(Fmt.time(start), "Продолжаю с этого места", 3200)
        }
    }

    private fun loadTorrentMeta() {
        val s = stream ?: return
        Thread {
            val api = TorrApi(s)
            val list = api.files()
            val stat = api.stat()
            runOnUiThread {
                if (stream?.hash != s.hash) return@runOnUiThread
                files = list.filter { it.isVideo }
                torrent = stat
                if (currentIndex == null && files.isNotEmpty()) {
                    currentIndex = files.first().index
                }
                if (episode == null && currentIndex != null) {
                    files.firstOrNull { it.index == currentIndex }?.let {
                        val parts = TitleParser.parse(it.name)
                        episode = parts.episode
                        season = season ?: parts.season
                        if (episodeTitle.isNullOrBlank()) episodeTitle = parts.episodeTitle
                    }
                }
                updateTitle()
                updateNavButtons()
                updateNextCard()
            }
        }.start()
    }

    // ---------------- playback UI ----------------

    private fun networkSpeedBps(): Long {
        return try {
            val uid = android.os.Process.myUid()
            var rx = android.net.TrafficStats.getUidRxBytes(uid)
            if (rx <= 0) rx = android.net.TrafficStats.getTotalRxBytes()
            val now = SystemClock.elapsedRealtime()
            var bps = 0L
            if (lastRxBytes >= 0 && now > lastRxAt && rx >= lastRxBytes) {
                bps = (rx - lastRxBytes) * 1000L / (now - lastRxAt)
            }
            lastRxBytes = rx
            lastRxAt = now
            bps
        } catch (_: Throwable) {
            0L
        }
    }

    private fun refreshTick() {
        val elapsed = SystemClock.elapsedRealtime()
        if (lastTickElapsed > 0 && engine.isPlaying) {
            val dt = (elapsed - lastTickElapsed).coerceIn(0, 2_000)
            watchAccumMs += dt
            if (watchAccumMs >= 10_000) {
                prefs.addWatchTime(watchAccumMs)
                watchAccumMs = 0
            }
        }
        lastTickElapsed = elapsed

        if (engine.isPlaying) {
            buffering.visibility = View.GONE
        } else if (buffering.visibility == View.VISIBLE &&
            SystemClock.uptimeMillis() - lastBufferingAt > 1500
        ) {
            // На паузе VLC может не прислать Playing после перемотки — прячем спиннер сами
            buffering.visibility = View.GONE
        }
        val len = engine.lengthMs
        if (len > 0) durationMs = len
        positionMs = engine.timeMs

        if (resumeTarget > 0 && positionMs > 0 && resumeTries < 6) {
            if (abs(positionMs - resumeTarget) > 3_500) {
                engine.seekTo(resumeTarget)
                resumeTries++
            } else {
                resumeTarget = 0
            }
        }
        if (!dragging) {
            seek.progress = if (durationMs > 0) {
                ((positionMs.toDouble() / durationMs) * 1000).toInt().coerceIn(0, 1000)
            } else 0
            timeCurrent.text = Fmt.time(positionMs)
        }
        timeTotal.text = if (durationMs > 0) Fmt.time(durationMs) else "--:--"

        val st = engine.stats()
        val netSpeed = networkSpeedBps()
        val effective = maxOf(st.speedBps, netSpeed)
        if (effective > 0) streamSpeed = effective
        val torrentSpeed = torrent?.downloadSpeed ?: 0L
        val shown = if (torrentSpeed > 0) torrentSpeed else streamSpeed
        speedText.text = Fmt.speed(shown)

        val vw = engine.videoSize()
        if (vw.first > 0 && (vw.first != lastVideoW || vw.second != lastVideoH)) {
            lastVideoW = vw.first
            lastVideoH = vw.second
            video.notifyVideoSize(vw.first, vw.second)
        }

        if (System.currentTimeMillis() - lastSavedAt > 5000) saveProgress(silent = true)
        statsView?.let { it.text = statsText() }
        updateNextCard()
        markIfCompleted()

        statTicks++
        if (statTicks % 6 == 0) refreshTorrentStat()
    }

    private fun refreshTorrentStat() {
        val s = stream ?: return
        val hash = s.hash ?: return
        Thread {
            val st = TorrApi(s).stat()
            if (st != null) runOnUiThread { if (stream?.hash == hash) torrent = st }
        }.start()
    }

    private fun onPlayerEvent(type: Int, bufferingPct: Float = 0f) {
        when (type) {
            MediaPlayer.Event.Playing -> {
                buffering.visibility = View.GONE
                updatePlayIcon()
                if (!trackPrefsApplied) {
                    applyTrackPrefs()
                    trackPrefsApplied = true
                }
                if (retries != 0) retries = 0
                updateNextCard()
                scheduleHide()
            }
            MediaPlayer.Event.Buffering -> {
                lastBufferingAt = SystemClock.uptimeMillis()
                buffering.visibility = if (bufferingPct >= 99f) View.GONE else View.VISIBLE
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> {
                updatePlayIcon()
                // Локальный буфер уже не грузится, если видео на паузе
                if (!engine.isPlaying) buffering.visibility = View.GONE
                showUi()
            }
            MediaPlayer.Event.LengthChanged -> {
                durationMs = engine.lengthMs
                timeTotal.text = if (durationMs > 0) Fmt.time(durationMs) else "--:--"
            }
            MediaPlayer.Event.EndReached -> {
                if (switching) return
                endReached = true
                markIfCompleted(force = true)
                saveProgress()
                val next = nextFile()
                if (next != null && prefs.autoNext) {
                    switchEpisode(next.index, 0)
                } else {
                    showUi()
                    showHud("Просмотр завершён", if (next != null) "Следующая серия — в панели" else "", 4000)
                    handler.removeCallbacks(hideRunnable)
                }
            }
            MediaPlayer.Event.EncounteredError -> {
                buffering.visibility = View.GONE
                if (retries < 1) {
                    retries++
                    val pos = positionMs
                    stream?.let { s ->
                        engine.open(
                            url = s.raw, startMs = pos, headers = s.headers,
                            externalSubs = externalSubs, bufferSec = prefs.bufferSec,
                            hwDecode = prefs.hwDecode, rate = baseRate,
                            scale = scaleFor(prefs.frameMode)
                        )
                    }
                } else {
                    showError()
                }
            }
        }
    }

    private fun showError() {
        showUi()
        val sheet = GlassSheet(this)
        sheet.title(getString(R.string.error_play), getString(R.string.error_hint))
        sheet.row(getString(R.string.retry), leading = R.drawable.ic_play) {
            retries = 0
            openPending(positionMs)
        }
        if (nextFile() != null) {
            sheet.row(getString(R.string.next_episode), leading = R.drawable.ic_next) {
                nextFile()?.let { switchEpisode(it.index, 0) }
            }
        }
        sheet.show()
    }

    /** Позиция для продолжения: не возвращаемся в последние 15 секунд и на «досмотрено». */
    private fun resumeStart(key: String, preferred: Long): Long {
        val saved = prefs.positionFor(key)
        val dur = prefs.durationFor(key)
        val pos = if (preferred > 5_000) preferred else saved
        if (pos <= 5_000) return 0
        if (dur > 0 && pos >= dur - 15_000) return 0
        return pos
    }

    private fun updateTitle() {
        val s = stream ?: return
        // Показываем поля текущей серии, а не смесь со старым файлом
        var ep = episode
        var se = season
        val epTitle = episodeTitle

        if (ep == null && files.size > 1 && currentIndex != null) {
            val ordered = files.sortedBy { it.index }
            val pos = ordered.indexOfFirst { it.index == currentIndex }
            if (pos >= 0) ep = pos + 1
        }

        titleText.text = seriesName ?: prettyName(s.fileName)
        val bits = ArrayList<String>()
        if (ep != null) {
            bits.add(
                if (se != null) String.format(Locale.US, "S%02d · E%02d", se, ep)
                else "Серия $ep"
            )
        }
        if (!epTitle.isNullOrBlank()) bits.add(epTitle)
        if (bits.isEmpty()) {
            val tag = qualityTag(s.fileName)
            if (tag.isNotBlank()) bits.add(tag)
        }
        episodeText.text = bits.joinToString(" · ")
        if (episodeText.text.isBlank()) episodeText.visibility = View.GONE
        else episodeText.visibility = View.VISIBLE
    }

    private fun qualityTag(fileName: String): String {
        val m = Regex("(?i)\\b(2160p|1080p|720p|480p|4K|UHD)\\b").find(fileName)
        return m?.value?.uppercase(Locale.US) ?: ""
    }

    private fun prettyName(fileName: String): String {
        val n = fileName.substringBeforeLast('.').ifBlank { fileName }
        return n.replace(Regex("[._]+"), " ").trim()
    }

    private fun setupControls() {
        findViewById<ImageButton>(R.id.btnClose).setOnClickListener { finishPlayer() }
        findViewById<ImageButton>(R.id.btnStats).setOnClickListener { showStats(); touch() }
        btnPlay.setOnClickListener {
            if (endReached) {
                endReached = false
                engine.seekTo(0)
                positionMs = 0
                engine.play()
            } else {
                engine.toggle()
            }
            updatePlayIcon()
            touch()
        }
        nextCard.setOnClickListener { nextFile()?.let { switchEpisode(it.index, 0) } }
        btnPrev.setOnClickListener { prevFile()?.let { switchEpisode(it.index, 0) } }
        btnNext.setOnClickListener { nextFile()?.let { switchEpisode(it.index, 0) } }

        findViewById<View>(R.id.btnSeries).setOnClickListener { showSeries(); touch() }
        findViewById<View>(R.id.btnTracks).setOnClickListener { showTracks(); touch() }
        findViewById<View>(R.id.btnSpeed).setOnClickListener { showSpeed(); touch() }
        findViewById<View>(R.id.btnVideo).setOnClickListener { showVideo(); touch() }
        findViewById<View>(R.id.btnSync).setOnClickListener { showSync(); touch() }
        findViewById<View>(R.id.btnMore).setOnClickListener { showMore(); touch() }

        lockBar.setOnClickListener { unlock() }
        findViewById<ImageButton>(R.id.btnUnlock).setOnClickListener { unlock() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val t = if (durationMs > 0) (durationMs * progress / 1000.0).toLong() else 0L
                timeCurrent.text = Fmt.time(t)
                showHud(Fmt.time(t), Fmt.signed(t - positionMs), 0)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                dragging = true
                handler.removeCallbacks(hideRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                dragging = false
                val t = if (durationMs > 0) (durationMs * (sb?.progress ?: 0) / 1000.0).toLong() else 0L
                engine.seekTo(t)
                positionMs = t
                endReached = false
                hideHudDelayed(600)
            }
        })
    }

    private fun setupGestures() {
        val g = View(this)
        g.setBackgroundColor(0x00000000)
        root.addView(g, 1, FrameLayout.LayoutParams(-1, -1))
        gestureView = g

        val gestures = PlayerGestures(g, object : PlayerGestures.Callback {
            override fun onSingleTap() {
                if (locked) return
                if (uiVisible) hideUi() else showUi()
            }

            override fun onDoubleTap(x: Float) {
                if (locked) return
                val w = g.width.toFloat()
                when {
                    x < w * 0.32f -> {
                        engine.seekBy(-10_000)
                        positionMs = engine.timeMs
                        endReached = false
                        saveProgress(silent = true)
                        showHud("−10 с", Fmt.time(positionMs), 700)
                    }
                    x > w * 0.68f -> {
                        engine.seekBy(10_000)
                        positionMs = engine.timeMs
                        endReached = false
                        saveProgress(silent = true)
                        showHud("+10 с", Fmt.time(positionMs), 700)
                    }
                    else -> {
                        if (endReached) {
                            endReached = false
                            engine.seekTo(0)
                            positionMs = 0
                            engine.play()
                        } else {
                            engine.toggle()
                        }
                        updatePlayIcon()
                    }
                }
            }


            override fun onSeekPreview(targetMs: Long, deltaMs: Long) {
                if (durationMs <= 0) return
                timeCurrent.text = Fmt.time(targetMs)
                seek.progress = ((targetMs.toDouble() / durationMs) * 1000).toInt().coerceIn(0, 1000)
                showHud(Fmt.time(targetMs), Fmt.signed(deltaMs), 0)
            }

            override fun onSeekCommit(targetMs: Long) {
                if (durationMs > 0) {
                    engine.seekTo(targetMs)
                    positionMs = targetMs
                    timeCurrent.text = Fmt.time(targetMs)
                    seek.progress = ((targetMs.toDouble() / durationMs) * 1000).toInt().coerceIn(0, 1000)
                    saveProgress(silent = true)
                }
                hideHudDelayed(500)
            }

            override fun onSeekCancel() {
                hideHudDelayed(0)
            }

            override fun onVertical(fraction: Float, brightness: Boolean) {
                if (brightness) {
                    setBrightness(fraction)
                    showLevel(true, fraction)
                } else {
                    setVolume(fraction)
                    showLevel(false, fraction)
                }
            }

            override fun onBoostStart(rate: Float) {
                boosting = true
                engine.setRate(2f)
                showHud("2.0×", "Ускорение", 0)
            }

            override fun onBoostChange(rate: Float) {
                // Скорость не меняем на каждом движении — только показываем подсказку
                hudText.text = "2.0×"
            }

            override fun onBoostEnd() {
                boosting = false
                engine.setRate(baseRate, force = true)
                // повторно, если VLC не применил скорость мгновенно
                handler.postDelayed({
                    if (!boosting) engine.setRate(baseRate, force = true)
                }, 150)
                hideHudDelayed(400)
            }

            override fun positionMs(): Long = engine.timeMs
            override fun durationMs(): Long = durationMs
            override fun brightness(): Float = currentBrightness()
            override fun volumeFraction(): Float = currentVolume()
            override fun onInteraction() {
                if (uiVisible) scheduleHide()
            }

            override fun onGestureEnd() {
                // Страховка: если по какой-то причине UP не дошёл, ускорение всё равно снимаем
                if (boosting) {
                    boosting = false
                    engine.setRate(baseRate, force = true)
                }
                if (!boosting) hideHudDelayed(450)
                scheduleHideLevels()
            }
        })
        g.setOnTouchListener(gestures)
    }

    private fun setupBack() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    locked -> {
                        lockBar.visibility = View.VISIBLE
                        showHud("Экран заблокирован", "Нажмите на замок, чтобы открыть", 1600)
                    }
                    uiVisible -> finishPlayer()
                    else -> showUi()
                }
            }
        })
    }

    // ---------------- ui visibility ----------------

    /** На время панели «Видео» убираем затемнение и блюр, чтобы сравнивать картинку вживую. */
    internal fun previewVideoClean(on: Boolean) {
        if (locked) return
        scrim.animate().alpha(if (on) 0f else 1f).setDuration(160).start()
        blurBackdrop.animate().alpha(if (on) 0f else 0.32f).setDuration(160).start()
    }

    internal fun showUi() {

        if (locked) return
        uiVisible = true
        if (topBar.visibility != View.VISIBLE) {
            topBar.visibility = View.VISIBLE
            topBar.alpha = 0f
        }
        if (bottomArea.visibility != View.VISIBLE) {
            bottomArea.visibility = View.VISIBLE
            bottomArea.alpha = 0f
        }
        topBar.animate().alpha(1f).setDuration(170).start()
        bottomArea.animate().alpha(1f).setDuration(170).start()
        scrim.animate().alpha(1f).setDuration(200).start()
        blurBackdrop.animate().alpha(0.32f).setDuration(220).start()
        updateBlur()
        updateNextCard()
        updateNavButtons()
        scheduleHide()
    }

    internal fun hideUi() {
        if (locked) return
        uiVisible = false
        topBar.animate().alpha(0f).setDuration(150).withEndAction {
            if (!uiVisible && !locked) topBar.visibility = View.GONE
        }.start()
        bottomArea.animate().alpha(0f).setDuration(150).withEndAction {
            if (!uiVisible && !locked) {
                bottomArea.visibility = View.GONE
            }
        }.start()
        scrim.animate().alpha(0f).setDuration(180).start()
        blurBackdrop.animate().alpha(0f).setDuration(180).start()
        hideHudDelayed(0)
    }

    internal fun touch() {
        if (uiVisible && !locked) scheduleHide()
    }

    internal fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        if (locked || !uiVisible) return
        if (engine.isPlaying) handler.postDelayed(hideRunnable, 4200)
    }

    private fun updateBlur() {
        if (blurBusy) return
        blurBusy = true
        handler.postDelayed({ blurBusy = false }, 2500)
        video.captureFrame { bmp ->
            val cropped = cropToVideo(bmp)
            ImageTools.blurAsync(cropped, 10) { blurred ->
                blurBusy = false
                if (isFinishing || isDestroyed) {
                    if (cropped !== bmp) bmp.recycle()
                    if (cropped !== blurred) cropped.recycle()
                    blurred.recycle()
                    return@blurAsync
                }
                val old = (blurBackdrop.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                blurBackdrop.setImageBitmap(blurred)
                if (old != null && old != blurred) old.recycle()
                if (cropped !== bmp) bmp.recycle()
                if (cropped !== blurred) cropped.recycle()
            }
        }
    }

    /** Обрезаем снимок по пропорциям видео, чтобы стекло не было чёрным в портрете. */
    private fun cropToVideo(bmp: android.graphics.Bitmap): android.graphics.Bitmap {
        val (vw, vh) = engine.videoSize()
        if (vw <= 0 || vh <= 0) return bmp
        return try {
            val target = vw.toFloat() / vh
            var cw = bmp.width
            var ch = (bmp.width / target).toInt()
            if (ch > bmp.height) {
                ch = bmp.height
                cw = (bmp.height * target).toInt()
            }
            if (cw <= 4 || ch <= 4) return bmp
            android.graphics.Bitmap.createBitmap(
                bmp,
                (bmp.width - cw) / 2,
                (bmp.height - ch) / 2,
                cw, ch
            )
        } catch (_: Throwable) {
            bmp
        }
    }

    private fun updatePlayIcon() {
        btnPlay.setImageResource(
            if (engine.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    internal fun showHud(text: String, sub: String, autoHideMs: Int) {
        hudText.text = text
        hudSub.text = sub
        hudSub.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
        centerHud.animate().cancel()
        centerHud.visibility = View.VISIBLE
        centerHud.alpha = 1f
        // Страховка от «залипшей» плашки: если жест не завершился, скрываем сами
        hideHudDelayed(if (autoHideMs > 0) autoHideMs else 6000)
    }

    internal fun hideHudDelayed(ms: Int) {
        handler.postDelayed({
            if (!dragging) centerHud.animate().alpha(0f).setDuration(200)
                .withEndAction { centerHud.visibility = View.GONE }.start()
        }, ms.toLong())
    }

    private val hideLevels = Runnable {
        handler.removeCallbacks(restoreLevelUi)
        brightnessPanel.animate().alpha(0f).setDuration(200)
            .withEndAction { brightnessPanel.visibility = View.GONE }.start()
        volumePanel.animate().alpha(0f).setDuration(200)
            .withEndAction { volumePanel.visibility = View.GONE }.start()
        handler.postDelayed(restoreLevelUi, 260)
    }

    /** Возвращает открытые элементы управления после того, как ползунок уровня скрылся. */
    private val restoreLevelUi = Runnable {
        if (levelHidUi && !locked &&
            brightnessPanel.visibility != View.VISIBLE &&
            volumePanel.visibility != View.VISIBLE
        ) {
            levelHidUi = false
            showUi()
        }
    }

    private fun showLevel(brightness: Boolean, fraction: Float) {
        handler.removeCallbacks(hideLevels)
        handler.removeCallbacks(restoreLevelUi)
        // Ползунок не должен наезжать на открытый интерфейс — убираем его на время регулировки
        if (uiVisible && !locked) {
            levelHidUi = true
            hideUi()
        }
        val panel = if (brightness) brightnessPanel else volumePanel
        val other = if (brightness) volumePanel else brightnessPanel
        if (other.visibility == View.VISIBLE) {
            other.visibility = View.GONE
            other.alpha = 0f
        }
        if (panel.visibility != View.VISIBLE) {
            panel.visibility = View.VISIBLE
            panel.alpha = 1f
        }
        panel.alpha = 1f
        val pct = (fraction * 100).roundToInt()
        if (brightness) {
            brightnessLevel.value = fraction
            brightnessValue.text = "$pct%"
        } else {
            volumeLevel.value = fraction
            volumeValue.text = "$pct%"
        }
    }

    private fun scheduleHideLevels() {
        handler.removeCallbacks(hideLevels)
        handler.postDelayed(hideLevels, 400)
    }

    // ---------------- episodes ----------------

    internal fun nextFile(): TorrentFile? {
        val idx = currentIndex ?: return null
        val ordered = files.sortedBy { it.index }
        val pos = ordered.indexOfFirst { it.index == idx }
        return if (pos >= 0 && pos + 1 < ordered.size) ordered[pos + 1] else null
    }

    internal fun prevFile(): TorrentFile? {
        val idx = currentIndex ?: return null
        val ordered = files.sortedBy { it.index }
        val pos = ordered.indexOfFirst { it.index == idx }
        return if (pos > 0) ordered[pos - 1] else null
    }

    internal fun switchEpisode(index: Int, startMs: Long) {
        val s = stream ?: return
        switching = true
        handler.postDelayed({ switching = false }, 2500)
        val file = files.firstOrNull { it.index == index } ?: return
        saveProgress()
        currentIndex = index
        val newUrl = s.withIndex(index)
        val ns = StreamInfo.parse(newUrl, s.headers)
        stream = ns
        val parts = TitleParser.parse(file.name)
        season = parts.season ?: season
        episode = parts.episode
        episodeTitle = parts.episodeTitle
        if (!parts.series.isNullOrBlank() && parts.episode != null) {
            seriesName = parts.series
        }
        externalSubs = emptyList()
        endReached = false
        retries = 0
        durationMs = 0
        positionMs = 0
        timeCurrent.text = "00:00"
        timeTotal.text = "--:--"
        seek.progress = 0
        updateTitle()
        updateNavButtons()
        val start = if (startMs > 0) startMs else resumeStart(ns.key, 0)
        resumeHint = start
        trackPrefsApplied = false
        engine.open(
            url = ns.raw,
            startMs = start,
            headers = ns.headers,
            externalSubs = externalSubs,
            bufferSec = prefs.bufferSec,
            hwDecode = prefs.hwDecode,
            rate = baseRate,
            scale = scaleFor(prefs.frameMode)
        )
        buffering.visibility = View.VISIBLE
        showUi()
        showHud("Серия ${episode ?: index + 1}", episodeTitle ?: "", 1800)
        updateBlur()
    }

    private fun updateNavButtons() {
        val hasPrev = prevFile() != null
        val hasNext = nextFile() != null
        btnPrev.isEnabled = hasPrev
        btnNext.isEnabled = hasNext
        btnPrev.alpha = if (hasPrev) 0.95f else 0.3f
        btnNext.alpha = if (hasNext) 0.95f else 0.3f
        updateNextCard()
    }

    internal fun updateNextCard() {
        val next = nextFile()
        val show = next != null && uiVisible && !locked &&
            (endReached || (durationMs > 0 && durationMs - positionMs < 120_000))
        nextCard.visibility = if (show) View.VISIBLE else View.GONE
        if (next != null) {
            val parts = TitleParser.parse(next.name)
            val label = buildString {
                if (parts.episode != null) {
                    append("Серия ").append(parts.episode)
                    if (!parts.episodeTitle.isNullOrBlank()) append(" · ").append(parts.episodeTitle)
                } else {
                    append(parts.series ?: next.name)
                }
            }
            nextTitle.text = label
        }
    }

    // ---------------- tracks / prefs ----------------

    internal fun applyTrackPrefs() {
        val s = stream ?: return
        val audio = prefs.audioTrackFor(s.key)
        if (audio >= 0 && engine.audioTracks().any { it.id == audio }) engine.selectAudio(audio)

        val sub = prefs.subTrackFor(s.key)
        val tracks = engine.subTracks()
        when {
            sub >= 0 && tracks.any { it.id == sub } -> engine.selectSub(sub)
            sub == -1 -> engine.selectSub(-1)
            prefs.defaultSubs == "off" && externalSubs.isEmpty() -> engine.selectSub(-1)
            prefs.defaultSubs == "ru" -> {
                tracks.firstOrNull {
                    it.name.contains("rus", true) || it.name.contains("рус", true)
                }?.let { engine.selectSub(it.id) }
            }
        }
        val ad = prefs.audioDelayFor(s.key)
        if (ad != 0) engine.setAudioDelayMs(ad)
        val sd = prefs.subDelayFor(s.key)
        if (sd != 0) engine.setSubDelayMs(sd)
        engine.setRate(baseRate)
        engine.setScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT)
    }

    internal fun scaleFor(mode: Int): MediaPlayer.ScaleType =
        MediaPlayer.ScaleType.SURFACE_BEST_FIT

    internal fun applyUpscale(mode: Int) {
        prefs.upscale = mode
        video.upscale = mode
    }

    /** «1920×1080 → 2249×1264 · 1.17×» — сразу видно, есть ли вообще что апскейлить. */
    internal fun upscaleInfo(): String {
        val vw = engine.videoSize().first
        val vh = engine.videoSize().second
        if (vw <= 0 || vh <= 0) return "Разрешение источника ещё не определено"
        val sw = if (video.width > 4) video.width else resources.displayMetrics.widthPixels
        val sh = if (video.height > 4) video.height else resources.displayMetrics.heightPixels
        val videoAr = vw.toFloat() / vh
        val viewAr = sw.toFloat() / sh
        val cw: Float
        val ch: Float
        if (videoAr > viewAr) {
            cw = sw.toFloat()
            ch = cw / videoAr
        } else {
            ch = sh.toFloat()
            cw = ch * videoAr
        }
        val factor = cw / vw
        return "$vw×$vh → ${cw.roundToInt()}×${ch.roundToInt()} · " +
            String.format(Locale.US, "%.2f", factor) + "×"
    }

    internal fun setFrameMode(mode: Int) {
        prefs.frameMode = mode
        video.frameMode = mode
        engine.setScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT)
    }

    // ---------------- audio / brightness ----------------

    private fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        return if (b < 0f) 0.5f else b.coerceIn(0f, 1f)
    }

    private fun setBrightness(v: Float) {
        val lp = window.attributes
        lp.screenBrightness = v.coerceIn(0.02f, 1f)
        window.attributes = lp
    }

    private fun currentVolume(): Float {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max).coerceIn(0f, 1f)
    }

    private fun setVolume(v: Float) {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (v * max).roundToInt().coerceIn(0, max), 0)
    }

    // ---------------- stats ----------------

    internal fun statsText(): String {
        val s = stream ?: return ""
        val st = engine.stats()
        val size = engine.videoSize()
        val sb = StringBuilder()
        sb.appendLine("Скорость потока: ${Fmt.speed(if (streamSpeed > 0) streamSpeed else st.speedBps)}")
        if (st.bitrate > 0) sb.appendLine("Битрейт: ${"%.1f".format(Locale.US, st.bitrate / 1_000_000.0)} Мбит/с")
        if (size.first > 0) sb.appendLine("Видео: ${size.first}×${size.second}")
        engine.videoInfo().takeIf { it.isNotBlank() }?.let { sb.appendLine("Кодек: $it") }
        engine.audioInfo().takeIf { it.isNotBlank() }?.let { sb.appendLine("Звук: $it") }
        if (st.droppedPictures > 0) sb.appendLine("Потеряно кадров: ${st.droppedPictures}")
        if (st.corrupted > 0) sb.appendLine("Повреждено пакетов: ${st.corrupted}")
        sb.appendLine("Буфер: ${prefs.bufferSec} с")
        torrent?.let { t ->
            sb.appendLine()
            sb.appendLine("TorrServer")
            sb.appendLine("Скорость: ${Fmt.speed(t.downloadSpeed)}")
            sb.appendLine("Пиры: ${t.peers} · Сиды: ${t.seeders}")
            sb.appendLine("Загрузка: ${t.percent}%")
        }
        sb.appendLine()
        sb.appendLine("Позиция: ${Fmt.time(positionMs)} / ${Fmt.time(durationMs)}")
        if (s.hash != null) sb.appendLine("Hash: ${s.hash?.take(12)}…")
        return sb.toString().trimEnd()
    }

    internal fun showStats() {
        val sheet = GlassSheet(this)
        sheet.title(getString(R.string.stats), "Обновляется каждую секунду")
        val tv = TextView(this).apply {
            setTextColor(color(R.color.text))
            textSize = 12.5f
            setLineSpacing(dp(4).toFloat(), 1f)
            text = statsText()
            typeface = android.graphics.Typeface.MONOSPACE
        }
        sheet.addView(tv)
        statsView = tv
        sheet.onDismiss = { statsView = null }
        sheet.show()
    }

    // ---------------- pip / rotation ----------------

    internal fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        val size = engine.videoSize()
        val ratio = if (size.first > 0 && size.second > 0) Rational(size.first, size.second)
        else Rational(16, 9)
        runCatching {
            val b = PictureInPictureParams.Builder().setAspectRatio(ratio)
            if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(true)
            setPictureInPictureParams(b.build())
            enterPictureInPictureMode(b.build())
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            handler.removeCallbacks(hideRunnable)
            topBar.visibility = View.GONE
            bottomArea.visibility = View.GONE
            scrim.visibility = View.GONE
            blurBackdrop.visibility = View.GONE
            lockBar.visibility = View.GONE
        } else {
            topBar.visibility = View.VISIBLE
            bottomArea.visibility = View.VISIBLE
            scrim.visibility = View.VISIBLE
            blurBackdrop.visibility = View.VISIBLE
            showUi()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (engine.isPlaying && Build.VERSION.SDK_INT >= 26) {
            runCatching { enterPip() }
        }
    }

    internal fun cycleRotation() {
        requestedOrientation = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ->
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ->
                ActivityInfo.SCREEN_ORIENTATION_SENSOR
            else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        val label = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> "Альбомная"
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> "Портретная"
            else -> "Авто"
        }
        showHud("Поворот", label, 900)
    }

    // ---------------- lock ----------------

    internal fun lock() {
        locked = true
        gestureView?.isEnabled = false
        uiVisible = false
        topBar.animate().alpha(0f).setDuration(120).withEndAction {
            if (locked) topBar.visibility = View.GONE
        }.start()
        bottomArea.animate().alpha(0f).setDuration(120).withEndAction {
            if (locked) bottomArea.visibility = View.GONE
        }.start()
        scrim.animate().alpha(0f).setDuration(120).start()
        blurBackdrop.animate().alpha(0f).setDuration(120).start()
        lockBar.visibility = View.VISIBLE
        centerHud.visibility = View.GONE
        brightnessPanel.visibility = View.GONE
        volumePanel.visibility = View.GONE
        levelHidUi = false
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(restoreLevelUi)
    }

    private fun unlock() {
        locked = false
        gestureView?.isEnabled = true
        lockBar.visibility = View.GONE
        centerHud.visibility = View.GONE
        showUi()
    }

    // ---------------- saving ----------------

    private fun flushWatchTime() {
        if (watchAccumMs > 0) {
            prefs.addWatchTime(watchAccumMs)
            watchAccumMs = 0
        }
    }

    private fun markIfCompleted(force: Boolean = false) {
        val s = stream ?: return
        val dur = durationMs
        if (dur <= 0) return
        val pos = if (force) dur else positionMs
        if (pos < dur * 95 / 100) return
        val isEpisode = episode != null || files.size > 1 || currentIndex != null
        prefs.markCompleted(s.key, isEpisode)
    }

    internal fun saveProgress(silent: Boolean = false) {
        flushWatchTime()
        val s = stream ?: return
        val dur = durationMs.coerceAtLeast(engine.lengthMs)
        var pos = if (engine.isPlaying || engine.timeMs > 0) engine.timeMs else positionMs
        // Досмотрено: сохраняем позицию в конце, чтобы Lampa отметила серию завершённой
        if (endReached && dur > 0) pos = dur
        if (pos <= 0) return
        prefs.savePosition(s.key, pos, dur)
        prefs.lastUrl = s.raw
        val file = files.firstOrNull { it.index == currentIndex }
        prefs.upsertRecent(
            RecentItem(
                url = s.raw,
                title = titleText.text.toString(),
                series = seriesName ?: TitleParser.parse(file?.name ?: s.fileName).series,
                season = season,
                episode = episode,
                episodeTitle = episodeTitle,
                positionMs = pos,
                durationMs = dur,
                updatedAt = System.currentTimeMillis(),
                key = s.key
            )
        )
        lastSavedAt = System.currentTimeMillis()
    }

    internal fun finishPlayer() {
        saveProgress()

        // Контракт Lampa (lampa-app/LAMPA, MainActivity.handleVlcPlayerResult):
        //   RESULT_OK + action "org.videolan.vlc.player.result"
        //   extra_position / extra_duration — Long в миллисекундах
        //   extra_uri — URL, который Lampa передала при запуске (по нему находится
        //   элемент плейлиста и обновляется timeline); data URI — дублирует его.
        //   Дополнительно кладём Int position/duration — для generic-обработчика.
        val current = stream
        val sameAsLaunch = launchKey.isNotEmpty() && current != null && current.key == launchKey
        val len = durationMs.coerceAtLeast(engine.lengthMs)
        val pos: Long
        val dur: Long
        if (sameAsLaunch) {
            val curPos = if (engine.timeMs > 0) engine.timeMs else positionMs
            pos = if (endReached && len > 0) len else curPos
            dur = len
        } else if (launchKey.isNotEmpty()) {
            // Внутри плеера переключились на другую серию — отдаём сохранённую
            // позицию той серии, которую запускала Lampa.
            pos = prefs.positionFor(launchKey)
            dur = prefs.durationFor(launchKey)
        } else {
            pos = 0
            dur = 0
        }

        if (launchUrl.isNotEmpty()) {
            val data = Intent().apply {
                action = "org.videolan.vlc.player.result"
                data = android.net.Uri.parse(launchUrl)
                putExtra("extra_uri", launchUrl)
                putExtra("extra_position", pos.coerceAtLeast(0))
                putExtra("extra_duration", dur.coerceAtLeast(0))
                putExtra("position", pos.coerceAtLeast(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                putExtra("duration", dur.coerceAtLeast(0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                putExtra("isEnded", endReached && sameAsLaunch)
                putExtra("end", endReached && sameAsLaunch)
            }
            setResult(RESULT_OK, data)
        }
        finish()
    }

    internal fun openExternal() {
        val s = stream ?: return
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(android.net.Uri.parse(s.raw), "video/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(i) }
    }

    // ---------------- lifecycle ----------------

    override fun onPause() {
        super.onPause()
        saveProgress()
        am.abandonAudioFocus(focusListener)
        if (Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode) {
            engine.pause()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            engine.pause()
            updatePlayIcon()
        }
    }

    override fun onResume() {
        super.onResume()
        setVolumeControlStream(AudioManager.STREAM_MUSIC)
        am.requestAudioFocus(
            focusListener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN
        )
        if (!opened) openPending()
        WindowCompat.getInsetsController(window, root).let {
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsetsCompat.Type.systemBars())
        }
        if (uiVisible) scheduleHide()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        saveProgress()
        runCatching { engine.release() }
        super.onDestroy()
    }
}



