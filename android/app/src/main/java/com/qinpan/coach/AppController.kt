package com.qinpan.coach

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.qinpan.coach.audio.PianoSound
import com.qinpan.coach.ble.BleDeviceItem
import com.qinpan.coach.ble.BleMidiManager
import com.qinpan.coach.ble.MidiNoteEvent
import com.qinpan.coach.core.Coach
import com.qinpan.coach.core.CoachReport
import com.qinpan.coach.core.MidiUtil
import com.qinpan.coach.core.Score
import com.qinpan.coach.core.ScoreEvent
import com.qinpan.coach.core.applyHand
import com.qinpan.coach.core.beatAtSec
import com.qinpan.coach.core.buildDisplayMusicXml
import com.qinpan.coach.core.extractMusicXmlText
import com.qinpan.coach.core.parseMusicXML
import com.qinpan.coach.core.parseScoreFile
import com.qinpan.coach.core.secAtBeats
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

data class MeasureLine(val beat: Double, val measure: Int?, var len: Double)
data class Flash(val midi: Int, val kind: String, val t0: Long)

class AppController(context: Context) {
    val appContext = context.applicationContext
    val sound = PianoSound(appContext)
    val ble = BleMidiManager(appContext)
    private val handler = Handler(Looper.getMainLooper())

    /* ------------------------------ 界面状态 ------------------------------ */
    var pieceTitle by mutableStateOf("还没有载入乐谱")
    var pieceMeta by mutableStateOf("支持 MusicXML 与 MIDI")
    var deviceName by mutableStateOf("未连接电钢琴")
    var ledState by mutableStateOf(0) // 0 灭 1 绿 2 红
    var handLabel by mutableStateOf("左右手：全部")
    var handEnabled by mutableStateOf(false)
    var rangeFromText by mutableStateOf("1")
    var rangeToText by mutableStateOf("1")
    var measureMin by mutableStateOf(1)
    var measureMax by mutableStateOf(1)
    var inputMode by mutableStateOf("touch") // ble / touch / keys
    var group by mutableStateOf(4)
    var soundEnabled by mutableStateOf(true)
    var volume by mutableStateOf(0.6f)
    var loop by mutableStateOf(false)
    var strict by mutableStateOf(true)

    var accNum by mutableStateOf("—")
    var accCap by mutableStateOf("准确率")
    var mCorrect by mutableStateOf("0")
    var mWrong by mutableStateOf("0")
    var mMissed by mutableStateOf("0")
    var mProgress by mutableStateOf("0 / 0")
    var hudMeasure by mutableStateOf("")
    var hudHint by mutableStateOf("")
    var progressPct by mutableStateOf(0f)

    var toastMsg by mutableStateOf<String?>(null)
    var showReport by mutableStateOf(false)
    var report by mutableStateOf<CoachReport?>(null)
    var reportSubTitle by mutableStateOf("")
    var soundSrc by mutableStateOf("正在载入钢琴采样…")

    var playBtnText by mutableStateOf("播放")
    var playStopEnabled by mutableStateOf(false)
    var playHint by mutableStateOf("导入谱子后，可以在这里自动演奏一遍。")
    var playHintClickable by mutableStateOf(false)
    var playFill by mutableStateOf(0f)
    var playTime by mutableStateOf("0:00 / 0:00")
    var playSpeed by mutableStateOf(1.0f)

    var bleDialogOpen by mutableStateOf(false)
    var bleDevices by mutableStateOf<List<BleDeviceItem>>(emptyList())
    var bleScanning by mutableStateOf(false)
    var bleConnecting by mutableStateOf(false)
    var bleConnectedDevice by mutableStateOf<String?>(null)
    var hasLastBle by mutableStateOf(false)
    var lastBleName by mutableStateOf<String?>(null)
    var hasScore by mutableStateOf(false)
    var playEnabled by mutableStateOf(false)
    var textFieldFocused by mutableStateOf(false)

    /* ------------------------------ 引擎状态 ------------------------------ */
    var rawScore: Score? = null
    var score: Score? = null
    var scoreXml by mutableStateOf<String?>(null)
    private var fallbackXml: String? = null
    var hand: String = "all"
    var userChoseMode: Boolean = false
    var coach: Coach? = null
    var measureLines: List<MeasureLine> = emptyList()
    var viewBeat: Double = 0.0
    var targetBeat: Double = 0.0
    val flashes = ArrayList<Flash>()
    val pressed = HashSet<Int>()
    var autoPressed: Set<Int> = emptySet()
    var rangeFrom: Int = 1
    var rangeTo: Int = 1
    var finishedHandled: Boolean = false

    var onNeedPermission: (() -> Unit)? = null
    private var toastRunnable: Runnable? = null

    /* ------------------------------ 自动弹奏状态 ------------------------------ */
    private var pbLoaded = false
    private var pbActive = false
    private var pbPlaying = false
    private var pbFinished = false
    private var pbSpeed = 1.0
    private class PbNote(
        val midi: Int, val beat: Double, val dur: Double,
        val startSec: Double, val endSec: Double,
        val measure: Int?, val segBeats: List<Double>
    )
    private var pbNotes = emptyList<PbNote>()
    private var pbStartBeat = 0.0
    private var pbStartSec = 0.0
    private var pbEndSec = 0.0
    private var pbBaseSec = 0.0
    private var pbBaseAudio = 0.0
    private var pbNextIndex = 0
    private var pbScheduledUntil = 0.0
    private var pbStopSec: Double? = null
    private var pbLastUI = 0L
    private var lastFrameMs = 0L

    /* ------------------------------ 键盘输入 ------------------------------ */
    private val groupWhite = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    private val groupKey = mapOf('a' to 0, 's' to 1, 'd' to 2, 'f' to 3, 'g' to 4, 'h' to 5, 'j' to 6)
    private val heldKeys = HashMap<Char, Int>()

    init {
        sound.onSourceChanged = {
            handler.post { soundSrc = sound.sourceLabel() }
        }
        soundSrc = sound.sourceLabel()

        ble.onNote = { ev -> handleBleNote(ev) }
        ble.onStatus = { text, kind ->
            deviceName = text
            ledState = kind
            bleConnecting = kind == 0 && text.startsWith("正在连接")
            if (kind == 2 && text.contains("权限")) {
                // 权限提示由对话框展示
            }
        }
        ble.onDevices = { bleDevices = it }
        ble.onScanning = { bleScanning = it }
        ble.onConnectionChanged = { ok, name ->
            bleConnectedDevice = if (ok) name else null
            hasLastBle = ble.hasLastDevice()
            lastBleName = ble.lastDeviceName()
            if (ok) {
                bleDialogOpen = false
                if (!userChoseMode) setMode("ble", false)
                sound.allOff()
            } else if (inputMode == "ble" && !userChoseMode) {
                setMode("touch", false)
            }
        }
        ble.onMessage = { msg -> toast(msg, 2400) }
        hasLastBle = ble.hasLastDevice()
        lastBleName = ble.lastDeviceName()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        ble.stopScan()
        ble.disconnect()
        sound.release()
    }

    /* ------------------------------ 提示 / 状态 ------------------------------ */

    fun toast(msg: String, ms: Int = 1800) {
        toastMsg = msg
        toastRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { toastMsg = null }
        toastRunnable = r
        handler.postDelayed(r, ms.toLong())
    }

    private fun handleBleNote(ev: MidiNoteEvent) {
        if (inputMode != "ble") return
        if (ev.isOn) noteOn(ev.midi, ev.velocity, ev.timeMs) else noteOff(ev.midi)
    }

    /* ------------------------------ 载入乐谱 ------------------------------ */

    fun loadScoreFromBytes(bytes: ByteArray, fileName: String) {
        try {
            val s = parseScoreFile(bytes, fileName)
            scoreXml = extractMusicXmlText(bytes, fileName)
            loadScore(s)
            toast("已载入 ${s.events.size} 个和弦位置")
        } catch (e: Exception) {
            toast(e.message ?: "载入失败", 4000)
        }
    }

    fun currentSheetMeasure(): Int {
        val m = coach?.currentEvent()?.measure
        if (m != null && m > 0) return m
        return measureMin.coerceAtLeast(1)
    }

    // 供 OSMD 逐音符光标使用："cursorBeat|onset@midi@measure;...|measure"
    // 第二段包含此刻所有正在发声的音符（各带自己的起拍，延音线按当前段落取符头）
    private fun fmtBeat(b: Double): String = (Math.round(b * 1000) / 1000.0).toString()

    private fun measureAtBeat(beat: Double): Int {
        val c = coach ?: return measureMin
        var m: Int? = null
        for (ev in c.active) {
            if (ev.beats <= beat + 1e-3) m = ev.measure else break
        }
        if (m != null && m > 0) return m
        return c.active.firstOrNull { it.beats >= beat - 1e-3 }?.measure
            ?: c.active.firstOrNull()?.measure ?: measureMin
    }

    private fun soundingItemsAt(beat: Double): List<Triple<Double, Int, Int>> {
        val out = ArrayList<Triple<Double, Int, Int>>()
        val seen = HashSet<String>()
        for (n in pbNotes) {
            if (n.beat > beat + 0.001 || beat >= n.beat + n.dur - 0.001) continue
            var seg = n.beat
            for (s in n.segBeats) if (s <= beat + 0.001) seg = s
            val key = fmtBeat(seg) + "|" + n.midi
            if (seen.add(key)) out.add(Triple(seg, n.midi, n.measure ?: 0))
        }
        return out
    }

    fun currentSheetState(): String? {
        val c = coach ?: return null
        if (pbActive || pbFinished) {
            val beat = if (pbFinished) {
                c.active.lastOrNull()?.beats ?: 0.0
            } else {
                beatAtSec(currentSec(), score?.tempos)
            }
            val items = if (pbFinished) emptyList() else soundingItemsAt(beat)
            val measure = if (pbFinished) (c.active.lastOrNull()?.measure ?: measureMin) else measureAtBeat(beat)
            val bStr = fmtBeat(beat)
            val itemsStr = items.joinToString(";") { "${fmtBeat(it.first)}@${it.second}@${it.third}" }
            return "$bStr|$itemsStr|$measure"
        }
        val ev = c.currentEvent() ?: c.active.lastOrNull() ?: return null
        val bStr = fmtBeat(ev.beats)
        val m = ev.measure ?: 0
        val itemsStr = ev.midis.joinToString(";") { "$bStr@$it@$m" }
        return "$bStr|$itemsStr|$m"
    }

    fun getOrBuildFallbackXml(): String {
        fallbackXml?.let { return it }
        val s = rawScore ?: return ""
        val xml = try {
            buildDisplayMusicXml(s)
        } catch (e: Exception) {
            ""
        }
        fallbackXml = xml
        return xml
    }

    private fun loadScore(s: Score) {
        rawScore = s
        fallbackXml = null
        hand = "all"
        handLabel = "左右手：全部"
        score = s
        rangeFrom = s.measureMin
        rangeTo = s.measureMax
        pieceTitle = s.title.ifEmpty { "未命名乐谱" }
        pieceMeta = if (s.source == "midi") "MIDI" else "MusicXML"
        rangeFromText = rangeFrom.toString()
        rangeToText = rangeTo.toString()
        measureMin = s.measureMin
        measureMax = s.measureMax
        hasScore = true
        handEnabled = s.staves.size >= 2
        rebuild(true)
    }

    private fun rebuild(resetPosition: Boolean) {
        val s = score ?: return
        buildMeasureLines()
        val c = Coach(s, strict = strict)
        val fromIdx = firstEventIndexInMeasure(rangeFrom)
        val toIdx = lastEventIndexInMeasure(rangeTo)
        c.setRange(fromIdx, toIdx)
        coach = c
        finishedHandled = false
        flashes.clear()
        if (resetPosition) {
            val first = c.active.firstOrNull()
            viewBeat = first?.beats ?: 0.0
            targetBeat = viewBeat
        }
        updateStats()
        playbackLoad()
    }

    private fun buildMeasureLines() {
        val s = score ?: return
        val ev = s.events
        val lines = ArrayList<MeasureLine>()
        var prev: Int? = null
        var hasPrev = false
        for (e in ev) {
            val m = e.measure
            if (!hasPrev || m != prev) {
                lines.add(MeasureLine(e.beats, m, 0.0))
                prev = m
                hasPrev = true
            }
        }
        for (j in lines.indices) {
            if (j + 1 < lines.size) {
                lines[j].len = lines[j + 1].beat - lines[j].beat
            } else {
                val sig = if (s.timeSigs.isNotEmpty()) s.timeSigs[0] else null
                val len = if (sig != null) sig.num * (4.0 / sig.den) else 4.0
                lines[j].len = max(1.0, len)
            }
        }
        measureLines = lines
    }

    private fun beatsPerMeasureAt(beat: Double): Int {
        val sigs = score?.timeSigs ?: return 4
        if (sigs.isEmpty()) return 4
        var chosen = sigs[0]
        for (sig in sigs) if (sig.beats <= beat + 1e-9) chosen = sig
        return max(1.0, chosen.num * (4.0 / chosen.den)).toInt().coerceAtLeast(1)
    }

    private fun firstEventIndexInMeasure(m: Int): Int {
        val ev = score?.events ?: return 0
        for (i in ev.indices) {
            val em = ev[i].measure
            if (em != null && em >= m) return i
        }
        return 0
    }

    private fun lastEventIndexInMeasure(m: Int): Int {
        val ev = score?.events ?: return 0
        val last = ev.size - 1
        for (i in ev.size - 1 downTo 0) {
            val em = ev[i].measure
            if (em != null && em <= m) return i
        }
        return last
    }

    /* ------------------------------ 统计 ------------------------------ */

    fun updateStats() {
        val c = coach ?: return
        val st = c.stats
        val acc = if (st.total > 0) (st.correct.toDouble() / st.total * 100).roundToInt() else 0
        accNum = if (st.total > 0) acc.toString() else "—"
        accCap = "准确率"
        mCorrect = st.correct.toString()
        mWrong = st.wrong.toString()
        mMissed = st.missed.toString()
        mProgress = "${c.p} / ${c.active.size}"
        progressPct = if (c.active.isNotEmpty()) c.p.toFloat() / c.active.size else 0f

        val cur = c.currentEvent()
        if (cur != null) {
            hudMeasure = "第 ${cur.measure} 小节"
            var hint = cur.midis.joinToString("  ") { MidiUtil.midiToName(it) }
            if (inputMode == "keys" && cur.midis.isNotEmpty()) {
                val gb = groupBase()
                val outLo = cur.midis.min() < gb
                val outHi = cur.midis.max() > gb + 11
                if (outLo || outHi) {
                    val need = if (outLo) max(0, floor(cur.midis.min() / 12.0).toInt() - 1)
                    else max(0, floor(cur.midis.max() / 12.0).toInt() - 1)
                    hint += "　·　按 $need 换组"
                }
            }
            hudHint = hint
        } else {
            hudMeasure = "已到结尾"
            hudHint = ""
        }
    }

    /* ------------------------------ 判定入口 ------------------------------ */

    fun noteOn(midi: Int, velocity: Int, timeOverrideMs: Double? = null) {
        if (pbActive) return
        pressed.add(midi)
        if (inputMode != "ble") sound.play(midi, velocity)
        val c = coach ?: return
        val res = c.noteOn(midi, timeOverrideMs ?: SystemClock.uptimeMillis().toDouble())
        val now = SystemClock.uptimeMillis()
        flashes.add(Flash(midi, if (res.type == "hit" || res.type == "jump") "good" else "bad", now))
        val cur = c.currentEvent()
        if (cur != null) targetBeat = cur.beats
        else if (c.active.isNotEmpty()) targetBeat = c.active.last().beats
        updateStats()
        if (c.finished && !finishedHandled) onPassEnd()
    }

    fun noteOff(midi: Int) {
        pressed.remove(midi)
        if (inputMode != "ble") sound.noteOff(midi)
    }

    private fun onPassEnd() {
        finishedHandled = true
        val c = coach ?: return
        val r = c.passResult()
        if (loop) {
            toast("第 ${c.passes} 遍 · ${r.accuracy}%", 1600)
            handler.postDelayed({
                if (coach === c) {
                    c.reset()
                    finishedHandled = false
                    val first = c.active.firstOrNull()
                    targetBeat = first?.beats ?: 0.0
                    viewBeat = targetBeat
                    updateStats()
                }
            }, 1100)
            return
        }
        showReport(r)
    }

    fun showReport(r: CoachReport) {
        report = r
        reportSubTitle = "${score?.title ?: ""}　第 $rangeFrom–$rangeTo 小节"
        showReport = true
    }

    fun hideReport() {
        showReport = false
    }

    fun restart() {
        if (pbLoaded) playbackStop(true)
        hideReport()
        val c = coach ?: return
        c.reset()
        finishedHandled = false
        val first = c.active.firstOrNull()
        targetBeat = first?.beats ?: 0.0
        viewBeat = targetBeat
        updateStats()
    }

    fun skipCurrent() {
        val c = coach ?: return
        c.skipCurrent()
        val cur = c.currentEvent()
        targetBeat = cur?.beats ?: targetBeat
        updateStats()
        if (c.finished && !finishedHandled) onPassEnd()
    }

    /* ------------------------------ 输入方式 / 组 ------------------------------ */

    fun setMode(mode: String, byUser: Boolean) {
        if (byUser) userChoseMode = true
        inputMode = mode
        releaseHeldKeys()
        pressed.clear()
        sound.allOff()
        if (coach != null) updateStats()
    }

    fun groupBase(): Int = (group + 1) * 12

    fun groupLabel(): String = MidiUtil.midiToName(groupBase()) + "–" + MidiUtil.midiToName(groupBase() + 11)

    fun updateGroup(g: Int) {
        val clamped = g.coerceIn(0, 9)
        if (clamped == group) return
        group = clamped
        if (coach != null) updateStats()
    }

    private fun releaseHeldKeys() {
        for (m in heldKeys.values.toList()) noteOff(m)
        heldKeys.clear()
    }

    /* ------------------------------ 物理键盘 ------------------------------ */

    fun onSpaceKey(down: Boolean) {
        if (inputMode == "touch" || inputMode == "keys") {
            sound.setPedal(down)
        }
    }

    fun onDigitKey(d: Int) {
        if (inputMode == "touch" || inputMode == "keys") updateGroup(d)
    }

    fun onLetterKey(k: Char, shift: Boolean, down: Boolean) {
        if (inputMode != "keys") return
        val key = k.lowercaseChar()
        if (!groupKey.containsKey(key)) return
        if (down) {
            if (heldKeys.containsKey(key)) return
            val midi = groupBase() + groupWhite[groupKey[key]!!] + if (shift) 1 else 0
            if (midi < 0 || midi > 127) return
            heldKeys[key] = midi
            noteOn(midi, humanVelocity(90))
        } else {
            val midi = heldKeys.remove(key) ?: return
            noteOff(midi)
        }
    }

    private fun humanVelocity(base: Int): Int {
        return (base + (Random.nextDouble() - 0.5) * 10).roundToInt().coerceIn(1, 127)
    }

    /* ------------------------------ 音效 / 练习设置 ------------------------------ */

    fun updateSoundEnabled(on: Boolean) {
        soundEnabled = on
        sound.changeEnabled(on)
    }

    fun updateVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        sound.updateVolume(volume)
    }

    fun updateLoop(on: Boolean) {
        loop = on
    }

    fun updateStrict(on: Boolean) {
        strict = on
        coach?.strict = on
    }

    fun onRangeFromChange(v: String) {
        rangeFromText = v
        applyRangeIfValid()
    }

    fun onRangeToChange(v: String) {
        rangeToText = v
        applyRangeIfValid()
    }

    fun applyRangeIfValid() {
        val s = score ?: return
        var from = rangeFromText.trim().toIntOrNull() ?: return
        var to = rangeToText.trim().toIntOrNull() ?: return
        if (from !in s.measureMin..s.measureMax) return
        if (to !in s.measureMin..s.measureMax) return
        if (to < from) {
            val t = from; from = to; to = t
        }
        if (from == rangeFrom && to == rangeTo) return
        rangeFrom = from
        rangeTo = to
        hideReport()
        rebuild(true)
    }

    /* ------------------------------ 左右手 ------------------------------ */

    fun cycleHand() {
        if (!handEnabled) return
        val order = listOf("all", "right", "left")
        val next = order[(order.indexOf(hand) + 1) % order.size]
        switchHand(next)
    }

    fun switchHand(h: String): Boolean {
        val raw = rawScore ?: return false
        if (raw.staves.size < 2) return false
        hand = h
        handLabel = "左右手：" + when (h) {
            "right" -> "右手"
            "left" -> "左手"
            else -> "全部"
        }
        val s = applyHand(raw, h)
        score = s
        rangeFrom = s.measureMin
        rangeTo = s.measureMax
        rangeFromText = rangeFrom.toString()
        rangeToText = rangeTo.toString()
        measureMin = s.measureMin
        measureMax = s.measureMax
        hideReport()
        rebuild(true)
        updateStats()
        return true
    }

    /* ------------------------------ 示例谱 ------------------------------ */

    private fun demoScoreXml(): String {
        fun note(name: String, dur: Int, staff: Int, isChord: Boolean): String {
            val m = Regex("^([A-G])(#|b)?(\\d)$").find(name)!!
            val alter = when (m.groupValues[2]) {
                "#" -> 1
                "b" -> -1
                else -> 0
            }
            val type = if (dur >= 4) "whole" else if (dur >= 2) "half" else "quarter"
            return "<note>" + (if (isChord) "<chord/>" else "") +
                "<pitch><step>${m.groupValues[1]}</step>" +
                (if (alter != 0) "<alter>$alter</alter>" else "") +
                "<octave>${m.groupValues[3]}</octave></pitch>" +
                "<duration>$dur</duration><voice>1</voice>" +
                "<type>$type</type>" +
                "<staff>$staff</staff></note>"
        }

        class Bar(val mel: List<Pair<String, Int>>, val bass: String)
        val bars = listOf(
            Bar(listOf("C4" to 1, "C4" to 1, "G4" to 1, "G4" to 1), "C3"),
            Bar(listOf("A4" to 1, "A4" to 1, "G4" to 2), "F3"),
            Bar(listOf("F4" to 1, "F4" to 1, "E4" to 1, "E4" to 1), "C3"),
            Bar(listOf("D4" to 1, "D4" to 1, "C4" to 2), "G2"),
            Bar(listOf("G4" to 1, "G4" to 1, "F4" to 1, "F4" to 1), "C3"),
            Bar(listOf("E4" to 1, "E4" to 1, "D4" to 2), "F3"),
            Bar(listOf("G4" to 1, "G4" to 1, "F4" to 1, "F4" to 1), "C3"),
            Bar(listOf("E4" to 1, "E4" to 1, "D4" to 2), "G2")
        )
        val body = bars.mapIndexed { i, bar ->
            val mel = bar.mel.joinToString("") { note(it.first, it.second, 1, false) }
            val bass = note(bar.bass, 4, 2, false)
            "<measure number=\"${i + 1}\">" +
                (if (i == 0) "<attributes><divisions>1</divisions>" +
                    "<time><beats>4</beats><beat-type>4</beat-type></time>" +
                    "<clef><sign>G</sign><line>2</line></clef></attributes>" else "") +
                mel + "<backup><duration>4</duration></backup>" + bass +
                "</measure>"
        }.joinToString("")

        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<score-partwise version=\"3.1\">" +
            "<work><work-title>小星星（左右手示例）</work-title></work>" +
            "<part-list><score-part id=\"P1\"><part-name>Piano</part-name></score-part></part-list>" +
            "<part id=\"P1\">$body</part></score-partwise>"
    }

    fun loadDemo() {
        try {
            val xml = demoScoreXml()
            val s = parseMusicXML(xml, "小星星")
            scoreXml = xml
            loadScore(s)
            val noPiano = inputMode != "ble" && s.staves.size >= 2
            if (noPiano) switchHand("right")
            toast(
                if (noPiano) {
                    if (inputMode == "keys") "没接琴，已切到右手：用 A S D F G H J 弹旋律"
                    else "没接琴，已切到右手：点屏幕上的琴键弹旋律"
                } else "示例已载入，从 C4 开始弹",
                if (noPiano) 6000 else 1800
            )
        } catch (e: Exception) {
            toast("示例载入失败：${e.message}", 4000)
        }
    }

    /* ------------------------------ 触屏按键 ------------------------------ */

    fun releaseTouchNote(midi: Int) {
        noteOff(midi)
    }

    /* ------------------------------ 自动弹奏 ------------------------------ */

    private fun fmtTime(sec: Double): String {
        val s = max(0.0, sec).roundToInt()
        val m = s / 60
        val r = s % 60
        return "$m:" + (if (r < 10) "0$r" else "$r")
    }

    private fun buildNotes(): Boolean {
        val notes = ArrayList<PbNote>()
        val c = coach ?: return false
        val s = score ?: return false
        if (c.active.isEmpty()) return false
        val tempos = s.tempos
        for (ev in c.active) {
            val durMap = HashMap<Int, Double>()
            val segMap = HashMap<Int, List<Double>>()
            for (n in ev.notes) {
                if (n.midi <= 0) continue
                if (n.durBeats >= (durMap[n.midi] ?: 0.0)) {
                    durMap[n.midi] = n.durBeats
                    val segs = ArrayList<Double>(n.tieOffsets.size + 1)
                    segs.add(n.startBeats)
                    for (off in n.tieOffsets) segs.add(n.startBeats + off)
                    segMap[n.midi] = segs
                }
            }
            for (m in ev.midis) {
                val d = max(0.05, durMap[m] ?: ev.durBeats.takeIf { it > 0.0 } ?: 0.25)
                notes.add(
                    PbNote(
                        m, ev.beats, d,
                        secAtBeats(ev.beats, tempos),
                        secAtBeats(ev.beats + d, tempos),
                        ev.measure,
                        segMap[m] ?: listOf(ev.beats)
                    )
                )
            }
        }
        notes.sortWith(compareBy<PbNote> { it.startSec }.thenBy { it.midi })
        if (notes.isEmpty()) return false
        pbNotes = notes
        pbStartBeat = notes[0].beat
        pbStartSec = notes[0].startSec
        var endB = pbStartBeat
        var endS = pbStartSec
        for (n in notes) {
            if (n.beat + n.dur > endB) endB = n.beat + n.dur
            if (n.endSec > endS) endS = n.endSec
        }
        if (!(endS > pbStartSec)) endS = pbStartSec + 0.5
        pbEndSec = endS
        return true
    }

    private fun currentSec(): Double {
        if (!pbPlaying) return pbBaseSec
        var s = pbBaseSec + max(0.0, sound.now() - pbBaseAudio) * pbSpeed
        if (s < pbStartSec) s = pbStartSec
        if (s > pbEndSec) s = pbEndSec
        return s
    }

    private fun autoVelocity(): Int = (88 + Random.nextDouble() * 5).roundToInt()

    private fun markAuto(ev: ScoreEvent) {
        ev.remaining.clear()
        ev.status = "hit"
        ev.hits = ev.midis.size
        ev.hitTime = SystemClock.uptimeMillis().toDouble()
        ev.missedList = null
        val now = SystemClock.uptimeMillis()
        for (m in ev.midis) flashes.add(Flash(m, "good", now))
    }

    private fun syncCoach(sec: Double) {
        val c = coach ?: return
        val s = score ?: return
        val beat = beatAtSec(sec, s.tempos)
        val evs = c.active
        var p = 0
        while (p < evs.size && evs[p].beats < beat - 1e-6) p++
        for (i in evs.indices) {
            val ev = evs[i]
            if (i < p) {
                ev.remaining.clear()
                ev.status = "hit"
                ev.hits = ev.midis.size
                ev.missedList = null
            } else {
                ev.status = "pending"
                ev.remaining = ev.midis.toHashSet()
                ev.hits = 0
                ev.hitTime = null
                ev.missedList = null
            }
        }
        c.p = p
        c.finished = p >= evs.size
        viewBeat = beat
        targetBeat = beat
        c.recountStatsFromCurrent()
        updateStats()
    }

    private fun scheduleSustained(fromSec: Double) {
        // 跳到/恢复到长音中间时，把正在延续的音按剩余时值重新弹出
        for (n in pbNotes) {
            if (n.startSec < fromSec - 0.02 && n.endSec > fromSec + 0.02) {
                val dur = (n.endSec - fromSec) / pbSpeed
                sound.playAt(n.midi, autoVelocity(), pbBaseAudio, dur)
            }
        }
    }

    private fun advanceVisual(beat: Double) {
        val c = coach ?: return
        val evs = c.active
        while (c.p < evs.size && evs[c.p].beats <= beat + 0.001) {
            markAuto(evs[c.p])
            c.p++
        }
        if (c.p >= evs.size) c.finished = true
    }

    private fun autoPressedAt(beat: Double): Set<Int> {
        val map = HashSet<Int>()
        for (n in pbNotes) {
            if (n.beat <= beat + 0.001 && beat < n.beat + n.dur - 0.001) map.add(n.midi)
        }
        return map
    }

    private fun playbackUpdateUI() {
        val total = max(0.0, pbEndSec - pbStartSec)
        val cur = if (pbActive) max(0.0, currentSec() - pbStartSec)
        else if (pbFinished) total
        else max(0.0, pbBaseSec - pbStartSec)
        val frac = if (total > 0) min(1.0, cur / total) else 0.0
        playFill = frac.toFloat()
        playTime = fmtTime(cur) + " / " + fmtTime(total)
        playBtnText = when {
            pbPlaying -> "暂停"
            pbActive -> "继续"
            pbFinished -> "重新播放"
            else -> "播放"
        }
        playStopEnabled = pbActive || pbFinished
        var handNote = ""
        if (pbLoaded && hand != "all") {
            handNote = " 当前只播放" + (if (hand == "right") "右手" else "左手") + "；点这里改为双手。"
        }
        playHint = when {
            !pbLoaded -> "导入谱子后，可以在这里自动演奏一遍。"
            pbPlaying -> "自动弹奏中，音符会跟着谱子下落。"
            pbActive -> "已暂停，按「继续」接着弹。"
            pbFinished -> "播放结束，按「重新播放」再来一遍。"
            else -> "按「播放」跟着谱子自动演奏。"
        } + handNote
        playHintClickable = handNote.isNotEmpty()
    }

    private fun playbackUpdateHud() {
        val c = coach ?: return
        val sec = currentSec()
        val beat = beatAtSec(sec, score?.tempos)
        val measure = measureAtBeat(beat)
        hudMeasure = "第 $measure 小节 · 自动弹奏"
        hudHint = if (pbPlaying) "播放中" else "已暂停"
        accNum = "—"
        accCap = if (pbPlaying) "自动弹奏中" else "已暂停"
        mCorrect = "—"
        mWrong = "—"
        mMissed = "—"
        mProgress = "${min(c.p, c.active.size)} / ${max(1, c.active.size)}"
        val total = pbEndSec - pbStartSec
        progressPct = if (total > 1e-6) ((sec - pbStartSec) / total).coerceIn(0.0, 1.0).toFloat() else 0f
    }

    private fun schedule() {
        if (!pbPlaying) return
        val s = score ?: return
        if (pbNotes.isEmpty()) return
        val now = currentSec()
        if (now >= pbEndSec - 1e-4) {
            if (loop) playbackLoop() else playbackFinish()
            return
        }
        val horizon = min(pbEndSec, now + max(0.08, 0.28 * pbSpeed))
        while (pbNextIndex < pbNotes.size && pbNotes[pbNextIndex].startSec <= horizon) {
            val n = pbNotes[pbNextIndex++]
            val stopAt = pbStopSec
            if (stopAt != null && n.startSec >= stopAt - 0.001) continue
            if (n.startSec < pbScheduledUntil - 0.02) continue
            if (n.startSec < now - 0.05) continue
            val whenSec = pbBaseAudio + (n.startSec - pbBaseSec) / pbSpeed
            val dur = (n.endSec - n.startSec) / pbSpeed
            sound.playAt(n.midi, autoVelocity(), whenSec, dur)
        }
        pbScheduledUntil = horizon
    }

    private fun resetSchedule(sec: Double) {
        pbScheduledUntil = sec - 0.001
        pbNextIndex = 0
        while (pbNextIndex < pbNotes.size && pbNotes[pbNextIndex].startSec < sec - 0.02) pbNextIndex++
    }

    private fun startClock(fromSec: Double): Boolean {
        pbBaseSec = fromSec
        pbBaseAudio = sound.now() + 0.08
        resetSchedule(fromSec)
        syncCoach(fromSec)
        autoPressed = autoPressedAt(beatAtSec(fromSec, score?.tempos))
        flashes.clear()
        scheduleSustained(fromSec)
        pbPlaying = true
        pbActive = true
        pbFinished = false
        playbackUpdateUI()
        playbackUpdateHud()
        return true
    }

    fun playbackToggle() {
        if (!pbLoaded) return
        if (pbPlaying) {
            playbackPause()
            return
        }
        if (!pbActive || pbFinished) {
            releaseHeldKeys()
            pressed.clear()
            sound.allOff()
            sound.setPedal(false)
            coach?.reset()
            pbStopSec = null
            val from = if (pbFinished) pbStartSec else if (pbBaseSec > pbStartSec) pbBaseSec else pbStartSec
            if (!startClock(from)) return
        } else {
            if (!startClock(pbBaseSec)) return
        }
        schedule()
    }

    private fun playbackPause() {
        if (!pbPlaying) return
        pbBaseSec = currentSec()
        pbPlaying = false
        sound.cancelAuto()
        autoPressed = emptySet()
        syncCoach(pbBaseSec)
        playbackUpdateUI()
        playbackUpdateHud()
    }

    fun playbackStop(alsoResetCoach: Boolean = true) {
        pbPlaying = false
        pbActive = false
        pbFinished = false
        pbStopSec = null
        sound.cancelAuto()
        sound.setPedal(false)
        autoPressed = emptySet()
        flashes.clear()
        pbBaseSec = pbStartSec
        resetSchedule(pbStartSec)
        viewBeat = pbStartBeat
        targetBeat = pbStartBeat
        if (alsoResetCoach) {
            coach?.let { it.reset(); updateStats() }
        }
        playbackUpdateUI()
    }

    private fun playbackFinish() {
        if (!pbPlaying && pbFinished) return
        pbPlaying = false
        pbActive = false
        pbFinished = true
        pbStopSec = null
        sound.setPedal(false)
        coach?.let {
            syncCoach(pbEndSec)
            it.p = it.active.size
            it.finished = true
            playbackUpdateHud()
        }
        autoPressed = emptySet()
        hudMeasure = "自动弹奏结束"
        hudHint = ""
        accCap = "播放结束"
        accNum = "—"
        progressPct = 1f
        playFill = 1f
        val t = fmtTime(pbEndSec - pbStartSec)
        playTime = "$t / $t"
        playbackUpdateUI()
        toast("自动弹奏结束", 1800)
    }

    private fun playbackLoop() {
        sound.cancelAuto()
        flashes.clear()
        coach?.reset()
        pbStopSec = null
        startClock(pbStartSec)
        schedule()
    }

    // 点击谱面某小节：从这一小节起弹，到小节末尾自动停止
    fun requestPlayMeasure(measure: Int) {
        handler.post { playMeasureOnce(measure) }
    }

    private fun playMeasureOnce(measure: Int) {
        if (!pbLoaded) return
        val inMeasure = pbNotes.filter { it.measure == measure }
        if (inMeasure.isEmpty()) {
            toast("这一小节没有可弹奏的音符", 1600)
            return
        }
        val segStartSec = inMeasure.minOf { it.startSec }
        val maxEndSec = inMeasure.maxOf { it.endSec }
        val lastBeatInMeasure = inMeasure.maxOf { it.beat }
        val nextBoundarySec = pbNotes.filter { it.beat > lastBeatInMeasure + 1e-6 }.minOfOrNull { it.startSec }
        val stopSec = if (nextBoundarySec != null && nextBoundarySec <= maxEndSec + 1e-3) {
            max(segStartSec + 0.05, nextBoundarySec - 0.01)
        } else {
            max(segStartSec + 0.05, maxEndSec)
        }
        releaseHeldKeys()
        pressed.clear()
        sound.cancelAuto()
        sound.setPedal(false)
        autoPressed = emptySet()
        flashes.clear()
        finishedHandled = false
        pbStopSec = stopSec
        if (!startClock(segStartSec)) return
        schedule()
        playbackUpdateUI()
        playbackUpdateHud()
    }

    private fun stopAtSegment(sec: Double) {
        pbBaseSec = sec
        pbPlaying = false
        pbStopSec = null
        sound.cancelAuto()
        autoPressed = emptySet()
        syncCoach(sec)
        playbackUpdateUI()
        playbackUpdateHud()
    }

    fun playbackSeek(f: Float) {
        if (!pbLoaded) return
        val frac = f.coerceIn(0f, 1f).toDouble()
        val target = pbStartSec + (pbEndSec - pbStartSec) * frac
        releaseHeldKeys()
        pressed.clear()
        sound.cancelAuto()
        sound.setPedal(false)
        autoPressed = emptySet()
        flashes.clear()
        finishedHandled = false
        pbStopSec = null
        // 点击进度条：跳到该处并立即从该处开始弹奏
        if (!startClock(target)) return
        schedule()
        playbackUpdateUI()
        playbackUpdateHud()
    }

    private fun playbackLoad() {
        playbackStop(false)
        pbStopSec = null
        pbLoaded = buildNotes()
        playEnabled = pbLoaded
        pbFinished = false
        pbActive = false
        pbBaseSec = pbStartSec
        coach?.reset()
        viewBeat = pbStartBeat
        targetBeat = pbStartBeat
        playbackUpdateUI()
        if (score != null) updateStats()
    }

    fun updatePlaySpeed(s: Float) {
        if (!(s > 0f) || abs(s - pbSpeed.toFloat()) < 1e-4f) return
        val cur = if (pbActive) currentSec() else pbBaseSec
        pbSpeed = s.toDouble()
        playSpeed = s
        if (pbPlaying) {
            sound.cancelAuto()
            if (!startClock(cur)) return
            schedule()
        } else {
            pbBaseSec = cur
        }
        playbackUpdateUI()
    }

    fun switchHandAllFromHint() {
        if (hand == "all") return
        val raw = rawScore ?: return
        if (raw.staves.size < 2) return
        val from = rangeFrom
        val to = rangeTo
        switchHand("all")
        if (from != rangeFrom || to != rangeTo) {
            val s = score ?: return
            val lo = s.measureMin
            val hi = s.measureMax
            val f = max(lo, min(from, hi))
            val t = max(lo, min(to, hi))
            if (t >= f) {
                rangeFrom = f
                rangeTo = t
                rangeFromText = f.toString()
                rangeToText = t.toString()
                rebuild(true)
            }
        }
    }

    private fun playbackFrame() {
        if (!pbActive) return
        if (!pbPlaying) {
            playbackUpdateUI()
            return
        }
        if (sound.now() + 0.001 < pbBaseAudio) {
            playbackUpdateUI()
            return
        }
        val sec = currentSec()
        val stopAt = pbStopSec
        if (stopAt != null && sec >= stopAt) {
            stopAtSegment(stopAt)
            return
        }
        val beat = beatAtSec(sec, score?.tempos)
        viewBeat = beat
        targetBeat = beat
        advanceVisual(beat)
        autoPressed = autoPressedAt(beat)
        schedule()
        val now = SystemClock.uptimeMillis()
        if (now - pbLastUI > 80) {
            pbLastUI = now
            playbackUpdateUI()
            playbackUpdateHud()
        }
        if (sec >= pbEndSec - 1e-4) {
            if (loop) playbackLoop() else playbackFinish()
        }
    }

    /* ------------------------------ 每帧驱动 ------------------------------ */

    fun onFrame(nowMs: Long) {
        val dt = if (lastFrameMs == 0L) 0.016 else ((nowMs - lastFrameMs).coerceIn(0, 100) / 1000.0)
        lastFrameMs = nowMs
        if (pbActive) {
            playbackFrame()
        } else {
            val diff = targetBeat - viewBeat
            if (abs(diff) < 0.002) {
                viewBeat = targetBeat
            } else if (abs(diff) > 6) {
                viewBeat = targetBeat
            } else {
                viewBeat += diff * min(1.0, dt * 9)
            }
        }
        if (flashes.isNotEmpty()) flashes.removeAll { nowMs - it.t0 >= 420 }
    }

    /* ------------------------------ 蓝牙交互 ------------------------------ */

    fun openBleDialog() {
        bleDialogOpen = true
        bleDevices = emptyList()
        bleScanning = false
        hasLastBle = ble.hasLastDevice()
        lastBleName = ble.lastDeviceName()
        if (!ble.hasPermissions()) {
            onNeedPermission?.invoke()
        }
    }

    fun closeBleDialog() {
        ble.stopScan()
        bleDialogOpen = false
    }

    fun startBleScan() {
        if (!ble.hasPermissions()) {
            onNeedPermission?.invoke()
            return
        }
        if (!ble.isBluetoothOn()) {
            toast("请先打开平板蓝牙", 2400)
            // 仍尝试走一次，给状态栏提示
            ble.startScan()
            return
        }
        ble.startScan()
    }

    fun stopBleScan() {
        ble.stopScan()
    }

    fun connectBle(device: BleDeviceItem) {
        bleConnecting = true
        ble.connect(device.address, device.name)
    }

    fun connectLastBle() {
        if (!ble.hasPermissions()) {
            onNeedPermission?.invoke()
            return
        }
        bleDialogOpen = false
        ble.connectLast()
    }

    fun disconnectBle() {
        ble.disconnect()
        toast("已断开电钢琴", 1600)
    }

    fun onBlePermissionGranted() {
        hasLastBle = ble.hasLastDevice()
        lastBleName = ble.lastDeviceName()
        if (bleDialogOpen) {
            startBleScan()
        } else if (bleConnectedDevice == null && ble.hasLastDevice()) {
            ble.connectLast()
        }
    }
}
