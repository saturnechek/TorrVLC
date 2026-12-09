package com.torr.vlc

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.torr.vlc.data.Prefs
import com.torr.vlc.data.RecentItem
import com.torr.vlc.home.RecentAdapter
import com.torr.vlc.ui.GlassSheet
import com.torr.vlc.ui.color
import com.torr.vlc.ui.dp
import com.torr.vlc.ui.shape
import com.torr.vlc.util.Fmt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var adapter: RecentAdapter
    private lateinit var recents: RecyclerView
    private lateinit var empty: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        prefs = (application as App).prefs

        val content = findViewById<LinearLayout>(R.id.content)
        val baseTop = content.paddingTop
        val baseBottom = content.paddingBottom
        content.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            content.updatePadding(top = baseTop + bars.top, bottom = baseBottom + bars.bottom)
            insets
        }

        recents = findViewById(R.id.recents)
        empty = findViewById(R.id.empty)
        adapter = RecentAdapter(
            click = { openPlayer(it) },
            longClick = { confirmRemove(it) }
        )
        recents.layoutManager = LinearLayoutManager(this)
        recents.adapter = adapter

        findViewById<View>(R.id.statsCard).setOnClickListener { showStats() }
        findViewById<View>(R.id.torrCard).setOnClickListener {
            startActivity(android.content.Intent(this, TorrServerActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener { showSettings() }
        findViewById<TextView>(R.id.btnClear).setOnClickListener { confirmClear() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val list = prefs.recents()
        adapter.submit(list)
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.statsSummary).text = summaryText()
        findViewById<TextView>(R.id.torrSummary).text =
            prefs.torrServerUrl.ifBlank { "Не настроен — нажмите, чтобы указать адрес" }
    }

    private fun summaryText(): String {
        val m = prefs.moviesWatched
        val e = prefs.episodesWatched
        return "${Fmt.watch(prefs.totalWatchMs)} · $m ${plural(m, "фильм", "фильма", "фильмов")} · " +
            "$e ${plural(e, "серия", "серии", "серий")}"
    }

    private fun plural(n: Int, one: String, few: String, many: String): String = when {
        n % 10 == 1 && n % 100 != 11 -> one
        n % 10 in 2..4 && n % 100 !in 12..14 -> few
        else -> many
    }

    private fun showStats() {
        val sheet = GlassSheet(this)
        sheet.title(getString(R.string.statistics), "Просмотр за всё время")
        sheet.row(
            text = getString(R.string.watched_total),
            subtitle = Fmt.watch(prefs.totalWatchMs),
            leading = R.drawable.ic_clock
        )
        sheet.row(
            text = getString(R.string.watched_today),
            subtitle = Fmt.watch(prefs.todayWatchMs),
            leading = R.drawable.ic_clock
        )
        sheet.row(
            text = getString(R.string.watched_movies),
            subtitle = "${prefs.moviesWatched}",
            leading = R.drawable.ic_play
        )
        sheet.row(
            text = getString(R.string.watched_episodes),
            subtitle = "${prefs.episodesWatched}",
            leading = R.drawable.ic_subs
        )
        sheet.row(
            text = "В истории",
            subtitle = "${prefs.recents().size}",
            leading = R.drawable.ic_list
        )
        sheet.section("Данные")
        sheet.row(
            text = getString(R.string.reset_stats),
            subtitle = "Время и счётчики обнулятся",
            leading = R.drawable.ic_close
        ) {
            prefs.clearStats()
            refresh()
            toast(getString(R.string.stats_cleared))
        }
        sheet.show()
    }

    private fun openPlayer(item: RecentItem) {
        val i = Intent(this, PlayerActivity::class.java).apply {
            putExtra("url", item.url)
            putExtra("title", item.title)
            item.series?.let { putExtra("series_title", it) }
            item.season?.let { putExtra("season", it) }
            item.episode?.let { putExtra("episode", it) }
            item.episodeTitle?.let { putExtra("episode_title", it) }
        }
        startActivity(i)
    }

    private fun showOpenDialog() {
        val sheet = GlassSheet(this)
        sheet.title(getString(R.string.open_link), "Ссылка TorrServer или любой видеопоток")
        val input = EditText(this).apply {
            hint = getString(R.string.open_link_hint)
            setTextColor(color(R.color.text))
            setHintTextColor(color(R.color.text_muted))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(false)
            minLines = 2
            background = shape(0x14FFFFFF, 14f, 0x2AFFFFFF)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            textSize = 13.5f
            val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val pasted = clip.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()
            if (!pasted.isNullOrBlank() && pasted.startsWith("http", true) && text.isBlank()) {
                setText(pasted)
            } else {
                val last = prefs.lastUrl
                if (last.isNotBlank() && text.isBlank()) setText(last)
            }
        }
        sheet.addView(input)
        sheet.button(getString(R.string.open), accent = true) {
            val url = input.text.toString().trim()
            if (url.isBlank()) {
                toast(getString(R.string.link_empty))
                return@button
            }
            prefs.lastUrl = url
            startActivity(Intent(this, PlayerActivity::class.java).putExtra("url", url))
        }
        sheet.show()
    }

    private fun showSettings() {
        val sheet = GlassSheet(this)
        sheet.title(getString(R.string.settings), "Всё хранится только на телефоне")

        sheet.section("Поток")
        sheet.slider(
            label = getString(R.string.prefs_buffer),
            min = 1, max = 20,
            value = prefs.bufferSec,
            step = 1, suffix = " с",
            onChange = { prefs.bufferSec = it }
        )

        sheet.section(getString(R.string.upscale_method))
        val methods = listOf(
            getString(R.string.upscale_off) to getString(R.string.upscale_off_sub),
            getString(R.string.upscale_bicubic) to getString(R.string.upscale_bicubic_sub),
            getString(R.string.upscale_lanczos) to getString(R.string.upscale_lanczos_sub),
            getString(R.string.upscale_fsr) to getString(R.string.upscale_fsr_sub),
            getString(R.string.upscale_anime) to getString(R.string.upscale_anime_sub)
        )
        methods.forEachIndexed { i, (name, sub) ->
            sheet.row(name, sub, checked = prefs.upscale == i) { prefs.upscale = i }
        }

        sheet.section(getString(R.string.subtitles))
        sheet.chips(
            listOf("Выключены", "Первые в файле", "Русские"),
            when (prefs.defaultSubs) {
                "first" -> 1
                "ru" -> 2
                else -> 0
            }
        ) { i ->
            prefs.defaultSubs = when (i) {
                1 -> "first"
                2 -> "ru"
                else -> "off"
            }
        }

        sheet.section("Поведение")
        sheet.row(
            text = getString(R.string.auto_next),
            subtitle = if (prefs.autoNext) getString(R.string.on) else getString(R.string.off),
            checked = prefs.autoNext,
            leading = R.drawable.ic_next
        ) {
            prefs.autoNext = !prefs.autoNext
            showSettings()
        }
        sheet.row(
            text = getString(R.string.prefs_gestures),
            subtitle = if (prefs.gestures) getString(R.string.on) else getString(R.string.off),
            checked = prefs.gestures,
            leading = R.drawable.ic_speed
        ) {
            prefs.gestures = !prefs.gestures
            showSettings()
        }
        sheet.row(
            text = getString(R.string.prefs_hw),
            subtitle = if (prefs.hwDecode) getString(R.string.on) else getString(R.string.off),
            checked = prefs.hwDecode,
            leading = R.drawable.ic_stats
        ) {
            prefs.hwDecode = !prefs.hwDecode
            showSettings()
        }
        sheet.row(
            text = "Автоповорот",
            subtitle = if (prefs.autoRotate) getString(R.string.on) else getString(R.string.off),
            checked = prefs.autoRotate,
            leading = R.drawable.ic_rotate
        ) {
            prefs.autoRotate = !prefs.autoRotate
            showSettings()
        }

        sheet.section("Данные")
        sheet.row(
            text = getString(R.string.clear_history),
            subtitle = "${prefs.recents().size} записей",
            leading = R.drawable.ic_close
        ) {
            prefs.clearHistory()
            refresh()
            toast(getString(R.string.history_cleared))
        }
        sheet.row(
            text = getString(R.string.about),
            subtitle = "TorrVLC ${BuildConfig.VERSION_NAME} · libVLC",
            leading = R.drawable.ic_link
        ) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.app_name))
                .setMessage(
                    "Плеер для связки Lampa + TorrServer.\n\n" +
                        "Движок: libVLC 3.6 — MKV, HEVC, AV1, DTS/AC3, битые файлы, HLS.\n" +
                        "Жесты: свайп — перемотка, удержание — ускорение, двойной тап — ±10 с.\n" +
                        "Стекло: размытый кадр видео под панелями.\n\n" +
                        "Позиции, дорожки и смещения хранятся локально."
                )
                .setPositiveButton(R.string.apply, null)
                .show()
        }
        sheet.show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_history)
            .setMessage("Удалить все недавние и сохранённые позиции?")
            .setPositiveButton(R.string.clear_history) { _, _ ->
                prefs.clearHistory()
                refresh()
                toast(getString(R.string.history_cleared))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmRemove(item: RecentItem) {
        AlertDialog.Builder(this)
            .setTitle(item.displayTitle)
            .setMessage("Убрать из истории?")
            .setPositiveButton(R.string.clear_history) { _, _ ->
                prefs.removeRecent(item.key)
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openLampa() {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://lampa.mx/")))
        }.onFailure { toast("Не удалось открыть браузер") }
    }

    private fun toast(text: String) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()
    }
}
