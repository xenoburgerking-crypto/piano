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
    private val soundPool: SoundPool
    private val loaded = HashMap<Int, Int>()        // sampleMidi -> soundId
    private val pendingLoad = HashMap<Int, Int>()   // soundId -> sampleMidi
    private val voices = HashMap<Int, Int>()        // midi -> streamId（交互声部）
    private val sustained = HashSet<Int>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoHandler = Handler(Looper.getMainLooper())
    private val autoStreams = HashMap<Long, Int>()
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

    private fun playRaw(midi: Int, velocity: Int): Int {
        val hit = nearestSample(midi) ?: return 0
        val (sampleMidi, soundId) = hit
        val v = max(0.05, min(1.0, (if (velocity <= 0) 90 else velocity) / 127.0))
        val rate = 2.0.pow((midi - sampleMidi) / 12.0).toFloat().coerceIn(0.5f, 2.0f)
        val vol = (v.pow(1.7) * 0.62 * volume).toFloat().coerceIn(0f, 1f)
        return soundPool.play(soundId, vol, vol, 1, 0, rate)
    }

    /* ------------------------------ 交互发声 ------------------------------ */

    fun play(midi: Int, velocity: Int) {
        if (!enabled || volume <= 0f) return
        sustained.remove(midi)
        stopVoice(midi)
        val sid = playRaw(midi, velocity)
        if (sid != 0) voices[midi] = sid
    }

    fun noteOff(midi: Int) {
        if (!enabled) return
        if (pedalDown) {
            sustained.add(midi)
            return
        }
        stopVoice(midi)
    }

    private fun stopVoice(midi: Int) {
        val sid = voices.remove(midi) ?: return
        try { soundPool.stop(sid) } catch (_: Exception) { }
    }

    fun setPedal(down: Boolean) {
        if (down == pedalDown) return
        pedalDown = down
        if (down) return
        for (m in sustained.toList()) stopVoice(m)
        sustained.clear()
    }

    fun isPedalDown(): Boolean = pedalDown

    fun allOff() {
        for (sid in voices.values) {
            try { soundPool.stop(sid) } catch (_: Exception) { }
        }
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
            val sid = playRaw(midi, velocity)
            if (sid != 0) autoStreams[token] = sid
            val stopMs = max(40L, (max(0.04, durSec) * 1000.0).toLong())
            autoHandler.postDelayed({
                stopAutoToken(token)
            }, stopMs)
        }, delayMs)
    }

    private fun stopAutoToken(token: Long) {
        if (!autoActive.remove(token)) return
        autoTokens.remove(token)
        val sid = autoStreams.remove(token)
        if (sid != null) {
            try { soundPool.stop(sid) } catch (_: Exception) { }
        }
    }

    fun cancelAuto() {
        autoHandler.removeCallbacksAndMessages(null)
        for (sid in autoStreams.values) {
            try { soundPool.stop(sid) } catch (_: Exception) { }
        }
        autoStreams.clear()
        autoTokens.clear()
        autoActive.clear()
    }

    fun release() {
        autoHandler.removeCallbacksAndMessages(null)
        mainHandler.removeCallbacksAndMessages(null)
        try { allOff() } catch (_: Exception) { }
        try { soundPool.release() } catch (_: Exception) { }
    }
}
