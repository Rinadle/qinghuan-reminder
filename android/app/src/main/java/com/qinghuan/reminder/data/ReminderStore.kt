package com.qinghuan.reminder.data

import android.content.Context
import com.qinghuan.reminder.model.AppSettings
import com.qinghuan.reminder.model.ChecklistItem
import com.qinghuan.reminder.model.ReminderTask
import org.json.JSONArray
import org.json.JSONObject

class ReminderStore(context: Context) {
    private val prefs = context.getSharedPreferences("qinghuan_store_v1", Context.MODE_PRIVATE)

    fun loadTasks(): MutableList<ReminderTask> {
        val raw = prefs.getString("tasks", null)
        if (raw == null) {
            val starters = createStarterTasks()
            saveTasks(starters)
            return starters
        }
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<ReminderTask>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                result.add(ReminderTask.fromJson(obj))
            }
            result
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveTasks(tasks: List<ReminderTask>) {
        val arr = JSONArray()
        tasks.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("tasks", arr.toString()).apply()
    }

    fun findTask(taskId: String): ReminderTask? = loadTasks().find { it.id == taskId }

    fun updateTask(updated: ReminderTask) {
        val list = loadTasks()
        val idx = list.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            list[idx] = updated
        } else {
            list.add(0, updated)
        }
        saveTasks(list)
    }

    fun deleteTask(taskId: String) {
        val list = loadTasks().filterNot { it.id == taskId }
        saveTasks(list)
    }

    fun loadSettings(): AppSettings {
        val raw = prefs.getString("settings", null) ?: return AppSettings()
        return try {
            AppSettings.fromJson(JSONObject(raw))
        } catch (_: Exception) {
            AppSettings()
        }
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit().putString("settings", settings.toJson().toString()).apply()
    }

    private fun createStarterTasks(): MutableList<ReminderTask> {
        val now = System.currentTimeMillis()
        return mutableListOf(
            ReminderTask(
                id = "qh_demo_call",
                title = "记得给重要的人回个电话",
                note = "点开卡片可以立即试听锁屏模拟来电与离线语音播报",
                dueAt = now + 25 * 60 * 1000L,
                level = "high"
            ),
            ReminderTask(
                id = "qh_demo_list",
                title = "明天出门前检查随身物品",
                note = "身份证\n充电宝\n雨伞",
                checklist = mutableListOf(
                    ChecklistItem("身份证"),
                    ChecklistItem("充电宝"),
                    ChecklistItem("雨伞")
                ),
                dueAt = now + 90 * 60 * 1000L,
                level = "medium"
            )
        )
    }
}
