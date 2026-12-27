package com.qinghuan.reminder.model

import org.json.JSONArray
import org.json.JSONObject

data class ChecklistItem(
    val text: String,
    var checked: Boolean = false
)

data class ReminderTask(
    val id: String,
    var title: String,
    var note: String = "",
    var checklist: MutableList<ChecklistItem> = mutableListOf(),
    var dueAt: Long,
    var level: String = "high", // high | medium | low
    var repeat: String = "none", // none | daily | weekdays | weekly | monthly | every_n
    var intervalDays: Int = 3,
    var earlyWarn: Boolean = false,
    var earlyTriggered: Boolean = false,
    var done: Boolean = false,
    var triggered: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    var completedAt: Long? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("note", note)
        put("dueAt", dueAt)
        put("level", level)
        put("repeat", repeat)
        put("intervalDays", intervalDays)
        put("earlyWarn", earlyWarn)
        put("earlyTriggered", earlyTriggered)
        put("done", done)
        put("triggered", triggered)
        put("createdAt", createdAt)
        if (completedAt != null) put("completedAt", completedAt)
        val arr = JSONArray()
        checklist.forEach { item ->
            arr.put(JSONObject().apply {
                put("text", item.text)
                put("checked", item.checked)
            })
        }
        put("checklist", arr)
    }

    companion object {
        fun fromJson(obj: JSONObject): ReminderTask {
            val list = mutableListOf<ChecklistItem>()
            val arr = obj.optJSONArray("checklist")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val itemObj = arr.optJSONObject(i) ?: continue
                    list.add(
                        ChecklistItem(
                            text = itemObj.optString("text", ""),
                            checked = itemObj.optBoolean("checked", false)
                        )
                    )
                }
            }
            return ReminderTask(
                id = obj.optString("id", "qh_${System.currentTimeMillis()}"),
                title = obj.optString("title", ""),
                note = obj.optString("note", ""),
                checklist = list,
                dueAt = obj.optLong("dueAt", System.currentTimeMillis()),
                level = obj.optString("level", "high"),
                repeat = obj.optString("repeat", "none"),
                intervalDays = obj.optInt("intervalDays", 3).coerceAtLeast(2),
                earlyWarn = obj.optBoolean("earlyWarn", false),
                earlyTriggered = obj.optBoolean("earlyTriggered", false),
                done = obj.optBoolean("done", false),
                triggered = obj.optBoolean("triggered", false),
                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                completedAt = if (obj.has("completedAt")) obj.optLong("completedAt") else null
            )
        }

        fun buildChecklistFromNote(note: String, previous: List<ChecklistItem> = emptyList()): MutableList<ChecklistItem> {
            val lines = note.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) return mutableListOf()
            return lines.map { line ->
                val old = previous.find { it.text == line }
                ChecklistItem(line, old?.checked ?: false)
            }.toMutableList()
        }
    }
}

data class AppSettings(
    var callerName: String = "轻唤 · 重要来电",
    var voiceEnabled: Boolean = true,
    var quietEnabled: Boolean = false,
    var quietStart: String = "23:00",
    var quietEnd: String = "07:30"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("callerName", callerName)
        put("voiceEnabled", voiceEnabled)
        put("quietEnabled", quietEnabled)
        put("quietStart", quietStart)
        put("quietEnd", quietEnd)
    }

    companion object {
        fun fromJson(obj: JSONObject): AppSettings = AppSettings(
            callerName = obj.optString("callerName", "轻唤 · 重要来电"),
            voiceEnabled = obj.optBoolean("voiceEnabled", true),
            quietEnabled = obj.optBoolean("quietEnabled", false),
            quietStart = obj.optString("quietStart", "23:00"),
            quietEnd = obj.optString("quietEnd", "07:30")
        )
    }
}
