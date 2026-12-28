package com.qinghuan.reminder.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlarmManager
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.transition.TransitionManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.qinghuan.reminder.alarm.AlarmScheduler
import com.qinghuan.reminder.data.ReminderStore
import com.qinghuan.reminder.model.AppSettings
import com.qinghuan.reminder.model.ReminderTask
import com.qinghuan.reminder.util.NaturalTimeParser
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var store: ReminderStore
    private var tasks: MutableList<ReminderTask> = mutableListOf()
    private var settings: AppSettings = AppSettings()

    private var showDone = false
    private var expandedTaskId: String? = null
    private var previewTts: TextToSpeech? = null
    private var previewTtsReady = false

    private lateinit var dateSubtitleTv: TextView
    private lateinit var upcomingCard: LinearLayout
    private lateinit var upcomingDot: View
    private lateinit var upcomingClock: TextView
    private lateinit var upcomingTitle: TextView
    private lateinit var pendingTab: TextView
    private lateinit var doneTab: TextView
    private lateinit var taskListContainer: LinearLayout
    private lateinit var emptyView: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateUpcomingCard()
            handler.postDelayed(this, 1000)
        }
    }

    private val notifyPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            Toast.makeText(this, "系统通知权限已开启", Toast.LENGTH_SHORT).show()
        }
    }

    private data class LifeScene(
        val label: String,
        val title: String,
        val note: String,
        val minutes: Int,
        val level: String,
        val repeat: String,
        val intervalDays: Int,
        val earlyWarn: Boolean
    )

    private val lifeScenes = listOf(
        LifeScene("敷面膜·15分", "敷完面膜去洗脸", "温水洗净\n拍水涂乳液", 15, "medium", "none", 3, false),
        LifeScene("关火/外卖·20分", "记得关火 / 拿外卖", "", 20, "high", "none", 3, false),
        LifeScene("抢票/尾款·预警", "准备抢票 / 付尾款", "提前打开页面\n确认地址和支付方式", 30, "high", "none", 3, true),
        LifeScene("吃药·每天", "按时吃药 / 保健品", "", 10, "medium", "daily", 3, false),
        LifeScene("换隐形·每14天", "换隐形眼镜 / 缴房租", "", 60, "medium", "every_n", 14, false),
        LifeScene("喝水·轻声", "记得喝杯温水", "", 30, "low", "none", 3, false)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlarmScheduler.ensureNotificationChannels(this)
        store = ReminderStore(this)
        settings = store.loadSettings()

        setContentView(buildRootView())
        requestNotificationPermissionIfNeeded()
        initPreviewTts()
    }

    private fun initPreviewTts() {
        previewTts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                previewTtsReady = true
                previewTts?.language = Locale.SIMPLIFIED_CHINESE
                try {
                    val best = previewTts?.voices
                        ?.filter { !it.isNetworkConnectionRequired && it.locale.language.equals("zh", ignoreCase = true) }
                        ?.maxByOrNull { v ->
                            var s = v.quality
                            if (v.locale.country.equals("CN", ignoreCase = true)) s += 200
                            if (v.quality >= Voice.QUALITY_HIGH) s += 120
                            s
                        }
                    if (best != null) previewTts?.voice = best
                } catch (_: Exception) {}
                previewTts?.setSpeechRate(0.94f)
                previewTts?.setPitch(1.0f)
            }
        }
    }

    override fun onDestroy() {
        try {
            previewTts?.stop()
            previewTts?.shutdown()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        tasks = store.loadTasks()
        settings = store.loadSettings()
        AlarmScheduler.rescheduleAll(this)
        renderTasks()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tickRunnable)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(fillHex: String, radiusDp: Int, strokeHex: String? = null, strokeDp: Int = 1): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(strokeDp), Color.parseColor(strokeHex))
        }
    }

    private fun levelColor(level: String): Int = when (level) {
        "high" -> Color.parseColor("#D46A6A")
        "medium" -> Color.parseColor("#D69352")
        else -> Color.parseColor("#7D8EA3")
    }

    private fun levelLabel(level: String): String = when (level) {
        "high" -> "模拟来电"
        "medium" -> "短信提醒"
        else -> "轻声提醒"
    }

    private fun repeatLabel(task: ReminderTask): String = when (task.repeat) {
        "daily" -> "每天"
        "weekdays" -> "工作日"
        "weekly" -> "每周"
        "monthly" -> "每月"
        "every_n" -> "每${task.intervalDays}天"
        else -> ""
    }

    /* ---------------- 极简奶白首页构建 ---------------- */
    private fun buildRootView(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#FAF8F5"))
        }

        val pageCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // 顶部栏
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(12))
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val brandTv = TextView(this).apply {
            text = "轻唤"
            textSize = 24f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
        }
        dateSubtitleTv = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#7A736D"))
            setPadding(0, dp(3), 0, 0)
        }
        titleCol.addView(brandTv)
        titleCol.addView(dateSubtitleTv)
        topBar.addView(titleCol)

        val settingsBtn = TextView(this).apply {
            text = "···"
            textSize = 16f
            setTextColor(Color.parseColor("#7A736D"))
            gravity = Gravity.CENTER
            background = roundedBg("#FFFFFF", 99, "#ECE7E0")
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(36))
            setOnClickListener { openSettingsSheet() }
        }
        topBar.addView(settingsBtn)
        pageCol.addView(topBar)

        // 主滚动内容
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(110))
        }

        // 1 小时内即将到来倒计时卡片
        upcomingCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", 20, "#DED7CE")
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        val upRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        upcomingDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(8) }
        }
        ObjectAnimator.ofFloat(upcomingDot, View.ALPHA, 1f, 0.3f, 1f).apply {
            duration = 1800L
            repeatCount = ValueAnimator.INFINITE
            start()
        }
        val upLabel = TextView(this).apply {
            text = "即将提醒"
            textSize = 12f
            setTextColor(Color.parseColor("#7A736D"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        upcomingClock = TextView(this).apply {
            text = "00:00"
            textSize = 18f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
        }
        upRow.addView(upcomingDot)
        upRow.addView(upLabel)
        upRow.addView(upcomingClock)
        upcomingTitle = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            setPadding(0, dp(6), 0, 0)
        }
        upcomingCard.addView(upRow)
        upcomingCard.addView(upcomingTitle)
        contentCol.addView(upcomingCard)

        // 待办 / 已完成切换
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(2), dp(4), dp(2), dp(14))
        }
        pendingTab = TextView(this).apply {
            textSize = 14.5f
            setPadding(0, dp(4), dp(20), dp(6))
            setOnClickListener {
                showDone = false
                expandedTaskId = null
                renderTasks()
            }
        }
        doneTab = TextView(this).apply {
            textSize = 14.5f
            setPadding(0, dp(4), dp(12), dp(6))
            setOnClickListener {
                showDone = true
                expandedTaskId = null
                renderTasks()
            }
        }
        tabRow.addView(pendingTab)
        tabRow.addView(doneTab)
        contentCol.addView(tabRow)

        taskListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        contentCol.addView(taskListContainer)

        emptyView = TextView(this).apply {
            text = "此刻没有待办\n点下方按钮，三步轻松记一件事"
            textSize = 14f
            setTextColor(Color.parseColor("#7A736D"))
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(64), dp(20), dp(64))
            visibility = View.GONE
        }
        contentCol.addView(emptyView)

        scroll.addView(contentCol)
        pageCol.addView(scroll)
        root.addView(pageCol)

        // 底部极简悬浮主按钮
        val addBtn = TextView(this).apply {
            text = "+  记一件事"
            textSize = 15f
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            background = roundedBg("#2F2A28", 99)
            elevation = dp(6).toFloat()
            setPadding(dp(28), dp(14), dp(28), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(24)
            }
            setOnClickListener { openWizardSheet(null) }
            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(120).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(1.6f)).start()
                }
                false
            }
        }
        root.addView(addBtn)

        return root
    }

    private fun updateUpcomingCard() {
        val now = System.currentTimeMillis()
        val next = tasks
            .filter { !it.done && !it.triggered && it.dueAt > now && it.dueAt - now <= 60 * 60 * 1000L }
            .minByOrNull { it.dueAt }

        if (next == null) {
            upcomingCard.visibility = View.GONE
            return
        }
        val totalSec = ((next.dueAt - now + 999) / 1000L).toInt().coerceAtLeast(0)
        upcomingDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(levelColor(next.level))
        }
        upcomingClock.text = String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
        upcomingTitle.text = next.title
        upcomingCard.visibility = View.VISIBLE
    }

    private fun updateDateSubtitle() {
        val base = SimpleDateFormat("M月d日 · EEEE", Locale.CHINA).format(Date())
        val todayCal = Calendar.getInstance()
        val doneToday = tasks.count { t ->
            val ts = t.completedAt ?: return@count false
            if (!t.done) return@count false
            val c = Calendar.getInstance().apply { timeInMillis = ts }
            c.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
                c.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR)
        }
        val pendingCount = tasks.count { !it.done }
        val tail = when {
            doneToday > 0 -> " · 今日已办妥 $doneToday 件"
            pendingCount == 0 -> " · 轻松无待办"
            else -> ""
        }
        dateSubtitleTv.text = "$base$tail"
    }

    private fun renderTasks() {
        updateDateSubtitle()
        val pendingCount = tasks.count { !it.done }
        val doneCount = tasks.count { it.done }

        pendingTab.text = "待办 $pendingCount"
        pendingTab.setTextColor(Color.parseColor(if (!showDone) "#2C2826" else "#ABA39C"))
        pendingTab.paint.isFakeBoldText = !showDone

        doneTab.text = "已完成 $doneCount"
        doneTab.setTextColor(Color.parseColor(if (showDone) "#2C2826" else "#ABA39C"))
        doneTab.paint.isFakeBoldText = showDone

        val list = tasks.filter { it.done == showDone }.sortedBy { it.dueAt }
        taskListContainer.removeAllViews()

        if (list.isEmpty()) {
            emptyView.text = if (!showDone) "此刻没有待办\n点下方按钮，三步轻松记一件事" else "还没有已完成的事项"
            emptyView.visibility = View.VISIBLE
            updateUpcomingCard()
            return
        }

        emptyView.visibility = View.GONE
        list.forEach { task ->
            taskListContainer.addView(buildTaskCard(task))
        }
        updateUpcomingCard()
    }

    private fun buildTaskCard(task: ReminderTask): View {
        val expanded = expandedTaskId == task.id
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", 20, if (expanded) "#DED7CE" else "#ECE7E0")
            setPadding(dp(16), dp(15), dp(16), dp(15))
            alpha = if (task.done) 0.58f else 1f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }

        // 勾选圆圈
        val checkBtn = TextView(this).apply {
            text = if (task.done) "✓" else ""
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (task.done) {
                    setColor(Color.parseColor("#2C2826"))
                } else {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), Color.parseColor("#CCC4BC"))
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                topMargin = dp(2)
                rightMargin = dp(12)
            }
            setOnClickListener { v ->
                val willDone = !task.done
                if (willDone) {
                    v.animate().scaleX(1.24f).scaleY(1.24f).setDuration(130).withEndAction {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(OvershootInterpolator()).start()
                    }.start()
                }
                task.done = willDone
                if (task.done) {
                    task.triggered = true
                    task.completedAt = System.currentTimeMillis()
                    AlarmScheduler.cancelTask(this@MainActivity, task.id)
                } else {
                    task.triggered = false
                    task.completedAt = null
                    AlarmScheduler.scheduleTask(this@MainActivity, task)
                }
                store.updateTask(task)
                handler.postDelayed({
                    TransitionManager.beginDelayedTransition(taskListContainer)
                    renderTasks()
                }, if (willDone) 180 else 0)
            }
        }
        topRow.addView(checkBtn)

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                TransitionManager.beginDelayedTransition(taskListContainer)
                expandedTaskId = if (expandedTaskId == task.id) null else task.id
                renderTasks()
            }
        }

        val titleLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = task.title
            textSize = 15.5f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            if (task.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(levelColor(task.level))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { leftMargin = dp(8) }
        }
        titleLine.addView(titleTv)
        titleLine.addView(dot)
        infoCol.addView(titleLine)

        if (task.checklist.isEmpty() && task.note.isNotBlank()) {
            val noteTv = TextView(this).apply {
                text = task.note
                textSize = 13f
                setTextColor(Color.parseColor("#7A736D"))
                setPadding(0, dp(4), 0, 0)
            }
            infoCol.addView(noteTv)
        }

        val (cdText, overdue) = NaturalTimeParser.formatCountdown(task.dueAt)
        val rep = repeatLabel(task)
        val checkSummary = if (task.checklist.isNotEmpty()) {
            " · 清单 ${task.checklist.count { it.checked }}/${task.checklist.size}"
        } else ""
        val subTv = TextView(this).apply {
            val parts = buildString {
                append(NaturalTimeParser.formatDisplayTime(task.dueAt))
                if (rep.isNotEmpty()) append(" · $rep")
                append(" · ")
                append(if (task.done) "已完成" else cdText)
                append(" · ${levelLabel(task.level)}")
                append(checkSummary)
            }
            text = parts
            textSize = 12f
            setTextColor(Color.parseColor(if (!task.done && overdue) "#D46A6A" else "#7A736D"))
            setPadding(0, dp(6), 0, 0)
        }
        infoCol.addView(subTv)
        topRow.addView(infoCol)
        card.addView(topRow)

        if (expanded) {
            // 展开小清单
            if (task.checklist.isNotEmpty()) {
                val listCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(34), dp(10), 0, dp(4))
                }
                task.checklist.forEachIndexed { idx, item ->
                    val cb = CheckBox(this).apply {
                        text = item.text
                        isChecked = item.checked
                        textSize = 13.5f
                        setTextColor(Color.parseColor("#2C2826"))
                        paintFlags = if (item.checked) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                        setOnCheckedChangeListener { _, checked ->
                            task.checklist[idx].checked = checked
                            store.updateTask(task)
                            renderTasks()
                        }
                    }
                    listCol.addView(cb)
                }
                card.addView(listCol)
            }

            // 展开极简操作行
            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(34), dp(10), 0, 0)
            }
            actionsRow.addView(smallPillButton("试提醒", "#F3F0EB", "#2C2826") {
                previewReminder(task.title, task.note, task.level, task.id)
            })
            if (task.done) {
                actionsRow.addView(smallPillButton("再来一次", "#F3F0EB", "#2C2826") {
                    openWizardSheet(task, reuseMode = true)
                })
            }
            actionsRow.addView(smallPillButton("编辑", "#F3F0EB", "#2C2826") {
                openWizardSheet(task, reuseMode = false)
            })
            actionsRow.addView(smallPillButton("删除", "#FBF0F0", "#D46A6A") {
                AlarmScheduler.cancelTask(this, task.id)
                store.deleteTask(task.id)
                tasks = store.loadTasks()
                expandedTaskId = null
                renderTasks()
            })
            card.addView(actionsRow)
        }

        return card
    }

    private fun smallPillButton(label: String, bgHex: String, textHex: String, onClick: () -> Unit): View {
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.parseColor(textHex))
            background = roundedBg(bgHex, 99)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    /* ---------------- 3 步引导式新建 / 编辑 BottomSheet（支持一步秒记与再来一次） ---------------- */
    private fun openWizardSheet(editTask: ReminderTask?, reuseMode: Boolean = false) {
        val dialog = BottomSheetDialog(this)
        var currentStep = if (reuseMode) 2 else 1
        var selectedDueAt = if (editTask != null && !reuseMode) editTask.dueAt else (System.currentTimeMillis() + 15 * 60 * 1000L)
        var userTouchedTime = editTask != null && !reuseMode
        var parsedDueAt: Long? = null
        var selectedLevel = editTask?.level ?: "high"
        var selectedRepeat = editTask?.repeat ?: "none"
        var selectedIntervalDays = editTask?.intervalDays ?: 3
        var earlyWarn = editTask?.earlyWarn ?: false

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", 24)
            setPadding(dp(22), dp(18), dp(22), dp(26))
        }

        // 顶部返回与进度文字
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }
        val backBtn = TextView(this).apply {
            text = "取消"
            textSize = 14f
            setTextColor(Color.parseColor("#2C2826"))
        }
        val stepIndicator = TextView(this).apply {
            text = "第 1 步 · 共 3 步"
            textSize = 12.5f
            setTextColor(Color.parseColor("#ABA39C"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "关闭"
            textSize = 14f
            setTextColor(Color.parseColor("#7A736D"))
            setOnClickListener { dialog.dismiss() }
        }
        topRow.addView(backBtn)
        topRow.addView(stepIndicator)
        topRow.addView(closeBtn)
        container.addView(topRow)

        /* ---- Step 1 ---- */
        val step1 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        step1.addView(TextView(this).apply {
            text = "想提醒自己做什么？"
            textSize = 20f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(14))
        })

        val titleInput = EditText(this).apply {
            hint = "可直接写时间，如：今晚8点敷面膜"
            setText(editTask?.title ?: "")
            textSize = 15.5f
            setTextColor(Color.parseColor("#2C2826"))
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
            setPadding(dp(14), dp(13), dp(14), dp(13))
        }
        step1.addView(titleInput)

        val smartHintTv = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Color.parseColor("#4EA87B"))
            setPadding(dp(4), dp(8), dp(4), 0)
            visibility = View.GONE
        }
        step1.addView(smartHintTv)

        val step1QuickSave = TextView(this).apply {
            text = "就按自动配好的，直接记下"
            textSize = 14f
            setTextColor(Color.parseColor("#2C2826"))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
            visibility = View.GONE
        }

        titleInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val parsed = NaturalTimeParser.parse(s?.toString() ?: "")
                if (parsed != null) {
                    parsedDueAt = parsed.dueAt
                    smartHintTv.text = "● 已自动识别时间：${parsed.label}"
                    smartHintTv.visibility = View.VISIBLE
                    step1QuickSave.text = "就按 ${parsed.label}，直接记下"
                    step1QuickSave.visibility = View.VISIBLE
                } else {
                    parsedDueAt = null
                    smartHintTv.visibility = View.GONE
                    if (!userTouchedTime) step1QuickSave.visibility = View.GONE
                }
            }
        })

        step1.addView(TextView(this).apply {
            text = "常用生活场景（点一下自动配好时间与提醒）"
            textSize = 12f
            setTextColor(Color.parseColor("#ABA39C"))
            setPadding(0, dp(14), 0, dp(8))
        })

        val noteInput = EditText(this).apply {
            hint = "每换一行自动变成可勾选的小清单，例如：\n身份证\n充电宝\n雨伞"
            setText(editTask?.note ?: "")
            minLines = 3
            gravity = Gravity.TOP
            textSize = 14f
            setTextColor(Color.parseColor("#2C2826"))
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = if (!editTask?.note.isNullOrBlank()) View.VISIBLE else View.GONE
        }

        // 生活场景两行展示
        val sceneGrid1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val sceneGrid2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val timeDisplayTv = TextView(this)
        val earlySwitch = SwitchCompat(this)

        lifeScenes.forEachIndexed { idx, scene ->
            val chip = TextView(this).apply {
                text = scene.label
                textSize = 12f
                setTextColor(Color.parseColor("#7A736D"))
                background = roundedBg("#F3F0EB", 99)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
                setOnClickListener {
                    titleInput.setText(scene.title)
                    noteInput.setText(scene.note)
                    noteInput.visibility = if (scene.note.isNotEmpty()) View.VISIBLE else View.GONE
                    selectedDueAt = System.currentTimeMillis() + scene.minutes * 60 * 1000L
                    userTouchedTime = true
                    selectedLevel = scene.level
                    selectedRepeat = scene.repeat
                    selectedIntervalDays = scene.intervalDays
                    earlyWarn = scene.earlyWarn
                    earlySwitch.isChecked = earlyWarn
                    timeDisplayTv.text = "当前时间：${NaturalTimeParser.formatDisplayTime(selectedDueAt)}"
                    smartHintTv.text = "● 已配好：${scene.minutes}分钟后 · ${levelLabel(scene.level)}"
                    smartHintTv.visibility = View.VISIBLE
                    step1QuickSave.text = "就按 ${scene.minutes}分钟后（${levelLabel(scene.level)}），直接记下"
                    step1QuickSave.visibility = View.VISIBLE
                }
            }
            if (idx < 3) sceneGrid1.addView(chip) else sceneGrid2.addView(chip)
        }
        step1.addView(sceneGrid1)
        step1.addView(sceneGrid2)

        val toggleNoteBtn = TextView(this).apply {
            text = if (noteInput.visibility == View.VISIBLE) "收起备注 / 清单" else "+ 加备注或出门小清单（可选）"
            textSize = 13f
            setTextColor(Color.parseColor("#7A736D"))
            setPadding(0, dp(14), 0, dp(8))
            setOnClickListener {
                noteInput.visibility = if (noteInput.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                text = if (noteInput.visibility == View.VISIBLE) "收起备注 / 清单" else "+ 加备注或出门小清单（可选）"
            }
        }
        step1.addView(toggleNoteBtn)
        step1.addView(noteInput)

        val step1Next = primaryButton("下一步，选时间") {}
        step1.addView(step1Next)
        step1.addView(step1QuickSave)

        /* ---- Step 2 ---- */
        val step2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        step2.addView(TextView(this).apply {
            text = "什么时候提醒你？"
            textSize = 20f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(12))
        })

        timeDisplayTv.apply {
            text = "当前时间：${NaturalTimeParser.formatDisplayTime(selectedDueAt)}"
            textSize = 14.5f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener {
                pickDateTime(selectedDueAt) { newTs ->
                    selectedDueAt = newTs
                    userTouchedTime = true
                    timeDisplayTv.text = "当前时间：${NaturalTimeParser.formatDisplayTime(selectedDueAt)}"
                }
            }
        }
        step2.addView(timeDisplayTv)

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(12))
        }
        listOf(1 to "1分测试", 15 to "15分后", 30 to "30分后", 60 to "1小时后").forEach { (mins, lbl) ->
            presetRow.addView(smallPillButton(lbl, "#F3F0EB", "#2C2826") {
                selectedDueAt = System.currentTimeMillis() + mins * 60 * 1000L
                userTouchedTime = true
                timeDisplayTv.text = "当前时间：${NaturalTimeParser.formatDisplayTime(selectedDueAt)}"
            })
        }
        step2.addView(presetRow)

        val repeatOptions = listOf(
            "none" to "仅这一次",
            "daily" to "每天重复",
            "weekdays" to "仅工作日",
            "weekly" to "每周重复",
            "monthly" to "每月同日",
            "every_n" to "每隔几天"
        )
        val repeatSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, repeatOptions.map { it.second })
            setSelection(repeatOptions.indexOfFirst { it.first == selectedRepeat }.coerceAtLeast(0))
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
        }
        val intervalInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(selectedIntervalDays.toString())
            hint = "间隔天数（如 3 或 14）"
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = if (selectedRepeat == "every_n") View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        repeatSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedRepeat = repeatOptions[position].first
                intervalInput.visibility = if (selectedRepeat == "every_n") View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        step2.addView(repeatSpinner)
        step2.addView(intervalInput)

        val earlyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        earlyRow.addView(TextView(this).apply {
            text = "提前 5 分钟先轻声提醒一次"
            textSize = 13.5f
            setTextColor(Color.parseColor("#2C2826"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        earlySwitch.isChecked = earlyWarn
        earlySwitch.setOnCheckedChangeListener { _, checked -> earlyWarn = checked }
        earlyRow.addView(earlySwitch)
        step2.addView(earlyRow)

        val step2Next = primaryButton("下一步，选提醒方式") {}
        step2.addView(step2Next)

        /* ---- Step 3 ---- */
        val step3 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        step3.addView(TextView(this).apply {
            text = "这件事有多重要？"
            textSize = 20f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(14))
        })

        val levelCardViews = mutableMapOf<String, LinearLayout>()
        fun refreshLevelSelection() {
            levelCardViews.forEach { (lv, cardView) ->
                cardView.background = if (lv == selectedLevel) {
                    roundedBg("#FFFFFF", 16, "#2C2826", 2)
                } else {
                    roundedBg("#FAF8F5", 16, "#ECE7E0", 1)
                }
            }
        }

        val levels = listOf(
            Triple("high", "一定要叫醒我", "锁屏自动亮屏全屏来电 · 循环响铃与语音"),
            Triple("medium", "重点提醒我", "顶部高优短信横幅 · 提示音与三连震动"),
            Triple("low", "轻声提一下", "安静通知栏提示 · 夜间自动静音")
        )
        levels.forEach { (lv, name, desc) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                setOnClickListener {
                    selectedLevel = lv
                    refreshLevelSelection()
                }
            }
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(levelColor(lv))
                }
                layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(12) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = name
                textSize = 15f
                setTextColor(Color.parseColor("#2C2826"))
                paint.isFakeBoldText = true
            })
            col.addView(TextView(this).apply {
                text = desc
                textSize = 12f
                setTextColor(Color.parseColor("#7A736D"))
                setPadding(0, dp(2), 0, 0)
            })
            val testBtn = smallPillButton("试听", "#FFFFFF", "#7A736D") {
                selectedLevel = lv
                refreshLevelSelection()
                val t = titleInput.text.toString().trim().ifEmpty { "试听提醒效果" }
                previewReminder(t, noteInput.text.toString().trim(), lv, null)
            }
            card.addView(dot)
            card.addView(col)
            card.addView(testBtn)
            levelCardViews[lv] = card
            step3.addView(card)
        }
        refreshLevelSelection()

        fun performSaveTask() {
            val title = titleInput.text.toString().trim()
            if (title.isEmpty()) {
                Toast.makeText(this, "请先写下想做的事", Toast.LENGTH_SHORT).show()
                return
            }
            if (parsedDueAt != null && !userTouchedTime) {
                selectedDueAt = parsedDueAt!!
            }
            val note = noteInput.text.toString().trim()
            val days = intervalInput.text.toString().toIntOrNull()?.coerceAtLeast(2) ?: selectedIntervalDays
            val savedTask = if (editTask != null && !reuseMode) {
                editTask.apply {
                    this.title = title
                    this.note = note
                    this.checklist = ReminderTask.buildChecklistFromNote(note, this.checklist)
                    this.dueAt = selectedDueAt
                    this.level = selectedLevel
                    this.repeat = selectedRepeat
                    this.intervalDays = days
                    this.earlyWarn = earlyWarn
                    this.earlyTriggered = false
                    this.done = false
                    this.triggered = false
                    this.completedAt = null
                }
            } else {
                ReminderTask(
                    id = "qh_${System.currentTimeMillis()}",
                    title = title,
                    note = note,
                    checklist = ReminderTask.buildChecklistFromNote(note),
                    dueAt = selectedDueAt,
                    level = selectedLevel,
                    repeat = selectedRepeat,
                    intervalDays = days,
                    earlyWarn = earlyWarn
                )
            }
            store.updateTask(savedTask)
            AlarmScheduler.scheduleTask(this, savedTask)
            tasks = store.loadTasks()
            showDone = false
            renderTasks()
            dialog.dismiss()
            Toast.makeText(this, "已设定：${NaturalTimeParser.formatDisplayTime(savedTask.dueAt)}", Toast.LENGTH_SHORT).show()
        }

        val saveBtn = primaryButton("完成设定") { performSaveTask() }
        step1QuickSave.setOnClickListener { performSaveTask() }
        step3.addView(saveBtn)

        fun switchStep(step: Int) {
            currentStep = step
            step1.visibility = if (step == 1) View.VISIBLE else View.GONE
            step2.visibility = if (step == 2) View.VISIBLE else View.GONE
            step3.visibility = if (step == 3) View.VISIBLE else View.GONE
            stepIndicator.text = "第 $step 步 · 共 3 步"
            backBtn.text = if (step == 1) "取消" else "上一步"
            if (step == 2) {
                if (parsedDueAt != null && !userTouchedTime) {
                    selectedDueAt = parsedDueAt!!
                }
                timeDisplayTv.text = "当前时间：${NaturalTimeParser.formatDisplayTime(selectedDueAt)}"
                repeatSpinner.setSelection(repeatOptions.indexOfFirst { it.first == selectedRepeat }.coerceAtLeast(0))
            }
            if (step == 3) refreshLevelSelection()
        }

        backBtn.setOnClickListener {
            if (currentStep <= 1) dialog.dismiss() else switchStep(currentStep - 1)
        }
        step1Next.setOnClickListener {
            if (titleInput.text.toString().trim().isEmpty()) {
                Toast.makeText(this, "先写下想提醒自己的事吧", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            switchStep(2)
        }
        step2Next.setOnClickListener { switchStep(3) }

        container.addView(step1)
        container.addView(step2)
        container.addView(step3)
        if (reuseMode) switchStep(2)

        dialog.setContentView(ScrollView(this).apply { addView(container) })
        dialog.show()
    }

    private fun primaryButton(textLabel: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = textLabel
            textSize = 15f
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            background = roundedBg("#2F2A28", 99)
            setPadding(0, dp(14), 0, dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18) }
            setOnClickListener { onClick() }
        }
    }

    private fun pickDateTime(initialTs: Long, onPicked: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = initialTs }
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                val result = Calendar.getInstance().apply {
                    set(y, m, d, h, min, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                onPicked(result.timeInMillis)
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun previewReminder(title: String, note: String, level: String, taskId: String?) {
        if (level == "high") {
            val intent = Intent(this, IncomingCallActivity::class.java).apply {
                putExtra("extra_is_preview", true)
                putExtra("extra_preview_title", title)
                putExtra("extra_preview_note", note)
                if (taskId != null) putExtra(AlarmScheduler.EXTRA_TASK_ID, taskId)
            }
            startActivity(intent)
        } else {
            showNativeBannerDialog(title, note, level, taskId)
        }
    }

    private fun triggerShortSoundAndVibration(isMedium: Boolean, speechTitle: String) {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            RingtoneManager.getRingtone(this, uri)?.play()
        } catch (_: Exception) {}

        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = if (isMedium) longArrayOf(0, 180, 100, 180, 100, 220) else longArrayOf(0, 100)
            vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {}

        if (isMedium && settings.voiceEnabled && previewTtsReady) {
            val friendly = speechTitle.replace(Regex("[/|·•]+"), "，或者").trim()
            handler.postDelayed({
                previewTts?.speak("嗨，时间到啦，记得${friendly}哦。", TextToSpeech.QUEUE_FLUSH, null, "qh_sms_tts")
            }, 650)
        }
    }

    private fun showNativeBannerDialog(title: String, note: String, level: String, taskId: String?) {
        val isMedium = level == "medium"
        triggerShortSoundAndVibration(isMedium, title)

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", 22, "#DED7CE")
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(levelColor(level))
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(8) }
        }
        val tag = TextView(this).apply {
            text = if (isMedium) "轻唤 · 重点提醒" else "轻唤 · 轻声提醒"
            textSize = 12f
            setTextColor(Color.parseColor("#7A736D"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val muteBtn = TextView(this).apply {
            text = "静音"
            textSize = 12f
            setTextColor(Color.parseColor("#7A736D"))
            background = roundedBg("#F3F0EB", 99)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                try { previewTts?.stop() } catch (_: Exception) {}
                text = "已静音"
            }
        }
        head.addView(dot)
        head.addView(tag)
        head.addView(muteBtn)
        card.addView(head)

        card.addView(TextView(this).apply {
            text = title
            textSize = 16.5f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
        })

        val existingTask = if (taskId != null) store.findTask(taskId) else null
        val checklist = existingTask?.checklist ?: ReminderTask.buildChecklistFromNote(note)
        if (checklist.isNotEmpty()) {
            val listCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(6))
            }
            checklist.forEachIndexed { idx, item ->
                listCol.addView(CheckBox(this).apply {
                    text = item.text
                    isChecked = item.checked
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#2C2826"))
                    setOnCheckedChangeListener { _, checked ->
                        checklist[idx].checked = checked
                        if (existingTask != null) {
                            store.updateTask(existingTask)
                            tasks = store.loadTasks()
                            renderTasks()
                        }
                    }
                })
            }
            card.addView(listCol)
        } else if (note.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = note
                textSize = 13.5f
                setTextColor(Color.parseColor("#7A736D"))
                setPadding(0, dp(4), 0, dp(8))
            })
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        if (isMedium) {
            listOf(5 to "5分钟后", 15 to "15分钟后").forEach { (mins, lbl) ->
                actions.addView(TextView(this).apply {
                    text = lbl
                    textSize = 13f
                    setTextColor(Color.parseColor("#2C2826"))
                    gravity = Gravity.CENTER
                    background = roundedBg("#F3F0EB", 12)
                    setPadding(0, dp(10), 0, dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        rightMargin = dp(8)
                    }
                    setOnClickListener {
                        try { previewTts?.stop() } catch (_: Exception) {}
                        if (existingTask != null) {
                            existingTask.dueAt = System.currentTimeMillis() + mins * 60 * 1000L
                            existingTask.triggered = false
                            existingTask.done = false
                            store.updateTask(existingTask)
                            AlarmScheduler.scheduleTask(this@MainActivity, existingTask)
                            tasks = store.loadTasks()
                            renderTasks()
                        }
                        dialog.dismiss()
                    }
                })
            }
        }
        actions.addView(TextView(this).apply {
            text = "好的"
            textSize = 13f
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            background = roundedBg("#2F2A28", 12)
            setPadding(0, dp(10), 0, dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f)
            setOnClickListener {
                try { previewTts?.stop() } catch (_: Exception) {}
                dialog.dismiss()
            }
        })
        card.addView(actions)

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.TOP)
            val params = attributes
            params.width = WindowManager.LayoutParams.MATCH_PARENT
            params.y = dp(18)
            attributes = params
            decorView.setPadding(dp(16), 0, dp(16), 0)
        }
        dialog.show()
    }

    /* ---------------- 极简设置抽屉 ---------------- */
    private fun openSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#FFFFFF", 24)
            setPadding(dp(22), dp(18), dp(22), dp(28))
        }

        col.addView(TextView(this).apply {
            text = "偏好与安卓锁屏权限"
            textSize = 17f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(16))
        })

        // 自定义来电称呼
        col.addView(TextView(this).apply {
            text = "自定义来电称呼"
            textSize = 12.5f
            setTextColor(Color.parseColor("#7A736D"))
            setPadding(0, 0, 0, dp(6))
        })
        val callerInput = EditText(this).apply {
            setText(settings.callerName)
            background = roundedBg("#FAF8F5", 12, "#ECE7E0")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 14.5f
        }
        col.addView(callerInput)

        // 离线语音播报
        val voiceSwitch = SwitchCompat(this).apply { isChecked = settings.voiceEnabled }
        col.addView(settingSwitchRow("离线中文语音轻声播报", "来电响铃时念出事项，化妆/手湿不用看屏", voiceSwitch))

        // 夜间免打扰（可点击自定义起止时间）
        val quietSwitch = SwitchCompat(this).apply { isChecked = settings.quietEnabled }
        val quietRow = settingSwitchRow(
            "夜间免打扰（${settings.quietStart} - ${settings.quietEnd}）",
            "普通与重点提醒静音，仅「一定要叫醒我」会响",
            quietSwitch
        )
        col.addView(quietRow)

        val quietTimeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = if (settings.quietEnabled) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        val startBtn = smallPillButton("开始 ${settings.quietStart}", "#F3F0EB", "#2C2826") {}
        val endBtn = smallPillButton("结束 ${settings.quietEnd}", "#F3F0EB", "#2C2826") {}
        fun pickHHMM(current: String, onPicked: (String) -> Unit) {
            val parts = current.split(":")
            val h = parts.getOrNull(0)?.toIntOrNull() ?: 23
            val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
            TimePickerDialog(this, { _, ph, pm ->
                onPicked(String.format(Locale.US, "%02d:%02d", ph, pm))
            }, h, m, true).show()
        }
        startBtn.setOnClickListener {
            pickHHMM(settings.quietStart) { v ->
                settings.quietStart = v
                (startBtn as TextView).text = "开始 $v"
            }
        }
        endBtn.setOnClickListener {
            pickHHMM(settings.quietEnd) { v ->
                settings.quietEnd = v
                (endBtn as TextView).text = "结束 $v"
            }
        }
        quietSwitch.setOnCheckedChangeListener { _, checked ->
            quietTimeBar.visibility = if (checked) View.VISIBLE else View.GONE
        }
        quietTimeBar.addView(startBtn)
        quietTimeBar.addView(endBtn)
        col.addView(quietTimeBar)

        // 精准闹钟权限引导（Android 12+）
        val exactBtn = primaryButton("检查安卓精准闹钟权限（锁屏必响）") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                if (!am.canScheduleExactAlarms()) {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                } else {
                    Toast.makeText(this, "精准闹钟权限已就绪，锁屏也能准时唤醒", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "当前系统默认支持精准闹钟", Toast.LENGTH_SHORT).show()
            }
        }
        col.addView(exactBtn)

        val doneBtn = primaryButton("保存设置") {
            settings.callerName = callerInput.text.toString().trim().ifEmpty { "轻唤 · 重要来电" }
            settings.voiceEnabled = voiceSwitch.isChecked
            settings.quietEnabled = quietSwitch.isChecked
            store.saveSettings(settings)
            dialog.dismiss()
            Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
        }
        col.addView(doneBtn)

        dialog.setContentView(ScrollView(this).apply { addView(col) })
        dialog.show()
    }

    private fun settingSwitchRow(title: String, sub: String, sw: SwitchCompat): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg("#FAF8F5", 14, "#ECE7E0")
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.parseColor("#2C2826"))
            paint.isFakeBoldText = true
        })
        textCol.addView(TextView(this).apply {
            text = sub
            textSize = 12f
            setTextColor(Color.parseColor("#7A736D"))
            setPadding(0, dp(2), dp(8), 0)
        })
        row.addView(textCol)
        row.addView(sw)
        return row
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifyPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
