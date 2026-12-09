package com.torr.vlc.ui

import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Жесты поверх видео:
 *  — свайп по горизонтали: перемотка с предпросмотром;
 *  — свайп слева/справа по вертикали: яркость / громкость;
 *  — удержание: ускорение 2×, при протяжке вправо — до 4×;
 *  — двойной тап: ±10 с (по центру — пауза);
 *  — одиночный тап: показать/скрыть интерфейс.
 */
class PlayerGestures(
    private val view: View,
    private val cb: Callback
) : View.OnTouchListener {

    interface Callback {
        fun onSingleTap()
        fun onDoubleTap(x: Float)
        fun onSeekPreview(targetMs: Long, deltaMs: Long)
        fun onSeekCommit(targetMs: Long)
        fun onSeekCancel()
        fun onVertical(fraction: Float, brightness: Boolean)
        fun onBoostStart(rate: Float)
        fun onBoostChange(rate: Float)
        fun onBoostEnd()
        fun positionMs(): Long
        fun durationMs(): Long
        fun brightness(): Float
        fun volumeFraction(): Float
        fun onInteraction()
        fun onGestureEnd()
    }

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var mode = NONE
    private var moved = false
    private var seekStart = 0L
    private var seekTarget = 0L
    private var seekRange = 120_000f
    private var vertStart = 0f
    private var boostRate = 2f
    private var lastTapAt = 0L
    private var lastTapX = 0f
    private var singleTapPending = false

    private val longPress = Runnable {
        if (mode == NONE && !moved) {
            mode = BOOST
            boostRate = 2f
            cb.onBoostStart(boostRate)
        }
    }

    private val singleTap = Runnable {
        if (singleTapPending) {
            singleTapPending = false
            cb.onSingleTap()
        }
    }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && e.y < view.dp(56)) {
            // Верхняя кромка экрана — не перехватываем: свайп оттуда должен
            // открывать системную шторку, а не менять яркость/громкость.
            view.removeCallbacks(longPress)
            mode = NONE
            moved = false
            return false
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downAt = System.currentTimeMillis()
                moved = false
                mode = NONE
                singleTapPending = false
                view.postDelayed(longPress, 380)
                cb.onInteraction()
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                val dy = e.y - downY
                if (!moved) {
                    if (abs(dx) > view.dp(40) && abs(dx) > abs(dy)) {
                        moved = true
                        view.removeCallbacks(longPress)
                        mode = SEEK
                        seekStart = cb.positionMs()
                        val dur = cb.durationMs()
                        seekRange = (dur * 0.25f).coerceIn(30_000f, 600_000f)
                        seekTarget = seekStart
                    } else if (abs(dy) > view.dp(8) && abs(dy) > abs(dx)) {
                        moved = true
                        view.removeCallbacks(longPress)
                        mode = VERTICAL
                        vertStart = if (downX < view.width / 2f) cb.brightness() else cb.volumeFraction()
                        // показываем слайдер сразу, не дожидаясь конца жеста
                        cb.onVertical(vertStart, downX < view.width / 2f)
                    }
                }
                when (mode) {
                    SEEK -> {
                        val delta = (dx / view.width.toFloat()) * seekRange
                        val dur = cb.durationMs()
                        if (dur > 0) {
                            seekTarget = (seekStart + delta.toLong()).coerceIn(0L, dur)
                            cb.onSeekPreview(seekTarget, seekTarget - seekStart)
                        }
                    }
                    VERTICAL -> {
                        val delta = (vertStart - dy / view.height.toFloat() * 1.25f).coerceIn(0f, 1f)
                        cb.onVertical(delta, downX < view.width / 2f)
                    }
                    BOOST -> {
                        boostRate = (2f + dx / view.width.toFloat() * 2f).coerceIn(1f, 4f)
                        cb.onBoostChange(boostRate)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(longPress)
                when (mode) {
                    SEEK -> cb.onSeekCommit(seekTarget)
                    BOOST -> cb.onBoostEnd()
                }
                if (!moved && mode == NONE && System.currentTimeMillis() - downAt < 400) {
                    val now = System.currentTimeMillis()
                    if (now - lastTapAt < 300 && abs(e.x - lastTapX) < view.dp(90)) {
                        view.removeCallbacks(singleTap)
                        singleTapPending = false
                        cb.onDoubleTap(e.x)
                    } else {
                        lastTapAt = now
                        lastTapX = e.x
                        singleTapPending = true
                        view.postDelayed(singleTap, 250)
                    }
                }
                mode = NONE
                cb.onGestureEnd()
                cb.onInteraction()
            }
        }
        return true
    }

    private companion object {
        const val NONE = 0
        const val SEEK = 1
        const val VERTICAL = 2
        const val BOOST = 3
    }
}

fun View.dp(v: Int): Int =
    (v * resources.displayMetrics.density).toInt()
