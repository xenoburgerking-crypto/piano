package com.qinpan.coach.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

data class Tempo(val beats: Double, val bpm: Double)
data class TimeSig(val beats: Double, val num: Double, val den: Double)

data class Note(
    val midi: Int,
    val startBeats: Double,
    var durBeats: Double,
    var measure: Int?,
    val staff: Int,
    val voice: String,
    val part: Int,
    val track: Int = 0,
    val grace: Boolean = false,
    val tieStart: Boolean = false,
    val tieStop: Boolean = false,
    // 记谱拼写：step 0..6 = C..B，-1 表示来自 MIDI、没有拼写信息
    val step: Int = -1,
    val alter: Int = 0,
    // 延音线合并前的分段起点（相对 startBeats），仅用于谱面显示
    val tieOffsets: MutableList<Double> = ArrayList()
)

data class Rest(
    val startBeats: Double,
    val durBeats: Double,
    val staff: Int,
    val measure: Int?
)

class ScoreEvent(
    val beats: Double,
    val midis: MutableList<Int>,
    val notes: MutableList<Note>,
    var measure: Int?,
    var durBeats: Double,
    val staffs: MutableSet<Int>
) {
    var index: Int = 0
    var sec: Double = 0.0
    var beatGap: Double = 0.0

    // 判定运行态
    var remaining: MutableSet<Int> = HashSet()
    var status: String = "pending"
    var hits: Int = 0
    var hitTime: Double? = null
    var wrong: Int = 0
    var missedList: MutableList<Int>? = null
    var localIndex: Int = 0
}

data class Score(
    val title: String,
    val source: String,
    val notes: List<Note>,
    val events: List<ScoreEvent>,
    val tempos: List<Tempo>,
    val timeSigs: List<TimeSig>,
    var measureStarts: List<Double>? = null,
    val minMidi: Int,
    val maxMidi: Int,
    val endBeats: Double,
    val endSec: Double,
    val staves: List<Int>,
    val measureMin: Int,
    val measureMax: Int,
    val noteCount: Int,
    val keyFifths: Int = 0,
    val rests: List<Rest> = emptyList()
)

object MidiUtil {
    private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun midiToName(midi: Int): String {
        val m = midi
        val n = ((m % 12) + 12) % 12
        val oct = floor(m / 12.0).toInt() - 1
        return NAMES[n] + oct
    }

    fun isBlackKey(midi: Int): Boolean {
        val m = midi
        val n = ((m % 12) + 12) % 12
        return n == 1 || n == 3 || n == 6 || n == 8 || n == 10
    }
}

fun secAtBeats(beats: Double, map: List<Tempo>): Double {
    var sec = 0.0
    for (i in map.indices) {
        val a = map[i]
        val nextBeat = if (i + 1 < map.size) map[i + 1].beats else Double.POSITIVE_INFINITY
        if (beats <= a.beats) return sec
        val upto = minOf(beats, nextBeat)
        sec += (upto - a.beats) * (60.0 / a.bpm)
        if (beats <= nextBeat) return sec
    }
    return sec
}

fun beatAtSec(sec: Double, tempos: List<Tempo>?): Double {
    if (tempos.isNullOrEmpty()) return sec * 2.0
    var acc = 0.0
    for (i in tempos.indices) {
        val a = tempos[i]
        if (i + 1 >= tempos.size) return a.beats + (sec - acc) * a.bpm / 60.0
        val next = tempos[i + 1]
        val dur = (next.beats - a.beats) * 60.0 / a.bpm
        if (sec < acc + dur) return a.beats + (sec - acc) * a.bpm / 60.0
        acc += dur
    }
    return tempos[tempos.size - 1].beats
}

fun nearlyEqual(a: Double, b: Double, eps: Double = 1e-6) = abs(a - b) < eps
