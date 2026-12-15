package com.qinpan.coach.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CoachStats(
    var correct: Int = 0,
    var wrong: Int = 0,
    var missed: Int = 0,
    var extra: Int = 0,
    var total: Int = 0,
    var jumps: Int = 0
)

data class RhythmResult(val bpm: Int, val driftMs: Int, val medianMs: Int, val samples: Int)

data class MeasureStat(
    val measure: String,
    var total: Int = 0,
    var correct: Int = 0,
    var wrong: Int = 0,
    var missed: Int = 0,
    var rate: Int = 0
)

data class CoachReport(
    val stats: CoachStats,
    val accuracy: Int,
    val rhythm: RhythmResult?,
    val byMeasure: Map<String, MeasureStat>,
    val weakest: List<MeasureStat>,
    val finished: Boolean,
    val progress: Double,
    val passed: Boolean
)

data class NoteResult(val type: String, val midi: Int, val event: ScoreEvent? = null, val skipped: Int = 0)

data class TimelineEntry(val index: Int, val time: Double, val beats: Double)

class Coach(score: Score, strict: Boolean = true, private val lookahead: Int = 6) {
    var score: Score = score
    var strict: Boolean = strict
    var rangeFrom: Int = 0
    var rangeTo: Int = max(0, score.events.size - 1)
    var passes: Int = 0
    var bestAccuracy: Int = 0
    var passThreshold: Int = 90

    lateinit var active: List<ScoreEvent>
    var p: Int = 0
    var started: Boolean = false
    var t0: Double? = null
    var lastNoteTime: Double? = null
    var stats: CoachStats = CoachStats()
    val timeline = ArrayList<TimelineEntry>()
    var finished: Boolean = false

    init {
        setRange(rangeFrom, rangeTo)
    }

    fun setRange(fromIdx: Int, toIdx: Int) {
        val events = score.events
        if (events.isEmpty()) {
            rangeFrom = 0
            rangeTo = 0
            active = emptyList()
            reset()
            return
        }
        val from = max(0, min(fromIdx, events.size - 1))
        val to = max(from, min(toIdx, events.size - 1))
        rangeFrom = from
        rangeTo = to
        active = events.subList(from, to + 1).toList()
        reset()
    }

    fun reset() {
        active.forEachIndexed { i, ev ->
            ev.remaining = ev.midis.toHashSet()
            ev.status = "pending"
            ev.hits = 0
            ev.hitTime = null
            ev.wrong = 0
            ev.missedList = null
            ev.localIndex = i
        }
        p = 0
        started = false
        t0 = null
        lastNoteTime = null
        stats = CoachStats()
        timeline.clear()
        finished = false
        for (ev in active) stats.total += ev.midis.size
    }

    fun isComplete(): Boolean = p >= active.size

    // 跳转后只统计当前位置及之后的音符，进度与准确率从跳转点重新算
    fun recountStatsFromCurrent() {
        stats = CoachStats()
        timeline.clear()
        for (i in p until active.size) {
            val ev = active[i]
            stats.total += ev.midis.size
            stats.correct += ev.hits
            stats.missed += ev.missedList?.size ?: 0
            stats.wrong += ev.wrong
        }
    }

    fun currentEvent(): ScoreEvent? = if (p < active.size) active[p] else null

    fun advance() {
        while (p < active.size && active[p].status == "hit") p++
        if (p >= active.size) finished = true
    }

    fun markHit(ev: ScoreEvent, midi: Int, time: Double): Boolean {
        if (!ev.remaining.contains(midi)) return false
        ev.remaining.remove(midi)
        ev.hits++
        stats.correct++
        if (ev.hitTime == null) ev.hitTime = time
        ev.status = if (ev.remaining.isEmpty()) "hit" else "partial"
        return true
    }

    fun markMissed(ev: ScoreEvent) {
        if (ev.status == "hit" || ev.status == "missed") return
        stats.missed += ev.remaining.size
        ev.missedList = ev.midis.filter { ev.remaining.contains(it) }.toMutableList()
        ev.remaining.clear()
        ev.status = "missed"
    }

    fun noteOn(midiIn: Int, timeIn: Double? = null): NoteResult {
        val midi = midiIn
        val time = timeIn ?: System.currentTimeMillis().toDouble()

        if (finished) {
            stats.extra++
            if (strict) stats.wrong++
            return NoteResult("extra", midi)
        }
        if (!started) {
            started = true
            t0 = time
        }
        lastNoteTime = time

        val pCur = p
        val cur = if (pCur < active.size) active[pCur] else null

        if (cur != null && cur.remaining.contains(midi)) {
            markHit(cur, midi, time)
            timeline.add(TimelineEntry(cur.localIndex, time, cur.beats))
            if (cur.remaining.isEmpty()) advance()
            return NoteResult("hit", midi, cur)
        }

        val limit = min(active.size, pCur + 1 + lookahead)
        for (q in (pCur + 1) until limit) {
            val target = active[q]
            if (target.remaining.contains(midi)) {
                var skipped = 0
                for (r in pCur until q) {
                    if (active[r].status != "hit") {
                        markMissed(active[r])
                        skipped++
                    }
                }
                markHit(target, midi, time)
                p = q
                timeline.add(TimelineEntry(target.localIndex, time, target.beats))
                if (target.remaining.isEmpty()) advance()
                stats.jumps++
                return NoteResult("jump", midi, target, skipped)
            }
        }

        stats.extra++
        if (strict) stats.wrong++
        cur?.let { it.wrong = it.wrong + 1 }
        return NoteResult("wrong", midi, cur)
    }

    fun skipCurrent() {
        if (finished) return
        val ev = if (p < active.size) active[p] else null ?: return
        markMissed(ev)
        p++
        advance()
    }

    fun jumpToMeasure(measure: Int) {
        for (i in active.indices) {
            if ((active[i].measure ?: Int.MIN_VALUE) >= measure) {
                for (r in p until i) markMissed(active[r])
                p = i
                return
            }
        }
    }

    fun progress(): Double {
        if (active.isEmpty()) return 0.0
        return min(1.0, p.toDouble() / active.size)
    }

    fun rhythm(): RhythmResult? {
        val tl = timeline
        if (tl.size < 4) return null
        val userSpan = tl[tl.size - 1].time - tl[0].time
        val beatSpan = tl[tl.size - 1].beats - tl[0].beats
        if (!(userSpan > 0) || !(beatSpan > 0)) return null
        val msPerBeat = userSpan / beatSpan
        val errs = ArrayList<Double>()
        for (i in 1 until tl.size) {
            val dt = tl[i].time - tl[i - 1].time
            val db = tl[i].beats - tl[i - 1].beats
            if (db <= 0) continue
            errs.add(abs(dt - db * msPerBeat))
        }
        if (errs.isEmpty()) return null
        errs.sort()
        val median = errs[errs.size / 2]
        val mean = errs.sum() / errs.size
        return RhythmResult(
            bpm = (60000.0 / msPerBeat).roundToInt(),
            driftMs = mean.roundToInt(),
            medianMs = median.roundToInt(),
            samples = errs.size
        )
    }

    fun report(): CoachReport {
        val byMeasure = LinkedHashMap<String, MeasureStat>()
        for (ev in active) {
            val key = ev.measure?.toString() ?: "?"
            val m = byMeasure.getOrPut(key) { MeasureStat(key) }
            m.total += ev.midis.size
            m.correct += ev.hits
            m.missed += ev.missedList?.size ?: 0
            m.wrong += ev.wrong
        }
        val accuracy = if (stats.total > 0) max(0, (stats.correct.toDouble() / stats.total * 100).roundToInt()) else 0
        val weakest = byMeasure.values
            .filter { it.total > 0 }
            .map {
                it.rate = ((it.correct - it.wrong * 0.5) / it.total * 100).roundToInt()
                it
            }
            .sortedBy { it.rate }
            .take(5)
        return CoachReport(
            stats = stats.copy(),
            accuracy = accuracy,
            rhythm = rhythm(),
            byMeasure = byMeasure,
            weakest = weakest,
            finished = finished,
            progress = progress(),
            passed = accuracy >= passThreshold
        )
    }

    fun passResult(): CoachReport {
        val r = report()
        passes++
        if (r.accuracy > bestAccuracy) bestAccuracy = r.accuracy
        return r
    }
}
