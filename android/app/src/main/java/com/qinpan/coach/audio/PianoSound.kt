package com.qinpan.coach.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 基于 SoundPool 的钢琴采样播放。
 * 采样来自 Salamander Grand Piano V3（CC BY 3.0），按小三度铺满 88 键，
 * 播放时用 rate 微调音高，最大偏移 1.5 个半音。
 */
class PianoSound(context: Context) {
    private val appContext = context.applicationContext
    private class Voice(val streamId: Int, val baseVol: Float) {
        var fade: Runnable? = null
    }

    private val soundPool: SoundPool
    private val loaded = HashMap<Int, Int>()        // sampleMidi -> soundId
    private val pendingLoad = HashMap<Int, Int>()   // soundId -> sampleMidi
    private val active = HashSet<Voice>()           // 所有还在出声的声部（含正在淡出的）
    private val voices = HashMap<Int, Voice>()      // midi -> 交互声部
    private val sustained = HashSet<Int>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoHandler = Handler(Looper.getMainLooper())
    private val fadeHandler = Handler(Looper.getMainLooper())
    private val autoStreams = HashMap<Long, Voice>()
    private val autoTokens = HashSet<Long>()
    private val autoActive = HashSet<Long>()
    private var autoTokenSeq = 0L

    var enabled: Boolean = true
    var volume: Float = 0.6f
    private var pedalDown = false
    var samplesLoading: Boolean = true
        private set

    var onSourceChanged: (() -> Unit)? = null

    init {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        soundPool = SoundPool.Builder()
            .setMaxStreams(48)
            .setAudioAttributes(attrs)
            .build()
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            val midi = pendingLoad.remove(sampleId)
            if (status == 0 && midi != null) {
                loaded[midi] = sampleId
                onSourceChanged?.invoke()
            }
        }
        loadSamples()
    }

    private fun toMidi(name: String): Int? {
        val m = Regex("^([A-G])([s#]?)(-?\\d+)$").find(name) ?: return null
        val base = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11)[m.groupValues[1]] ?: return null
        val oct = m.groupValues[3].toIntOrNull() ?: return null
        return (oct + 1) * 12 + base + (if (m.groupValues[2].isNotEmpty()) 1 else 0)
    }

    private fun loadSamples() {
        try {
            val names = appContext.assets.list("samples") ?: emptyArray()
            var count = 0
            for (file in names) {
                if (!file.endsWith(".ogg", ignoreCase = true)) continue
                val midi = toMidi(file.removeSuffix(".ogg").removeSuffix(".OGG")) ?: continue
                val afd = appContext.assets.openFd("samples/$file")
                val soundId = soundPool.load(afd, 1)
                afd.close()
                if (soundId != 0) {
                    pendingLoad[soundId] = midi
                    count++
                }
            }
            samplesLoading = count > 0 && loaded.isEmpty()
        } catch (e: Exception) {
            samplesLoading = false
        }
    }

    fun sampleCount(): Int = loaded.size

    fun sourceLabel(): String {
        return when {
            loaded.isNotEmpty() -> "钢琴采样 · Salamander Grand Piano"
            samplesLoading -> "正在载入钢琴采样…"
            else -> "合成音色（未找到采样文件）"
        }
    }

    fun now(): Double = SystemClock.uptimeMillis() / 1000.0

    private fun nearestSample(midi: Int): Pair<Int, Int>? {
        if (loaded.isEmpty()) return null
        var bestMidi = -1
        var bestDist = Int.MAX_VALUE
        for (m in loaded.keys) {
            val d = abs(m - midi)
            if (d < bestDist) {
                bestDist = d
                bestMidi = m
            }
        }
        val sid = loaded[bestMidi] ?: return null
        return Pair(bestMidi, sid)
    }

    private fun playRaw(midi: Int, velocity: Int): Voice? {
        val hit = nearestSample(midi) ?: return null
        val (sampleMidi, soundId) = hit
        val v = max(0.05, min(1.0, (if (velocity <= 0) 90 else velocity) / 127.0))
        val rate = 2.0.pow((midi - sampleMidi) / 12.0).toFloat().coerceIn(0.5f, 2.0f)
        val vol = (v.pow(1.7) * 0.62 * volume).toFloat().coerceIn(0f, 1f)
        val sid = soundPool.play(soundId, vol, vol, 1, 0, rate)
        if (sid == 0) return null
        val voice = Voice(sid, vol)
        active.add(voice)
        return voice
    }

    private fun damperSec(midi: Int): Double {
        val t = ((midi - 21) / 87.0).coerceIn(0.0, 1.0)
        return 0.09 + 0.17 * (1 - t)
    }

    // SoundPool.stop 是硬切，波形截断会"啪"一声；像网页版那样先衰减到 0 再停。
    private fun fadeOut(v: Voice, durationMs: Long) {
        v.fade?.let { fadeHandler.removeCallbacks(it) }
        val steps = max(1, (durationMs / FADE_STEP_MS).toInt())
        var step = 0
        val run = object : Runnable {
            override fun run() {
                step++
                if (step >= steps) {
                    v.fade = null
                    active.remove(v)
                    try { soundPool.stop(v.streamId) } catch (_: Exception) { }
                    return
                }
                val remain = 1f - step.toFloat() / steps
                val g = v.baseVol * remain * remain
                try { soundPool.setVolume(v.streamId, g, g) } catch (_: Exception) { }
                fadeHandler.postDelayed(this, FADE_STEP_MS)
            }
        }
        v.fade = run
        fadeHandler.postDelayed(run, FADE_STEP_MS)
    }

    /* ------------------------------ 交互发声 ------------------------------ */

    fun play(midi: Int, velocity: Int) {
        if (!enabled || volume <= 0f) return
        sustained.remove(midi)
        stopVoice(midi, 0.02)
        val v = playRaw(midi, velocity) ?: return
        voices[midi] = v
    }

    fun noteOff(midi: Int) {
        if (!enabled) return
        if (pedalDown) {
            sustained.add(midi)
            return
        }
        stopVoice(midi, damperSec(midi))
    }

    private fun stopVoice(midi: Int, relSec: Double) {
        val v = voices.remove(midi) ?: return
        fadeOut(v, (relSec * 8000).toLong().coerceIn(20L, 2500L))
    }

    fun setPedal(down: Boolean) {
        if (down == pedalDown) return
        pedalDown = down
        if (down) return
        for (m in sustained.toList()) stopVoice(m, damperSec(m))
        sustained.clear()
    }

    fun isPedalDown(): Boolean = pedalDown

    fun allOff() {
        for (v in active.toList()) fadeOut(v, 400)
        voices.clear()
        sustained.clear()
        pedalDown = false
    }

    fun changeEnabled(on: Boolean) {
        enabled = on
        if (!enabled) {
            allOff()
            cancelAuto()
        }
    }

    fun updateVolume(v: Float) {
        volume = max(0f, min(1f, v))
    }

    /* ------------------------------ 自动弹奏 ------------------------------ */

    /**
     * 按绝对时间（秒，基于 [now]）排一个音。durSec 之后自动放开。
     */
    fun playAt(midi: Int, velocity: Int, whenSec: Double, durSec: Double) {
        if (!enabled || volume <= 0f) return
        if (nearestSample(midi) == null) return
        val token = autoTokenSeq++
        autoTokens.add(token)
        autoActive.add(token)
        val now = now()
        val delayMs = max(0L, ((whenSec - now) * 1000.0).toLong())
        autoHandler.postDelayed({
            if (token !in autoActive || !enabled) return@postDelayed
            val voice = playRaw(midi, velocity)
            if (voice != null) autoStreams[token] = voice
            val stopMs = max(40L, (max(0.04, durSec) * 1000.0).toLong())
            val rel = min(0.22, max(0.06, damperSec(midi) * 0.8))
            val fadeMs = (rel * 8000).toLong()
            autoHandler.postDelayed({
                stopAutoToken(token, fadeMs)
            }, stopMs)
        }, delayMs)
    }

    private fun stopAutoToken(token: Long, fadeMs: Long) {
        if (!autoActive.remove(token)) return
        autoTokens.remove(token)
        val v = autoStreams.remove(token) ?: return
        fadeOut(v, fadeMs)
    }

    fun cancelAuto() {
        autoHandler.removeCallbacksAndMessages(null)
        for (v in autoStreams.values) fadeOut(v, 360)
        autoStreams.clear()
        autoTokens.clear()
        autoActive.clear()
    }

    fun release() {
        autoHandler.removeCallbacksAndMessages(null)
        mainHandler.removeCallbacksAndMessages(null)
        fadeHandler.removeCallbacksAndMessages(null)
        for (v in active.toList()) {
            try { soundPool.stop(v.streamId) } catch (_: Exception) { }
        }
        active.clear()
        voices.clear()
        autoStreams.clear()
        try { soundPool.release() } catch (_: Exception) { }
    }

    companion object {
        private const val FADE_STEP_MS = 10L
    }
}
