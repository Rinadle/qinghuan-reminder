(() => {
  'use strict';

  const STORAGE_KEYS = {
    TASKS: 'qinghuan_tasks_v1',
    LEGACY_TASKS: 'urgent_reminder_tasks_v1',
    SETTINGS: 'qinghuan_settings_v1'
  };

  const DEFAULT_SETTINGS = {
    ringtone: 'marimba',
    callerName: '轻唤 · 重要来电',
    voiceEnabled: true,
    voiceURI: 'auto',
    quietEnabled: false,
    quietStart: '23:00',
    quietEnd: '07:30',
    shortcutName: '轻唤闹钟',
    keepAwake: false
  };

  const LEVEL_TEXT = {
    high: '模拟来电',
    medium: '短信提醒',
    low: '轻声提醒'
  };

  // 生活小场景预设（点一下自动带好时间、周期与最合适的提醒等级）
  const LIFE_SCENES = {
    mask: {
      title: '敷完面膜去洗脸',
      note: '温水洗净\n拍水涂乳液',
      minutes: 15,
      level: 'medium',
      repeat: 'none',
      intervalDays: 3,
      earlyWarn: false
    },
    stove: {
      title: '记得关火 / 拿外卖',
      note: '',
      minutes: 20,
      level: 'high',
      repeat: 'none',
      intervalDays: 3,
      earlyWarn: false
    },
    ticket: {
      title: '准备抢票 / 付尾款',
      note: '提前打开页面\n确认收货地址和支付方式',
      minutes: 30,
      level: 'high',
      repeat: 'none',
      intervalDays: 3,
      earlyWarn: true
    },
    medicine: {
      title: '按时吃药 / 保健品',
      note: '',
      minutes: 10,
      level: 'medium',
      repeat: 'daily',
      intervalDays: 3,
      earlyWarn: false
    },
    lens: {
      title: '换隐形眼镜 / 缴房租',
      note: '',
      minutes: 60,
      level: 'medium',
      repeat: 'every_n',
      intervalDays: 14,
      earlyWarn: false
    },
    water: {
      title: '记得喝杯温水',
      note: '',
      minutes: 30,
      level: 'low',
      repeat: 'none',
      intervalDays: 3,
      earlyWarn: false
    }
  };

  const ua = navigator.userAgent || '';
  const IS_IOS = /iP(hone|ad|od)/i.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  const IS_ANDROID = /Android/i.test(ua);

  const state = {
    tasks: [],
    settings: { ...DEFAULT_SETTINGS },
    filterStatus: 'pending',
    expandedTaskId: null,
    activeAlertTask: null,
    audioUnlocked: false,
    wakeLock: null,
    deferredInstallPrompt: null,
    wizard: {
      step: 1,
      editId: '',
      selectedLevel: 'high',
      lastSavedTask: null,
      parsedDueAt: null,
      userTouchedTime: false
    }
  };

  /* ---------------- 音频与离线自然语音播报引擎 ---------------- */
  class SoundEngine {
    constructor() {
      this.ctx = null;
      this.ringInterval = null;
      this.vibrateInterval = null;
      this.voiceTimer = null;
      this.ringResumeTimer = null;
      this.cachedZhVoices = [];
      this.initVoiceList();
    }

    initVoiceList() {
      if (typeof window.speechSynthesis === 'undefined') return;
      const load = () => {
        try {
          const all = window.speechSynthesis.getVoices ? window.speechSynthesis.getVoices() : [];
          const zh = all
            .filter((v) => /zh|cmn|chinese|中文|普通话/i.test(`${v.lang} ${v.name}`))
            .map((voice) => ({ voice, score: this.scoreVoice(voice) }))
            .sort((a, b) => b.score - a.score);
          this.cachedZhVoices = zh.map((item) => item.voice);
          if (typeof populateVoiceSelector === 'function') populateVoiceSelector();
        } catch {}
      };
      load();
      if ('onvoiceschanged' in window.speechSynthesis) {
        window.speechSynthesis.onvoiceschanged = load;
      }
    }

    scoreVoice(v) {
      const name = `${v.name || ''} ${v.voiceURI || ''}`;
      let score = 40;
      if (/zh[-_]?CN|cmn/i.test(v.lang || '')) score += 15;
      // 微软自然神经网络女声（Edge/Windows 最自然好听）
      if (/Xiaoxiao.*Natural|Xiaoyi.*Natural/i.test(name)) score += 90;
      else if (/Natural|Neural/i.test(name)) score += 72;
      else if (/Xiaoxiao|Xiaoyi|Yunxia/i.test(name)) score += 62;
      // 苹果优化版/高品质女声（iPhone/macOS）
      if (/Premium|Enhanced|优化|增强|高级|Siri/i.test(name)) score += 68;
      if (/Tingting|Ting-Ting|Meijia|Mei-Jia|Sinji|婷婷|美佳/i.test(name)) score += 32;
      // 谷歌普通话自然声
      if (/Google.*(普通话|中文|Mandarin|zh-CN)/i.test(name)) score += 55;
      // 明显避开老旧生硬机械音
      if (/Huihui|Kangkang|Yaoyao/i.test(name) && !/Natural|Neural/i.test(name)) score -= 35;
      if (/Compact/i.test(name)) score -= 18;
      return score;
    }

    getZhVoices() {
      if (!this.cachedZhVoices.length) this.initVoiceList();
      return this.cachedZhVoices;
    }

    pickBestVoice() {
      const list = this.getZhVoices();
      if (!list.length) return null;
      const preferred = state.settings.voiceURI;
      if (preferred && preferred !== 'auto') {
        const matched = list.find((v) => v.voiceURI === preferred || v.name === preferred);
        if (matched) return matched;
      }
      return list[0];
    }

    formatFriendlySpeech(rawText) {
      const cleaned = String(rawText || '')
        .replace(/[\/|·•]+/g, '，或者')
        .replace(/\s+/g, '，')
        .trim();
      if (!cleaned) return '嗨，时间到啦，记得看看你的轻唤提醒哦。';
      return `嗨，时间到啦，记得${cleaned}哦。`;
    }

    ensureContext() {
      if (!this.ctx) {
        const AudioCtx = window.AudioContext || window.webkitAudioContext;
        if (!AudioCtx) return null;
        this.ctx = new AudioCtx();
      }
      if (this.ctx.state === 'suspended') {
        this.ctx.resume().catch(() => {});
      }
      return this.ctx;
    }

    unlock() {
      const ctx = this.ensureContext();
      if (!ctx) return false;
      try {
        const buffer = ctx.createBuffer(1, 1, 22050);
        const src = ctx.createBufferSource();
        src.buffer = buffer;
        src.connect(ctx.destination);
        src.start(0);
        state.audioUnlocked = true;
        updateAudioUI();
        return true;
      } catch {
        return false;
      }
    }

    safeVibrate(pattern) {
      if (typeof navigator.vibrate !== 'function') return;
      if (navigator.userActivation && !navigator.userActivation.hasBeenActive) return;
      try {
        navigator.vibrate(pattern);
      } catch {}
    }

    playTone(freq, startOffset, duration, type = 'sine', volume = 0.22) {
      const ctx = this.ensureContext();
      if (!ctx) return;
      const now = ctx.currentTime + startOffset;
      const osc = ctx.createOscillator();
      const gain = ctx.createGain();
      osc.type = type;
      osc.frequency.setValueAtTime(freq, now);
      gain.gain.setValueAtTime(0.0001, now);
      gain.gain.exponentialRampToValueAtTime(volume, now + 0.02);
      gain.gain.exponentialRampToValueAtTime(0.0001, now + duration);
      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start(now);
      osc.stop(now + duration + 0.02);
    }

    playCallCycle(style = 'marimba') {
      if (style === 'urgent') {
        for (let i = 0; i < 4; i++) {
          const offset = i * 0.24;
          this.playTone(960, offset, 0.14, 'sawtooth', 0.16);
          this.playTone(1320, offset + 0.07, 0.12, 'triangle', 0.18);
        }
      } else if (style === 'classic') {
        [0, 0.26, 0.52, 0.78].forEach((offset) => {
          this.playTone(440, offset, 0.18, 'sine', 0.22);
          this.playTone(480, offset, 0.18, 'sine', 0.22);
        });
      } else {
        const notes = [523.25, 659.25, 783.99, 1046.5, 783.99, 659.25, 880, 1046.5];
        notes.forEach((n, idx) => {
          this.playTone(n, idx * 0.14, 0.2, 'triangle', 0.22);
        });
      }
    }

    // 柔和单次前奏，用于语音播报前引出，避免与人声重叠
    playSoftChime() {
      this.playTone(587.33, 0, 0.18, 'triangle', 0.18);
      this.playTone(783.99, 0.14, 0.22, 'triangle', 0.18);
      this.playTone(1046.5, 0.28, 0.34, 'sine', 0.16);
    }

    speakTask(text, delayMs = 650, onFinished = null) {
      if (!state.settings.voiceEnabled || typeof window.speechSynthesis === 'undefined') {
        if (onFinished) onFinished();
        return;
      }
      this.stopSpeech();
      let finished = false;
      const done = () => {
        if (finished) return;
        finished = true;
        if (onFinished) onFinished();
      };

      this.voiceTimer = setTimeout(() => {
        try {
          const utter = new SpeechSynthesisUtterance(this.formatFriendlySpeech(text));
          utter.lang = 'zh-CN';
          utter.rate = 0.95;
          utter.pitch = 1.0;
          utter.volume = 1.0;
          const best = this.pickBestVoice();
          if (best) utter.voice = best;
          utter.onend = done;
          utter.onerror = done;
          window.speechSynthesis.speak(utter);
          // 兜底防止某些浏览器不触发 onend
          this.ringResumeTimer = setTimeout(done, 5200);
        } catch {
          done();
        }
      }, delayMs);
    }

    stopSpeech() {
      if (this.voiceTimer) {
        clearTimeout(this.voiceTimer);
        this.voiceTimer = null;
      }
      if (this.ringResumeTimer) {
        clearTimeout(this.ringResumeTimer);
        this.ringResumeTimer = null;
      }
      try {
        if (typeof window.speechSynthesis !== 'undefined') {
          window.speechSynthesis.cancel();
        }
      } catch {}
    }

    startCallRing(style = 'marimba', speechText = '') {
      this.stopAll();
      this.unlock();

      const beginLoop = () => {
        if (this.ringInterval) return;
        this.playCallCycle(style);
        this.ringInterval = setInterval(() => this.playCallCycle(style), 1950);
      };

      this.safeVibrate([420, 220, 420, 480]);
      this.vibrateInterval = setInterval(() => this.safeVibrate([420, 220, 420, 480]), 1800);

      // 先柔和提示音 -> 静音间隙完整连贯播报语音 -> 播报完再循环来电铃声
      if (speechText && state.settings.voiceEnabled && typeof window.speechSynthesis !== 'undefined') {
        this.playSoftChime();
        this.speakTask(speechText, 680, () => {
          this.ringResumeTimer = setTimeout(beginLoop, 350);
        });
      } else {
        beginLoop();
      }
    }

    playSmsAlert(speechText = '') {
      this.stopAll();
      this.unlock();
      // 柔和双音提示，不与人声打架
      [0, 0.42].forEach((base) => {
        this.playTone(783.99, base, 0.12, 'triangle', 0.19);
        this.playTone(1046.5, base + 0.11, 0.18, 'sine', 0.19);
      });
      this.safeVibrate([160, 100, 160, 100, 220]);
      if (speechText) this.speakTask(speechText, 850);
    }

    playLowAlert() {
      this.stopAll();
      this.unlock();
      this.playTone(659.25, 0, 0.18, 'sine', 0.18);
      this.playTone(880, 0.12, 0.26, 'sine', 0.18);
      this.safeVibrate(100);
    }

    stopAll() {
      if (this.ringInterval) {
        clearInterval(this.ringInterval);
        this.ringInterval = null;
      }
      if (this.vibrateInterval) {
        clearInterval(this.vibrateInterval);
        this.vibrateInterval = null;
      }
      this.stopSpeech();
      this.safeVibrate(0);
    }
  }

  const sound = new SoundEngine();
  const $ = (id) => document.getElementById(id);

  function pad2(n) {
    return String(n).padStart(2, '0');
  }

  function createId() {
    return `qh_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 7)}`;
  }

  function toDatetimeLocalValue(ts) {
    const d = new Date(ts);
    return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}T${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  }

  function updateTodayHeader() {
    const d = new Date();
    const days = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'];
    const base = `${d.getMonth() + 1}月${d.getDate()}日 · ${days[d.getDay()]}`;
    const todayDone = state.tasks.filter((t) => {
      if (!t.done || !t.completedAt) return false;
      const cd = new Date(t.completedAt);
      return cd.getFullYear() === d.getFullYear() && cd.getMonth() === d.getMonth() && cd.getDate() === d.getDate();
    }).length;
    const pendingCount = state.tasks.filter((t) => !t.done).length;
    let tail = '';
    if (todayDone > 0) tail = ` · 今日已办妥 ${todayDone} 件`;
    else if (pendingCount === 0) tail = ' · 轻松无待办';
    $('today-date').textContent = `${base}${tail}`;
  }

  function formatDisplayTime(ts) {
    const d = new Date(ts);
    const now = new Date();
    const isToday =
      d.getFullYear() === now.getFullYear() &&
      d.getMonth() === now.getMonth() &&
      d.getDate() === now.getDate();
    const tomorrow = new Date(now);
    tomorrow.setDate(now.getDate() + 1);
    const isTomorrow =
      d.getFullYear() === tomorrow.getFullYear() &&
      d.getMonth() === tomorrow.getMonth() &&
      d.getDate() === tomorrow.getDate();

    const hhmm = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
    if (isToday) return `今天 ${hhmm}`;
    if (isTomorrow) return `明天 ${hhmm}`;
    return `${d.getMonth() + 1}月${d.getDate()}日 ${hhmm}`;
  }

  function formatCountdown(ts) {
    const diff = ts - Date.now();
    if (diff <= 0) {
      const m = Math.floor(Math.abs(diff) / 60000);
      if (m < 1) return { text: '刚刚到期', overdue: true };
      if (m < 60) return { text: `已过 ${m} 分钟`, overdue: true };
      return { text: `已过 ${Math.floor(m / 60)} 小时`, overdue: true };
    }
    const sec = Math.ceil(diff / 1000);
    if (sec < 60) return { text: `${sec} 秒后`, overdue: false };
    const min = Math.ceil(diff / 60000);
    if (min < 60) return { text: `${min} 分钟后`, overdue: false };
    const h = Math.floor(min / 60);
    const rm = min % 60;
    if (h < 24) return { text: rm ? `${h}小时${rm}分后` : `${h}小时后`, overdue: false };
    return { text: `${Math.floor(h / 24)} 天后`, overdue: false };
  }

  function formatRepeatBadge(task) {
    if (task.repeat === 'daily') return '每天';
    if (task.repeat === 'weekdays') return '工作日';
    if (task.repeat === 'weekly') return '每周';
    if (task.repeat === 'monthly') return '每月';
    if (task.repeat === 'every_n') return `每${task.intervalDays || 3}天`;
    return '';
  }

  function spawnConfettiBurst(anchorEl) {
    if (!anchorEl || (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches)) return;
    const rect = anchorEl.getBoundingClientRect();
    const cx = rect.left + rect.width / 2;
    const cy = rect.top + rect.height / 2;
    const colors = ['#d46a6a', '#d69352', '#7d8ea3', '#4ea87b', '#c7a4b5', '#b9a89a'];
    for (let i = 0; i < 6; i++) {
      const dot = document.createElement('span');
      dot.className = 'burst-dot';
      const angle = (Math.PI * 2 * i) / 6 + (Math.random() * 0.35 - 0.17);
      const dist = 20 + Math.random() * 14;
      dot.style.left = `${cx}px`;
      dot.style.top = `${cy}px`;
      dot.style.background = colors[i % colors.length];
      dot.style.setProperty('--dx', `${Math.cos(angle) * dist}px`);
      dot.style.setProperty('--dy', `${Math.sin(angle) * dist}px`);
      document.body.appendChild(dot);
      setTimeout(() => dot.remove(), 600);
    }
  }

  function escapeHtml(str) {
    return String(str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  /* ---------------- 口语自然语言时间识别 ---------------- */
  function chineseToNumber(str) {
    if (!str) return NaN;
    if (/^\d+$/.test(str)) return Number(str);
    const map = { 零: 0, 一: 1, 二: 2, 两: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9 };
    if (str === '十') return 10;
    if (str.includes('十')) {
      const [a, b] = str.split('十');
      const tens = a ? map[a] : 1;
      const ones = b ? map[b] : 0;
      if (tens === undefined || ones === undefined) return NaN;
      return tens * 10 + ones;
    }
    return map[str] !== undefined ? map[str] : NaN;
  }

  function parseNaturalTime(rawText) {
    const text = (rawText || '').trim();
    if (!text) return null;
    const now = new Date();

    // 1. 相对时间：半小时后 / X分钟后 / X小时后
    if (/半个?小时后/.test(text)) {
      const dueAt = Date.now() + 30 * 60 * 1000;
      return { dueAt, label: `${formatDisplayTime(dueAt)}（30分钟后）` };
    }

    const relMin = text.match(/([0-9一二两三四五六七八九十]+)\s*分钟?后/);
    if (relMin) {
      const mins = chineseToNumber(relMin[1]);
      if (mins > 0 && mins <= 1440) {
        const dueAt = Date.now() + mins * 60 * 1000;
        return { dueAt, label: `${formatDisplayTime(dueAt)}（${mins}分钟后）` };
      }
    }

    const relHour = text.match(/([0-9一二两三四五六七八九十]+)\s*个?小时后/);
    if (relHour) {
      const hrs = chineseToNumber(relHour[1]);
      if (hrs > 0 && hrs <= 72) {
        const dueAt = Date.now() + hrs * 60 * 60 * 1000;
        return { dueAt, label: `${formatDisplayTime(dueAt)}（${hrs}小时后）` };
      }
    }

    // 2. 日期偏移 + 具体时钟（今晚8点、明早7点半、后天下午3点15、周五14:30）
    let dayOffset = null;
    if (/大后天/.test(text)) dayOffset = 3;
    else if (/后天/.test(text)) dayOffset = 2;
    else if (/明天|明早|明晚/.test(text)) dayOffset = 1;
    else if (/今天|今早|今晚/.test(text)) dayOffset = 0;

    const weekMatch = text.match(/(?:下)?(?:周|星期)([一二三四五六日天])/);
    if (weekMatch) {
      const wkMap = { 日: 0, 天: 0, 一: 1, 二: 2, 三: 3, 四: 4, 五: 5, 六: 6 };
      const targetDay = wkMap[weekMatch[1]];
      let diff = targetDay - now.getDay();
      if (diff <= 0) diff += 7;
      if (weekMatch[0].startsWith('下')) diff += 7;
      dayOffset = diff;
    }

    const periodMatch = text.match(/(凌晨|早上|早晨|上午|明早|今早|中午|下午|傍晚|晚上|今晚|明晚)/);
    const period = periodMatch ? periodMatch[1] : '';

    let hour = null;
    let minute = 0;

    const colonTime = text.match(/(\d{1,2})\s*[:：]\s*(\d{2})/);
    if (colonTime) {
      hour = Number(colonTime[1]);
      minute = Number(colonTime[2]);
    } else {
      const cnTime = text.match(/([0-9一二两三四五六七八九十]+)\s*[点时](半|一刻|三刻|([0-9一二两三四五六七八九十]+)\s*分?)?/);
      if (cnTime) {
        hour = chineseToNumber(cnTime[1]);
        if (cnTime[2] === '半') minute = 30;
        else if (cnTime[2] === '一刻') minute = 15;
        else if (cnTime[2] === '三刻') minute = 45;
        else if (cnTime[3]) {
          const parsedMin = chineseToNumber(cnTime[3]);
          if (!Number.isNaN(parsedMin) && parsedMin >= 0 && parsedMin < 60) minute = parsedMin;
        }
      }
    }

    if (hour === null || Number.isNaN(hour) || hour > 23 || minute > 59) {
      if (dayOffset !== null && period) {
        // 仅说了“明早/今晚”默认给一个贴心时间
        hour = /晚|今晚|明晚/.test(period) ? 20 : /下午/.test(period) ? 15 : /中午/.test(period) ? 12 : 8;
        minute = 0;
      } else {
        return null;
      }
    }

    if (/下午|傍晚|晚上|今晚|明晚/.test(period) && hour >= 1 && hour <= 11) {
      hour += 12;
    } else if (/中午/.test(period) && hour >= 1 && hour <= 5) {
      hour += 12;
    }

    const target = new Date(now);
    target.setSeconds(0, 0);
    if (dayOffset !== null) {
      target.setDate(target.getDate() + dayOffset);
    }
    target.setHours(hour, minute, 0, 0);

    // 未指定具体日期但该时间今天已经过去，则顺延到明天
    if (dayOffset === null && target.getTime() <= Date.now()) {
      target.setDate(target.getDate() + 1);
    }

    return { dueAt: target.getTime(), label: formatDisplayTime(target.getTime()) };
  }

  /* ---------------- 夜间免打扰判断 ---------------- */
  function timeStrToMinutes(hhmm) {
    const [h, m] = String(hhmm || '00:00').split(':').map(Number);
    return (h || 0) * 60 + (m || 0);
  }

  function isInQuietHours() {
    if (!state.settings.quietEnabled) return false;
    const now = new Date();
    const cur = now.getHours() * 60 + now.getMinutes();
    const start = timeStrToMinutes(state.settings.quietStart || '23:00');
    const end = timeStrToMinutes(state.settings.quietEnd || '07:30');
    if (start === end) return false;
    return start < end ? cur >= start && cur < end : cur >= start || cur < end;
  }

  /* ---------------- 清单子项工具 ---------------- */
  function buildChecklistFromNote(noteText, prevList = []) {
    const lines = String(noteText || '')
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter(Boolean);
    if (lines.length < 2) return [];
    return lines.map((text) => {
      const old = prevList.find((item) => item.text === text);
      return { text, checked: old ? Boolean(old.checked) : false };
    });
  }

  function renderAlertChecklist(containerEl, task) {
    const list = Array.isArray(task.checklist) ? task.checklist : [];
    if (!list.length) {
      containerEl.hidden = true;
      containerEl.innerHTML = '';
      return;
    }
    containerEl.hidden = false;
    containerEl.innerHTML = list
      .map(
        (item, idx) => `
          <button type="button" class="checklist-item ${item.checked ? 'checked' : ''}" data-alert-check-idx="${idx}">
            <span class="checklist-box">${item.checked ? '✓' : ''}</span>
            <span class="checklist-text">${escapeHtml(item.text)}</span>
          </button>
        `
      )
      .join('');
  }

  /* ---------------- 本地存储 ---------------- */
  function loadState() {
    try {
      const s = JSON.parse(localStorage.getItem(STORAGE_KEYS.SETTINGS) || 'null');
      if (s && typeof s === 'object') state.settings = { ...DEFAULT_SETTINGS, ...s };
    } catch {
      state.settings = { ...DEFAULT_SETTINGS };
    }

    try {
      const raw = localStorage.getItem(STORAGE_KEYS.TASKS) || localStorage.getItem(STORAGE_KEYS.LEGACY_TASKS);
      const parsed = JSON.parse(raw || 'null');
      if (Array.isArray(parsed)) {
        state.tasks = parsed.map((t) => ({
          ...t,
          intervalDays: t.intervalDays || 3,
          earlyWarn: Boolean(t.earlyWarn),
          earlyTriggered: Boolean(t.earlyTriggered),
          checklist: Array.isArray(t.checklist) ? t.checklist : buildChecklistFromNote(t.note)
        }));
      } else {
        state.tasks = createStarterTasks();
        saveTasks();
      }
    } catch {
      state.tasks = createStarterTasks();
      saveTasks();
    }
  }

  function saveTasks() {
    localStorage.setItem(STORAGE_KEYS.TASKS, JSON.stringify(state.tasks));
  }

  function saveSettings() {
    localStorage.setItem(STORAGE_KEYS.SETTINGS, JSON.stringify(state.settings));
  }

  function createStarterTasks() {
    const now = Date.now();
    return [
      {
        id: createId(),
        title: '记得给重要的人回个电话',
        note: '点开卡片可试听「模拟来电」与离线语音播报',
        checklist: [],
        dueAt: now + 22 * 60 * 1000,
        level: 'high',
        repeat: 'none',
        intervalDays: 3,
        earlyWarn: false,
        earlyTriggered: false,
        done: false,
        triggered: false,
        createdAt: now
      },
      {
        id: createId(),
        title: '明天出门前检查随身物品',
        note: '身份证\n充电宝\n雨伞',
        checklist: [
          { text: '身份证', checked: false },
          { text: '充电宝', checked: false },
          { text: '雨伞', checked: false }
        ],
        dueAt: now + 90 * 60 * 1000,
        level: 'medium',
        repeat: 'none',
        intervalDays: 3,
        earlyWarn: false,
        earlyTriggered: false,
        done: false,
        triggered: false,
        createdAt: now
      }
    ];
  }

  /* ---------------- 安卓原生系统通知栏推送 ---------------- */
  async function sendSystemNotification(task, isEarly = false) {
    if (typeof Notification === 'undefined' || Notification.permission !== 'granted') return;
    const title = isEarly ? `5分钟后：${task.title}` : `${state.settings.callerName || '轻唤'} · ${task.title}`;
    const body = task.note ? task.note.replace(/\r?\n/g, ' / ') : `提醒时间：${formatDisplayTime(task.dueAt)}`;
    const vibratePattern = task.level === 'high' ? [400, 200, 400, 200, 400] : [180, 100, 180];

    try {
      const reg = navigator.serviceWorker ? await navigator.serviceWorker.getRegistration() : null;
      if (reg && typeof reg.showNotification === 'function') {
        await reg.showNotification(title, {
          body,
          icon: './icons/icon-180.png',
          badge: './icons/icon-180.png',
          tag: `qinghuan-${task.id}-${isEarly ? 'early' : 'due'}`,
          vibrate: vibratePattern,
          requireInteraction: task.level === 'high'
        });
        return;
      }
      new Notification(title, { body, icon: './icons/icon-180.png' });
    } catch {}
  }

  async function requestNotificationPermission() {
    if (typeof Notification === 'undefined') {
      alert('当前浏览器暂不支持系统通知栏推送，可使用「写入手机日历」作为锁屏保底。');
      return;
    }
    try {
      const res = await Notification.requestPermission();
      updateNotifyUI();
      if (res === 'granted') {
        sendSystemNotification(
          { id: 'test', title: '系统通知已开启', note: '切到后台也能收到轻唤提醒与震动', dueAt: Date.now(), level: 'medium' },
          false
        );
      }
    } catch {}
  }

  function updateNotifyUI() {
    const row = $('notify-setting-row');
    const divider = $('notify-divider');
    const btn = $('request-notify-btn');
    const txt = $('notify-status-text');

    if (typeof Notification === 'undefined') {
      row.hidden = true;
      divider.hidden = true;
      return;
    }
    row.hidden = false;
    divider.hidden = false;

    if (Notification.permission === 'granted') {
      btn.textContent = '已开启';
      txt.textContent = '已授权，应用在后台时也能推送系统通知与震动。';
    } else if (Notification.permission === 'denied') {
      btn.textContent = '已被拒';
      txt.textContent = '请在手机系统浏览器设置中重新允许「轻唤」发送通知。';
    } else {
      btn.textContent = '开启';
      txt.textContent = '允许后切到后台也能收到系统通知与震动';
    }
  }

  /* ---------------- iOS 闹钟 & 通用日历 .ics 联动 ---------------- */
  function syncTaskToiPhoneAlarm(task) {
    const d = new Date(task.dueAt);
    const timeStr = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
    const name = (state.settings.shortcutName || '轻唤闹钟').trim();
    const payload = `${timeStr}|${task.title}`;
    window.location.href = `shortcuts://run-shortcut?name=${encodeURIComponent(name)}&input=text&text=${encodeURIComponent(payload)}`;
  }

  function formatIcsDate(ts) {
    const d = new Date(ts);
    return (
      d.getUTCFullYear() +
      pad2(d.getUTCMonth() + 1) +
      pad2(d.getUTCDate()) +
      'T' +
      pad2(d.getUTCHours()) +
      pad2(d.getUTCMinutes()) +
      pad2(d.getUTCSeconds()) +
      'Z'
    );
  }

  function buildIcsEvent(task) {
    const start = formatIcsDate(task.dueAt);
    const end = formatIcsDate(task.dueAt + 15 * 60 * 1000);
    const stamp = formatIcsDate(Date.now());
    const summary = task.title.replace(/\r?\n/g, ' ');
    const desc = (task.note || '轻唤本地提醒').replace(/\r?\n/g, ' / ');
    const lines = [
      'BEGIN:VEVENT',
      `UID:${task.id}@qinghuan.local`,
      `DTSTAMP:${stamp}`,
      `DTSTART:${start}`,
      `DTEND:${end}`,
      `SUMMARY:${summary}`,
      `DESCRIPTION:${desc}`
    ];
    if (task.repeat === 'daily') lines.push('RRULE:FREQ=DAILY');
    else if (task.repeat === 'weekdays') lines.push('RRULE:FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR');
    else if (task.repeat === 'weekly') lines.push('RRULE:FREQ=WEEKLY');
    else if (task.repeat === 'monthly') lines.push('RRULE:FREQ=MONTHLY');
    else if (task.repeat === 'every_n') lines.push(`RRULE:FREQ=DAILY;INTERVAL=${task.intervalDays || 3}`);

    lines.push('BEGIN:VALARM', 'ACTION:DISPLAY', `DESCRIPTION:${summary}`, 'TRIGGER:PT0M', 'END:VALARM');
    if (task.earlyWarn || task.level === 'high' || task.level === 'medium') {
      lines.push('BEGIN:VALARM', 'ACTION:DISPLAY', `DESCRIPTION:5分钟后：${summary}`, 'TRIGGER:-PT5M', 'END:VALARM');
    }
    lines.push('END:VEVENT');
    return lines.join('\r\n');
  }

  function exportTasksToIcs(tasks, filename = 'qinghuan.ics') {
    if (!tasks.length) return;
    const ics = [
      'BEGIN:VCALENDAR',
      'VERSION:2.0',
      'PRODID:-//QingHuan//Local Reminder//CN',
      'CALSCALE:GREGORIAN',
      ...tasks.map(buildIcsEvent),
      'END:VCALENDAR'
    ].join('\r\n');

    if (IS_IOS) {
      const dataUri = `data:text/calendar;charset=utf-8,${encodeURIComponent(ics)}`;
      window.location.href = dataUri;
      return;
    }

    const blob = new Blob([ics], { type: 'text/calendar;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1500);
  }

  /* ---------------- 提醒触发与交互 ---------------- */
  let callTimerInterval = null;
  let callRingSec = 0;

  function triggerTaskReminder(task, isPreview = false, isEarly = false) {
    dismissActiveAlerts(false);
    state.activeAlertTask = { ...task, _isPreview: isPreview, _isEarly: isEarly };

    const quietNow = !isPreview && isInQuietHours();
    const effectiveLevel = isEarly ? 'low' : task.level;
    const notePreview = task.checklist && task.checklist.length ? '' : task.note || formatDisplayTime(task.dueAt);

    // 后台/安卓系统通知栏同步推送
    if (!isPreview && (!quietNow || effectiveLevel === 'high')) {
      sendSystemNotification(task, isEarly);
    }

    if (effectiveLevel === 'high') {
      // 最高级「一定要叫醒我」始终突破夜间免打扰
      $('call-caller-label').textContent = state.settings.callerName || '轻唤 · 重要来电';
      $('call-task-title').textContent = task.title;
      $('call-task-note').textContent = notePreview;
      renderAlertChecklist($('call-checklist'), task);

      callRingSec = 0;
      $('call-ring-timer').textContent = '正在响铃 00:00';
      $('call-mute-btn').textContent = '先静音';
      $('call-mute-btn').classList.remove('muted');
      $('call-overlay').classList.remove('is-muted');
      $('call-snooze-options').hidden = true;
      $('call-overlay').hidden = false;
      syncModalOpenClass();
      sound.startCallRing(state.settings.ringtone, task.title);

      callTimerInterval = setInterval(() => {
        callRingSec += 1;
        $('call-ring-timer').textContent = `正在响铃 ${pad2(Math.floor(callRingSec / 60))}:${pad2(callRingSec % 60)}`;
      }, 1000);
    } else if (effectiveLevel === 'medium') {
      $('sms-tag-label').textContent = quietNow ? '轻唤 · 夜间静音提醒' : '轻唤 · 重点提醒';
      $('sms-task-title').textContent = task.title;
      $('sms-task-note').textContent = notePreview;
      $('sms-mute-btn').textContent = quietNow ? '已静音' : '静音';
      renderAlertChecklist($('sms-checklist'), task);
      $('sms-banner').hidden = false;
      if (!quietNow) sound.playSmsAlert(task.title);
    } else {
      $('low-task-title').textContent = isEarly ? `5分钟后：${task.title}` : task.title;
      $('low-task-note').textContent = isEarly
        ? `将于 ${formatDisplayTime(task.dueAt)} 正式提醒`
        : quietNow
          ? '夜间免打扰已静音'
          : notePreview;
      $('low-toast').hidden = false;
      if (!quietNow) sound.playLowAlert();
    }
  }

  function syncModalOpenClass() {
    const anyModal = !$('wizard-backdrop').hidden || !$('settings-backdrop').hidden || !$('call-overlay').hidden;
    document.body.classList.toggle('modal-open', anyModal);
  }

  function dismissActiveAlerts(clear = true) {
    sound.stopAll();
    if (callTimerInterval) {
      clearInterval(callTimerInterval);
      callTimerInterval = null;
    }
    $('call-overlay').hidden = true;
    $('call-snooze-options').hidden = true;
    $('sms-banner').hidden = true;
    $('low-toast').hidden = true;
    syncModalOpenClass();
    if (clear) state.activeAlertTask = null;
  }

  function computeNextRepeat(task) {
    const d = new Date(task.dueAt);
    if (task.repeat === 'daily') {
      d.setDate(d.getDate() + 1);
      return d.getTime();
    }
    if (task.repeat === 'weekdays') {
      do {
        d.setDate(d.getDate() + 1);
      } while (d.getDay() === 0 || d.getDay() === 6);
      return d.getTime();
    }
    if (task.repeat === 'weekly') {
      d.setDate(d.getDate() + 7);
      return d.getTime();
    }
    if (task.repeat === 'monthly') {
      d.setMonth(d.getMonth() + 1);
      return d.getTime();
    }
    if (task.repeat === 'every_n') {
      d.setDate(d.getDate() + Math.max(2, Number(task.intervalDays || 3)));
      return d.getTime();
    }
    return null;
  }

  function completeActiveAlert() {
    const active = state.activeAlertTask;
    dismissActiveAlerts(true);
    if (!active || active._isPreview || active._isEarly) return;
    const t = state.tasks.find((x) => x.id === active.id);
    if (!t) return;
    const next = computeNextRepeat(t);
    if (next) {
      t.dueAt = next;
      t.triggered = false;
      t.earlyTriggered = false;
      t.done = false;
      t.completedAt = Date.now();
      if (Array.isArray(t.checklist)) {
        t.checklist = t.checklist.map((item) => ({ ...item, checked: false }));
      }
    } else {
      t.done = true;
      t.triggered = true;
      t.completedAt = Date.now();
    }
    saveTasks();
    renderTasks();
  }

  function snoozeActiveAlert(minutes = 5) {
    const active = state.activeAlertTask;
    dismissActiveAlerts(true);
    if (!active || active._isPreview || active._isEarly) return;
    const t = state.tasks.find((x) => x.id === active.id);
    if (!t) return;
    t.dueAt = Date.now() + minutes * 60 * 1000;
    t.triggered = false;
    t.done = false;
    saveTasks();
    renderTasks();
  }

  function toggleAlertChecklistItem(idx) {
    const active = state.activeAlertTask;
    if (!active || !Array.isArray(active.checklist) || !active.checklist[idx]) return;
    active.checklist[idx].checked = !active.checklist[idx].checked;

    if (!active._isPreview) {
      const target = state.tasks.find((t) => t.id === active.id);
      if (target && Array.isArray(target.checklist) && target.checklist[idx]) {
        target.checklist[idx].checked = active.checklist[idx].checked;
        saveTasks();
        renderTasks();
      }
    }

    if (!$('call-overlay').hidden) renderAlertChecklist($('call-checklist'), active);
    if (!$('sms-banner').hidden) renderAlertChecklist($('sms-checklist'), active);
  }

  function checkDueTasks() {
    if (state.activeAlertTask) return;
    const now = Date.now();
    const weight = { high: 3, medium: 2, low: 1 };

    // 1. 先检查准点到期任务
    const due = state.tasks
      .filter((t) => !t.done && !t.triggered && t.dueAt <= now)
      .sort((a, b) => weight[b.level] - weight[a.level] || a.dueAt - b.dueAt);

    if (due.length > 0) {
      const target = due[0];
      target.triggered = true;
      target.earlyTriggered = true;
      saveTasks();
      renderTasks();
      triggerTaskReminder(target, false, false);
      return;
    }

    // 2. 再检查提前 5 分钟预警
    const earlyDue = state.tasks
      .filter(
        (t) =>
          !t.done &&
          !t.triggered &&
          t.earlyWarn &&
          !t.earlyTriggered &&
          t.dueAt - now <= 5 * 60 * 1000 &&
          t.dueAt > now + 20 * 1000
      )
      .sort((a, b) => a.dueAt - b.dueAt);

    if (earlyDue.length > 0) {
      const target = earlyDue[0];
      target.earlyTriggered = true;
      saveTasks();
      triggerTaskReminder(target, false, true);
    }
  }

  /* ---------------- 1 小时内即将到来秒级倒计时卡片 ---------------- */
  function updateUpcomingCard() {
    const card = $('upcoming-card');
    const now = Date.now();
    const withinHour = state.tasks
      .filter((t) => !t.done && !t.triggered && t.dueAt > now && t.dueAt - now <= 60 * 60 * 1000)
      .sort((a, b) => a.dueAt - b.dueAt);

    if (withinHour.length === 0) {
      card.hidden = true;
      return;
    }

    const nextTask = withinHour[0];
    const remainingMs = Math.max(0, nextTask.dueAt - now);
    const totalSec = Math.ceil(remainingMs / 1000);
    const mm = Math.floor(totalSec / 60);
    const ss = totalSec % 60;

    $('upcoming-dot').className = `level-dot ${nextTask.level}`;
    const ringEl = $('upcoming-dot-ring');
    if (ringEl) ringEl.className = `upcoming-dot-ring ${nextTask.level}`;
    $('upcoming-title').textContent = nextTask.title;
    $('upcoming-clock').textContent = `${pad2(mm)}:${pad2(ss)}`;

    const totalSpan = Math.max(60 * 1000, nextTask.dueAt - (nextTask.createdAt || nextTask.dueAt - 60 * 60 * 1000));
    const clampedSpan = Math.min(totalSpan, 60 * 60 * 1000);
    const progress = Math.max(4, Math.min(100, ((clampedSpan - remainingMs) / clampedSpan) * 100));
    $('upcoming-progress-fill').style.width = `${progress.toFixed(1)}%`;

    card.hidden = false;
  }

  /* ---------------- 首页与设置渲染 ---------------- */
  function updateAudioUI() {
    const btn = $('audio-status-btn');
    const txt = $('audio-status-text');
    if (state.audioUnlocked) {
      btn.classList.add('ready');
      txt.textContent = '响铃开';
    } else {
      btn.classList.remove('ready');
      txt.textContent = '点此开声音';
    }
  }

  function updateStandaloneUI() {
    const standalone =
      window.matchMedia('(display-mode: standalone)').matches || window.navigator.standalone === true;
    const badge = $('standalone-badge');
    const txt = $('standalone-status-text');
    const settingsInstallBtn = $('settings-install-btn');
    const topInstallChip = $('android-install-chip');

    if (standalone) {
      badge.textContent = '已安装';
      badge.classList.add('installed');
      txt.textContent = '当前已作为桌面独立应用离线运行。';
      settingsInstallBtn.hidden = true;
      topInstallChip.hidden = true;
    } else {
      badge.textContent = '网页版';
      badge.classList.remove('installed');
      if (state.deferredInstallPrompt) {
        txt.textContent = '当前手机支持一键安装，点下方按钮直接装到桌面。';
        settingsInstallBtn.hidden = false;
        topInstallChip.hidden = false;
      } else if (IS_IOS) {
        txt.textContent = '用 Safari 点底部「分享 → 添加到主屏幕」，即可像独立 App 一样离线使用。';
        settingsInstallBtn.hidden = true;
        topInstallChip.hidden = true;
      } else {
        txt.textContent = '在浏览器菜单选择「添加到主屏幕 / 安装应用」，即可离线本地运行。';
        settingsInstallBtn.hidden = true;
        topInstallChip.hidden = true;
      }
    }
  }

  function renderTasks(animateList = false) {
    const pendingList = state.tasks.filter((t) => !t.done);
    const doneList = state.tasks.filter((t) => t.done);
    $('pending-count').textContent = pendingList.length;
    $('done-count').textContent = doneList.length;

    const list = (state.filterStatus === 'pending' ? pendingList : doneList)
      .slice()
      .sort((a, b) => a.dueAt - b.dueAt);

    const listEl = $('task-list');
    const emptyEl = $('empty-state');

    if (list.length === 0) {
      listEl.innerHTML = '';
      $('empty-title').textContent = state.filterStatus === 'pending' ? '此刻没有待办' : '还没有已完成的事项';
      $('empty-sub').textContent =
        state.filterStatus === 'pending'
          ? '点下方「记一件事」，用三步轻松设定提醒'
          : '完成后的任务会安静地收在这里';
      emptyEl.hidden = false;
      updateUpcomingCard();
      updateTodayHeader();
      return;
    }

    emptyEl.hidden = true;
    listEl.innerHTML = list
      .map((task, idx) => {
        const cd = formatCountdown(task.dueAt);
        const expanded = state.expandedTaskId === task.id;
        const repeatBadge = formatRepeatBadge(task);
        const checklist = Array.isArray(task.checklist) ? task.checklist : [];
        const checkedCount = checklist.filter((i) => i.checked).length;

        const checklistSummary = checklist.length ? `清单 ${checkedCount}/${checklist.length}` : '';
        const showSingleNote = !checklist.length && task.note;
        const animAttr = animateList ? `style="--stagger-i:${Math.min(idx, 8)}"` : '';

        return `
          <article class="task-card ${task.done ? 'is-done' : ''} ${expanded ? 'expanded' : ''} ${animateList ? 'animate-in' : ''}" data-task-id="${task.id}" ${animAttr}>
            <div class="task-row">
              <button type="button" class="check-btn" data-action="toggle-done" aria-label="完成">${task.done ? '✓' : ''}</button>
              <button type="button" class="task-main" data-action="toggle-expand">
                <div class="task-title-line">
                  <span class="task-title">${escapeHtml(task.title)}</span>
                  <span class="level-dot ${task.level}" title="${LEVEL_TEXT[task.level] || ''}"></span>
                </div>
                ${showSingleNote ? `<p class="task-note">${escapeHtml(task.note)}</p>` : ''}
                <div class="task-sub-line">
                  <span>${formatDisplayTime(task.dueAt)}</span>
                  ${repeatBadge ? `<span>· ${repeatBadge}</span>` : ''}
                  <span>·</span>
                  <span class="${!task.done && cd.overdue ? 'overdue' : ''}">${task.done ? '已完成' : cd.text}</span>
                  <span>· ${LEVEL_TEXT[task.level] || '轻声提醒'}</span>
                  ${checklistSummary ? `<span>· ${checklistSummary}</span>` : ''}
                </div>
              </button>
            </div>

            <div class="task-expand-wrap">
              <div class="task-expand-inner">
                ${
                  checklist.length
                    ? `<div class="task-checklist">
                        ${checklist
                          .map(
                            (item, cIdx) => `
                              <button type="button" class="checklist-item ${item.checked ? 'checked' : ''}" data-action="toggle-subcheck" data-check-idx="${cIdx}">
                                <span class="checklist-box">${item.checked ? '✓' : ''}</span>
                                <span class="checklist-text">${escapeHtml(item.text)}</span>
                              </button>
                            `
                          )
                          .join('')}
                      </div>`
                    : ''
                }

                <div class="task-drawer">
                  <button type="button" class="drawer-btn" data-action="test-now">试提醒</button>
                  ${
                    !task.done
                      ? `${IS_IOS ? '<button type="button" class="drawer-btn" data-action="sync-alarm">同步闹钟</button>' : ''}
                         <button type="button" class="drawer-btn" data-action="export-ics">写日历</button>`
                      : '<button type="button" class="drawer-btn" data-action="reuse">再来一次</button>'
                  }
                  <button type="button" class="drawer-btn" data-action="edit">编辑</button>
                  <button type="button" class="drawer-btn danger" data-action="delete">删除</button>
                </div>
              </div>
            </div>
          </article>
        `;
      })
      .join('');

    updateUpcomingCard();
    updateTodayHeader();
  }

  /* ---------------- 3 步引导式新建 / 编辑 ---------------- */
  function setWizardStep(step) {
    const prevStep = state.wizard.step;
    const isBack = step < prevStep;
    state.wizard.step = step;
    document.querySelectorAll('.wizard-step').forEach((el) => {
      const isActive = Number(el.getAttribute('data-step-panel')) === step;
      el.classList.toggle('dir-back', isBack);
      el.classList.toggle('active', isActive);
    });

    const dotsWrap = $('step-dots');
    const backBtn = $('wizard-back-btn');
    if (step === 4) {
      dotsWrap.style.visibility = 'hidden';
      backBtn.style.visibility = 'hidden';
    } else {
      dotsWrap.style.visibility = 'visible';
      backBtn.style.visibility = 'visible';
      backBtn.textContent = step === 1 ? '取消' : '上一步';
      document.querySelectorAll('.step-dot').forEach((dot) => {
        const s = Number(dot.getAttribute('data-step'));
        dot.classList.toggle('active', s === step);
        dot.classList.toggle('done', s < step);
      });
    }

    if (step === 1) {
      setTimeout(() => $('wizard-title-input').focus(), 100);
    }
  }

  function selectWizardLevel(level) {
    state.wizard.selectedLevel = level;
    document.querySelectorAll('.level-card').forEach((card) => {
      card.classList.toggle('selected', card.getAttribute('data-level-choice') === level);
    });
  }

  function updateRepeatIntervalUI() {
    $('repeat-interval-wrap').hidden = $('wizard-repeat-input').value !== 'every_n';
  }

  function updateSmartParseHint() {
    const text = $('wizard-title-input').value;
    const parsed = parseNaturalTime(text);
    const hint = $('smart-parse-hint');
    const quickBtn = $('step1-quick-save-btn');
    if (parsed) {
      state.wizard.parsedDueAt = parsed.dueAt;
      $('smart-parse-text').textContent = `已自动识别时间：${parsed.label}`;
      hint.hidden = false;
      quickBtn.textContent = `就按 ${parsed.label}，直接记下`;
      quickBtn.hidden = false;
    } else {
      state.wizard.parsedDueAt = null;
      hint.hidden = true;
      quickBtn.hidden = !state.wizard.userTouchedTime;
    }
  }

  function openWizard(task = null, startStep = 1) {
    sound.unlock();
    state.wizard.lastSavedTask = null;
    state.wizard.parsedDueAt = null;
    state.wizard.userTouchedTime = false;
    $('smart-parse-hint').hidden = true;
    $('step1-quick-save-btn').hidden = true;
    document.querySelectorAll('#scene-tags .soft-tag').forEach((b) => b.classList.remove('active'));

    if (task) {
      state.wizard.editId = task._reuse ? '' : task.id;
      state.wizard.userTouchedTime = !task._reuse;
      $('wizard-title-input').value = task.title;
      $('wizard-note-input').value = task.note || '';
      $('wizard-note-input').hidden = !task.note;
      $('toggle-note-btn').textContent = task.note ? '收起备注 / 清单' : '+ 加备注或出门小清单（可选）';
      const defaultDue = task._reuse ? Date.now() + 15 * 60 * 1000 : task.dueAt;
      $('wizard-time-input').value = toDatetimeLocalValue(defaultDue);
      $('wizard-repeat-input').value = task.repeat || 'none';
      $('wizard-interval-days').value = task.intervalDays || 3;
      $('wizard-early-toggle').checked = Boolean(task.earlyWarn);
      updateRepeatIntervalUI();
      selectWizardLevel(task.level || 'high');
    } else {
      state.wizard.editId = '';
      $('wizard-title-input').value = '';
      $('wizard-note-input').value = '';
      $('wizard-note-input').hidden = true;
      $('toggle-note-btn').textContent = '+ 加备注或出门小清单（可选）';
      $('wizard-time-input').value = toDatetimeLocalValue(Date.now() + 15 * 60 * 1000);
      $('wizard-repeat-input').value = 'none';
      $('wizard-interval-days').value = 3;
      $('wizard-early-toggle').checked = false;
      updateRepeatIntervalUI();
      document.querySelectorAll('.time-preset').forEach((b) => {
        b.classList.toggle('active', b.getAttribute('data-preset-min') === '15');
      });
      selectWizardLevel('high');
    }

    setWizardStep(startStep);
    $('wizard-backdrop').hidden = false;
    syncModalOpenClass();
  }

  function closeWizard() {
    $('wizard-backdrop').hidden = true;
    syncModalOpenClass();
  }

  function saveWizardTask() {
    const title = $('wizard-title-input').value.trim();
    const note = $('wizard-note-input').value.trim();
    const timeVal = $('wizard-time-input').value;
    const repeat = $('wizard-repeat-input').value;
    const intervalDays = Math.max(2, Number($('wizard-interval-days').value || 3));
    const earlyWarn = $('wizard-early-toggle').checked;
    const level = state.wizard.selectedLevel || 'high';
    const dueAt = new Date(timeVal).getTime();

    if (!title || Number.isNaN(dueAt)) {
      setWizardStep(1);
      return;
    }

    let saved = null;
    if (state.wizard.editId) {
      const existing = state.tasks.find((t) => t.id === state.wizard.editId);
      if (existing) {
        existing.title = title;
        existing.note = note;
        existing.checklist = buildChecklistFromNote(note, existing.checklist || []);
        existing.dueAt = dueAt;
        existing.level = level;
        existing.repeat = repeat;
        existing.intervalDays = intervalDays;
        existing.earlyWarn = earlyWarn;
        existing.earlyTriggered = false;
        existing.done = false;
        existing.triggered = false;
        saved = existing;
      }
    } else {
      saved = {
        id: createId(),
        title,
        note,
        checklist: buildChecklistFromNote(note),
        dueAt,
        level,
        repeat,
        intervalDays,
        earlyWarn,
        earlyTriggered: false,
        done: false,
        triggered: false,
        createdAt: Date.now()
      };
      state.tasks.unshift(saved);
    }

    saveTasks();
    state.filterStatus = 'pending';
    updateFilterTabUI();
    renderTasks();

    if (saved && (saved.level === 'high' || saved.level === 'medium')) {
      state.wizard.lastSavedTask = saved;
      $('step4-summary').textContent = `将在 ${formatDisplayTime(saved.dueAt)} 用「${LEVEL_TEXT[saved.level]}」提醒你。如果待会儿锁屏，可顺手同步到手机系统：`;
      // 按手机系统展示最顺手的锁屏保底按钮
      $('step4-alarm-btn').hidden = IS_ANDROID;
      const canAskNotify = typeof Notification !== 'undefined' && Notification.permission !== 'granted';
      $('step4-notify-btn').hidden = IS_IOS || !canAskNotify;
      setWizardStep(4);
    } else {
      closeWizard();
    }
  }

  function updateFilterTabUI() {
    document.querySelectorAll('.filter-tab').forEach((btn) => {
      btn.classList.toggle('active', btn.getAttribute('data-filter') === state.filterStatus);
    });
  }

  function populateVoiceSelector() {
    const select = $('voice-select');
    if (!select) return;
    const voices = sound.getZhVoices();
    const topName = voices[0] ? voices[0].name.replace(/Microsoft |Google |Apple /g, '') : '系统默认中文';
    const options = [
      `<option value="auto">智能优选自然女声（${escapeHtml(topName)}）</option>`,
      ...voices.map((v) => {
        const cleanLabel = v.name.replace(/Microsoft /g, '').replace(/Online \(Natural\)/g, '自然女声');
        return `<option value="${escapeHtml(v.voiceURI)}">${escapeHtml(cleanLabel)}</option>`;
      })
    ];
    select.innerHTML = options.join('');
    select.value = state.settings.voiceURI || 'auto';
    if (!select.value) select.value = 'auto';
  }

  function syncSettingsUI() {
    document.querySelectorAll('.ring-pill').forEach((btn) => {
      btn.classList.toggle('active', btn.getAttribute('data-ring') === state.settings.ringtone);
    });
    $('caller-name-input').value = state.settings.callerName || '轻唤 · 重要来电';
    $('voice-toggle').checked = Boolean(state.settings.voiceEnabled);
    $('voice-picker-box').hidden = !state.settings.voiceEnabled;
    populateVoiceSelector();
    $('quiet-toggle').checked = Boolean(state.settings.quietEnabled);
    $('quiet-time-row').hidden = !state.settings.quietEnabled;
    $('quiet-start-input').value = state.settings.quietStart || '23:00';
    $('quiet-end-input').value = state.settings.quietEnd || '07:30';
    $('wakelock-toggle').checked = Boolean(state.settings.keepAwake);
    $('shortcut-name-input').value = state.settings.shortcutName || '轻唤闹钟';
    $('shortcut-name-preview').textContent = state.settings.shortcutName || '轻唤闹钟';
    updateNotifyUI();
  }

  async function applyWakeLock(enable) {
    if (!('wakeLock' in navigator)) {
      if (enable) $('wakelock-toggle').checked = false;
      return;
    }
    try {
      if (enable) {
        state.wakeLock = await navigator.wakeLock.request('screen');
      } else if (state.wakeLock) {
        await state.wakeLock.release();
        state.wakeLock = null;
      }
    } catch {
      $('wakelock-toggle').checked = false;
    }
  }

  /* ---------------- 备份与恢复 ---------------- */
  function exportBackupJson() {
    const payload = {
      app: 'qinghuan',
      exportedAt: new Date().toISOString(),
      settings: state.settings,
      tasks: state.tasks
    };
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `qinghuan-backup-${new Date().toISOString().slice(0, 10)}.json`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1500);
  }

  function importBackupFile(file) {
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      try {
        const data = JSON.parse(String(reader.result || '{}'));
        if (Array.isArray(data.tasks)) {
          state.tasks = data.tasks;
          saveTasks();
        }
        if (data.settings && typeof data.settings === 'object') {
          state.settings = { ...DEFAULT_SETTINGS, ...data.settings };
          saveSettings();
          syncSettingsUI();
        }
        renderTasks();
        alert('备份已恢复。');
      } catch {
        alert('备份文件格式不正确，请重新选择。');
      }
    };
    reader.readAsText(file);
  }

  async function triggerAndroidInstall() {
    if (!state.deferredInstallPrompt) return;
    try {
      state.deferredInstallPrompt.prompt();
      await state.deferredInstallPrompt.userChoice;
    } catch {}
    state.deferredInstallPrompt = null;
    updateStandaloneUI();
  }

  /* ---------------- 事件绑定 ---------------- */
  function bindEvents() {
    document.addEventListener(
      'pointerdown',
      () => {
        if (!state.audioUnlocked) sound.unlock();
      },
      { passive: true }
    );

    // 监听安卓 / Chrome 原生 PWA 一键安装事件
    window.addEventListener('beforeinstallprompt', (e) => {
      e.preventDefault();
      state.deferredInstallPrompt = e;
      updateStandaloneUI();
    });

    window.addEventListener('appinstalled', () => {
      state.deferredInstallPrompt = null;
      updateStandaloneUI();
    });

    $('android-install-chip').addEventListener('click', triggerAndroidInstall);
    $('settings-install-btn').addEventListener('click', triggerAndroidInstall);

    $('audio-status-btn').addEventListener('click', () => {
      sound.unlock();
      sound.playLowAlert();
    });

    // 筛选切换
    document.querySelectorAll('.filter-tab').forEach((btn) => {
      btn.addEventListener('click', () => {
        state.filterStatus = btn.getAttribute('data-filter');
        state.expandedTaskId = null;
        updateFilterTabUI();
        renderTasks(true);
      });
    });

    // 任务列表事件委托
    $('task-list').addEventListener('click', (e) => {
      const actionEl = e.target.closest('[data-action]');
      if (!actionEl) return;
      const card = actionEl.closest('[data-task-id]');
      if (!card) return;
      const task = state.tasks.find((t) => t.id === card.getAttribute('data-task-id'));
      if (!task) return;

      const action = actionEl.getAttribute('data-action');
      if (action === 'toggle-done') {
        const willBeDone = !task.done;
        if (willBeDone) {
          actionEl.classList.add('pop-anim');
          spawnConfettiBurst(actionEl);
        }
        task.done = willBeDone;
        if (task.done) {
          task.triggered = true;
          task.completedAt = Date.now();
        } else {
          task.completedAt = null;
        }
        saveTasks();
        setTimeout(() => renderTasks(false), willBeDone ? 260 : 0);
      } else if (action === 'toggle-expand') {
        const nextExpanded = state.expandedTaskId === task.id ? null : task.id;
        state.expandedTaskId = nextExpanded;
        // 直接切换 DOM class 以播放丝滑手风琴展开/收起过渡
        $('task-list').querySelectorAll('.task-card').forEach((el) => {
          el.classList.toggle('expanded', el.getAttribute('data-task-id') === nextExpanded);
        });
      } else if (action === 'toggle-subcheck') {
        const idx = Number(actionEl.getAttribute('data-check-idx'));
        if (Array.isArray(task.checklist) && task.checklist[idx]) {
          task.checklist[idx].checked = !task.checklist[idx].checked;
          if (task.checklist[idx].checked) spawnConfettiBurst(actionEl.querySelector('.checklist-box') || actionEl);
          saveTasks();
          renderTasks(false);
        }
      } else if (action === 'test-now') {
        triggerTaskReminder(task, true, false);
      } else if (action === 'sync-alarm') {
        syncTaskToiPhoneAlarm(task);
      } else if (action === 'export-ics') {
        exportTasksToIcs([task], `qinghuan-${task.id}.ics`);
      } else if (action === 'reuse') {
        openWizard({ ...task, _reuse: true }, 2);
      } else if (action === 'edit') {
        openWizard(task, 1);
      } else if (action === 'delete') {
        state.tasks = state.tasks.filter((t) => t.id !== task.id);
        if (state.expandedTaskId === task.id) state.expandedTaskId = null;
        saveTasks();
        renderTasks();
      }
    });

    // 引导流程
    $('open-wizard-btn').addEventListener('click', () => openWizard(null));
    $('wizard-close-btn').addEventListener('click', closeWizard);
    $('wizard-backdrop').addEventListener('click', (e) => {
      if (e.target === $('wizard-backdrop')) closeWizard();
    });

    $('wizard-back-btn').addEventListener('click', () => {
      if (state.wizard.step <= 1) closeWizard();
      else setWizardStep(state.wizard.step - 1);
    });

    $('wizard-title-input').addEventListener('input', updateSmartParseHint);

    // 生活小场景一键套用
    $('scene-tags').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-scene]');
      if (!btn) return;
      const scene = LIFE_SCENES[btn.getAttribute('data-scene')];
      if (!scene) return;

      document.querySelectorAll('#scene-tags .soft-tag').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');

      $('wizard-title-input').value = scene.title;
      $('wizard-note-input').value = scene.note || '';
      $('wizard-note-input').hidden = !scene.note;
      $('toggle-note-btn').textContent = scene.note ? '收起备注 / 清单' : '+ 加备注或出门小清单（可选）';

      const targetTime = Date.now() + scene.minutes * 60 * 1000;
      $('wizard-time-input').value = toDatetimeLocalValue(targetTime);
      state.wizard.userTouchedTime = true;
      state.wizard.parsedDueAt = null;
      $('smart-parse-text').textContent = `已自动配好：${scene.minutes}分钟后 · ${LEVEL_TEXT[scene.level]}`;
      $('smart-parse-hint').hidden = false;
      $('step1-quick-save-btn').textContent = `就按 ${scene.minutes}分钟后（${LEVEL_TEXT[scene.level]}），直接记下`;
      $('step1-quick-save-btn').hidden = false;

      $('wizard-repeat-input').value = scene.repeat;
      $('wizard-interval-days').value = scene.intervalDays || 3;
      $('wizard-early-toggle').checked = Boolean(scene.earlyWarn);
      updateRepeatIntervalUI();
      selectWizardLevel(scene.level);
    });

    $('step1-quick-save-btn').addEventListener('click', () => {
      const val = $('wizard-title-input').value.trim();
      if (!val) {
        $('wizard-title-input').focus();
        return;
      }
      if (state.wizard.parsedDueAt && !state.wizard.userTouchedTime) {
        $('wizard-time-input').value = toDatetimeLocalValue(state.wizard.parsedDueAt);
      }
      saveWizardTask();
    });

    $('toggle-note-btn').addEventListener('click', () => {
      const input = $('wizard-note-input');
      input.hidden = !input.hidden;
      $('toggle-note-btn').textContent = input.hidden ? '+ 加备注或出门小清单（可选）' : '收起备注 / 清单';
      if (!input.hidden) input.focus();
    });

    $('step1-next-btn').addEventListener('click', () => {
      const val = $('wizard-title-input').value.trim();
      if (!val) {
        $('wizard-title-input').focus();
        return;
      }
      if (state.wizard.parsedDueAt && !state.wizard.userTouchedTime) {
        $('wizard-time-input').value = toDatetimeLocalValue(state.wizard.parsedDueAt);
        document.querySelectorAll('.time-preset').forEach((b) => b.classList.remove('active'));
      }
      setWizardStep(2);
    });

    $('wizard-title-input').addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        $('step1-next-btn').click();
      }
    });

    document.querySelectorAll('.time-preset').forEach((btn) => {
      btn.addEventListener('click', () => {
        const mins = Number(btn.getAttribute('data-preset-min') || 15);
        $('wizard-time-input').value = toDatetimeLocalValue(Date.now() + mins * 60 * 1000);
        state.wizard.userTouchedTime = true;
        document.querySelectorAll('.time-preset').forEach((b) => b.classList.remove('active'));
        btn.classList.add('active');
      });
    });

    $('wizard-time-input').addEventListener('change', () => {
      state.wizard.userTouchedTime = true;
      document.querySelectorAll('.time-preset').forEach((b) => b.classList.remove('active'));
    });

    $('wizard-repeat-input').addEventListener('change', updateRepeatIntervalUI);

    $('step2-next-btn').addEventListener('click', () => {
      if (!$('wizard-time-input').value) return;
      setWizardStep(3);
    });

    document.querySelectorAll('.level-card').forEach((card) => {
      card.addEventListener('click', (e) => {
        const previewBtn = e.target.closest('[data-preview-level]');
        const level = card.getAttribute('data-level-choice');
        selectWizardLevel(level);
        if (previewBtn) {
          e.stopPropagation();
          const sampleTitle = $('wizard-title-input').value.trim() || '试听提醒效果';
          const sampleNote = $('wizard-note-input').value.trim();
          triggerTaskReminder(
            {
              id: 'preview',
              title: sampleTitle,
              note: sampleNote || '这是一次试听预览',
              checklist: buildChecklistFromNote(sampleNote),
              dueAt: Date.now(),
              level
            },
            true,
            false
          );
        }
      });
    });

    $('step3-save-btn').addEventListener('click', saveWizardTask);

    $('step4-alarm-btn').addEventListener('click', () => {
      if (state.wizard.lastSavedTask) syncTaskToiPhoneAlarm(state.wizard.lastSavedTask);
      closeWizard();
    });

    $('step4-notify-btn').addEventListener('click', async () => {
      await requestNotificationPermission();
      closeWizard();
    });

    $('step4-ics-btn').addEventListener('click', () => {
      if (state.wizard.lastSavedTask) exportTasksToIcs([state.wizard.lastSavedTask], 'qinghuan-task.ics');
      closeWizard();
    });

    $('step4-finish-btn').addEventListener('click', closeWizard);

    // 设置抽屉
    $('open-settings-btn').addEventListener('click', () => {
      updateStandaloneUI();
      updateNotifyUI();
      $('settings-backdrop').hidden = false;
      syncModalOpenClass();
    });
    $('close-settings-btn').addEventListener('click', () => {
      $('settings-backdrop').hidden = true;
      syncModalOpenClass();
    });
    $('settings-backdrop').addEventListener('click', (e) => {
      if (e.target === $('settings-backdrop')) {
        $('settings-backdrop').hidden = true;
        syncModalOpenClass();
      }
    });

    $('ringtone-list').addEventListener('click', (e) => {
      const pill = e.target.closest('[data-ring]');
      if (!pill) return;
      state.settings.ringtone = pill.getAttribute('data-ring');
      saveSettings();
      syncSettingsUI();
      sound.unlock();
      sound.playCallCycle(state.settings.ringtone);
    });

    $('caller-name-input').addEventListener('input', (e) => {
      state.settings.callerName = e.target.value.trim() || '轻唤 · 重要来电';
      saveSettings();
    });

    $('voice-toggle').addEventListener('change', (e) => {
      state.settings.voiceEnabled = e.target.checked;
      $('voice-picker-box').hidden = !e.target.checked;
      saveSettings();
      if (e.target.checked) {
        sound.playSoftChime();
        sound.speakTask('敷完面膜去洗脸', 550);
      } else {
        sound.stopSpeech();
      }
    });

    $('voice-select').addEventListener('change', (e) => {
      state.settings.voiceURI = e.target.value || 'auto';
      saveSettings();
      sound.speakTask('敷完面膜去洗脸', 120);
    });

    $('voice-preview-btn').addEventListener('click', () => {
      sound.unlock();
      sound.playSoftChime();
      sound.speakTask('敷完面膜去洗脸', 550);
    });

    $('quiet-toggle').addEventListener('change', (e) => {
      state.settings.quietEnabled = e.target.checked;
      $('quiet-time-row').hidden = !e.target.checked;
      saveSettings();
    });

    $('quiet-start-input').addEventListener('change', (e) => {
      state.settings.quietStart = e.target.value || '23:00';
      saveSettings();
    });

    $('quiet-end-input').addEventListener('change', (e) => {
      state.settings.quietEnd = e.target.value || '07:30';
      saveSettings();
    });

    $('wakelock-toggle').addEventListener('change', (e) => {
      state.settings.keepAwake = e.target.checked;
      saveSettings();
      applyWakeLock(e.target.checked);
    });

    $('request-notify-btn').addEventListener('click', requestNotificationPermission);

    $('shortcut-name-input').addEventListener('input', (e) => {
      const val = e.target.value.trim() || '轻唤闹钟';
      state.settings.shortcutName = val;
      $('shortcut-name-preview').textContent = val;
      saveSettings();
    });

    $('test-shortcut-btn').addEventListener('click', () => {
      syncTaskToiPhoneAlarm({ title: '轻唤测试闹钟', dueAt: Date.now() + 2 * 60 * 1000 });
    });

    $('export-all-ics-btn').addEventListener('click', () => {
      exportTasksToIcs(state.tasks.filter((t) => !t.done), 'qinghuan-all.ics');
    });

    $('clear-done-btn').addEventListener('click', () => {
      state.tasks = state.tasks.filter((t) => !t.done);
      saveTasks();
      renderTasks();
      $('settings-backdrop').hidden = true;
    });

    $('backup-export-btn').addEventListener('click', exportBackupJson);
    $('backup-import-btn').addEventListener('click', () => $('backup-file-input').click());
    $('backup-file-input').addEventListener('change', (e) => {
      importBackupFile(e.target.files && e.target.files[0]);
      e.target.value = '';
    });

    // 提醒交互与弹窗内清单勾选
    $('call-checklist').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-alert-check-idx]');
      if (btn) toggleAlertChecklistItem(Number(btn.getAttribute('data-alert-check-idx')));
    });

    $('sms-checklist').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-alert-check-idx]');
      if (btn) toggleAlertChecklistItem(Number(btn.getAttribute('data-alert-check-idx')));
    });

    $('call-mute-btn').addEventListener('click', () => {
      sound.stopAll();
      $('call-mute-btn').textContent = '已静音';
      $('call-mute-btn').classList.add('muted');
      $('call-overlay').classList.add('is-muted');
    });

    $('call-snooze-btn').addEventListener('click', () => {
      $('call-snooze-options').hidden = !$('call-snooze-options').hidden;
    });

    $('call-snooze-options').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-call-snooze]');
      if (btn) snoozeActiveAlert(Number(btn.getAttribute('data-call-snooze') || 5));
    });

    $('call-answer-btn').addEventListener('click', completeActiveAlert);

    $('sms-mute-btn').addEventListener('click', () => {
      sound.stopAll();
      $('sms-mute-btn').textContent = '已静音';
    });
    $('sms-done-btn').addEventListener('click', completeActiveAlert);
    $('sms-snooze-5-btn').addEventListener('click', () => snoozeActiveAlert(5));
    $('sms-snooze-15-btn').addEventListener('click', () => snoozeActiveAlert(15));
    $('low-done-btn').addEventListener('click', completeActiveAlert);

    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible') {
        checkDueTasks();
        renderTasks();
        if (state.settings.keepAwake) applyWakeLock(true);
      }
    });
  }

  function registerSW() {
    if ('serviceWorker' in navigator && (location.protocol === 'https:' || location.hostname === 'localhost' || location.hostname === '127.0.0.1')) {
      navigator.serviceWorker.register('./sw.js').catch(() => {});
    }
  }

  function init() {
    loadState();
    updateTodayHeader();
    syncSettingsUI();
    updateStandaloneUI();
    updateAudioUI();
    bindEvents();
    renderTasks(true);
    registerSW();

    // 每秒检查到期与更新 1 小时内实时倒计时卡片
    setInterval(() => {
      checkDueTasks();
      updateUpcomingCard();
    }, 1000);

    // 每 15 秒刷新任务列表相对时间文案
    setInterval(() => {
      if (!state.activeAlertTask) renderTasks();
    }, 15000);
  }

  document.addEventListener('DOMContentLoaded', init);
})();
