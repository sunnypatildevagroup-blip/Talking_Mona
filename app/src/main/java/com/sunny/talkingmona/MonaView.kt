package com.sunny.talkingmona

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/** Shows Mona's photo and animates jaw (talking) and blinking. */
class MonaView(ctx: Context) : View(ctx) {
    private val bmp: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.mona)
    private val bw = bmp.width.toFloat()
    private val bh = bmp.height.toFloat()

    @Volatile var level = 0f
    private var mouth = 0f
    private var blinkStart = 0L
    private var nextBlink = 0L
    private var pokeUntil = 0L
    private var shakeStart = 0L

    private val cols = 24
    private val rows = 100
    private val verts = FloatArray((cols + 1) * (rows + 1) * 2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bg = Paint().apply { color = Color.parseColor("#0B3D3F") }

    // Positions as fractions of the photo. Tune these if the face parts look misplaced.
    private val mouthX = 0.571f * bw
    private val mouthY = 0.329f * bh
    private val mouthHalfW = 0.045f * bw
    private val eyeLX = 0.503f * bw
    private val eyeLY = 0.269f * bh
    private val eyeRX = 0.606f * bw
    private val eyeRY = 0.247f * bh
    private val eyeW = 0.022f * bw
    private val eyeH = 0.0095f * bh

    private val skinL = avgColor(eyeLX, eyeLY + 0.022f * bh)
    private val skinR = avgColor(eyeRX, eyeRY + 0.022f * bh)

    private fun avgColor(cx: Float, cy: Float): Int {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (dx in -2..2) for (dy in -2..2) {
            val x = (cx + dx).toInt().coerceIn(0, bmp.width - 1)
            val y = (cy + dy).toInt().coerceIn(0, bmp.height - 1)
            val c = bmp.getPixel(x, y)
            r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
        }
        return Color.rgb(r / n, g / n, b / n)
    }

    private fun weightY(y: Float): Float {
        val a = y - mouthY
        val up = 0.03f * bh
        val hold = 0.05f * bh
        val end = 0.07f * bh
        return when {
            a <= 0f -> 0f
            a < up -> a / up
            a < hold -> 1f
            a < end -> 1f - (a - hold) / (end - hold)
            else -> 0f
        }
    }

    private fun weightX(x: Float): Float {
        val dx = abs(x - mouthX)
        val inner = 0.08f * bw
        val outer = 0.14f * bw
        if (dx <= inner) return 1f
        if (dx >= outer) return 0f
        val t = (dx - inner) / (outer - inner)
        return 1f - t * t * (3f - 2f * t)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN) {
            val now = System.currentTimeMillis()
            pokeUntil = now + 450
            shakeStart = now
            blinkStart = now
            nextBlink = now + 2500
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        c.drawPaint(bg)

        val target = max(level, if (now < pokeUntil) 0.85f else 0f)
        mouth += (target - mouth) * 0.45f
        val d = mouth * bh * 0.035f

        for (j in 0..rows) {
            val y0 = bh * j / rows
            val wy = weightY(y0)
            for (i in 0..cols) {
                val x0 = bw * i / cols
                val idx = (j * (cols + 1) + i) * 2
                verts[idx] = x0
                verts[idx + 1] = y0 + d * wy * weightX(x0)
            }
        }

        val s = width / bw
        val top = (height - bh * s) / 2f

        c.save()
        c.translate(0f, top)
        c.scale(s, s)

        // little head wobble while talking, shake when poked
        if (mouth > 0.05f) {
            c.rotate(sin(now / 90.0).toFloat() * mouth * 1.2f, mouthX, mouthY)
        }
        val shakeT = now - shakeStart
        if (shakeT in 0L..500L) {
            val decay = 1f - shakeT / 500f
            c.translate(sin(shakeT / 25.0).toFloat() * 8f * decay, 0f)
        }

        c.drawBitmapMesh(bmp, cols, rows, verts, 0, null, 0, paint)

        // open mouth
        if (mouth > 0.06f) {
            val ry = d * 0.55f + 1f
            val cy = mouthY + d * 0.45f
            val rx = mouthHalfW * (1f - 0.15f * mouth)
            val oval = RectF(mouthX - rx, cy - ry, mouthX + rx, cy + ry)
            val path = Path().apply { addOval(oval, Path.Direction.CW) }
            c.save()
            c.clipPath(path)
            c.drawColor(Color.parseColor("#4A1018"))
            fill.color = Color.parseColor("#F4EFE6")
            c.drawRect(oval.left, oval.top, oval.right, oval.top + ry * 0.45f, fill)
            fill.color = Color.parseColor("#C4545E")
            c.drawOval(
                RectF(mouthX - rx * 0.6f, cy + ry * 0.2f, mouthX + rx * 0.6f, cy + ry * 1.4f),
                fill
            )
            c.restore()
            stroke.color = Color.parseColor("#7A2E3A")
            stroke.strokeWidth = 2f
            c.drawOval(oval, stroke)
        }

        // blink
        if (now >= nextBlink) {
            blinkStart = now
            nextBlink = now + 2500 + (Math.random() * 3000).toLong()
        }
        val bt = now - blinkStart
        val amt = if (bt in 0L..180L) 1f - abs(bt - 90) / 90f else 0f
        if (amt > 0.05f) {
            drawLid(c, eyeLX, eyeLY, skinL, amt)
            drawLid(c, eyeRX, eyeRY, skinR, amt)
        }

        c.restore()
        postInvalidateOnAnimation()
    }

    private fun drawLid(c: Canvas, ex: Float, ey: Float, skin: Int, amt: Float) {
        fill.color = skin
        val hh = eyeH * 1.5f * amt
        c.drawOval(RectF(ex - eyeW * 1.2f, ey - hh, ex + eyeW * 1.2f, ey + hh), fill)
        if (amt > 0.7f) {
            stroke.color = Color.parseColor("#2A1612")
            stroke.strokeWidth = 2.2f
            val p = Path()
            p.moveTo(ex - eyeW, ey)
            p.quadTo(ex, ey + eyeH * 0.9f, ex + eyeW, ey)
            c.drawPath(p, stroke)
        }
    }
}
