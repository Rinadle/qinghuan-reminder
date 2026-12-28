package com.qinghuan.reminder.ui

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.qinghuan.reminder.alarm.AlarmScheduler
import com.qinghuan.reminder.data.ReminderStore
import com.qinghuan.reminder.model.ReminderTask
import com.qinghuan.reminder.util.NaturalTimeParser
import java.util.Locale

class IncomingCallActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var store: ReminderStore
    private var task: ReminderTask? = null
    private var isPreview: Boolean = false

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isSpeaking = false
    private var isMuted = false
    private val runningAnimators = mutableListOf<AnimatorSet>()

    private val handler = Handler(Looper.getMainLooper())
    private var ringSeconds = 0
    private lateinit var timerView: TextView

    private val timerRunnable = object : Runnable {
        override fun run() {
            ringSeconds += 1
            val mm = String.format(Locale.US, "%02d", ringSeconds / 60)
            val ss = String.format(Locale.US, "%02d", ringSeconds % 60)
            timerView.text = if (isMuted) "已静音 · 保留清单查看" else "正在响铃 $mm:$ss"
            if (!isMuted && !isSpeaking && ringtone?.isPlaying == false) {
                try { ringtone?.play() } catch (_: Exception) {}
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableShowOnLockScreen()

        store = ReminderStore(this)
        val settings = store.loadSettings()
        val taskId = intent.getStringExtra(AlarmScheduler.EXTRA_TASK_ID)
        isPreview = intent.getBooleanExtra("extra_is_preview", false)

        task = if (taskId != null) store.findTask(taskId) else null
        val displayTitle = intent.getStringExtra("extra_preview_title") ?: task?.title ?: "重要事项提醒"
        val displayNote = intent.getStringExtra("extra_preview_note") ?: task?.note ?: ""

        setContentView(buildCallView(settings.callerName, displayTitle, displayNote))

        startRingAndVibration()
        if (settings.voiceEnabled) {
            tts = TextToSpeech(this, this)
        }
        handler.postDelayed(timerRunnable, 1000)
    }

    private fun enableShowOnLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            km.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildCallView(callerLabel: String, title: String, note: String): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1F1C1E"))
            setPadding(dp(28), dp(68), dp(28), dp(52))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val topScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val topCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // 顶部柔和声波呼吸环
        val rippleWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply { bottomMargin = dp(14) }
        }
        val ring1 = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), Color.parseColor("#88E4A1A1"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)
        }
        val ring2 = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), Color.parseColor("#66E4A1A1"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER)
        }
        val coreDot = TextView(this).apply {
            text = "♪"
            textSize = 18f
            setTextColor(Color.parseColor("#E6FFFFFF"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1CFFFFFF"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER)
        }
        rippleWrap.addView(ring1)
        rippleWrap.addView(ring2)
        rippleWrap.addView(coreDot)
        startRipplePulse(ring1, 0L)
        startRipplePulse(ring2, 950L)
        topCol.addView(rippleWrap)

        val callerTv = TextView(this).apply {
            text = callerLabel
            textSize = 13.5f
            setTextColor(Color.parseColor("#99FFFFFF"))
            gravity = Gravity.CENTER
        }
        topCol.addView(callerTv)

        val titleTv = TextView(this).apply {
            text = title
            textSize = 29f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(10))
        }
        topCol.addView(titleTv)

        val currentTask = task
        val hasChecklist = currentTask != null && currentTask.checklist.isNotEmpty()

        if (!hasChecklist && note.isNotBlank()) {
            val noteTv = TextView(this).apply {
                text = note
                textSize = 15f
                setTextColor(Color.parseColor("#B3FFFFFF"))
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(12))
            }
            topCol.addView(noteTv)
        }

        if (hasChecklist && currentTask != null) {
            val listBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#18FFFFFF"))
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(16), dp(12), dp(16), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(14)
                }
            }

            currentTask.checklist.forEachIndexed { idx, item ->
                val cb = CheckBox(this).apply {
                    text = item.text
                    isChecked = item.checked
                    setTextColor(Color.WHITE)
                    textSize = 14.5f
                    paintFlags = if (item.checked) paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                    setOnCheckedChangeListener { buttonView, isChecked ->
                        currentTask.checklist[idx].checked = isChecked
                        buttonView.paintFlags = if (isChecked) {
                            buttonView.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                        } else {
                            buttonView.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                        }
                        if (!isPreview) store.updateTask(currentTask)
                    }
                }
                listBox.addView(cb)
            }
            topCol.addView(listBox)
        }

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        timerView = TextView(this).apply {
            text = "正在响铃 00:00"
            textSize = 14f
            setTextColor(Color.parseColor("#E4A1A1"))
            gravity = Gravity.CENTER
        }
        val muteBtn = TextView(this).apply {
            text = "先静音"
            textSize = 12f
            setTextColor(Color.parseColor("#DDFFFFFF"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#24FFFFFF"))
                cornerRadius = dp(99).toFloat()
            }
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(10) }
            setOnClickListener {
                muteAlertsOnly()
                text = "已静音"
                setTextColor(Color.parseColor("#B5EBD0"))
                timerView.text = "已静音 · 保留清单查看"
            }
        }
        statusRow.addView(timerView)
        statusRow.addView(muteBtn)
        topCol.addView(statusRow)
        topScroll.addView(topCol)
        root.addView(topScroll)

        // 多档延迟选项栏（点击稍后展开）
        val snoozeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(10), 0, dp(6))
        }
        listOf(5 to "5 分钟后", 15 to "15 分钟后", 30 to "30 分钟后").forEach { (mins, lbl) ->
            val chip = TextView(this).apply {
                text = lbl
                textSize = 12.5f
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#29FFFFFF"))
                    cornerRadius = dp(99).toFloat()
                }
                setPadding(dp(13), dp(7), dp(13), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(4); rightMargin = dp(4) }
                setOnClickListener { snoozeTask(mins) }
            }
            snoozeBar.addView(chip)
        }
        root.addView(snoozeBar)

        // 底部双按钮：稍后再打（展开多档） / 接听完成
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16)
            }
        }

        val snoozeBtn = createCircleActionButton("稍后", "推迟再打", Color.parseColor("#2BFFFFFF")) {
            TransitionManager.beginDelayedTransition(root)
            snoozeBar.visibility = if (snoozeBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), 1)
        }
        val answerBtn = createCircleActionButton("接听", "我知道了", Color.parseColor("#4EA87B")) {
            completeTask()
        }
        startGentleButtonPulse(answerBtn)

        actionRow.addView(snoozeBtn)
        actionRow.addView(spacer)
        actionRow.addView(answerBtn)
        root.addView(actionRow)

        return root
    }

    private fun createCircleActionButton(
        circleText: String,
        subLabel: String,
        bgColor: Int,
        onClick: () -> Unit
    ): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val circle = TextView(this).apply {
            text = circleText
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bgColor)
            }
            layoutParams = LinearLayout.LayoutParams(dp(74), dp(74))
        }
        val label = TextView(this).apply {
            text = subLabel
            textSize = 13f
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setPadding(0, dp(10), 0, 0)
        }
        col.addView(circle)
        col.addView(label)
        return col
    }

    private fun startRingAndVibration() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    isLooping = true
                }
                play()
            }
        } catch (_: Exception) {}

        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = longArrayOf(0, 420, 220, 420, 520)
            vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } catch (_: Exception) {}
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.language = Locale.SIMPLIFIED_CHINESE
            // 优先挑选高品质自然中文女声
            try {
                val bestVoice = tts?.voices
                    ?.filter { v ->
                        !v.isNetworkConnectionRequired &&
                            v.locale.language.equals("zh", ignoreCase = true)
                    }
                    ?.maxByOrNull { v ->
                        var score = v.quality
                        val n = v.name.lowercase(Locale.US)
                        if (v.locale.country.equals("CN", ignoreCase = true)) score += 200
                        if (n.contains("female") || n.contains("xiaoxiao") || n.contains("ting") || n.contains("neural")) score += 150
                        if (v.quality >= Voice.QUALITY_HIGH) score += 120
                        score
                    }
                if (bestVoice != null) tts?.voice = bestVoice
            } catch (_: Exception) {}

            tts?.setSpeechRate(0.94f)
            tts?.setPitch(1.0f)

            val rawTitle = intent.getStringExtra("extra_preview_title") ?: task?.title ?: return
            val friendlyTitle = rawTitle.replace(Regex("[/|·•]+"), "，或者").trim()

            // 播报语音期间暂停铃声，播完恢复循环响铃，避免人声与铃声打架
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeaking = true
                    runOnUiThread {
                        try { ringtone?.stop() } catch (_: Exception) {}
                    }
                }

                override fun onDone(utteranceId: String?) {
                    resumeRingAfterSpeech()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    resumeRingAfterSpeech()
                }
            })

            handler.postDelayed({
                if (ttsReady && !isFinishing) {
                    isSpeaking = true
                    try { ringtone?.stop() } catch (_: Exception) {}
                    tts?.speak("嗨，时间到啦，记得${friendlyTitle}哦。", TextToSpeech.QUEUE_FLUSH, null, "qh_call_tts")
                    handler.postDelayed({ if (isSpeaking) resumeRingAfterSpeech() }, 5500)
                }
            }, 900)
        }
    }

    private fun resumeRingAfterSpeech() {
        isSpeaking = false
        runOnUiThread {
            if (!isFinishing && !isMuted) {
                try { ringtone?.play() } catch (_: Exception) {}
            }
        }
    }

    private fun startRipplePulse(target: View, delayMs: Long) {
        val sx = ObjectAnimator.ofFloat(target, View.SCALE_X, 1f, 1.85f).apply {
            duration = 1900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val sy = ObjectAnimator.ofFloat(target, View.SCALE_Y, 1f, 1.85f).apply {
            duration = 1900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val al = ObjectAnimator.ofFloat(target, View.ALPHA, 0.72f, 0f).apply {
            duration = 1900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val set = AnimatorSet().apply {
            playTogether(sx, sy, al)
            startDelay = delayMs
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
        runningAnimators.add(set)
    }

    private fun startGentleButtonPulse(target: View) {
        val sx = ObjectAnimator.ofFloat(target, View.SCALE_X, 1f, 1.05f, 1f).apply {
            duration = 1700L
            repeatCount = ValueAnimator.INFINITE
        }
        val sy = ObjectAnimator.ofFloat(target, View.SCALE_Y, 1f, 1.05f, 1f).apply {
            duration = 1700L
            repeatCount = ValueAnimator.INFINITE
        }
        val set = AnimatorSet().apply {
            playTogether(sx, sy)
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
        runningAnimators.add(set)
    }

    private fun stopCallAnimations() {
        runningAnimators.forEach { anim ->
            try { anim.cancel() } catch (_: Exception) {}
        }
        runningAnimators.clear()
    }

    private fun muteAlertsOnly() {
        isMuted = true
        isSpeaking = false
        stopCallAnimations()
        try { ringtone?.stop() } catch (_: Exception) {}
        try { vibrator?.cancel() } catch (_: Exception) {}
        try { tts?.stop() } catch (_: Exception) {}
    }

    private fun stopAlerts() {
        handler.removeCallbacks(timerRunnable)
        stopCallAnimations()
        try { ringtone?.stop() } catch (_: Exception) {}
        try { vibrator?.cancel() } catch (_: Exception) {}
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}

        task?.let {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(it.id.hashCode() and 0x0FFFFFFF)
        }
    }

    private fun completeTask() {
        stopAlerts()
        val current = task
        if (current != null && !isPreview) {
            val next = NaturalTimeParser.computeNextRepeat(current)
            if (next != null) {
                current.dueAt = next
                current.triggered = false
                current.earlyTriggered = false
                current.done = false
                current.completedAt = System.currentTimeMillis()
                current.checklist.forEach { it.checked = false }
                store.updateTask(current)
                AlarmScheduler.scheduleTask(this, current)
            } else {
                current.done = true
                current.triggered = true
                current.completedAt = System.currentTimeMillis()
                store.updateTask(current)
                AlarmScheduler.cancelTask(this, current.id)
            }
        }
        finish()
    }

    private fun snoozeTask(minutes: Int) {
        stopAlerts()
        val current = task
        if (current != null && !isPreview) {
            current.dueAt = System.currentTimeMillis() + minutes * 60 * 1000L
            current.triggered = false
            current.done = false
            store.updateTask(current)
            AlarmScheduler.scheduleTask(this, current)
        }
        finish()
    }

    override fun onDestroy() {
        stopAlerts()
        super.onDestroy()
    }
}
