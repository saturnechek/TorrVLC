package com.torr.vlc

import com.torr.vlc.data.TitleParser
import com.torr.vlc.ui.GlassSheet
import com.torr.vlc.util.Fmt
import kotlin.math.abs

/** Панели плеера: дорожки, скорость, видео, синхронизация, серии. */

internal fun PlayerActivity.showTracks(subFocus: Boolean = false) {
    val sheet = GlassSheet(this)
    val key = stream?.key ?: ""
    sheet.title(getString(R.string.tracks), seriesName ?: titleText.text.toString())

    sheet.section(getString(R.string.audio))
    val audios = engine.audioTracks().filter { it.id >= 0 }
    if (audios.isEmpty()) {
        sheet.row("Нет аудиодорожек", "Похоже, в этом файле только видео")
        sheet.row("Обновить список", "Если дорожки ещё загружаются", leading = R.drawable.ic_audio) {
            showTracks()
        }
    } else {
        sheet.row(
            text = "Без звука",
            checked = engine.currentAudioId() < 0,
            leading = R.drawable.ic_audio
        ) {
            engine.selectAudio(-1)
            prefs.saveAudioTrack(key, -1)
            showHud("Звук", "Выключен", 900)
        }
        audios.forEach { t ->
            sheet.row(
                text = t.name,
                checked = t.selected,
                leading = R.drawable.ic_audio
            ) {
                engine.selectAudio(t.id)
                prefs.saveAudioTrack(key, t.id)
                showHud("Звук", t.name, 900)
            }
        }
    }

    sheet.section(getString(R.string.subtitles))
    sheet.row(
        text = getString(R.string.subtitles_off),
        checked = engine.currentSubId() <= 0,
        leading = R.drawable.ic_subs
    ) {
        engine.selectSub(-1)
        prefs.saveSubTrack(key, -1)
        showHud("Субтитры", "Выключены", 900)
    }
    val subs = engine.subTracks().filter { it.id > 0 }
    if (subs.isEmpty()) {
        sheet.row("Встроенных субтитров нет", "Можно подключить внешние из Lampa")
    }
    subs.forEach { t ->
        sheet.row(
            text = t.name,
            checked = t.selected,
            leading = R.drawable.ic_subs
        ) {
            engine.selectSub(t.id)
            prefs.saveSubTrack(key, t.id)
            showHud("Субтитры", t.name, 900)
        }
    }
    if (externalSubs.isNotEmpty()) {
        sheet.row(
            text = "Внешние субтитры (${externalSubs.size})",
            subtitle = externalSubs.first(),
            leading = R.drawable.ic_link
        ) { showHud("Внешние субтитры", "Уже подключены", 1200) }
    }

    sheet.show()
}

internal fun PlayerActivity.showSpeed() {
    val rates = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
    val labels = rates.map { if (it == it.toInt().toFloat()) "${it.toInt()}×" else "$it×" }
    val idx = rates.indexOfFirst { abs(it - baseRate) < 0.01f }.coerceAtLeast(0)
    val sheet = GlassSheet(this)
    sheet.title(getString(R.string.speed), "Звук не меняет тон")
    sheet.chips(labels, idx) { i ->
        baseRate = rates[i]
        engine.setRate(baseRate)
        stream?.let { prefs.saveSpeed(it.key, baseRate) }
        showHud(String.format(java.util.Locale.US, "%.2f×", baseRate), "", 800)
    }
    sheet.show()
}

internal fun PlayerActivity.showVideo() {
    val sheet = GlassSheet(this, dimAmount = 0f)
    previewVideoClean(true)
    sheet.onDismiss = { previewVideoClean(false) }
    sheet.title(getString(R.string.video), upscaleInfo())

    sheet.section(getString(R.string.frame_mode))
    sheet.chips(
        listOf(getString(R.string.frame_fit), getString(R.string.frame_crop), getString(R.string.frame_stretch)),
        prefs.frameMode
    ) { mode ->
        setFrameMode(mode)
        showHud(
            getString(R.string.frame_mode),
            when (mode) {
                1 -> getString(R.string.frame_crop)
                2 -> getString(R.string.frame_stretch)
                else -> getString(R.string.frame_fit)
            },
            900
        )
    }

    sheet.section(getString(R.string.upscale_method))
    val methods = listOf(
        getString(R.string.upscale_off) to getString(R.string.upscale_off_sub),
        getString(R.string.upscale_bicubic) to getString(R.string.upscale_bicubic_sub),
        getString(R.string.upscale_lanczos) to getString(R.string.upscale_lanczos_sub),
        getString(R.string.upscale_fsr) to getString(R.string.upscale_fsr_sub),
        getString(R.string.upscale_anime) to getString(R.string.upscale_anime_sub)
    )
    methods.forEachIndexed { i, (name, sub) ->
        sheet.row(name, sub, checked = prefs.upscale == i) {
            applyUpscale(i)
            showHud(getString(R.string.upscale_method), name, 900)
        }
    }

    sheet.slider(
        label = getString(R.string.sharpness),
        min = 0, max = 150,
        value = (prefs.sharpness * 100).toInt(),
        step = 5, suffix = "%",
        onChange = { v ->
            video.sharpness = v / 100f
            prefs.sharpness = v / 100f
        }
    )
    sheet.slider(
        label = getString(R.string.saturation),
        min = 50, max = 160,
        value = (prefs.saturation * 100).toInt(),
        step = 5, suffix = "%",
        onChange = { v ->
            video.saturation = v / 100f
            prefs.saturation = v / 100f
        }
    )
    sheet.show()
}

internal fun PlayerActivity.showSync() {
    val key = stream?.key ?: ""
    val sheet = GlassSheet(this)
    sheet.title("Синхронизация", "Сдвиньте, если звук или субтитры отстают")
    sheet.slider(
        label = getString(R.string.audio_delay),
        min = -2000, max = 2000,
        value = prefs.audioDelayFor(key),
        step = 10, suffix = " мс",
        onChange = { engine.setAudioDelayMs(it) },
        onDone = { prefs.saveAudioDelay(key, it) }
    )
    sheet.slider(
        label = getString(R.string.sub_delay),
        min = -2000, max = 2000,
        value = prefs.subDelayFor(key),
        step = 10, suffix = " мс",
        onChange = { engine.setSubDelayMs(it) },
        onDone = { prefs.saveSubDelay(key, it) }
    )
    sheet.button("Сбросить смещения") {
        engine.setAudioDelayMs(0)
        engine.setSubDelayMs(0)
        prefs.saveAudioDelay(key, 0)
        prefs.saveSubDelay(key, 0)
        showHud("Синхронизация", "Сброшена", 900)
    }
    sheet.show()
}

internal fun PlayerActivity.showSeries() {
    val sheet = GlassSheet(this)
    sheet.title(getString(R.string.series_list), seriesName ?: "")
    val ordered = files.sortedBy { it.index }
    if (ordered.isEmpty()) {
        sheet.row(getString(R.string.no_series), getString(R.string.loading_series))
        sheet.show()
        return
    }

    val parsed = ordered.map { it to TitleParser.parse(it.name) }
    val groups = parsed.groupBy { it.second.season }
    val seasons = groups.keys.sortedBy { it ?: Int.MAX_VALUE }
    val showHeaders = seasons.size > 1 || seasons.firstOrNull() != null

    for (season in seasons) {
        if (showHeaders) {
            sheet.section(if (season != null) "Сезон $season" else "Без сезона")
        }
        groups[season]?.forEach { (f, p) ->
            val label = if (p.episode != null) {
                buildString {
                    append("Серия ").append(p.episode)
                    if (!p.episodeTitle.isNullOrBlank()) append(" · ").append(p.episodeTitle)
                }
            } else f.name
            sheet.row(
                text = label,
                subtitle = Fmt.size(f.length),
                checked = f.index == currentIndex,
                leading = R.drawable.ic_play
            ) {
                if (f.index != currentIndex) switchEpisode(f.index, 0)
            }
        }
    }
    sheet.show()
}

internal fun PlayerActivity.showMore() {
    val sheet = GlassSheet(this)
    sheet.title(getString(R.string.more))

    sheet.section("Настройки просмотра")
    sheet.row(
        text = getString(R.string.auto_next),
        subtitle = if (prefs.autoNext) getString(R.string.on) else getString(R.string.off),
        checked = prefs.autoNext,
        leading = R.drawable.ic_next
    ) {
        prefs.autoNext = !prefs.autoNext
        showHud(getString(R.string.auto_next), if (prefs.autoNext) getString(R.string.on) else getString(R.string.off), 900)
    }
    sheet.row(text = getString(R.string.rotate), leading = R.drawable.ic_rotate) { cycleRotation() }
    sheet.row(text = getString(R.string.pip), leading = R.drawable.ic_pip) { enterPip() }
    sheet.row(text = getString(R.string.lock), leading = R.drawable.ic_lock) { lock() }

    sheet.section("Прочее")
    sheet.row(text = getString(R.string.start_from_beginning), leading = R.drawable.ic_clock) {
        engine.seekTo(0)
        positionMs = 0
        showHud("С начала", "", 800)
    }
    sheet.show()
}
