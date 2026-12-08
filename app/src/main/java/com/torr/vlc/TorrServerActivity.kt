package com.torr.vlc

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.torr.vlc.data.Prefs
import com.torr.vlc.net.TorrentFile
import com.torr.vlc.net.TorrentInfo
import com.torr.vlc.net.TorrApi
import com.torr.vlc.ui.GlassSheet
import com.torr.vlc.ui.color
import com.torr.vlc.ui.dp
import com.torr.vlc.ui.shape
import com.torr.vlc.util.Fmt

class TorrServerActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private lateinit var loading: ProgressBar
    private lateinit var error: TextView
    private lateinit var host: TextView

    private var loadingNow = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_torrserver)
        prefs = (application as App).prefs
        intent?.getStringExtra("url")?.takeIf { it.isNotBlank() }?.let {
            prefs.torrServerUrl = it.trim().trimEnd('/')
        }

        val content = findViewById<LinearLayout>(R.id.content)
        val baseTop = content.paddingTop
        val baseBottom = content.paddingBottom
        content.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            content.updatePadding(top = baseTop + bars.top, bottom = baseBottom + bars.bottom)
            insets
        }

        list = findViewById(R.id.list)
        loading = findViewById(R.id.loading)
        error = findViewById(R.id.error)
        host = findViewById(R.id.host)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.btnRefresh).setOnClickListener { loadTorrents() }
        host.setOnClickListener { askAddress() }
        findViewById<ImageButton>(R.id.btnEdit).setOnClickListener { askAddress() }

        if (prefs.torrServerUrl.isBlank()) {
            askAddress()
        } else {
            loadTorrents()
        }
    }

    private fun showAddress() {
        host.text = prefs.torrServerUrl.ifBlank { "Адрес TorrServer не задан — нажмите, чтобы указать" }
    }

    override fun onResume() {
        super.onResume()
        showAddress()
    }

    private fun askAddress() {
        val input = EditText(this).apply {
            hint = "http://192.168.1.10:8090"
            setText(prefs.torrServerUrl)
            setTextColor(color(R.color.text))
            setHintTextColor(color(R.color.text_muted))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = shape(0x14FFFFFF, 14f, 0x2AFFFFFF)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            textSize = 14f
            setSingleLine(true)
        }
        val wrap = android.widget.FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, android.widget.FrameLayout.LayoutParams(-1, -2))
        }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.torrserver))
            .setMessage("Адрес сервера, например http://192.168.1.10:8090")
            .setView(wrap)
            .setPositiveButton(getString(R.string.connect), null)
            .setNegativeButton(getString(R.string.cancel), null)
            .create()

        dialog.setOnShowListener {
            input.requestFocus()
            dialog.window?.setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                var url = input.text.toString().trim()
                if (url.isNotEmpty() && !url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    url = "http://$url"
                }
                prefs.torrServerUrl = url.trimEnd('/')
                dialog.dismiss()
                loadTorrents()
            }
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    private fun loadTorrents() {
        if (loadingNow) return
        val url = prefs.torrServerUrl
        showAddress()
        if (url.isBlank()) {
            askAddress()
            return
        }
        loadingNow = true
        loading.visibility = View.VISIBLE
        error.visibility = View.GONE
        list.removeAllViews()

        val api = TorrApi(url)
        Thread {
            val items = try {
                api.torrents()
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                loadingNow = false
                loading.visibility = View.GONE
                if (items == null) {
                    showError("Не удалось подключиться к TorrServer.\nПроверьте адрес и что сервер запущен.")
                } else if (items.isEmpty()) {
                    showError("На TorrServer пока нет торрентов.\nДобавьте их через Lampa или веб-интерфейс TorrServer.")
                } else {
                    items.forEach { addTorrentRow(it) }
                }
            }
        }.start()
    }

    private fun showError(text: String) {
        error.text = text
        error.visibility = View.VISIBLE
    }

    private fun addTorrentRow(info: TorrentInfo) {
        val ctx = this
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(0x14FFFFFF, 18f, 0x24FFFFFF)
            setPadding(dp(16), dp(14), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.bottomMargin = dp(8)
            layoutParams = lp
            setOnClickListener { openTorrent(info) }
        }

        row.addView(TextView(ctx).apply {
            text = info.title
            setTextColor(color(R.color.text))
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            maxLines = 2
        })

        val meta = buildString {
            if (info.size > 0) append(Fmt.size(info.size)).append(" · ")
            append("${info.percent}%")
            if (info.speed > 0) append(" · ").append(Fmt.speed(info.speed))
            if (info.peers > 0) append(" · ").append(info.peers).append(" пиров")
        }
        row.addView(TextView(ctx).apply {
            text = meta
            setTextColor(color(R.color.text_muted))
            textSize = 11.5f
            setPadding(0, dp(3), 0, dp(8))
        })

        row.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = info.percent * 10
            progressTintList = android.content.res.ColorStateList.valueOf(color(R.color.accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x26FFFFFF)
            minimumHeight = dp(3)
        })

        list.addView(row)
    }

    private fun openTorrent(info: TorrentInfo) {
        loading.visibility = View.VISIBLE
        error.visibility = View.GONE
        val api = TorrApi(prefs.torrServerUrl)
        Thread {
            val files = try {
                api.files(info.hash).filter { it.isVideo }.sortedBy { com.torr.vlc.data.TitleParser.naturalKey(it.path) }
            } catch (t: Throwable) {
                null
            }
            runOnUiThread {
                loading.visibility = View.GONE
                if (files == null) {
                    showError("Не удалось получить список файлов торрента.")
                    return@runOnUiThread
                }
                if (files.isEmpty()) {
                    showError("В этом торренте нет видеофайлов.")
                    return@runOnUiThread
                }
                showFiles(info, files)
            }
        }.start()
    }

    private fun showFiles(info: TorrentInfo, files: List<TorrentFile>) {
        val sheet = GlassSheet(this)
        sheet.title(info.title, "Выберите серию или файл")
        files.forEach { f ->
            val parts = com.torr.vlc.data.TitleParser.parse(f.name)
            val label = if (parts.episode != null) {
                buildString {
                    append("Серия ").append(parts.episode)
                    if (!parts.episodeTitle.isNullOrBlank()) append(" · ").append(parts.episodeTitle)
                }
            } else f.name
            sheet.row(
                text = label,
                subtitle = Fmt.size(f.length),
                leading = R.drawable.ic_play
            ) {
                play(info, f)
            }
        }
        sheet.show()
    }

    private fun play(info: TorrentInfo, file: TorrentFile) {
        val base = prefs.torrServerUrl.trimEnd('/')
        val name = Uri.encode(file.name)
        val url = "$base/stream/$name?link=${info.hash}&index=${file.index}&play"
        startActivity(
            Intent(this, PlayerActivity::class.java).apply {
                putExtra("url", url)
                putExtra("series_title", info.title)
            }
        )
    }
}
