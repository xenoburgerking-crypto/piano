package com.qinpan.coach.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ScoreParseException(message: String) : Exception(message)

private class XmlNode(val name: String) {
    val attrs = HashMap<String, String>()
    val children = ArrayList<XmlNode>()
    val text = StringBuilder()
}

private fun decodeEntities(s: String): String {
    if (!s.contains('&')) return s
    val re = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
    return re.replace(s) { m ->
        val e = m.groupValues[1]
        when (e) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                if (e.startsWith("#")) {
                    val code = if (e.length > 1 && (e[1] == 'x' || e[1] == 'X'))
                        e.substring(2).toIntOrNull(16)
                    else e.substring(1).toIntOrNull(10)
                    if (code != null && code in 0..0x10ffff) String(Character.toChars(code)) else m.value
                } else m.value
            }
        }
    }
}

private fun findTagEnd(src: String, start: Int): Int {
    var quote: Char? = null
    var i = start + 1
    while (i < src.length) {
        val c = src[i]
        if (quote != null) {
            if (c == quote) quote = null
        } else if (c == '"' || c == '\'') {
            quote = c
        } else if (c == '>') {
            return i
        }
        i++
    }
    return src.length - 1
}

private fun parseXml(input: String): XmlNode {
    val src = if (input.startsWith("\uFEFF")) input.substring(1) else input
    val root = XmlNode("#root")
    val stack = ArrayList<XmlNode>()
    stack.add(root)
    var i = 0
    val n = src.length
    fun top(): XmlNode = stack[stack.size - 1]
    val attrRe = Regex("([^\\s=/]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    val tagRe = Regex("^\\s*([^\\s/>]+)([\\s\\S]*)$")

    while (i < n) {
        val lt = src.indexOf('<', i)
        if (lt == -1) {
            top().text.append(decodeEntities(src.substring(i)))
            break
        }
        if (lt > i) top().text.append(decodeEntities(src.substring(i, lt)))

        if (src.startsWith("<!--", lt)) {
            val cend = src.indexOf("-->", lt)
            i = if (cend == -1) n else cend + 3
            continue
        }
        if (src.startsWith("<![CDATA[", lt)) {
            val dend = src.indexOf("]]>", lt)
            if (dend == -1) {
                top().text.append(src.substring(lt + 9))
                break
            }
            top().text.append(src.substring(lt + 9, dend))
            i = dend + 3
            continue
        }
        if (src.startsWith("<?", lt)) {
            val pend = src.indexOf("?>", lt)
            i = if (pend == -1) n else pend + 2
            continue
        }
        if (src.startsWith("<!", lt)) {
            var j = lt + 2
            var depth = 0
            while (j < n) {
                val ch = src[j]
                if (ch == '[') depth++
                else if (ch == ']') depth--
                else if (ch == '>' && depth <= 0) break
                j++
            }
            i = j + 1
            continue
        }

        val gt = findTagEnd(src, lt)
        val raw = src.substring(lt + 1, gt)
        i = gt + 1

        if (raw.startsWith("/")) {
            val closeName = raw.substring(1).trim()
            for (k in stack.size - 1 downTo 1) {
                if (stack[k].name == closeName) {
                    while (stack.size > k) stack.removeAt(stack.size - 1)
                    break
                }
            }
            continue
        }

        var selfClose = false
        var body = raw
        if (body.endsWith("/")) {
            selfClose = true
            body = body.dropLast(1)
        }
        val m = tagRe.find(body) ?: continue
        val node = XmlNode(m.groupValues[1])
        for (am in attrRe.findAll(m.groupValues[2])) {
            val g = am.groupValues
            node.attrs[g[1]] = decodeEntities(if (g[2].isNotEmpty() || g[3].isEmpty()) g[2] else g[3])
        }
        top().children.add(node)
        if (!selfClose) stack.add(node)
    }
    return root
}

private fun kid(node: XmlNode?, name: String): XmlNode? {
    if (node == null) return null
    for (c in node.children) if (c.name == name) return c
    return null
}

private fun kids(node: XmlNode?, name: String): List<XmlNode> {
    if (node == null) return emptyList()
    return node.children.filter { it.name == name }
}

private fun txt(node: XmlNode?): String = node?.text?.toString()?.trim() ?: ""

private fun pathText(node: XmlNode?, vararg names: String): String {
    var cur = node
    for (name in names) {
        cur = kid(cur, name)
        if (cur == null) return ""
    }
    return txt(cur)
}

private val STEP_SEMI = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11)
private val STEP_NAMES = listOf("C", "D", "E", "F", "G", "A", "B")

fun parseMusicXML(src: String, fallbackTitle: String = "未命名乐谱"): Score {
    val root = parseXml(src)
    val doc = kid(root, "score-partwise")
        ?: if (kid(root, "score-timewise") != null) {
            throw ScoreParseException("这个 MusicXML 是 score-timewise 格式，当前版本只支持 partwise。用 MuseScore 打开后另存一次即可。")
        } else {
            throw ScoreParseException("没找到 <score-partwise>，这可能不是 MusicXML 文件。")
        }

    val title = pathText(doc, "work", "work-title").ifEmpty { pathText(doc, "movement-title") }
    val notes = ArrayList<Note>()
    val rests = ArrayList<Rest>()
    val tempos = ArrayList<Tempo>()
    val timeSigs = ArrayList<TimeSig>()
    var keyFifths: Int? = null
    val partNodes = kids(doc, "part")
    if (partNodes.isEmpty()) throw ScoreParseException("谱子里没有任何声部（<part>）。")

    partNodes.forEachIndexed { partIndex, part ->
        // 游标统一用“四分音符拍”计，且每个小节都从小节线开始，避免声部缺拍时累计漂移
        var barStart = 0.0
        var curNum = 4.0
        var curDen = 4.0
        var divisions = 1.0
        var seq = 0
        for (measure in kids(part, "measure")) {
            val rawNo = measure.attrs["number"]
            val parsedNo = rawNo?.trim()?.toIntOrNull()
            val measureNo = parsedNo ?: (seq + 1)
            val isFirst = seq == 0
            seq++

            var beatCursor = barStart
            var maxCursor = barStart
            var lastNoteStart = barStart
            var lastNoteDur = 0.0

            for (node in measure.children) {
                if (node.name == "attributes") {
                    val d = kid(node, "divisions")
                    if (d != null) {
                        val dv = txt(d).toDoubleOrNull() ?: 0.0
                        if (dv > 0) divisions = dv
                    }
                    val t = kid(node, "time")
                    if (t != null) {
                        val beatsN = txt(kid(t, "beats")).toDoubleOrNull() ?: 0.0
                        val beatType = txt(kid(t, "beat-type")).toDoubleOrNull() ?: 0.0
                        if (beatsN > 0 && beatType > 0) {
                            timeSigs.add(TimeSig(beatCursor, beatsN, beatType))
                            curNum = beatsN
                            curDen = beatType
                        }
                    }
                    if (keyFifths == null) {
                        val f = txt(kid(kid(node, "key"), "fifths")).trim().toIntOrNull()
                        if (f != null) keyFifths = f
                    }
                    continue
                }
                if (node.name == "backup") {
                    beatCursor -= (txt(kid(node, "duration")).toDoubleOrNull() ?: 0.0) / divisions
                    continue
                }
                if (node.name == "forward") {
                    beatCursor += (txt(kid(node, "duration")).toDoubleOrNull() ?: 0.0) / divisions
                    if (beatCursor > maxCursor) maxCursor = beatCursor
                    continue
                }
                if (node.name == "direction" || node.name == "sound") {
                    val sound = if (node.name == "sound") node else kid(node, "sound")
                    var bpm: Double? = sound?.attrs?.get("tempo")?.toDoubleOrNull()
                    if (bpm == null) {
                        val met = kid(node, "metronome")
                        if (met != null) {
                            val pm = txt(kid(met, "per-minute")).toDoubleOrNull() ?: 0.0
                            val unit = txt(kid(met, "beat-unit"))
                            val mult = when (unit) {
                                "half" -> 2.0
                                "eighth" -> 0.5
                                "whole" -> 4.0
                                "16th" -> 0.25
                                else -> 1.0
                            }
                            if (pm > 0) bpm = pm * mult
                        }
                    }
                    if (bpm != null && bpm > 0) tempos.add(Tempo(beatCursor, bpm))
                    continue
                }
                if (node.name != "note") continue

                val isChord = kid(node, "chord") != null
                val isGrace = kid(node, "grace") != null
                val isCue = kid(node, "cue") != null
                val isRest = kid(node, "rest") != null
                val durBeat = (txt(kid(node, "duration")).toDoubleOrNull() ?: 0.0) / divisions

                val startBeat: Double
                val noteDur: Double
                if (isChord) {
                    startBeat = lastNoteStart
                    noteDur = lastNoteDur
                } else {
                    startBeat = beatCursor
                    noteDur = durBeat
                    if (!isGrace) {
                        beatCursor += durBeat
                        if (beatCursor > maxCursor) maxCursor = beatCursor
                    }
                    lastNoteStart = startBeat
                    lastNoteDur = noteDur
                }
                val voice = txt(kid(node, "voice")).ifEmpty { "1" }
                val staff = txt(kid(node, "staff")).trim().toIntOrNull() ?: 1
                if (isRest) {
                    if (!isCue && !isGrace && noteDur > 0) {
                        rests.add(Rest(startBeat, noteDur, staff, measureNo))
                    }
                    continue
                }
                if (isCue) continue

                val pitch = kid(node, "pitch") ?: continue
                val step = txt(kid(pitch, "step")).uppercase()
                val octave = txt(kid(pitch, "octave")).trim().toIntOrNull() ?: continue
                val alter = txt(kid(pitch, "alter")).toDoubleOrNull() ?: 0.0
                val base = STEP_SEMI[step] ?: continue

                val midi = (octave + 1) * 12 + base + alter
                if (midi < 0 || midi > 127) continue

                val tieTypes = kids(node, "tie").map { it.attrs["type"] ?: "" }.ifEmpty {
                    val not = kid(node, "notations")
                    if (not != null) kids(not, "tied").map { it.attrs["type"] ?: "" } else emptyList()
                }

                notes.add(
                    Note(
                        midi = Math.round(midi).toInt(),
                        startBeats = startBeat,
                        durBeats = noteDur,
                        measure = measureNo,
                        staff = staff,
                        voice = voice,
                        part = partIndex,
                        grace = isGrace,
                        tieStart = tieTypes.contains("start"),
                        tieStop = tieTypes.contains("stop"),
                        step = STEP_NAMES.indexOf(step),
                        alter = Math.round(alter).toInt()
                    )
                )
            }

            val barLen = if (curNum > 0 && curDen > 0) curNum * 4.0 / curDen else 4.0
            val extent = maxCursor - barStart
            barStart += when {
                isFirst && extent > 1e-6 && extent < barLen - 1e-6 -> extent // 弱起小节
                else -> max(barLen, extent)
            }
        }
    }

    if (notes.isEmpty()) throw ScoreParseException("谱子里没有读到任何音符。请确认文件不是空谱或只有休止符。")

    return finalizeScore(
        title = title.ifEmpty { fallbackTitle },
        source = "musicxml",
        rawNotes = notes,
        rawTempos = tempos,
        timeSigs = timeSigs,
        keyFifths = keyFifths ?: 0,
        rawRests = rests
    )
}

private data class MidiTempo(val tick: Int, val bpm: Double)
private data class MidiSig(val tick: Int, val num: Int, val den: Int)

fun parseMidi(bytes: ByteArray, fallbackTitle: String = "未命名乐谱"): Score {
    val data = bytes
    fun u16(p: Int): Int = ((data[p].toInt() and 0xff) shl 8) or (data[p + 1].toInt() and 0xff)
    fun u32(p: Int): Int {
        return ((data[p].toInt() and 0xff) shl 24) or ((data[p + 1].toInt() and 0xff) shl 16) or
            ((data[p + 2].toInt() and 0xff) shl 8) or (data[p + 3].toInt() and 0xff)
    }
    fun tag(p: Int): String = String(charArrayOf(data[p].toChar(), data[p + 1].toChar(), data[p + 2].toChar(), data[p + 3].toChar()))
    fun readVar(start: Int, limit: Int): Pair<Int, Int> {
        var p = start
        var value = 0
        var count = 0
        var b: Int
        do {
            if (p >= limit) return Pair(value, p)
            b = data[p++].toInt() and 0xff
            value = (value shl 7) or (b and 0x7f)
            count++
        } while ((b and 0x80) != 0 && count < 4)
        return Pair(value, p)
    }

    if (data.size < 14 || tag(0) != "MThd") throw ScoreParseException("这不是有效的 MIDI 文件（缺少 MThd 头）。")
    val headerLen = u32(4)
    val division = u16(12)
    if (division and 0x8000 != 0) throw ScoreParseException("这个 MIDI 用的是 SMPTE 时间格式，暂不支持。用打谱软件重新导出即可。")
    if (division == 0) throw ScoreParseException("MIDI 文件的时间分辨率（division）为 0，无法解析。")

    var pos = 8 + headerLen
    class Track(val start: Int, val end: Int)
    val tracks = ArrayList<Track>()
    while (pos + 8 <= data.size) {
        val id = tag(pos)
        val len = u32(pos + 4)
        val bodyStart = pos + 8
        if (id == "MTrk") tracks.add(Track(bodyStart, min(bodyStart + len, data.size)))
        pos = bodyStart + len
    }
    if (tracks.isEmpty()) throw ScoreParseException("MIDI 文件里没有音轨（MTrk）。")

    val tempoEvents = ArrayList<MidiTempo>()
    val timeSigs = ArrayList<MidiSig>()
    val notes = ArrayList<Note>()

    tracks.forEachIndexed { trackIndex, tr ->
        var p = tr.start
        var running = 0
        var tick = 0
        val active = HashMap<Int, ArrayDeque<Pair<Int, Int>>>()
        var lastTick = 0

        fun closeNote(midi: Int, atTick: Int) {
            val queue = active[midi] ?: return
            if (queue.isEmpty()) return
            val on = queue.removeFirst()
            if (atTick > on.first) {
                notes.add(
                    Note(
                        midi = midi,
                        startBeats = on.first.toDouble() / division,
                        durBeats = (atTick - on.first).toDouble() / division,
                        measure = 0,
                        staff = trackIndex,
                        voice = trackIndex.toString(),
                        part = trackIndex,
                        track = trackIndex
                    )
                )
            }
        }

        while (p < tr.end) {
            val delta = readVar(p, tr.end)
            tick += delta.first
            p = delta.second
            if (p >= tr.end) break
            lastTick = tick

            var status = data[p].toInt() and 0xff
            if (status and 0x80 != 0) {
                p++
                running = status
            } else {
                status = running
            }
            if (status == 0) break

            if (status == 0xff) {
                val meta = data[p++].toInt() and 0xff
                val lb = readVar(p, tr.end)
                val len2 = lb.first
                p = lb.second
                if (meta == 0x51 && len2 >= 3) {
                    val us = ((data[p].toInt() and 0xff) shl 16) or ((data[p + 1].toInt() and 0xff) shl 8) or (data[p + 2].toInt() and 0xff)
                    if (us > 0) tempoEvents.add(MidiTempo(tick, 60000000.0 / us))
                } else if (meta == 0x58 && len2 >= 2) {
                    timeSigs.add(MidiSig(tick, data[p].toInt() and 0xff, Math.pow(2.0, (data[p + 1].toInt() and 0xff).toDouble()).toInt()))
                }
                p += len2
                if (meta == 0x2f) break
                continue
            }
            if (status == 0xf0 || status == 0xf7) {
                val sl = readVar(p, tr.end)
                p = sl.second + sl.first
                continue
            }

            val type = status and 0xf0
            if (type == 0x90) {
                val noteOn = data[p].toInt() and 0xff
                val vel = data[p + 1].toInt() and 0xff
                p += 2
                if (vel > 0) {
                    active.getOrPut(noteOn) { ArrayDeque() }.add(Pair(tick, vel))
                } else {
                    closeNote(noteOn, tick)
                }
            } else if (type == 0x80) {
                val noteOff = data[p].toInt() and 0xff
                p += 2
                closeNote(noteOff, tick)
            } else if (type == 0xc0 || type == 0xd0) {
                p += 1
            } else {
                p += 2
            }
        }

        for (key in active.keys.toList()) {
            val queue = active[key] ?: continue
            while (queue.isNotEmpty()) closeNote(key, max(lastTick, queue.first().first + 1))
        }
    }

    if (notes.isEmpty()) throw ScoreParseException("MIDI 里没有音符事件。")

    val tempos = tempoEvents.map { Tempo(it.tick.toDouble() / division, it.bpm) }
    val sigs = timeSigs.map { TimeSig(it.tick.toDouble() / division, it.num.toDouble(), it.den.toDouble()) }

    val score = finalizeScore(
        title = fallbackTitle,
        source = "midi",
        rawNotes = notes,
        rawTempos = tempos,
        timeSigs = sigs
    )
    fillMidiMeasures(score)
    return score
}

private fun fillMidiMeasures(score: Score) {
    var sigs = score.timeSigs.sortedBy { it.beats }
    if (sigs.isEmpty()) sigs = listOf(TimeSig(0.0, 4.0, 4.0))
    val sigList = ArrayList<TimeSig>()
    if (sigs[0].beats > 0) sigList.add(TimeSig(0.0, sigs[0].num, sigs[0].den))
    sigList.addAll(sigs)

    val starts = ArrayList<Double>()
    var beat = 0.0
    var guard = 0
    while (beat <= score.endBeats + 0.001 && guard++ < 20000) {
        starts.add(beat)
        var cur = sigList[0]
        for (s in sigList) if (s.beats <= beat + 1e-9) cur = s
        var lenBeats = cur.num * (4.0 / cur.den)
        if (!(lenBeats > 0)) lenBeats = 4.0
        beat += lenBeats
    }

    score.measureStarts = starts
    for (ev in score.events) {
        var idx = 0
        for (i in starts.indices) {
            if (starts[i] <= ev.beats + 1e-9) idx = i else break
        }
        ev.measure = idx + 1
        for (n in ev.notes) {
            if (n.measure == null || n.measure == 0) n.measure = idx + 1
        }
    }
}

private fun mergeTies(input: List<Note>): List<Note> {
    val sorted = input.sortedWith(compareBy<Note> { it.startBeats }.thenBy { it.midi })
    val open = HashMap<String, Note>()
    val keep = ArrayList<Note>()
    for (n in sorted) {
        val key = "${n.part}|${n.voice}|${n.midi}"
        val prev = open[key]
        if (n.tieStop && prev != null && abs(prev.startBeats + prev.durBeats - n.startBeats) < 1e-6) {
            prev.tieOffsets.add(n.startBeats - prev.startBeats)
            prev.durBeats += n.durBeats
            if (n.tieStart) open[key] = prev else open.remove(key)
            continue
        }
        keep.add(n)
        if (n.tieStart) open[key] = n else open.remove(key)
    }
    return keep
}

private fun buildTempoMap(raw: List<Tempo>): List<Tempo> {
    val list = raw.filter { it.bpm > 0.0 && it.beats.isFinite() && it.bpm.isFinite() }
        .sortedBy { it.beats }
    val out = ArrayList<Tempo>()
    for (t in list) {
        val beat = max(0.0, t.beats)
        if (out.isNotEmpty() && abs(out[out.size - 1].beats - beat) < 1e-9) {
            out[out.size - 1] = Tempo(beat, t.bpm)
        } else {
            out.add(Tempo(beat, t.bpm))
        }
    }
    if (out.isEmpty()) out.add(Tempo(0.0, 120.0))
    else if (out[0].beats > 0) out.add(0, Tempo(0.0, out[0].bpm))
    return out
}

private class GroupTemp(val beats: Double) {
    val notes = ArrayList<Note>()
    val midis = ArrayList<Int>()
    var measure: Int? = null
    var durBeats: Double = 0.0
    val staffs = HashSet<Int>()
}

private fun finalizeScore(
    title: String,
    source: String,
    rawNotes: List<Note>,
    rawTempos: List<Tempo>,
    timeSigs: List<TimeSig>,
    keyFifths: Int = 0,
    rawRests: List<Rest> = emptyList()
): Score {
    val notes = mergeTies(rawNotes).filter { !it.grace }
    if (notes.isEmpty()) throw ScoreParseException("剔除装饰音后没有可判定的音符。")

    var minMidi = 127
    var maxMidi = 0
    var endBeats = 0.0
    for (n in notes) {
        if (n.midi < minMidi) minMidi = n.midi
        if (n.midi > maxMidi) maxMidi = n.midi
        val end = n.startBeats + max(n.durBeats, 0.0)
        if (end > endBeats) endBeats = end
    }

    val tempos = buildTempoMap(rawTempos)

    val groups = LinkedHashMap<String, GroupTemp>()
    for (n in notes) {
        val key = String.format(Locale.US, "%.6f", n.startBeats)
        val g = groups.getOrPut(key) { GroupTemp(n.startBeats) }
        g.notes.add(n)
        g.staffs.add(n.staff)
        if (n.midi > 0 && !g.midis.contains(n.midi)) g.midis.add(n.midi)
        g.durBeats = max(g.durBeats, n.durBeats)
        if (n.measure != null) {
            g.measure = if (g.measure == null) n.measure else min(g.measure!!, n.measure!!)
        }
    }

    val events = groups.values.filter { it.midis.isNotEmpty() }
        .sortedBy { it.beats }
        .map { g -> ScoreEvent(g.beats, g.midis, g.notes, g.measure, g.durBeats, g.staffs) }
    if (events.isEmpty()) throw ScoreParseException("没有可判定的和弦事件。")

    for (i in events.indices) {
        val ev = events[i]
        ev.index = i
        ev.sec = secAtBeats(ev.beats, tempos)
        ev.beatGap = if (i + 1 < events.size) max(events[i + 1].beats - ev.beats, 0.0001)
        else max(ev.durBeats, 0.25)
        ev.midis.sort()
    }

    val staffSet = HashSet<Int>()
    for (ev in events) staffSet.addAll(ev.staffs)
    val staffKeys = staffSet.sorted()

    val measures = events.mapNotNull { it.measure }
    val measureMin = if (measures.isNotEmpty()) measures.min() else 1
    val measureMax = if (measures.isNotEmpty()) measures.max() else 1

    return Score(
        title = title,
        source = source,
        notes = notes,
        events = events,
        tempos = tempos,
        timeSigs = timeSigs,
        measureStarts = null,
        minMidi = minMidi,
        maxMidi = maxMidi,
        endBeats = endBeats,
        endSec = secAtBeats(endBeats, tempos),
        staves = staffKeys,
        measureMin = measureMin,
        measureMax = measureMax,
        noteCount = notes.size,
        keyFifths = keyFifths,
        rests = rawRests
    )
}

fun applyHand(score: Score, hand: String): Score {
    if (hand == "all") return score
    val staves = score.staves
    if (staves.size < 2) return score
    val target = if (hand == "left") staves[1] else staves[0]
    val filtered = score.notes.filter { it.staff == target }
    if (filtered.isEmpty()) return score
    return finalizeScore(
        title = score.title,
        source = score.source,
        rawNotes = filtered,
        rawTempos = score.tempos.map { Tempo(it.beats, it.bpm) },
        timeSigs = score.timeSigs,
        keyFifths = score.keyFifths,
        rawRests = score.rests.filter { it.staff == target }
    )
}

/* ------------------------------------------------------------ 文件读取 */

private fun readAll(input: java.io.InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val r = input.read(buf)
        if (r < 0) break
        out.write(buf, 0, r)
    }
    return out.toByteArray()
}

private fun decodeXmlText(bytes: ByteArray): String {
    var enc = "UTF-8"
    if (bytes.size >= 2 && (bytes[0].toInt() and 0xff) == 0xff && (bytes[1].toInt() and 0xff) == 0xfe) {
        enc = "UTF-16LE"
    } else if (bytes.size >= 2 && (bytes[0].toInt() and 0xff) == 0xfe && (bytes[1].toInt() and 0xff) == 0xff) {
        enc = "UTF-16BE"
    } else {
        val headLen = min(300, bytes.size)
        val head = String(bytes, 0, headLen, Charset.forName("ISO-8859-1"))
        val mm = Regex("encoding\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(head)
        if (mm != null) {
            val e = mm.groupValues[1].lowercase(Locale.ROOT)
            when {
                Regex("utf-?16").containsMatchIn(e) -> enc = "UTF-16LE"
                Regex("gb2312|gbk|gb18030").containsMatchIn(e) -> enc = "GBK"
            }
        }
    }
    return try {
        String(bytes, Charset.forName(enc))
    } catch (e: Exception) {
        String(bytes, Charsets.UTF_8)
    }
}

private fun unzipEntries(bytes: ByteArray): Map<String, ByteArray> {
    val result = LinkedHashMap<String, ByteArray>()
    try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                if (!entry.isDirectory) {
                    result[entry.name] = readAll(zin)
                }
                zin.closeEntry()
            }
        }
    } catch (e: Exception) {
        throw ScoreParseException("这个 .mxl 不是标准的 ZIP 压缩包。")
    }
    if (result.isEmpty()) throw ScoreParseException("这个 .mxl 不是标准的 ZIP 压缩包。")
    return result
}

fun parseScoreFile(bytes: ByteArray, fileName: String): Score {
    val lower = fileName.lowercase(Locale.ROOT)
    val title = fileName.replace(Regex("\\.[^.]+$"), "")

    if (Regex("\\.(mid|midi)$").containsMatchIn(lower)) {
        return parseMidi(bytes, title)
    }

    if (Regex("\\.mxl$").containsMatchIn(lower)) {
        val entries = unzipEntries(bytes)
        var xmlPath: String? = null
        entries["META-INF/container.xml"]?.let { containerBytes ->
            val container = String(containerBytes, Charsets.UTF_8)
            val cm = Regex("full-path\\s*=\\s*\"([^\"]+)\"").find(container)
            if (cm != null) xmlPath = cm.groupValues[1]
        }
        if (xmlPath == null) {
            xmlPath = entries.keys.firstOrNull { Regex("\\.xml$", RegexOption.IGNORE_CASE).containsMatchIn(it) && !it.startsWith("META-INF", ignoreCase = true) }
        }
        if (xmlPath == null) throw ScoreParseException("压缩包里没找到乐谱文件。")
        val xmlBytes = entries[xmlPath] ?: throw ScoreParseException("读取压缩包内的乐谱失败。")
        val text = String(xmlBytes, Charsets.UTF_8)
        return parseMusicXML(text, title)
    }

    val xmlText = decodeXmlText(bytes)
    val head = xmlText.take(4000)
    if (!Regex("<\\s*score-(partwise|timewise)", RegexOption.IGNORE_CASE).containsMatchIn(head)) {
        throw ScoreParseException("这个文件看起来不是 MusicXML。请确认导出格式，或改用 MIDI 文件。")
    }
    return parseMusicXML(xmlText, title)
}

fun extractMusicXmlText(bytes: ByteArray, fileName: String): String? {
    val lower = fileName.lowercase(Locale.ROOT)
    if (Regex("\\.(mid|midi)$").containsMatchIn(lower)) return null
    return try {
        if (Regex("\\.mxl$").containsMatchIn(lower)) {
            val entries = unzipEntries(bytes)
            var xmlPath: String? = null
            entries["META-INF/container.xml"]?.let { containerBytes ->
                val container = String(containerBytes, Charsets.UTF_8)
                val cm = Regex("full-path\\s*=\\s*\"([^\"]+)\"").find(container)
                if (cm != null) xmlPath = cm.groupValues[1]
            }
            if (xmlPath == null) {
                xmlPath = entries.keys.firstOrNull { Regex("\\.xml$", RegexOption.IGNORE_CASE).containsMatchIn(it) && !it.startsWith("META-INF", ignoreCase = true) }
            }
            val xmlBytes = entries[xmlPath] ?: return null
            String(xmlBytes, Charsets.UTF_8)
        } else decodeXmlText(bytes)
    } catch (e: Exception) {
        null
    }
}
