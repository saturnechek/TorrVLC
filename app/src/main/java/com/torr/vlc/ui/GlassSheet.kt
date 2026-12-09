package com.torr.vlc.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.torr.vlc.R
import kotlin.math.roundToInt

fun Context.dp(v: Float): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
).roundToInt()

fun Context.dp(v: Int): Int = dp(v.toFloat())

fun Context.color(id: Int): Int = ContextCompat.getColor(this, id)

/** Короткая блокировка касаний после закрытия шторки, чтобы тап не «проваливался» в кнопку под ней. */
object SheetGuard {
    @Volatile
    var blockUntil: Long = 0L
}

/** Круглая/скруглённая заливка для чипов и строк. */
fun Context.shape(fill: Int, radiusDp: Float, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        if (stroke != null) setStroke(dp(1), stroke)
    }

/**
 * Стеклянная нижняя шторка, собранная кодом: заголовок, секции, строки,
 * чипы, слайдеры. Никаких XML на каждый диалог.
 */
class GlassSheet(context: Context, private val dimAmount: Float = 0.35f) {

    val dialog = BottomSheetDialog(context).apply {
        setCanceledOnTouchOutside(true)
        window?.setDimAmount(dimAmount)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    var onDismiss: (() -> Unit)? = null

    private val ctx = context
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(18), 0, context.dp(18), context.dp(16))
    }

    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        clipToPadding = false
        addView(root, ViewGroup.LayoutParams(-1, -2))
    }

    init {
        dialog.setOnDismissListener {
            SheetGuard.blockUntil = android.os.SystemClock.uptimeMillis() + 350
            onDismiss?.invoke()
        }
        // «ручка» сверху
        val handle = View(context).apply {
            background = context.shape(Color.parseColor("#40FFFFFF"), 4f)
        }
        val handleWrap = FrameLayout(context).apply {
            addView(handle, FrameLayout.LayoutParams(context.dp(38), context.dp(4), Gravity.CENTER))
            setPadding(0, context.dp(8), 0, context.dp(4))
        }
        // Скруглённая карточка: фон на ней, а не на прокручиваемом содержимом,
        // чтобы нижние углы не срезались при длинном списке.
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.shape(Color.parseColor("#F2131622"), 26f)
            clipToOutline = true
            addView(handleWrap, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, -2))
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(card, LinearLayout.LayoutParams(-1, -2))
            // прозрачный отступ снизу: нижние скругления остаются видимыми
            addView(View(context), LinearLayout.LayoutParams(-1, context.dp(12)))
        }
        dialog.setContentView(container)
        // не даём шторке раскрыться на весь экран
        runCatching {
            dialog.behavior.isDraggable = false
            dialog.behavior.skipCollapsed = true
        }
    }

    fun title(text: String, subtitle: String? = null): GlassSheet {
        val t = TextView(ctx).apply {
            this.text = text
            setTextColor(ctx.color(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            setPadding(0, ctx.dp(10), 0, ctx.dp(2))
        }
        root.addView(t)
        if (!subtitle.isNullOrBlank()) {
            val s = TextView(ctx).apply {
                this.text = subtitle
                setTextColor(ctx.color(R.color.text_muted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, 0, 0, ctx.dp(6))
            }
            root.addView(s)
        }
        return this
    }

    fun section(text: String): GlassSheet {
        val t = TextView(ctx).apply {
            this.text = text.uppercase()
            setTextColor(ctx.color(R.color.text_muted))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            setPadding(ctx.dp(2), ctx.dp(16), 0, ctx.dp(6))
        }
        root.addView(t)
        return this
    }

    fun row(
        text: String,
        subtitle: String? = null,
        checked: Boolean = false,
        leading: Int? = null,
        onClick: () -> Unit = {}
    ): GlassSheet {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(11), ctx.dp(10), ctx.dp(11))
            background = ctx.shape(Color.parseColor("#0DFFFFFF"), 14f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                onClick()
                dialog.dismiss()
            }
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.bottomMargin = ctx.dp(6)
            layoutParams = lp
        }
        if (leading != null) {
            val iv = ImageView(ctx).apply {
                setImageResource(leading)
                setColorFilter(ctx.color(R.color.text))
                val lp = LinearLayout.LayoutParams(ctx.dp(19), ctx.dp(19))
                lp.marginEnd = ctx.dp(12)
                layoutParams = lp
            }
            row.addView(iv)
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        col.addView(TextView(ctx).apply {
            this.text = text
            setTextColor(ctx.color(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!subtitle.isNullOrBlank()) {
            col.addView(TextView(ctx).apply {
                this.text = subtitle
                setTextColor(ctx.color(R.color.text_muted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(0, ctx.dp(2), 0, 0)
            })
        }
        row.addView(col)
        if (checked) {
            val iv = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(ctx.color(R.color.accent))
                layoutParams = LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20))
            }
            row.addView(iv)
        }
        root.addView(row)
        return this
    }

    fun chips(options: List<String>, selected: Int, onSelect: (Int) -> Unit): GlassSheet {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dp(2), 0, ctx.dp(2))
        }
        options.forEachIndexed { i, name ->
            val on = i == selected
            val tv = TextView(ctx).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (on) ctx.color(R.color.bg) else ctx.color(R.color.text))
                typeface = android.graphics.Typeface.create(
                    if (on) "sans-serif-medium" else "sans-serif", 0
                )
                gravity = Gravity.CENTER
                setPadding(ctx.dp(14), ctx.dp(9), ctx.dp(14), ctx.dp(9))
                background = if (on)
                    ctx.shape(ctx.color(R.color.accent), 100f)
                else
                    ctx.shape(Color.parseColor("#14FFFFFF"), 100f, Color.parseColor("#2AFFFFFF"))
                isClickable = true
                setOnClickListener {
                    onSelect(i)
                    dialog.dismiss()
                }
                val lp = LinearLayout.LayoutParams(-2, -2)
                lp.marginEnd = ctx.dp(8)
                layoutParams = lp
            }
            wrap.addView(tv)
        }
        val hs = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(wrap)
        }
        root.addView(hs, LinearLayout.LayoutParams(-1, -2))
        return this
    }

    fun slider(
        label: String,
        min: Int,
        max: Int,
        value: Int,
        step: Int = 1,
        suffix: String = "",
        onChange: (Int) -> Unit,
        onDone: ((Int) -> Unit)? = null
    ): GlassSheet {
        var current = value.coerceIn(min, max)
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(4), ctx.dp(10), ctx.dp(4), 0)
        }
        val title = TextView(ctx).apply {
            text = label
            setTextColor(ctx.color(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val valueView = TextView(ctx).apply {
            text = "$current$suffix"
            setTextColor(ctx.color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
        }
        head.addView(title)
        head.addView(valueView)
        root.addView(head)

        val steps = ((max - min) / step).coerceAtLeast(1)
        val bar = SeekBar(ctx).apply {
            this.max = steps
            progress = ((current - min) / step).coerceIn(0, steps)
            progressDrawable = ContextCompat.getDrawable(ctx, R.drawable.seekbar_progress)
            thumb = ContextCompat.getDrawable(ctx, R.drawable.seek_thumb)
            thumbOffset = 0
            setPadding(ctx.dp(8), ctx.dp(6), ctx.dp(8), ctx.dp(6))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    current = (min + p * step).coerceIn(min, max)
                    valueView.text = "$current$suffix"
                    if (fromUser) onChange(current)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    onDone?.invoke(current)
                }
            })
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        return this
    }

    fun space(dp: Int): GlassSheet {
        root.addView(View(ctx), LinearLayout.LayoutParams(1, ctx.dp(dp)))
        return this
    }

    fun button(text: String, accent: Boolean = false, onClick: () -> Unit): GlassSheet {
        val tv = TextView(ctx).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (accent) ctx.color(R.color.bg) else ctx.color(R.color.text))
            typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            setPadding(ctx.dp(14), ctx.dp(13), ctx.dp(14), ctx.dp(13))
            background = if (accent)
                ctx.shape(ctx.color(R.color.accent), 16f)
            else
                ctx.shape(Color.parseColor("#14FFFFFF"), 16f, Color.parseColor("#2AFFFFFF"))
            isClickable = true
            setOnClickListener {
                onClick()
                dialog.dismiss()
            }
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.topMargin = ctx.dp(10)
            layoutParams = lp
        }
        root.addView(tv)
        return this
    }

    fun show() {
        val dm = ctx.resources.displayMetrics
        // в альбомной ориентации даём шторке больше высоты, чтобы ничего не прижималось к краю
        val maxH = (dm.heightPixels * 0.88f).toInt()
        runCatching {
            scroll.measure(
                View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            if (scroll.measuredHeight > maxH && scroll.layoutParams?.height != maxH) {
                scroll.layoutParams = scroll.layoutParams.apply { height = maxH }
            }
        }
        runCatching { dialog.behavior.maxWidth = dm.widthPixels }
        dialog.window?.let { w ->
            w.setDimAmount(dimAmount)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            val c = androidx.core.view.WindowInsetsControllerCompat(w, w.decorView)
            c.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        dialog.show()
        runCatching { dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED }
    }

    fun dismiss() = dialog.dismiss()

    fun addView(v: View): GlassSheet {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = ctx.dp(6)
        root.addView(v, lp)
        return this
    }
}
