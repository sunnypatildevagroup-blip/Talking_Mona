package com.sunny.talkingmona

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Listens to the mic; when you stop talking, plays your own voice back with a funny effect.
 * effect: 0 Chipmunk, 1 Baby, 2 Monster, 3 Robot, 4 Echo
 */
class Voice(
    private val onLevel: (Float, Float) -> Unit,   // mouth level 0..1, mouth width 0..1
    private val onStatus: (String) -> Unit
) {
    @Volatile private var running = false
    @Volatile var effect = 0
    @Volatile private var pendingSound = 0
    private var thread: Thread? = null
    private val rate = 16000
    private val idleText = "Say something, Mona will repeat!"

    fun start() {
        if (running) return
        running = true
        thread = Thread { loop() }.also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(2500)
        thread = null
    }

    /** 1 = laugh, 2 = ouch/boing, 3 = grumble, 5 = kiss */
    fun playSound(kind: Int) {
        pendingSound = kind
    }

    private fun rms(b: ShortArray, from: Int, n: Int): Float {
        if (n <= 0) return 0f
        var s = 0.0
        for (i in from until from + n) {
            val v = b[i].toDouble()
            s += v * v
        }
        return sqrt(s / n).toFloat()
    }

    private fun loop() {
        val chunk = rate / 50 // 20 ms
        val minBuf = AudioRecord.getMinBufferSize(
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec: AudioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, chunk * 16)
            )
        } catch (e: Exception) {
            onStatus("Microphone error")
            running = false
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            onStatus("Microphone error")
            running = false
            return
        }

        val buf = ShortArray(chunk)
        val pre = ArrayDeque<ShortArray>()
        var captured = ArrayList<ShortArray>()
        var noise = 300f
        var recording = false
        var silent = 0

        rec.startRecording()
        onStatus(idleText)

        while (running) {
            if (!recording && pendingSound != 0) {
                val kind = pendingSound
                pendingSound = 0
                rec.stop()
                output(synth(kind), rate, true)
                pre.clear()
                try { Thread.sleep(200) } catch (e: InterruptedException) { }
                if (running) rec.startRecording()
                continue
            }

            val n = rec.read(buf, 0, chunk)
            if (n <= 0) continue
            val level = rms(buf, 0, n)
            val thr = max(noise * 3f, 700f)
            val frame = buf.copyOf(n)

            if (!recording) {
                if (level > thr) {
                    recording = true
                    silent = 0
                    captured = ArrayList()
                    captured.addAll(pre)
                    captured.add(frame)
                    onStatus("Listening...")
                } else {
                    noise = noise * 0.95f + level * 0.05f
                    pre.addLast(frame)
                    if (pre.size > 6) pre.removeFirst()
                }
            } else {
                captured.add(frame)
                if (level < thr * 0.7f) silent++ else silent = 0
                if (silent >= 25 || captured.size >= 400) { // 0.5s silence or 8s max
                    recording = false
                    rec.stop()
                    val speechFrames = captured.size - silent
                    if (speechFrames >= 12) {
                        onStatus("Mona is talking...")
                        play(captured, silent)
                    }
                    pre.clear()
                    captured = ArrayList()
                    if (running) {
                        try { Thread.sleep(250) } catch (e: InterruptedException) { }
                        rec.startRecording()
                        onStatus(idleText)
                    }
                }
            }
        }
        try { rec.stop() } catch (e: Exception) { }
        rec.release()
    }

    private fun play(frames: List<ShortArray>, trailingSilent: Int) {
        val keepCount = frames.size - max(0, trailingSilent - 3)
        val kept = frames.subList(0, keepCount)
        val total = kept.sumOf { it.size }
        val pcm = ShortArray(total)
        var p = 0
        for (f in kept) {
            System.arraycopy(f, 0, pcm, p, f.size)
            p += f.size
        }

        var peak = 1
        for (s in pcm) peak = max(peak, abs(s.toInt()))
        val gain = min(4f, 24000f / peak)
        for (i in pcm.indices) {
            val v = (pcm[i] * gain).toInt()
            pcm[i] = v.coerceIn(-32768, 32767).toShort()
        }

        var data = pcm
        val factor: Float
        when (effect) {
            0 -> factor = 1.55f + Random.nextFloat() * 0.35f   // chipmunk
            1 -> factor = 2.0f + Random.nextFloat() * 0.3f     // baby
            2 -> factor = 0.62f + Random.nextFloat() * 0.1f    // monster
            3 -> { factor = 1.05f; data = robot(pcm) }         // robot
            else -> { factor = 1.35f; data = echo(pcm) }       // echo
        }
        output(data, (rate * factor).toInt(), false)
    }

    private fun robot(p: ShortArray): ShortArray {
        val o = ShortArray(p.size)
        for (i in p.indices) {
            val m = sin(2.0 * PI * 70.0 * i / rate)
            o[i] = (p[i] * (0.45 + 0.55 * m)).toInt().coerceIn(-32768, 32767).toShort()
        }
        return o
    }

    private fun echo(p: ShortArray): ShortArray {
        val d1 = (rate * 0.22).toInt()
        val d2 = (rate * 0.44).toInt()
        val o = IntArray(p.size + d2 + rate / 4)
        for (i in p.indices) {
            val v = p[i].toInt()
            o[i] += v
            o[i + d1] += (v * 0.5).toInt()
            o[i + d2] += (v * 0.25).toInt()
        }
        return ShortArray(o.size) { o[it].coerceIn(-32768, 32767).toShort() }
    }

    private fun burst(f0: Double, f1: Double, dur: Double, amp: Double): DoubleArray {
        val n = (dur * rate).toInt()
        val o = DoubleArray(n)
        var ph = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / n
            val f = (f0 + (f1 - f0) * t) * (1.0 + 0.04 * sin(2.0 * PI * 9.0 * i / rate))
            ph += 2.0 * PI * f / rate
            val env = Math.pow(sin(PI * t), 1.2)
            o[i] = (sin(ph) + 0.5 * sin(2 * ph) + 0.3 * sin(3 * ph)) * env * amp
        }
        return o
    }

    private fun synth(kind: Int): ShortArray {
        val parts = ArrayList<DoubleArray>()
        if (kind == 1) { // ha ha ha ha
            for (b in 0 until 4) {
                parts.add(burst(520.0 - 45 * b, 440.0 - 45 * b, 0.13, 1.0 - 0.12 * b))
                parts.add(DoubleArray((0.07 * rate).toInt()))
            }
        } else if (kind == 3) { // annoyed grumble
            parts.add(burst(150.0, 105.0, 0.4, 1.0))
        } else if (kind == 5) { // kiss: mwah
            parts.add(burst(700.0, 1500.0, 0.09, 0.7))
            parts.add(DoubleArray((0.05 * rate).toInt()))
            parts.add(burst(1300.0, 600.0, 0.07, 0.6))
        } else { // ouch / boing
            parts.add(burst(760.0, 240.0, 0.24, 1.0))
        }
        val total = parts.sumOf { it.size }
        val out = ShortArray(total)
        var p = 0
        for (part in parts) {
            for (v in part) {
                out[p++] = (v * 9000.0).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return out
    }

    private fun output(pcm: ShortArray, outRate: Int, synthetic: Boolean) {
        val minB = AudioTrack.getMinBufferSize(
            outRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(outRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minB, 4096))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.play()
        var i = 0
        val step = 640
        while (i < pcm.size && running) {
            val n = min(step, pcm.size - i)
            val level = min(1f, rms(pcm, i, n) / 7000f)
            var zc = 0
            for (k in i + 1 until i + n) {
                if ((pcm[k] >= 0) != (pcm[k - 1] >= 0)) zc++
            }
            val wide = if (synthetic) 0.4f else ((zc.toFloat() / n - 0.04f) / 0.12f).coerceIn(0f, 1f)
            onLevel(level, wide)
            track.write(pcm, i, n)
            i += n
        }
        try { track.stop() } catch (e: Exception) { }
        track.release()
        onLevel(0f, 0f)
    }
}
