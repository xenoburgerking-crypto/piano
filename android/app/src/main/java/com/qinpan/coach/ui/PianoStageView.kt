package com.qinpan.coach.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.qinpan.coach.AppController
import com.qinpan.coach.core.MidiUtil
import com.qinpan.coach.core.Score
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PianoStageView(context: Context, private val ctl: AppController) : View(context) {
    private val d = resources.displayMetrics.density
    private val W: Float get() = width.toFloat()
    private val H: Float get() = height.toFloat()

    private val visibleBeats = 6.0
    private val keyAreaRatio = 0.24f
    private val keyAreaMin = 64f * d
    private val keyAreaMax = 118f * d

    private class KeyRect(val midi: Int, val x: Float, val w: Float, val white: Boolean)
    private class Layout(val lo: Int, val hi: Int, val xs: Array<KeyRect?>)

    private var layout: Layout? = null
    private var builtScore: Score? = null
    private var builtW = -1
    private var builtH = -1

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private var playheadPaint: Paint? = null
    private var playheadY = -1f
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

    private fun beatToY(beat: Double, playY: Float, pxPerBeat: Float): Float =
        (playY - (beat - ctl.viewBeat) * pxPerBeat).toFloat()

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

    private fun beatsPerMeasureAt(beat: Double): Int {
        val sigs = ctl.score?.timeSigs ?: return 4
        if (sigs.isEmpty()) return 4
        var chosen = sigs[0]
        for (sig in sigs) if (sig.beats <= beat + 1e-9) chosen = sig
        return max(1.0, chosen.num * (4.0 / chosen.den)).toInt().coerceAtLeast(1)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ensureLayout()
        val now = SystemClock.uptimeMillis()

        val K = keyArea()
        val playY = H - K - 1f

        canvas.drawColor(COL_BG)

        if (ctl.score == null || layout == null) {
            drawEmptyKeyboard(canvas, playY, K)
            drawPlayhead(canvas, playY)
            return
        }

        val pxPerBeat = playY / visibleBeats.toFloat()
        drawGrid(canvas, playY, pxPerBeat)
        drawNotes(canvas, playY, pxPerBeat)
        drawPlayhead(canvas, playY)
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

    private fun drawGrid(canvas: Canvas, playY: Float, pxPerBeat: Float) {
        val lines = ctl.measureLines
        val top = min(0f, playY - visibleBeats.toFloat() * pxPerBeat)
        val bottom = playY

        for (ln in lines) {
            val y = beatToY(ln.beat, playY, pxPerBeat)
            if (y < top - pxPerBeat * 3 || y > bottom + 4f) continue

            fill(canvas, 0x1AE9E3D5, 0f, Math.round(y) + 0.5f, W, Math.round(y) + 0.5f + d)

            textPaint.color = 0x4DE9E3D5
            textPaint.textSize = 10f * d
            textPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(ln.measure?.toString() ?: "", 8f * d, y - 4f * d, textPaint)

            val bpm = beatsPerMeasureAt(ln.beat)
            for (k in 1 until bpm) {
                val yb = beatToY(ln.beat + (ln.len / bpm) * k, playY, pxPerBeat)
                if (yb < top || yb > bottom) continue
                fill(canvas, 0x09E9E3D5, 0f, Math.round(yb) + 0.5f, W, Math.round(yb) + 0.5f + d)
            }
        }
    }

    private fun noteColors(kind: String): Pair<Int, Int> = when (kind) {
        "hit" -> Pair(0xD963C39A.toInt(), 0xFF63C39A.toInt())
        "now" -> Pair(0xE0D8A850.toInt(), 0xFFE8BE74.toInt())
        "missed" -> Pair(0x24D96A5F, 0xBFD96A5F.toInt())
        "past" -> Pair(0x1AE9E3D5, 0x29E9E3D5)
        else -> Pair(0x42E9E3D5, 0x66E9E3D5)
    }

    private fun drawNotes(canvas: Canvas, playY: Float, pxPerBeat: Float) {
        val coach = ctl.coach ?: return
        val events = coach.active
        val p = coach.p

        canvas.save()
        canvas.clipRect(0f, 0f, W, playY + 1f)

        val beatLo = ctl.viewBeat - 1.2
        val beatHi = ctl.viewBeat + visibleBeats + 1.5

        var i = max(0, p - 1)
        while (i < events.size) {
            val ev = events[i]
            if (ev.beats > beatHi) break
            if (ev.beats < beatLo - 2) {
                i++
                continue
            }
            val y = beatToY(ev.beats, playY, pxPerBeat)
            val h = max(9f * d, min((ev.durBeats * pxPerBeat * 0.9).toFloat(), pxPerBeat * 2.5f))

            for (midi in ev.midis) {
                val rect = keyRect(midi) ?: continue
                val kind = when {
                    i < p -> "past"
                    i == p -> if (ev.remaining.contains(midi)) "now" else "hit"
                    ev.status == "missed" -> "missed"
                    else -> "future"
                }
                val (fillCol, strokeCol) = noteColors(kind)
                val x = rect.x
                val w = rect.w

                if (kind == "now") {
                    drawRR(canvas, 0x21D8A850, x - 2f * d, y - h - 2f * d, max(4f * d, w + 2f * d), h + 4f * d, 5f * d)
                }
                drawRR(canvas, fillCol, x + 1f * d, y - h, max(2f * d, w - 2f * d), h, 3f * d)

                val r = rr(x + 1f * d, y - h, max(2f * d, w - 2f * d), h, 3f * d)
                if (kind == "missed") {
                    dashPaint.color = strokeCol
                    dashPaint.strokeWidth = 1f * d
                    dashPaint.pathEffect = DashPathEffect(floatArrayOf(3f * d, 3f * d), 0f)
                    canvas.drawRoundRect(r, 3f * d, 3f * d, dashPaint)
                    dashPaint.pathEffect = null
                } else if (kind == "now" || kind == "hit") {
                    strokePaint.color = strokeCol
                    strokePaint.strokeWidth = 1f * d
                    canvas.drawRoundRect(r, 3f * d, 3f * d, strokePaint)
                }
            }
            i++
        }
        canvas.restore()
    }

    private fun drawPlayhead(canvas: Canvas, playY: Float) {
        if (playheadPaint == null || playheadY != playY) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, playY - 18f * d, 0f, playY,
                intArrayOf(0x00D8A850, 0x21D8A850), null, Shader.TileMode.CLAMP
            )
            playheadPaint = p
            playheadY = playY
        }
        canvas.drawRect(0f, playY - 18f * d, W, playY, playheadPaint!!)
        fill(canvas, 0xE6D8A850.toInt(), 0f, playY, W, playY + 1.5f * d)
    }

    private fun drawEmptyKeyboard(canvas: Canvas, topY: Float, K: Float) {
        fill(canvas, 0x0FE9E3D5, 0f, topY, W, topY + K)
        fill(canvas, 0x24E9E3D5, 0f, topY, W, topY + d)
    }

    private fun drawKeyboard(canvas: Canvas, topY: Float, K: Float, now: Long) {
        val L = layout ?: return

        // 白键底
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (!r.white) continue
            fill(canvas, 0xFFBDB7A8.toInt(), r.x + 0.5f * d, topY, r.x + max(0.5f * d, r.w - 1f * d), topY + K)
            fill(canvas, 0x8C0A0F11.toInt(), Math.round(r.x) + 0.5f, topY, Math.round(r.x) + 0.5f + d, topY + K)
        }
        // 黑键底
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (r.white) continue
            drawRR(canvas, 0xFF171F20.toInt(), r.x, topY, r.w, K * 0.62f, 1.5f * d)
        }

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

        // 白键高亮
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (!r.white) continue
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

        // 黑键高亮
        for (m in L.lo..L.hi) {
            val r = L.xs[m] ?: continue
            if (r.white) continue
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
