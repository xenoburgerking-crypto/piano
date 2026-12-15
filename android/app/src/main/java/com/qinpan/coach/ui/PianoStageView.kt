package com.qinpan.coach.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.qinpan.coach.AppController
import com.qinpan.coach.core.MidiUtil
import com.qinpan.coach.core.Note
import com.qinpan.coach.core.Score
import com.qinpan.coach.core.ScoreEvent
import com.qinpan.coach.core.TimeSig
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PianoStageView(context: Context, private val ctl: AppController) : View(context) {
    private val d = resources.displayMetrics.density
    private val W: Float get() = width.toFloat()
    private val H: Float get() = height.toFloat()

    private val keyAreaRatio = 0.24f
    private val keyAreaMin = 64f * d
    private val keyAreaMax = 118f * d

    private class KeyRect(val midi: Int, val x: Float, val w: Float, val white: Boolean)
    private class Layout(val lo: Int, val hi: Int, val xs: Array<KeyRect?>)

    private var layout: Layout? = null
    private var builtScore: Score? = null
    private var builtW = -1
    private var builtH = -1

    private class SheetMeasure(val beats: Double, val len: Double, val label: Int, val events: List<ScoreEvent>)
    private var sheetScoreRef: Score? = null
    private var sheetMeas: List<SheetMeasure>? = null
    // 谱表上下留白（单位：线间距 ss），按全曲音域算，保证加线音不被裁掉
    private var sheetTopFactor = 1.6f
    private var sheetBottomFactor = 0.8f
    private val headRect = RectF()
    private val glyphBounds = android.graphics.Rect()
    private val path = android.graphics.Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    private val rectF = RectF()

    private var pointerNote: Int? = null
    private var activePointerId = -1

    private val frameRunnable = object : Runnable {
        override fun run() {
            ctl.onFrame(SystemClock.uptimeMillis())
            invalidate()
            postOnAnimation(this)
        }
    }

    init {
        setBackgroundColor(COL_BG)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postOnAnimation(frameRunnable)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    private fun keyArea(): Float = max(keyAreaMin, min(H * keyAreaRatio, keyAreaMax))

    private fun ensureLayout() {
        val score = ctl.score
        if (layout != null && builtScore === score && builtW == width && builtH == height) return
        builtScore = score
        builtW = width
        builtH = height
        var lo: Int
        var hi: Int
        if (score != null) {
            lo = max(21, score.minMidi - 2)
            hi = min(108, score.maxMidi + 2)
            if (hi - 12 < lo) hi = min(108, lo + 12)
        } else {
            lo = 36
            hi = 84
        }
        var whites = 0
        for (m in lo..hi) if (!MidiUtil.isBlackKey(m)) whites++
        val w = W / max(1, whites)
        val xs = arrayOfNulls<KeyRect>(128)
        var wi = 0
        for (k in lo..hi) {
            if (!MidiUtil.isBlackKey(k)) {
                xs[k] = KeyRect(k, wi * w, w, true)
                wi++
            }
        }
        var running = 0
        for (b in lo..hi) {
            if (MidiUtil.isBlackKey(b)) {
                xs[b] = KeyRect(b, running * w - w * 0.31f, w * 0.62f, false)
            } else {
                running++
            }
        }
        layout = Layout(lo, hi, xs)
    }

    private fun keyRect(midi: Int): KeyRect? {
        val L = layout ?: return null
        if (midi < L.lo || midi > L.hi) return null
        return L.xs.getOrNull(midi)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ensureLayout()
        ensureSheetData()
        val now = SystemClock.uptimeMillis()

        val K = keyArea()
        val playY = H - K - 1f

        canvas.drawColor(COL_BG)

        if (ctl.score == null || layout == null) {
            drawEmptyKeyboard(canvas, playY, K)
            return
        }

        // 有 MusicXML 时五线谱由上层 WebView（OSMD）渲染，这里只画琴键
        if (ctl.scoreXml == null) {
            val shTop = 40f * d
            val shH = max(120f * d, playY - shTop - 8f * d)
            drawSheet(canvas, shTop, shH)
        }
        drawKeyboard(canvas, playY, K, now)
    }

    private fun fill(canvas: Canvas, color: Int, l: Float, t: Float, r: Float, b: Float) {
        fillPaint.color = color
        canvas.drawRect(l, t, r, b, fillPaint)
    }

    private fun rr(x: Float, y: Float, w: Float, h: Float, r: Float): RectF {
        val rad = min(r, min(w / 2f, h / 2f))
        rectF.set(x, y, x + max(0f, w), y + max(0f, h))
        return rectF
    }

    private fun drawRR(canvas: Canvas, color: Int, x: Float, y: Float, w: Float, h: Float, r: Float) {
        if (w <= 0f || h <= 0f) return
        fillPaint.color = color
        canvas.drawRoundRect(rr(x, y, w, h, r), r, r, fillPaint)
    }


    private fun drawEmptyKeyboard(canvas: Canvas, topY: Float, K: Float) {
        fill(canvas, 0x0FE9E3D5, 0f, topY, W, topY + K)
        fill(canvas, 0x24E9E3D5, 0f, topY, W, topY + d)
    }

    private fun drawKeyboard(canvas: Canvas, topY: Float, K: Float, now: Long) {
        val L = layout ?: return

        // 期望键
        val expected = HashMap<Int, String>()
        val cur = ctl.coach?.currentEvent()
        if (cur != null) {
            for (m in cur.midis) expected[m] = if (cur.remaining.contains(m)) "now" else "hit"
        }
        val flashMap = HashMap<Int, Pair<String, Float>>()
        for (f in ctl.flashes) {
            val age = (now - f.t0) / 420f
            flashMap[f.midi] = Pair(f.kind, 1f - age)
        }

        // 白键底 + 高亮（必须在黑键之前画完，否则会盖住压在上面的黑键）
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (!r.white) continue
            fill(canvas, 0xFFBDB7A8.toInt(), r.x + 0.5f * d, topY, r.x + max(0.5f * d, r.w - 1f * d), topY + K)
            fill(canvas, 0x8C0A0F11.toInt(), Math.round(r.x) + 0.5f, topY, Math.round(r.x) + 0.5f + d, topY + K)

            val isPressed = ctl.pressed.contains(m) || ctl.autoPressed.contains(m)
            val isCur = expected[m]
            val fl = flashMap[m]
            val base: Int? = when {
                fl != null && fl.first == "bad" -> 0xFFE0918A.toInt()
                fl != null && fl.first == "good" -> 0xFF8FD6B6.toInt()
                isCur == "hit" -> 0xFF8FD6B6.toInt()
                isCur == "now" -> 0xFFE2C07C.toInt()
                else -> null
            }
            if (base != null) {
                fill(canvas, base, r.x + 0.5f * d, topY, r.x + max(0.5f * d, r.w - 1f * d), topY + K)
                fill(canvas, 0x8C0A0F11.toInt(), Math.round(r.x) + 0.5f, topY, Math.round(r.x) + 0.5f + d, topY + K)
            }
            if (isPressed) {
                fill(canvas, 0x2E000000, r.x + 0.5f * d, topY, r.x + max(0.5f * d, r.w - 1f * d), topY + K)
            }
        }

        // 黑键底 + 高亮
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (r.white) continue
            drawRR(canvas, 0xFF171F20.toInt(), r.x, topY, r.w, K * 0.62f, 1.5f * d)
            val isPressed = ctl.pressed.contains(m) || ctl.autoPressed.contains(m)
            val isCur = expected[m]
            val fl = flashMap[m]
            val fillCol: Int? = when {
                fl != null && fl.first == "bad" -> 0xFF8D4038.toInt()
                fl != null && fl.first == "good" -> 0xFF3F8F72.toInt()
                isCur == "hit" -> 0xFF3F8F72.toInt()
                isCur == "now" -> 0xFF8A6A2C.toInt()
                else -> null
            }
            if (fillCol != null) {
                drawRR(canvas, fillCol, r.x, topY, r.w, K * 0.62f, 1.5f * d)
                if (isCur != null || fl != null) {
                    val good = isCur == "hit" || (fl != null && fl.first == "good")
                    strokePaint.color = if (good) 0xE663C39A.toInt() else 0xE6D8A850.toInt()
                    strokePaint.strokeWidth = 1f * d
                    val rect = rr(r.x, topY, r.w, K * 0.62f, 1.5f * d)
                    canvas.drawRoundRect(rect, 1.5f * d, 1.5f * d, strokePaint)
                }
            }
            if (isPressed) {
                drawRR(canvas, 0x38000000, r.x, topY, r.w, K * 0.62f, 1.5f * d)
            }
        }

        // C 音名
        textPaint.color = 0x660A0F11
        textPaint.textSize = 9f * d
        textPaint.textAlign = Paint.Align.CENTER
        for (m in L.lo..L.hi) {
            if (m % 12 != 0) continue
            val r = L.xs[m] ?: continue
            if (r.w <= 16f * d) continue
            canvas.drawText(MidiUtil.midiToName(m), r.x + r.w / 2f, topY + K - 4f * d, textPaint)
        }

        // 当前组标线
        if (ctl.inputMode != "ble") {
            val gb = ctl.groupBase()
            var gx0: Float? = null
            var gx1: Float? = null
            for (gm in gb until gb + 12) {
                val gr = keyRect(gm) ?: continue
                if (gx0 == null) gx0 = gr.x
                gx1 = gr.x + gr.w
            }
            if (gx0 != null && gx1 != null) {
                fill(canvas, 0xF2D8A850.toInt(), gx0 + 1f * d, topY + K - 7f * d, gx0 + max(2f * d, gx1 - gx0 - 2f * d), topY + K - 7f * d + 3f * d)
            } else {
                val atLeft = gb + 11 < L.lo
                val x0 = if (atLeft) 0f else W - 12f * d
                fill(canvas, 0xCCD8A850.toInt(), x0, topY + K - 7f * d, x0 + 12f * d, topY + K - 7f * d + 3f * d)
            }
        }

        fill(canvas, 0x24E9E3D5, 0f, topY, W, topY + d)
    }

    /* ------------------------------ 五线谱 ------------------------------ */

    private val SHARP_STEPS = intArrayOf(0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6)
    private val SHARP_ALTER = intArrayOf(0, 1, 0, 1, 0, 0, 1, 0, 1, 0, 1, 0)
    private val FLAT_STEPS = intArrayOf(0, 1, 1, 2, 2, 3, 4, 4, 5, 5, 6, 6)
    private val FLAT_ALTER = intArrayOf(0, -1, 0, -1, 0, 0, -1, 0, -1, 0, -1, 0)
    private val STEP_SEMI = intArrayOf(0, 2, 4, 5, 7, 9, 11)

    private fun ensureSheetData() {
        val sc = ctl.score
        if (sheetScoreRef === sc && sheetMeas != null) return
        sheetScoreRef = sc
        if (sc == null) {
            sheetMeas = null
            return
        }
        val sigs = sc.timeSigs.ifEmpty { listOf(TimeSig(0.0, 4.0, 4.0)) }
        val evs = sc.events
        // 按音域算上下留白：高音谱表最高音、低音谱表最低音各需要多少空间
        var maxT = 30   // 高音谱表底线 E4
        var minB = 18   // 低音谱表底线 G2
        for (n in sc.notes) {
            val staffNo = if (sc.staves.size > 1) n.staff else if (n.midi >= 60) 1 else 2
            val (dia, _) = spellNote(n.midi, n, sc.keyFifths)
            if (staffNo != 2) maxT = max(maxT, dia) else minB = min(minB, dia)
        }
        sheetTopFactor = max(1.6f, (maxT - 38) / 2f + 0.25f)
        sheetBottomFactor = max(0.8f, (18 - minB) / 2f + 0.25f)
        val list = ArrayList<SheetMeasure>()
        var start = 0.0
        var ei = 0
        val end = max(sc.endBeats, 1.0)
        var guard = 0
        while (start < end - 1e-6 && guard++ < 4000) {
            var sig = sigs[0]
            for (s in sigs) if (s.beats <= start + 1e-6) sig = s
            val len = max(0.25, sig.num * (4.0 / sig.den))
            while (ei < evs.size && evs[ei].beats < start - 1e-6) ei++
            val mEvs = ArrayList<ScoreEvent>()
            while (ei < evs.size && evs[ei].beats < start + len - 1e-6) {
                mEvs.add(evs[ei])
                ei++
            }
            val label = mEvs.firstOrNull()?.measure?.takeIf { it > 0 } ?: (list.size + 1)
            list.add(SheetMeasure(start, len, label, mEvs))
            start += len
        }
        sheetMeas = list
    }

    // 返回 diatonic（八度*7 + C=0..B=6）与 alter；MusicXML 自带拼写，MIDI 按调号选升降号
    private fun spellNote(midi: Int, note: Note?, fifths: Int): Pair<Int, Int> {
        if (note != null && note.step in 0..6) {
            val oct = Math.floorDiv(midi - STEP_SEMI[note.step] - note.alter, 12) - 1
            return Pair(oct * 7 + note.step, note.alter)
        }
        val pc = ((midi % 12) + 12) % 12
        val oct = Math.floorDiv(midi, 12) - 1
        return if (fifths < 0) Pair(oct * 7 + FLAT_STEPS[pc], FLAT_ALTER[pc])
        else Pair(oct * 7 + SHARP_STEPS[pc], SHARP_ALTER[pc])
    }

    private fun keyAlterFor(step: Int, fifths: Int): Int {
        if (fifths == 0) return 0
        if (fifths > 0) {
            val order = intArrayOf(3, 0, 4, 1, 5, 2, 6) // F C G D A E B
            for (i in 0 until min(fifths, 7)) if (order[i] == step) return 1
        } else {
            val order = intArrayOf(6, 2, 5, 1, 4, 0, 3) // B E A D G C F
            for (i in 0 until min(-fifths, 7)) if (order[i] == step) return -1
        }
        return 0
    }

    private fun drawSheet(canvas: Canvas, top: Float, h: Float) {
        val sc = ctl.score ?: return
        val data = sheetMeas ?: return
        if (data.isEmpty()) return
        val x0 = 12f * d
        val x1 = W - 12f * d
        fillPaint.color = 0xFF0B1214.toInt()
        canvas.drawRoundRect(rr(x0, top, x1 - x0, h, 8f * d), 8f * d, 8f * d, fillPaint)
        strokePaint.color = 0x24E9E3D5
        strokePaint.strokeWidth = 1f * d
        canvas.drawRoundRect(rr(x0, top, x1 - x0, h, 8f * d), 8f * d, 8f * d, strokePaint)

        val vb = ctl.coach?.currentEvent()?.beats ?: ctl.viewBeat
        var ci = 0
        for (i in data.indices) if (data[i].beats <= vb + 1e-6) ci = i

        val pad = 8f * d
        val rowGap = 8f * d
        val colW = x1 - x0 - pad * 2
        val rowH = (h - pad * 2 - rowGap) / 2f
        val active = ctl.coach?.active
        val p = ctl.coach?.p ?: 0
        for (k in 0..1) {
            val m = data.getOrNull(ci + k) ?: continue
            drawSheetMeasure(canvas, sc, x0 + pad, top + pad + k * (rowH + rowGap), colW, rowH, m, k == 0, active, p)
        }
    }

    // 按字形实际包围盒把符号缩放到 targetH 并居中画在 (cx, cy)
    private fun drawGlyphCentered(canvas: Canvas, glyph: String, targetH: Float, cx: Float, cy: Float) {
        textPaint.textSize = 100f
        textPaint.getTextBounds(glyph, 0, glyph.length, glyphBounds)
        val bh = max(1f, glyphBounds.height().toFloat())
        textPaint.textSize = 100f * targetH / bh
        textPaint.getTextBounds(glyph, 0, glyph.length, glyphBounds)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(glyph, cx, cy - (glyphBounds.top + glyphBounds.bottom) / 2f, textPaint)
    }

    private fun findEventFor(sc: Score, beats: Double, midi: Int): ScoreEvent? {
        var lo = 0
        var hi = sc.events.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val eb = sc.events[mid].beats
            if (abs(eb - beats) < 1e-6) {
                val ev = sc.events[mid]
                return if (ev.midis.contains(midi)) ev else null
            }
            if (eb < beats) lo = mid + 1 else hi = mid - 1
        }
        return null
    }

    // 画一个符头（含符干、符尾、附点）
    private fun drawSheetHead(canvas: Canvas, bx: Float, ny: Float, dur: Double, col: Int, current: Boolean, ss: Float, onLine: Boolean) {
        val filled = dur < 1.75
        canvas.save()
        canvas.rotate(-20f, bx, ny)
        headRect.set(bx - 3.4f * d, ny - 2.3f * d, bx + 3.4f * d, ny + 2.3f * d)
        if (filled) {
            fillPaint.color = col
            canvas.drawOval(headRect, fillPaint)
        } else {
            fillPaint.color = if (current) 0xFF1B1E18.toInt() else 0xFF0B1214.toInt()
            canvas.drawOval(headRect, fillPaint)
            strokePaint.color = col
            strokePaint.strokeWidth = 1.6f * d
            canvas.drawOval(headRect, strokePaint)
        }
        canvas.restore()

        val dotted = when {
            dur >= 3.5 -> dur >= 5.5 && dur < 7.0
            dur >= 1.75 -> dur >= 2.75
            dur >= 0.875 -> dur >= 1.4
            dur >= 0.4 -> dur >= 0.7
            else -> false
        }
        val flags = when {
            dur >= 0.875 -> 0
            dur >= 0.4 -> 1
            else -> 2
        }

        // 符干 + 符尾（全音符除外）
        if (dur < 3.5) {
            strokePaint.color = col
            strokePaint.strokeWidth = 1.2f * d
            val sx = bx + 3.0f * d
            val topY = ny - 3.0f * ss
            canvas.drawLine(sx, ny - 0.4f * d, sx, topY, strokePaint)
            if (flags > 0) {
                strokePaint.strokeWidth = 1.5f * d
                for (f in 0 until flags) {
                    val fy = topY + f * 4.5f * d
                    path.reset()
                    path.moveTo(sx, fy)
                    path.quadTo(sx + 5.5f * d, fy + 3.5f * d, sx + 3.0f * d, fy + 8.5f * d)
                    canvas.drawPath(path, strokePaint)
                }
            }
        }
        // 附点
        if (dotted) {
            fillPaint.color = col
            canvas.drawCircle(bx + 7.5f * d, if (onLine) ny - ss * 0.25f else ny, 1.2f * d, fillPaint)
        }
    }

    private fun drawSheetMeasure(
        canvas: Canvas, sc: Score, x: Float, y: Float, w: Float, h: Float,
        m: SheetMeasure, current: Boolean, active: List<ScoreEvent>?, p: Int
    ) {
        val innerPad = 8f * d
        if (current) {
            fillPaint.color = 0x14D8A850
            canvas.drawRoundRect(rr(x, y, w, h, 6f * d), 6f * d, 6f * d, fillPaint)
        }
        canvas.save()
        canvas.clipRect(x, y, x + w, y + h)

        val clefW = 30f * d
        val staffL = x + innerPad + clefW
        val staffR = x + w - innerPad
        val labelH = 16f * d
        val gapStaves = 20f * d
        val margin = 6f * d
        // 谱线间距保持原来的大小（上限 10dp），不随容器变高而放大
        val ss = max(4.5f * d, min(10f * d, (h - labelH - gapStaves - margin) / (sheetTopFactor + 8f + sheetBottomFactor)))
        // 行内多出来的高度全部给谱表上方，高音和上/下加线更宽松
        val contentH = (sheetTopFactor + 8f + sheetBottomFactor) * ss + gapStaves + labelH + margin
        val topPad = sheetTopFactor * ss + max(0f, h - contentH)
        val yT = y + topPad
        val yB = yT + 4f * ss + gapStaves
        val staffBottomB = yB + 4f * ss

        strokePaint.color = 0x66E9E3D5
        strokePaint.strokeWidth = 1f * d
        for (i in 0..4) {
            canvas.drawLine(staffL, yT + i * ss, staffR, yT + i * ss, strokePaint)
            canvas.drawLine(staffL, yB + i * ss, staffR, yB + i * ss, strokePaint)
        }
        canvas.drawLine(staffL, yT, staffL, staffBottomB, strokePaint)
        canvas.drawLine(staffR, yT, staffR, staffBottomB, strokePaint)

        // 谱号
        textPaint.color = 0x99E9E3D5.toInt()
        val clefCx = x + innerPad + clefW / 2f
        drawGlyphCentered(canvas, "𝄞", 7f * ss, clefCx, yT + 2f * ss)
        drawGlyphCentered(canvas, "𝄢", 5f * ss, clefCx, yB + 2f * ss)

        // 拍号（只在全曲第一小节画）
        val isFirst = m.beats <= 1e-6
        val tsW = if (isFirst) 18f * d else 8f * d
        val contentL = staffL + tsW
        if (isFirst) {
            val sig = sc.timeSigs.lastOrNull { it.beats <= m.beats + 1e-6 } ?: sc.timeSigs.firstOrNull()
            val num = (sig?.num ?: 4.0).roundToInt()
            val den = (sig?.den ?: 4.0).roundToInt()
            textPaint.color = 0xCCE9E3D5.toInt()
            val tsCx = staffL + tsW / 2f - 2f * d
            drawGlyphCentered(canvas, num.toString(), 1.8f * ss, tsCx, yT + 1f * ss)
            drawGlyphCentered(canvas, den.toString(), 1.8f * ss, tsCx, yT + 3f * ss)
        }
        val contentR = staffR - 4f * d

        // 小节号（空白的尾部小节不标）
        if (m.events.isNotEmpty()) {
            textPaint.textAlign = Paint.Align.RIGHT
            textPaint.textSize = 9.5f * d
            textPaint.color = if (current) 0xCCD8A850.toInt() else 0x66E9E3D5
            canvas.drawText("第 ${m.label} 小节", x + w - innerPad, y + h - 3f * d, textPaint)
        }

        val fifths = sc.keyFifths

        // 休止符
        for (r in sc.rests) {
            if (r.startBeats < m.beats - 1e-6 || r.startBeats >= m.beats + m.len - 1e-6) continue
            val restTreble = if (sc.staves.size > 1) r.staff != 2 else sc.staves.firstOrNull() != 2
            val restY = if (restTreble) yT + 2f * ss else yB + 2f * ss
            val rx = contentL + (((r.startBeats - m.beats) / m.len).coerceIn(0.0, 1.0)).toFloat() * (contentR - contentL)
            val glyph: String
            val gh: Float
            when {
                r.durBeats >= 3.5 -> { glyph = "𝄻"; gh = 1.3f * ss }   // 全休止符
                r.durBeats >= 1.75 -> { glyph = "𝄼"; gh = 1.3f * ss }  // 二分休止符
                r.durBeats >= 0.875 -> { glyph = "𝄽"; gh = 2.6f * ss } // 四分休止符
                r.durBeats >= 0.375 -> { glyph = "𝄾"; gh = 2.2f * ss } // 八分休止符
                else -> { glyph = "𝄿"; gh = 3.2f * ss }                // 十六分休止符
            }
            textPaint.color = 0x80E9E3D5.toInt()
            drawGlyphCentered(canvas, glyph, gh, rx, restY)
        }

        val quarter = ss / 2f
        for (note in sc.notes) {
            val noteEnd = note.startBeats + note.durBeats
            if (noteEnd <= m.beats + 1e-6 || note.startBeats >= m.beats + m.len - 1e-6) continue

            val staffNo = if (sc.staves.size > 1) note.staff else if (note.midi >= 60) 1 else 2
            val treble = staffNo != 2
            val (diatonic, alter) = spellNote(note.midi, note, fifths)
            val baseStep = if (treble) 30 else 18   // E4 / G2
            val bottomY = if (treble) yT + 4f * ss else staffBottomB
            val stepsAbove = diatonic - baseStep
            val ny = bottomY - stepsAbove * quarter

            val ev = findEventFor(sc, note.startBeats, note.midi)
            val ai = if (current && active != null && ev != null) active.indexOf(ev) else -1
            val col: Int = when {
                !current -> 0x99E9E3D5.toInt()
                ai < 0 -> 0x99E9E3D5.toInt()
                ai < p -> 0x55E9E3D5
                ai == p -> if (ev != null && ev.remaining.contains(note.midi)) 0xFFE8BE74.toInt() else 0xFF63C39A.toInt()
                else -> 0xFFE9E3D5.toInt()
            }

            // 按延音线分段：每段画一个符头，段与段之间画连音线
            val bounds = ArrayList<Double>(note.tieOffsets.size + 2)
            bounds.add(0.0)
            bounds.addAll(note.tieOffsets)
            bounds.add(note.durBeats)

            for (si in 0 until bounds.size - 1) {
                val segStart = note.startBeats + bounds[si]
                val segDur = bounds[si + 1] - bounds[si]
                if (segDur <= 1e-6) continue
                if (segStart < m.beats - 1e-6 || segStart >= m.beats + m.len - 1e-6) continue
                val bx = contentL + (((segStart - m.beats) / m.len).coerceIn(0.0, 1.0)).toFloat() * (contentR - contentL)

                // 加线
                strokePaint.color = 0x55E9E3D5
                strokePaint.strokeWidth = 1f * d
                var s = -2
                while (s >= stepsAbove) {
                    val ly = bottomY - s * quarter
                    canvas.drawLine(bx - 5.5f * d, ly, bx + 5.5f * d, ly, strokePaint)
                    s -= 2
                }
                s = 10
                while (s <= stepsAbove) {
                    val ly = bottomY - s * quarter
                    canvas.drawLine(bx - 5.5f * d, ly, bx + 5.5f * d, ly, strokePaint)
                    s += 2
                }

                // 临时记号
                val stepIdx = ((diatonic % 7) + 7) % 7
                val ka = keyAlterFor(stepIdx, fifths)
                if (alter != ka) {
                    val glyph = when {
                        alter > 0 -> "♯"
                        alter < 0 -> "♭"
                        else -> "♮"
                    }
                    textPaint.color = col
                    textPaint.textSize = 11f * d
                    textPaint.textAlign = Paint.Align.RIGHT
                    canvas.drawText(glyph, bx - 5f * d, ny + 3f * d, textPaint)
                }

                drawSheetHead(canvas, bx, ny, segDur, col, current, ss, stepsAbove % 2 == 0)
            }

            // 连音线（延音线）
            for (si in 0 until bounds.size - 2) {
                val a = note.startBeats + bounds[si]
                val b = note.startBeats + bounds[si + 1]
                if (b < m.beats - 1e-6 || a >= m.beats + m.len - 1e-6) continue
                val x1 = contentL + (((a - m.beats) / m.len).coerceIn(0.0, 1.0)).toFloat() * (contentR - contentL) + 4.5f * d
                val x2 = contentL + (((b - m.beats) / m.len).coerceIn(0.0, 1.0)).toFloat() * (contentR - contentL) - 4.5f * d
                if (x2 - x1 < 6f * d) continue
                path.reset()
                val dx = x2 - x1
                val sag = min(1.2f * ss, max(0.5f * ss, dx * 0.05f))
                val y0 = ny + 2.2f * d
                val cy = y0 + sag * 2.2f
                path.moveTo(x1, y0)
                path.cubicTo(x1 + dx * 0.22f, cy, x2 - dx * 0.22f, cy, x2, y0)
                strokePaint.color = col
                strokePaint.strokeWidth = 1.3f * d
                canvas.drawPath(path, strokePaint)
            }
        }
        canvas.restore()
    }

    /* ------------------------------ 触屏 ------------------------------ */

    private fun keyAtPoint(x: Float, y: Float): Int? {
        val L = layout ?: return null
        val K = keyArea()
        val topY = H - K - 1f
        if (y < topY || y > H) return null
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (r.white) continue
            if (x >= r.x && x <= r.x + r.w && y <= topY + K * 0.62f) return m
        }
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (!r.white) continue
            if (x >= r.x && x <= r.x + r.w) return m
        }
        return null
    }

    private fun velocityAt(y: Float): Int {
        val K = keyArea()
        val topY = H - K - 1f
        val f = ((y - topY) / K).coerceIn(0f, 1f)
        return (70 + 45 * f).roundToInt()
    }

    private fun pressAt(x: Float, y: Float): Int? {
        val m = keyAtPoint(x, y) ?: return null
        ctl.updateGroup(max(0, floor(m / 12.0).toInt() - 1))
        pointerNote = m
        ctl.noteOn(m, velocityAt(y))
        return m
    }

    private fun release() {
        val m = pointerNote
        pointerNote = null
        activePointerId = -1
        if (m != null) ctl.releaseTouchNote(m)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ctl.inputMode != "touch") return false
        ensureLayout()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                pressAt(event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointerNote == null) return true
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                val m = keyAtPoint(x, y)
                if (m == null) {
                    val old = pointerNote
                    pointerNote = null
                    if (old != null) ctl.releaseTouchNote(old)
                } else if (m != pointerNote) {
                    val old = pointerNote
                    pointerNote = null
                    if (old != null) ctl.releaseTouchNote(old)
                    pressAt(x, y)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                release()
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                release()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    companion object {
        const val COL_BG = 0xFF0A0F11.toInt()
    }
}
