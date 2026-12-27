package com.qinghuan.reminder.util

import com.qinghuan.reminder.model.AppSettings
import com.qinghuan.reminder.model.ReminderTask
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class ParsedTime(val dueAt: Long, val label: String)

object NaturalTimeParser {

    private val cnMap = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
        '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )

    private fun cnToInt(raw: String): Int? {
        raw.toIntOrNull()?.let { return it }
        if (raw == "十") return 10
        if (raw.contains('十')) {
            val parts = raw.split('十')
            val tens = if (parts[0].isEmpty()) 1 else cnMap[parts[0][0]] ?: return null
            val ones = if (parts.size < 2 || parts[1].isEmpty()) 0 else cnMap[parts[1][0]] ?: return null
            return tens * 10 + ones
        }
        return if (raw.length == 1) cnMap[raw[0]] else null
    }

    fun parse(rawText: String): ParsedTime? {
        val text = rawText.trim()
        if (text.isEmpty()) return null
        val now = System.currentTimeMillis()

        if (Regex("半个?小时后").containsMatchIn(text)) {
            val due = now + 30 * 60 * 1000L
            return ParsedTime(due, "${formatDisplayTime(due)}（30分钟后）")
        }

        Regex("([0-9一二两三四五六七八九十]+)\\s*分钟?后").find(text)?.let { match ->
            val mins = cnToInt(match.groupValues[1]) ?: return null
            if (mins in 1..1440) {
                val due = now + mins * 60 * 1000L
                return ParsedTime(due, "${formatDisplayTime(due)}（${mins}分钟后）")
            }
        }

        Regex("([0-9一二两三四五六七八九十]+)\\s*个?小时后").find(text)?.let { match ->
            val hrs = cnToInt(match.groupValues[1]) ?: return null
            if (hrs in 1..72) {
                val due = now + hrs * 60 * 60 * 1000L
                return ParsedTime(due, "${formatDisplayTime(due)}（${hrs}小时后）")
            }
        }

        var dayOffset: Int? = when {
            text.contains("大后天") -> 3
            text.contains("后天") -> 2
            Regex("明天|明早|明晚").containsMatchIn(text) -> 1
            Regex("今天|今早|今晚").containsMatchIn(text) -> 0
            else -> null
        }

        val calNow = Calendar.getInstance()
        Regex("(下)?(周|星期)([一二三四五六日天])").find(text)?.let { m ->
            val wkMap = mapOf(
                "日" to Calendar.SUNDAY, "天" to Calendar.SUNDAY,
                "一" to Calendar.MONDAY, "二" to Calendar.TUESDAY,
                "三" to Calendar.WEDNESDAY, "四" to Calendar.THURSDAY,
                "五" to Calendar.FRIDAY, "六" to Calendar.SATURDAY
            )
            val targetDow = wkMap[m.groupValues[3]] ?: Calendar.MONDAY
            var diff = targetDow - calNow.get(Calendar.DAY_OF_WEEK)
            if (diff <= 0) diff += 7
            if (m.groupValues[1] == "下") diff += 7
            dayOffset = diff
        }

        val period = Regex("(凌晨|早上|早晨|上午|明早|今早|中午|下午|傍晚|晚上|今晚|明晚)").find(text)?.value ?: ""
        var hour: Int? = null
        var minute = 0

        val colon = Regex("(\\d{1,2})\\s*[:：]\\s*(\\d{2})").find(text)
        if (colon != null) {
            hour = colon.groupValues[1].toIntOrNull()
            minute = colon.groupValues[2].toIntOrNull() ?: 0
        } else {
            val cnTime = Regex("([0-9一二两三四五六七八九十]+)\\s*[点时](半|一刻|三刻|([0-9一二两三四五六七八九十]+)\\s*分?)?").find(text)
            if (cnTime != null) {
                hour = cnToInt(cnTime.groupValues[1])
                when (cnTime.groupValues[2]) {
                    "半" -> minute = 30
                    "一刻" -> minute = 15
                    "三刻" -> minute = 45
                    else -> {
                        if (cnTime.groupValues[3].isNotEmpty()) {
                            minute = cnToInt(cnTime.groupValues[3]) ?: 0
                        }
                    }
                }
            }
        }

        if (hour == null || hour !in 0..23 || minute !in 0..59) {
            if (dayOffset != null && period.isNotEmpty()) {
                hour = when {
                    Regex("晚|今晚|明晚").containsMatchIn(period) -> 20
                    period.contains("下午") -> 15
                    period.contains("中午") -> 12
                    else -> 8
                }
                minute = 0
            } else {
                return null
            }
        }

        if (Regex("下午|傍晚|晚上|今晚|明晚").containsMatchIn(period) && hour in 1..11) {
            hour += 12
        } else if (period.contains("中午") && hour in 1..5) {
            hour += 12
        }

        val target = Calendar.getInstance().apply {
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (dayOffset != null) add(Calendar.DAY_OF_YEAR, dayOffset!!)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }
        if (dayOffset == null && target.timeInMillis <= now) {
            target.add(Calendar.DAY_OF_YEAR, 1)
        }
        return ParsedTime(target.timeInMillis, formatDisplayTime(target.timeInMillis))
    }

    fun formatDisplayTime(ts: Long): String {
        val target = Calendar.getInstance().apply { timeInMillis = ts }
        val now = Calendar.getInstance()
        val tomorrow = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
        val hhmm = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ts))
        return when {
            isSameDay(target, now) -> "今天 $hhmm"
            isSameDay(target, tomorrow) -> "明天 $hhmm"
            else -> SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(ts))
        }
    }

    fun formatCountdown(ts: Long): Pair<String, Boolean> {
        val diff = ts - System.currentTimeMillis()
        if (diff <= 0) {
            val mins = (kotlin.math.abs(diff) / 60000L).toInt()
            return when {
                mins < 1 -> "刚刚到期" to true
                mins < 60 -> "已过 ${mins} 分钟" to true
                else -> "已过 ${mins / 60} 小时" to true
            }
        }
        val sec = ((diff + 999) / 1000).toInt()
        if (sec < 60) return "${sec} 秒后" to false
        val min = ((diff + 59999) / 60000).toInt()
        if (min < 60) return "${min} 分钟后" to false
        val h = min / 60
        val rm = min % 60
        if (h < 24) return (if (rm > 0) "${h}小时${rm}分后" else "${h}小时后") to false
        return "${h / 24} 天后" to false
    }

    fun isInQuietHours(settings: AppSettings): Boolean {
        if (!settings.quietEnabled) return false
        val now = Calendar.getInstance()
        val cur = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val start = parseMinutes(settings.quietStart, 23 * 60)
        val end = parseMinutes(settings.quietEnd, 7 * 60 + 30)
        if (start == end) return false
        return if (start < end) cur in start until end else (cur >= start || cur < end)
    }

    fun computeNextRepeat(task: ReminderTask): Long? {
        val cal = Calendar.getInstance().apply { timeInMillis = task.dueAt }
        return when (task.repeat) {
            "daily" -> {
                cal.add(Calendar.DAY_OF_YEAR, 1)
                cal.timeInMillis
            }
            "weekdays" -> {
                do {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                } while (cal.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY)
                cal.timeInMillis
            }
            "weekly" -> {
                cal.add(Calendar.DAY_OF_YEAR, 7)
                cal.timeInMillis
            }
            "monthly" -> {
                cal.add(Calendar.MONTH, 1)
                cal.timeInMillis
            }
            "every_n" -> {
                cal.add(Calendar.DAY_OF_YEAR, task.intervalDays.coerceAtLeast(2))
                cal.timeInMillis
            }
            else -> null
        }
    }

    private fun parseMinutes(hhmm: String, fallback: Int): Int {
        val parts = hhmm.split(":")
        if (parts.size != 2) return fallback
        val h = parts[0].toIntOrNull() ?: return fallback
        val m = parts[1].toIntOrNull() ?: return fallback
        return h * 60 + m
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}
