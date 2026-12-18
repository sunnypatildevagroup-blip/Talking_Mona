package com.sunny.talkingmona

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** Listens to the mic, and when you stop talking plays your own voice back in a funny chipmunk style. */
class Voice(
    private val onLevel: (Float) -> Unit,
    private val onStatus: (String) -> Unit
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private val rate = 16000

    fun start() {
        if (running) return
        running = true
        thread = Thread { loop() }.also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(2000)
        thread = null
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
        onStatus("Say something, Mona will repeat!")

        while (running) {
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
                        try { Thread.sleep(250) } catch (e: InterruptedException) {}
                        rec.startRecording()
                        onStatus("Say something, Mona will repeat!")
                    }
                }
            }
        }
        try { rec.stop() } catch (e: Exception) {}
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

        // make it loud and clear
        var peak = 1
        for (s in pcm) peak = max(peak, abs(s.toInt()))
        val gain = min(4f, 24000f / peak)
        for (i in pcm.indices) {
            val v = (pcm[i] * gain).toInt()
            pcm[i] = v.coerceIn(-32768, 32767).toShort()
        }

        // chipmunk effect: play the same samples at a higher sample rate (higher pitch + faster)
        val factor = 1.55f + Random.nextFloat() * 0.35f
        val outRate = (rate * factor).toInt()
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
            onLevel(min(1f, rms(pcm, i, n) / 7000f))
            track.write(pcm, i, n)
            i += n
        }
        try { track.stop() } catch (e: Exception) {}
        track.release()
        onLevel(0f)
    }
}
