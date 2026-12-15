package com.qinpan.coach

import com.qinpan.coach.core.Coach
import com.qinpan.coach.core.applyHand
import com.qinpan.coach.core.parseMidi
import com.qinpan.coach.core.parseMusicXML
import java.io.File

/** 开发期自检：与网页版判定核心的输出对照，不参与界面。 */
object CoreCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val root = File(args.firstOrNull() ?: ".")
        fun check(cond: Boolean, msg: String) {
            if (!cond) throw AssertionError(msg)
        }
        val midi = parseMidi(File(root, "天空之城-主题.mid").readBytes(), "t")
        check(midi.events.size == 224, "theme midi events ${midi.events.size}")
        check(midi.noteCount == 356, "theme notes ${midi.noteCount}")
        check(midi.staves == listOf(1, 2), "staves ${midi.staves}")
        check(midi.minMidi == 36 && midi.maxMidi == 84, "range ${midi.minMidi}..${midi.maxMidi}")
        check(midi.events[0].midis == listOf(72), "first ${midi.events[0].midis}")
        check(kotlin.math.abs(midi.events[1].beats - 3.5) < 0.001, "ev1 beats ${midi.events[1].beats}")
        check(kotlin.math.abs(midi.tempos[0].bpm - 96.0) < 0.001, "bpm ${midi.tempos[0].bpm}")

        val full = parseMidi(File(root, "天空之城-完整版.mid").readBytes(), "t")
        check(full.events.size == 751, "full events ${full.events.size}")
        check(full.noteCount == 1044, "full notes ${full.noteCount}")
        check(full.staves == listOf(1), "full staves ${full.staves}")
        check(full.minMidi == 35 && full.maxMidi == 94, "full range")

        val xml = parseMusicXML(File(root, "天空之城-主题.xml").readText(), "t")
        check(xml.events.size == 224, "xml events ${xml.events.size}")
        check(xml.noteCount == 356, "xml notes ${xml.noteCount}")
        check(xml.staves == listOf(1, 2), "xml staves ${xml.staves}")
        check(xml.measureMin == 1 && xml.measureMax == 54, "xml measures ${xml.measureMin}..${xml.measureMax}")
        check(xml.events[0].midis == listOf(72), "xml first")

        val c = Coach(midi)
        var t = 1000.0
        check(c.noteOn(midi.events[0].midis[0], t).type == "hit", "hit")
        t += 100
        check(c.noteOn(1, t).type == "wrong", "wrong")
        t += 100
        check(c.noteOn(midi.events[1].midis[0], t).type == "hit", "hit2")
        t += 100
        val jump = c.noteOn(midi.events[5].midis[0], t)
        check(jump.type == "jump" && jump.skipped == 3, "jump ${jump.type} ${jump.skipped}")
        check(c.p == 6, "p ${c.p}")
        check(c.stats.correct == 3 && c.stats.wrong == 1 && c.stats.missed == 5 && c.stats.extra == 1 && c.stats.total == 356 && c.stats.jumps == 1, "stats")
        val rep = c.report()
        check(rep.accuracy == 1, "acc ${rep.accuracy}")
        check(rep.weakest[0].rate == 0, "weakest")
        check(rep.progress > 0.026 && rep.progress < 0.027, "progress")
        check(applyHand(midi, "left").events.size == 135, "left")
        check(applyHand(midi, "right").events.size == 159, "right")

        // 示例谱（与页面里的「载入示例」相同）
        val demo = parseMusicXML(demoXml(), "小星星")
        check(demo.events.size == 28, "demo events ${demo.events.size}")
        check(demo.noteCount == 36, "demo notes ${demo.noteCount}")
        check(demo.staves == listOf(1, 2), "demo staves ${demo.staves}")
        println("CORE CHECK OK")
    }

    private fun demoXml(): String {
        fun note(name: String, dur: Int, staff: Int, isChord: Boolean): String {
            val m = Regex("^([A-G])(#|b)?(\\d)$").find(name)!!
            val alter = when (m.groupValues[2]) { "#" -> 1; "b" -> -1; else -> 0 }
            val type = if (dur >= 4) "whole" else if (dur >= 2) "half" else "quarter"
            return "<note>" + (if (isChord) "<chord/>" else "") +
                "<pitch><step>${m.groupValues[1]}</step>" + (if (alter != 0) "<alter>$alter</alter>" else "") +
                "<octave>${m.groupValues[3]}</octave></pitch><duration>$dur</duration><voice>1</voice>" +
                "<type>$type</type><staff>$staff</staff></note>"
        }
        val bars = listOf(
            Triple(listOf("C4" to 1, "C4" to 1, "G4" to 1, "G4" to 1), "C3", 0),
            Triple(listOf("A4" to 1, "A4" to 1, "G4" to 2), "F3", 0),
            Triple(listOf("F4" to 1, "F4" to 1, "E4" to 1, "E4" to 1), "C3", 0),
            Triple(listOf("D4" to 1, "D4" to 1, "C4" to 2), "G2", 0),
            Triple(listOf("G4" to 1, "G4" to 1, "F4" to 1, "F4" to 1), "C3", 0),
            Triple(listOf("E4" to 1, "E4" to 1, "D4" to 2), "F3", 0),
            Triple(listOf("G4" to 1, "G4" to 1, "F4" to 1, "F4" to 1), "C3", 0),
            Triple(listOf("E4" to 1, "E4" to 1, "D4" to 2), "G2", 0)
        )
        val body = bars.mapIndexed { i, bar ->
            val mel = bar.first.joinToString("") { note(it.first, it.second, 1, false) }
            val bass = note(bar.second, 4, 2, false)
            "<measure number=\"${i + 1}\">" +
                (if (i == 0) "<attributes><divisions>1</divisions><time><beats>4</beats><beat-type>4</beat-type></time><clef><sign>G</sign><line>2</line></clef></attributes>" else "") +
                mel + "<backup><duration>4</duration></backup>" + bass + "</measure>"
        }.joinToString("")
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><score-partwise version=\"3.1\"><work><work-title>小星星（左右手示例）</work-title></work><part-list><score-part id=\"P1\"><part-name>Piano</part-name></score-part></part-list><part id=\"P1\">$body</part></score-partwise>"
    }
}
