package com.qinpan.coach.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

// 从解析后的 Score 重建一份规范的 MusicXML，供 OSMD 渲染那些缺少 <type>、时值不规整的文件
private val STD_UNITS = intArrayOf(16, 12, 8, 6, 4, 3, 2, 1)
private val STD_BEATS = doubleArrayOf(4.0, 3.0, 2.0, 1.5, 1.0, 0.75, 0.5, 0.25)
private const val DIV = 4 // 每四分音符 4 个 division，最小单位 = 十六分音符

private fun typeFor(units: Int): Pair<String, Int> = when (units) {
    16 -> "whole" to 0
    12 -> "half" to 1
    8 -> "half" to 0
    6 -> "quarter" to 1
    4 -> "quarter" to 0
    3 -> "eighth" to 1
    2 -> "eighth" to 0
    1 -> "16th" to 0
    else -> "quarter" to 0
}

private fun splitDuration(units: Int): List<Int> {
    val out = ArrayList<Int>()
    var rem = units
    for (v in STD_UNITS) {
        while (rem >= v) {
            out.add(v)
            rem -= v
        }
    }
    return out
}

private fun snapUnits(durBeats: Double): Int {
    var best = 1
    var bestDiff = Double.MAX_VALUE
    for (i in STD_UNITS.indices) {
        val d = abs(durBeats - STD_BEATS[i])
        if (d < bestDiff) {
            bestDiff = d
            best = STD_UNITS[i]
        }
    }
    return best
}

private data class DisplaySeg(
    val measureIdx: Int,
    val startU: Int,
    val durU: Int,
    val midi: Int,
    val step: Int,
    val alter: Int,
    val tieStart: Boolean,
    val tieStop: Boolean,
    val staffIdx: Int,
    var lane: Int = 0
)

private data class ChordUnit(
    val measureIdx: Int,
    val startU: Int,
    val durU: Int,
    val staffIdx: Int,
    val segs: MutableList<DisplaySeg>,
    var lane: Int = 0
)

private val SHARP_STEPS = intArrayOf(0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6)
private val SHARP_ALTERS = intArrayOf(0, 1, 0, 1, 0, 0, 1, 0, 1, 0, 1, 0)
private const val STEP_NAMES = "CDEFGAB"

fun buildDisplayMusicXml(score: Score): String {
    val staves = if (score.staves.size >= 2) 2 else 1
    val ts = score.timeSigs.minByOrNull { it.beats } ?: TimeSig(0.0, 4.0, 4.0)
    val num = if (ts.num > 0) ts.num else 4.0
    val den = if (ts.den > 0) ts.den else 4.0
    val measureLenU = ((num * 4.0 / den) * DIV).roundToInt().coerceAtLeast(1)

    val rawStarts = score.measureStarts
    val measureStartsU: IntArray
    val firstMeasureNo: Int
    if (rawStarts != null && rawStarts.isNotEmpty()) {
        measureStartsU = IntArray(rawStarts.size) { (rawStarts[it] * DIV).roundToInt() }
        firstMeasureNo = score.measureMin
    } else {
        val cnt = (score.measureMax - score.measureMin + 1).coerceAtLeast(1)
        measureStartsU = IntArray(cnt) { it * measureLenU }
        firstMeasureNo = score.measureMin
    }
    val measureCount = measureStartsU.size

    fun measureBounds(idx: Int): Pair<Int, Int> {
        val start = measureStartsU[idx]
        val end = if (idx + 1 < measureCount) measureStartsU[idx + 1] else start + measureLenU
        return start to end
    }

    fun measureIndexAt(absU: Int): Int {
        var idx = 0
        for (i in 0 until measureCount) {
            if (measureStartsU[i] <= absU) idx = i else break
        }
        return idx
    }

    val allSegs = ArrayList<DisplaySeg>()
    for (n in score.notes) {
        if (n.grace) continue
        val midi = n.midi
        if (midi < 0 || midi > 127) continue
        val staffRaw = n.staff
        var staffIdx = score.staves.indexOf(staffRaw)
        if (staffIdx < 0) staffIdx = if (staffRaw <= 1) 0 else 1
        staffIdx = staffIdx.coerceIn(0, staves - 1) + 1

        val startAbs = (maxOf(n.startBeats, 0.0) * DIV).roundToInt()
        val totalDur = snapUnits(n.durBeats.coerceAtLeast(0.05))
        if (startAbs < 0) continue

        val pieces = ArrayList<Triple<Int, Int, Int>>() // measureIdx, localStart, durU
        var pos = startAbs
        var remaining = totalDur
        var idx = measureIndexAt(startAbs)
        var guard = 0
        while (remaining > 0 && idx < measureCount && guard++ < 256) {
            val (mStart, mEnd) = measureBounds(idx)
            val local = pos - mStart
            if (local >= 0 && local < mEnd - mStart) {
                val avail = mEnd - pos
                val take = minOf(remaining, avail)
                for (part in splitDuration(take)) {
                    pieces.add(Triple(idx, pos - mStart, part))
                    pos += part
                }
                remaining -= take
                if (pos >= mEnd) idx++
            } else {
                idx++
            }
        }
        if (pieces.isEmpty()) continue

        val step: Int
        val alter: Int
        if (n.step in 0..6) {
            step = n.step
            alter = n.alter
        } else {
            val pc = ((midi % 12) + 12) % 12
            step = SHARP_STEPS[pc]
            alter = SHARP_ALTERS[pc]
        }
        pieces.forEachIndexed { i, (mIdx, localStart, durU) ->
            allSegs.add(
                DisplaySeg(
                    measureIdx = mIdx,
                    startU = localStart,
                    durU = durU,
                    midi = midi,
                    step = step,
                    alter = alter,
                    tieStart = i < pieces.size - 1,
                    tieStop = i > 0,
                    staffIdx = staffIdx
                )
            )
        }
    }

    // 和弦合并 + 分声部（同一谱表内按开始时间贪心分配到不重叠的声部）
    val unitsByStaff = HashMap<Int, ArrayList<ChordUnit>>()
    val unitIndex = HashMap<String, ChordUnit>()
    for (seg in allSegs) {
        val list = unitsByStaff.getOrPut(seg.staffIdx) { ArrayList() }
        val key = "${seg.staffIdx}|${seg.measureIdx}|${seg.startU}|${seg.durU}"
        val existing = unitIndex[key]
        if (existing != null) {
            if (existing.segs.none { it.midi == seg.midi }) existing.segs.add(seg)
        } else {
            val u = ChordUnit(seg.measureIdx, seg.startU, seg.durU, seg.staffIdx, arrayListOf(seg))
            unitIndex[key] = u
            list.add(u)
        }
    }

    for ((_, list) in unitsByStaff) {
        val sorted = list.sortedWith(compareBy<ChordUnit>({ measureStartsU[it.measureIdx] + it.startU }, { -it.durU }))
        val laneEnds = ArrayList<Int>()
        for (u in sorted) {
            val gStart = measureStartsU[u.measureIdx] + u.startU
            val gEnd = gStart + u.durU
            var chosen = -1
            for (li in laneEnds.indices) {
                if (laneEnds[li] <= gStart) {
                    chosen = li
                    break
                }
            }
            if (chosen < 0) {
                chosen = laneEnds.size
                laneEnds.add(gEnd)
            } else {
                laneEnds[chosen] = gEnd
            }
            u.lane = chosen
            for (s in u.segs) s.lane = chosen
        }
    }

    val sb = StringBuilder()
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    sb.append("<score-partwise version=\"3.1\">\n")
    sb.append("<part-list><score-part id=\"P1\"><part-name>Piano</part-name></score-part></part-list>\n")
    sb.append("<part id=\"P1\">\n")

    for (mIdx in 0 until measureCount) {
        val mNumber = firstMeasureNo + mIdx
        val mLen = measureBounds(mIdx).second - measureBounds(mIdx).first
        sb.append("<measure number=\"").append(mNumber).append("\">\n")
        if (mIdx == 0) {
            sb.append("<attributes><divisions>").append(DIV).append("</divisions>")
            sb.append("<key><fifths>").append(score.keyFifths).append("</fifths></key>")
            sb.append("<time><beats>").append(num.roundToInt()).append("</beats><beat-type>")
                .append(den.roundToInt()).append("</beat-type></time>")
            sb.append("<staves>").append(staves).append("</staves>")
            sb.append("<clef number=\"1\"><sign>G</sign><line>2</line></clef>")
            if (staves >= 2) sb.append("<clef number=\"2\"><sign>F</sign><line>4</line></clef>")
            sb.append("</attributes>\n")
        }

        val voices = ArrayList<Triple<Int, Int, ArrayList<ChordUnit>>>() // staffIdx, lane, units
        for (st in 1..staves) {
            val list = unitsByStaff[st] ?: ArrayList()
            val maxLane = list.maxOfOrNull { it.lane } ?: 0
            for (lane in 0..maxLane) {
                val inMeasure = list.filter { it.lane == lane && it.measureIdx == mIdx && it.startU < mLen }
                if (inMeasure.isEmpty() && lane != 0) continue
                voices.add(Triple(st, lane, ArrayList(inMeasure.sortedBy { it.startU })))
            }
        }

        voices.forEachIndexed { vi, (staffIdx, lane, units) ->
            val voiceId = (staffIdx - 1) * 4 + lane + 1
            if (units.isEmpty()) {
                emitRest(sb, measureLenU = mLen, durU = mLen, voiceId = voiceId, staffIdx = staffIdx, fullMeasure = true)
            } else {
                var cursor = 0
                for (u in units) {
                    if (u.startU > cursor) {
                        for (gap in splitDuration(u.startU - cursor)) {
                            emitRest(sb, measureLenU = mLen, durU = gap, voiceId = voiceId, staffIdx = staffIdx, fullMeasure = false)
                        }
                        cursor = u.startU
                    } else if (u.startU < cursor) {
                        continue
                    }
                    u.segs.forEachIndexed { si, seg ->
                        emitNote(sb, seg, voiceId = voiceId, staffIdx = staffIdx, isChord = si > 0)
                    }
                    cursor += u.durU
                }
                if (cursor < mLen) {
                    for (gap in splitDuration(mLen - cursor)) {
                        emitRest(sb, measureLenU = mLen, durU = gap, voiceId = voiceId, staffIdx = staffIdx, fullMeasure = false)
                    }
                }
            }
            if (vi < voices.size - 1) {
                sb.append("<backup><duration>").append(mLen).append("</duration></backup>\n")
            }
        }
        sb.append("</measure>\n")
    }
    sb.append("</part>\n</score-partwise>\n")
    return sb.toString()
}

private fun emitRest(sb: StringBuilder, measureLenU: Int, durU: Int, voiceId: Int, staffIdx: Int, fullMeasure: Boolean) {
    sb.append("<note><rest")
    if (fullMeasure && durU == measureLenU) sb.append(" measure=\"yes\"")
    sb.append("/>")
    sb.append("<duration>").append(durU).append("</duration>")
    sb.append("<voice>").append(voiceId).append("</voice>")
    if (fullMeasure && durU == measureLenU) {
        sb.append("<type>whole</type>")
    } else {
        val (type, dots) = typeFor(durU)
        sb.append("<type>").append(type).append("</type>")
        repeat(dots) { sb.append("<dot/>") }
    }
    sb.append("<staff>").append(staffIdx).append("</staff></note>\n")
}

private fun emitNote(sb: StringBuilder, seg: DisplaySeg, voiceId: Int, staffIdx: Int, isChord: Boolean) {
    val stepChar = STEP_NAMES[seg.step.coerceIn(0, 6)]
    val octave = floor((seg.midi - seg.alter) / 12.0).toInt() - 1
    sb.append("<note>")
    if (isChord) sb.append("<chord/>")
    sb.append("<pitch><step>").append(stepChar).append("</step>")
    if (seg.alter != 0) sb.append("<alter>").append(seg.alter).append("</alter>")
    sb.append("<octave>").append(octave).append("</octave></pitch>")
    sb.append("<duration>").append(seg.durU).append("</duration>")
    if (seg.tieStop) sb.append("<tie type=\"stop\"/>")
    if (seg.tieStart) sb.append("<tie type=\"start\"/>")
    sb.append("<voice>").append(voiceId).append("</voice>")
    val (type, dots) = typeFor(seg.durU)
    sb.append("<type>").append(type).append("</type>")
    repeat(dots) { sb.append("<dot/>") }
    sb.append("<staff>").append(staffIdx).append("</staff>")
    if (seg.tieStart || seg.tieStop) {
        sb.append("<notations>")
        if (seg.tieStop) sb.append("<tied type=\"stop\"/>")
        if (seg.tieStart) sb.append("<tied type=\"start\"/>")
        sb.append("</notations>")
    }
    sb.append("</note>\n")
}
