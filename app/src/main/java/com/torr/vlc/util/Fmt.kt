package com.torr.vlc.util

import java.util.Locale
import kotlin.math.abs

object Fmt {

    fun time(ms: Long): String {
        if (ms <= 0) return "00:00"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun timeLong(ms: Long): String {
        if (ms <= 0) return "0:00:00"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    }

    fun speed(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0) return "0.0 МБ/с"
        val kb = bytesPerSecond / 1024.0
        return if (kb < 1000) {
            String.format(Locale.US, "%.0f КБ/с", kb)
        } else {
            String.format(Locale.US, "%.1f МБ/с", kb / 1024.0)
        }
    }

    fun size(bytes: Long): String {
        if (bytes <= 0) return "0 Б"
        val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return if (i == 0) "${bytes} Б" else String.format(Locale.US, "%.1f %s", v, units[i])
    }

    fun signed(ms: Long): String {
        val sign = if (ms >= 0) "+" else "−"
        val a = abs(ms)
        val s = a / 1000
        return String.format(Locale.US, "%s%d:%02d", sign, s / 60, s % 60)
    }

    /** «1 ч 23 мин» / «23 мин» / «52 сек» для статистики */
    fun watch(ms: Long): String {
        if (ms <= 0) return "0 мин"
        val totalSec = ms / 1000
        if (totalSec < 60) return "$totalSec сек"
        val totalMin = totalSec / 60
        if (totalMin < 60) return "$totalMin мин"
        val h = totalMin / 60
        val m = totalMin % 60
        return if (m == 0L) "$h ч" else "$h ч $m мин"
    }
}
