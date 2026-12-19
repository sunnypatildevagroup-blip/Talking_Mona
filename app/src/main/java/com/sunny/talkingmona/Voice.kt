package com.sunny.talkingmona

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Listens to the mic; when you stop talking, plays your own voice back with a funny effect.
 * While it plays, the voice is analysed (energy, zero-crossings, LPC formants F1/F2) to drive
 * vowel-like mouth shapes: open (jaw), spread (ee), pucker (oo).
 * effect: 0 Chipmunk, 1 Baby, 2 Monster, 3 Robot, 4 Echo
 */
class Voice(
    private val onMouth: (Float, Float, Float) -> Unit,   // open 0..1, spread 0..1, pucker 0..1
    private val onStatus: (String) -> Unit
) {
    private val rate = 16000
    @Volatile private var running = false
    @Volatile var effect = 0
    @Volatile private var pendingSound = 0
    private var thread: Thread? = null
    private val idleText = "Say something, Mona will repeat!"

    // ---- analysis tables ----
    private val hop = 160          // 10 ms
    private val frameLen = 400     // 25 ms
    private val order = 10
    private val nFreq = 48
    private val freqs = DoubleArray(nFreq) { 250.0 + it * (3600.0 - 250.0) / (nFreq - 1) }
    private val cosT = Array(nFreq) { k -> DoubleArray(order + 1) { m -> cos(2.0 * PI * freqs[k] / rate * m) } }
    private val sinT = Array(nFreq) { k -> DoubleArray(order + 1) { m -> sin(2.0 * PI * freqs[k] / rate * m) } }
    private val win = DoubleArray(frameLen) { 0.54 - 0.46 * cos(2.0 * PI * it / (frameLen - 1)) }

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
                output(synth(kind), rate, null)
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

        // mouth shapes come from the clean original speech
        val vis = analyze(pcm)

        var data = pcm
        val factor: Float
        when (effect) {
            0 -> factor = 1.55f + Random.nextFloat() * 0.35f   // chipmunk
            1 -> factor = 2.0f + Random.nextFloat() * 0.3f     // baby
            2 -> factor = 0.62f + Random.nextFloat() * 0.1f    // monster
            3 -> { factor = 1.05f; data = robot(pcm) }         // robot
            else -> { factor = 1.35f; data = echo(pcm) }       // echo
        }
        output(data, (rate * factor).toInt(), vis)
    }

    /**
     * Turns speech into mouth shapes, one triple (open, spread, pucker) per 10 ms.
     *  - silence / dips between syllables -> lips closed
     *  - high zero-crossing rate (s, sh, f) -> teeth showing, lips spread, jaw nearly shut
     *  - vowels: F1 -> jaw opening, F2 high -> "ee" spread, F2 low -> "oo" pucker
     */
    private fun analyze(pcm: ShortArray): FloatArray {
        val n = max(1, pcm.size / hop)
        val rmsA = FloatArray(n)
        val zcrA = FloatArray(n)
        val f1 = FloatArray(n)
        val f2 = FloatArray(n)
        var maxRms = 1f
        val x = DoubleArray(frameLen)
        val r = DoubleArray(order + 1)
        val a = DoubleArray(order + 1)
        val tmp = DoubleArray(order + 1)
        val env = DoubleArray(nFreq)

        for (fi in 0 until n) {
            val c0 = fi * hop
            val end = min(pcm.size, c0 + hop)
            var ss = 0.0
            var zc = 0
            for (i in c0 until end) {
                val v = pcm[i].toDouble()
                ss += v * v
                if (i > c0 && (pcm[i] >= 0) != (pcm[i - 1] >= 0)) zc++
            }
            val cnt = max(1, end - c0)
            rmsA[fi] = sqrt(ss / cnt).toFloat()
            zcrA[fi] = zc.toFloat() / cnt
            if (rmsA[fi] > maxRms) maxRms = rmsA[fi]

            val start = c0 + hop / 2 - frameLen / 2
            for (m in 0 until frameLen) {
                val idx = start + m
                val s = if (idx >= 1 && idx < pcm.size) pcm[idx] - 0.97 * pcm[idx - 1] else 0.0
                x[m] = s * win[m]
            }
            for (lag in 0..order) {
                var acc = 0.0
                for (m in lag until frameLen) acc += x[m] * x[m - lag]
                r[lag] = acc
            }
            f1[fi] = 650f
            f2[fi] = 1450f
            if (r[0] < 1.0) continue

            java.util.Arrays.fill(a, 0.0)
            a[0] = 1.0
            var err = r[0] * 1.0001 + 1e-9
            for (i in 1..order) {
                var acc = r[i]
                for (j in 1 until i) acc += a[j] * r[i - j]
                val k = -acc / err
                for (j in 1 until i) tmp[j] = a[j] + k * a[i - j]
                for (j in 1 until i) a[j] = tmp[j]
                a[i] = k
                err *= (1.0 - k * k)
                if (err < 1e-9) break
            }
            for (k in 0 until nFreq) {
                var re = 0.0
                var im = 0.0
                for (m in 0..order) {
                    re += a[m] * cosT[k][m]
                    im -= a[m] * sinT[k][m]
                }
                env[k] = 1.0 / (re * re + im * im + 1e-12)
            }
            var p1 = 0.0
            var p2 = 0.0
            for (k in 1 until nFreq - 1) {
                if (env[k] > env[k - 1] && env[k] >= env[k + 1]) {
                    val fq = freqs[k]
                    if (p1 == 0.0) {
                        if (fq in 250.0..1100.0) p1 = fq
                    } else if (p2 == 0.0 && fq > p1 + 300.0) {
                        p2 = fq
                    }
                }
            }
            if (p1 != 0.0) f1[fi] = p1.toFloat()
            f2[fi] = if (p2 != 0.0) p2.toFloat() else f1[fi] + 800f
        }

        val raw = FloatArray(n * 3)
        for (fi in 0 until n) {
            val e = rmsA[fi] / maxRms
            var open = 0f
            var spread = 0f
            var pucker = 0f
            if (e < 0.10f) {
                // lips closed (silence, m / b / p)
            } else if (zcrA[fi] > 0.28f) {
                open = 0.12f
                spread = 0.7f
            } else {
                val op = ((f1[fi] - 300f) / 500f).coerceIn(0f, 1f)
                val sp = ((f2[fi] - 1250f) / 900f).coerceIn(0f, 1f)
                val pk = ((1050f - f2[fi]) / 350f).coerceIn(0f, 1f) * (1f - op * 0.6f)
                val energy = (e / 0.7f).coerceIn(0f, 1f)
                open = (0.2f + 0.8f * op) * (0.35f + 0.65f * energy)
                spread = sp * (1f - op * 0.3f)
                pucker = pk
            }
            raw[fi * 3] = open
            raw[fi * 3 + 1] = spread
            raw[fi * 3 + 2] = pucker
        }
        // light smoothing over time
        val out = FloatArray(n * 3)
        for (fi in 0 until n) {
            val p = max(0, fi - 1)
            val q = min(n - 1, fi + 1)
            for (c in 0..2) {
                out[fi * 3 + c] = 0.25f * raw[p * 3 + c] + 0.5f * raw[fi * 3 + c] + 0.25f * raw[q * 3 + c]
            }
        }
        return out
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

    private fun pushMouth(head: Int, pcm: ShortArray, vis: FloatArray?) {
        if (vis != null) {
            val frames = vis.size / 3
            val f = (head / hop).coerceIn(0, frames - 1)
            onMouth(vis[f * 3], vis[f * 3 + 1], vis[f * 3 + 2])
        } else {
            val from = head.coerceIn(0, max(0, pcm.size - 1))
            val n = min(320, pcm.size - from)
            val lvl = min(1f, rms(pcm, from, n) / 7000f)
            onMouth(lvl, 0.4f, 0f)
        }
    }

    /** Plays [pcm] at [outRate]; the mouth follows what is actually being heard (playback head). */
    private fun output(pcm: ShortArray, outRate: Int, vis: FloatArray?) {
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
            .setBufferSizeInBytes(max(minB, 2048))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.play()
        val step = 320
        var i = 0
        while (i < pcm.size && running) {
            val n = min(step, pcm.size - i)
            track.write(pcm, i, n)
            i += n
            pushMouth(track.playbackHeadPosition, pcm, vis)
        }
        var guard = 0
        while (running && track.playbackHeadPosition < pcm.size && guard < 150) {
            pushMouth(track.playbackHeadPosition, pcm, vis)
            try { Thread.sleep(8) } catch (e: InterruptedException) { }
            guard++
        }
        try { track.stop() } catch (e: Exception) { }
        track.release()
        onMouth(0f, 0f, 0f)
    }
}
