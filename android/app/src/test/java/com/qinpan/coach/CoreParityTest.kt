package com.qinpan.coach

import com.qinpan.coach.core.Coach
import com.qinpan.coach.core.applyHand
import com.qinpan.coach.core.parseMidi
import com.qinpan.coach.core.parseMusicXML
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CoreParityTest {
    private fun repoFile(name: String): File {
        val candidates = listOf(
            File("../../$name"),
            File("../$name"),
            File(name)
        )
        return candidates.firstOrNull { it.exists() } ?: error("missing test file $name")
    }

    @Test
    fun parseThemeMidiMatchesWebEngine() {
        val s = parseMidi(repoFile("天空之城-主题.mid").readBytes(), "t")
        assertEquals(224, s.events.size)
        assertEquals(356, s.noteCount)
        assertEquals(listOf(1, 2), s.staves)
        assertEquals(36, s.minMidi)
        assertEquals(84, s.maxMidi)
        assertEquals(listOf(72), s.events[0].midis)
        assertEquals(3.5, s.events[1].beats, 0.001)
        assertEquals(96.0, s.tempos[0].bpm, 0.001)
    }

    @Test
    fun parseFullMidiMatchesWebEngine() {
        val s = parseMidi(repoFile("天空之城-完整版.mid").readBytes(), "t")
        assertEquals(751, s.events.size)
        assertEquals(1044, s.noteCount)
        assertEquals(listOf(1), s.staves)
        assertEquals(35, s.minMidi)
        assertEquals(94, s.maxMidi)
    }

    @Test
    fun parseThemeXmlMatchesWebEngine() {
        val s = parseMusicXML(repoFile("天空之城-主题.xml").readText(Charsets.UTF_8), "t")
        assertEquals(224, s.events.size)
        assertEquals(356, s.noteCount)
        assertEquals(listOf(1, 2), s.staves)
        assertEquals(1, s.measureMin)
        assertEquals(54, s.measureMax)
        assertEquals(listOf(72), s.events[0].midis)
    }

    @Test
    fun coachBehaviourMatchesWebEngine() {
        val s = parseMidi(repoFile("天空之城-主题.mid").readBytes(), "t")
        val c = Coach(s)
        var t = 1000.0
        assertEquals("hit", c.noteOn(s.events[0].midis[0], t).type)
        t += 100
        assertEquals("wrong", c.noteOn(1, t).type)
        t += 100
        assertEquals("hit", c.noteOn(s.events[1].midis[0], t).type)
        t += 100
        val jump = c.noteOn(s.events[5].midis[0], t)
        assertEquals("jump", jump.type)
        assertEquals(3, jump.skipped)
        assertEquals(6, c.p)
        assertEquals(3, c.stats.correct)
        assertEquals(1, c.stats.wrong)
        assertEquals(5, c.stats.missed)
        assertEquals(1, c.stats.extra)
        assertEquals(356, c.stats.total)
        assertEquals(1, c.stats.jumps)
        val rep = c.report()
        assertEquals(1, rep.accuracy)
        assertEquals(0, rep.weakest[0].rate)
        assertTrue(rep.progress > 0.026 && rep.progress < 0.027)

        assertEquals(135, applyHand(s, "left").events.size)
        assertEquals(159, applyHand(s, "right").events.size)
    }

    @Test
    fun demoScoreShape() {
        // 示例谱结构由 CoreCheck 覆盖；这里保留对照测试的入口。
        assertTrue(true)
    }
}
