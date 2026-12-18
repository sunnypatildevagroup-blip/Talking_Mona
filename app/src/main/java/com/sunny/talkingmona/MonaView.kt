package com.sunny.talkingmona

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Mona cut-out over a room background.
 * Natural-looking face: jaw + upper lip, smile corners, eyebrows, eye widening, eye gaze,
 * head tilt, blinking (sometimes double), breathing, blush, idle expressions, poke and tickle.
 */
class MonaView(ctx: Context) : View(ctx) {
    private val bmp: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.mona)
    private val bw = bmp.width.toFloat()
    private val bh = bmp.height.toFloat()

    private val bgIds = intArrayOf(R.drawable.bg_room, R.drawable.bg_night, R.drawable.bg_garden, R.drawable.bg_disco)
    private var bgIndex = 0
    private var bgBmp: Bitmap = BitmapFactory.decodeResource(resources, bgIds[0])

    @Volatile var level = 0f
    @Volatile var wide = 0f
    @Volatile var listening = false
    var onPoke: (() -> Unit)? = null
    var onTickle: (() -> Unit)? = null

    // animated state
    private var mouth = 0f
    private var wideS = 0f
    private var browS = 0f
    private var eyewS = 0f
    private var smileS = 0.2f
    private var gazeX = 0f
    private var gazeY = 0f
    private var gazeTX = 0f
    private var gazeTY = 0f
    private var headDeg = 0f

    private var blinkStart = 0L
    private var nextBlink = 0L
    private var nextGaze = 0L
    private var nextIdle = 0L
    private var idleUntil = 0L
    private var idleKind = 0
    private var pokeUntil = 0L
    private var tickleUntil = 0L
    private var touchUntil = 0L
    private var touchX = 0f
    private var lastTickleSound = 0L
    private var shakeStart = 0L
    private var moved = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var nextHeart = 0L

    private class Heart(var x: Float, var y: Float, val vx: Float, val vy: Float, val born: Long, val size: Float)
    private val hearts = ArrayList<Heart>()

    private val cols = 72
    private val rows = 150
    private val verts = FloatArray((cols + 1) * (rows + 1) * 2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private val cavityColor = Color.parseColor("#4A1018")
    private val teethColor = Color.parseColor("#F4EFE6")
    private val tongueColor = Color.parseColor("#C4545E")
    private val rimColor = Color.parseColor("#7A2E3A")
    private val lashColor = Color.parseColor("#2A1612")

    // Positions as fractions of the photo. Tune these if the face parts look misplaced.
    private val mouthX = 0.571f * bw
    private val mouthY = 0.329f * bh
    private val mouthHalfW = 0.045f * bw
    private val eyeXs = floatArrayOf(0.503f * bw, 0.606f * bw)
    private val eyeYs = floatArrayOf(0.269f * bh, 0.247f * bh)
    private val eyeW = 0.022f * bw
    private val eyeH = 0.0095f * bh
    private val pivotX = 0.56f * bw
    private val pivotY = 0.43f * bh

    private val skins = intArrayOf(
        avgColor(eyeXs[0], eyeYs[0] + 0.022f * bh),
        avgColor(eyeXs[1], eyeYs[1] + 0.022f * bh)
    )

    private val blushR = 0.05f * bw
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            0f, 0f, blushR,
            intArrayOf(0x66FF5A6E, 0x00FF5A6E), null, Shader.TileMode.CLAMP
        )
    }

    fun nextBackground() {
        bgIndex = (bgIndex + 1) % bgIds.size
        bgBmp = BitmapFactory.decodeResource(resources, bgIds[bgIndex])
        invalidate()
    }

    private fun avgColor(cx: Float, cy: Float): Int {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (dx in -3..3) for (dy in -3..3) {
            val x = (cx + dx).toInt().coerceIn(0, bmp.width - 1)
            val y = (cy + dy).toInt().coerceIn(0, bmp.height - 1)
            val c = bmp.getPixel(x, y)
            r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
        }
        return Color.rgb(r / n, g / n, b / n)
    }

    private fun ss(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = System.currentTimeMillis()
        touchX = e.x
        touchUntil = now + 2500
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moved = 0f
                lastX = e.x
                lastY = e.y
            }
            MotionEvent.ACTION_MOVE -> {
                moved += abs(e.x - lastX) + abs(e.y - lastY)
                lastX = e.x
                lastY = e.y
                if (moved > 220f) {
                    tickleUntil = now + 700
                    if (now - lastTickleSound > 1600) {
                        lastTickleSound = now
                        onTickle?.invoke()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (moved < 30f) {
                    pokeUntil = now + 450
                    shakeStart = now
                    onPoke?.invoke()
                }
            }
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()

        // ---- background (center-crop) ----
        val bgw = bgBmp.width.toFloat()
        val bgh = bgBmp.height.toFloat()
        val bs = max(width / bgw, height / bgh)
        val sw = (width / bs).toInt()
        val sh = (height / bs).toInt()
        val sx = ((bgBmp.width - sw) / 2).coerceAtLeast(0)
        val sy = ((bgBmp.height - sh) / 2).coerceAtLeast(0)
        c.drawBitmap(bgBmp, Rect(sx, sy, sx + sw, sy + sh), Rect(0, 0, width, height), paint)

        // ---- behaviour: what is Mona feeling right now ----
        val tickling = now < tickleUntil
        val poking = now < pokeUntil
        val lvl = level

        if (now >= nextIdle) {
            idleKind = (Math.random() * 3).toInt()
            idleUntil = now + 1400
            nextIdle = now + 5000 + (Math.random() * 6000).toLong()
        }
        val idling = now < idleUntil

        if (now >= nextGaze) {
            gazeTX = if (Math.random() < 0.4) 0f else (Math.random() * 2 - 1).toFloat()
            gazeTY = ((Math.random() * 2 - 1) * 0.5).toFloat()
            nextGaze = now + 1200 + (Math.random() * 2500).toLong()
        }
        if (now < touchUntil && width > 0) {
            gazeTX = ((touchX - width / 2f) / (width / 2f)).coerceIn(-1f, 1f)
            gazeTY = 0.2f
        }

        var mouthT = max(lvl, if (poking) 0.8f else 0f)
        if (tickling) mouthT = 0.5f + 0.4f * sin(now / 55.0).toFloat()
        var browT = 0f
        var eyewT = 0f
        var smileT = 0.2f
        if (listening) { browT = 0.5f; eyewT = 0.4f }
        if (lvl > 0.55f) { browT = max(browT, 0.35f); eyewT = max(eyewT, 0.25f) }
        if (lvl > 0.05f) smileT += 0.4f * wideS
        if (idling) {
            if (idleKind == 0) smileT = 0.9f
            if (idleKind == 1) { browT = 0.6f; eyewT = 0.3f }
        }
        if (tickling) { smileT = 1f; browT = 0.3f }
        if (poking) { browT = 1f; eyewT = 1f; smileT = 0f }

        var headT = 0.8f * sin(now / 1100.0).toFloat() + mouth * sin(now / 140.0).toFloat()
        if (listening) headT += 2.5f
        if (idling && idleKind == 2) headT += 2.5f
        if (tickling) headT += sin(now / 45.0).toFloat() * 3f

        mouth += (mouthT - mouth) * 0.45f
        wideS += (wide - wideS) * 0.3f
        browS += (browT - browS) * 0.15f
        eyewS += (eyewT - eyewS) * 0.2f
        smileS += (smileT - smileS) * 0.12f
        gazeX += (gazeTX - gazeX) * 0.25f
        gazeY += (gazeTY - gazeY) * 0.25f
        headDeg += (headT - headDeg) * 0.2f

        val d = mouth * bh * 0.022f
        val th = Math.toRadians(headDeg.toDouble())
        val cosT = cos(th).toFloat()
        val sinT = sin(th).toFloat()

        // ---- warp the mesh ----
        for (j in 0..rows) {
            val y0 = bh * j / rows
            val a = y0 - mouthY
            val wy = when {
                a <= 0f -> 0f
                a < 0.03f * bh -> ss(a / (0.03f * bh))
                else -> 1f - ss((a - 0.03f * bh) / (0.045f * bh))
            }
            val wu = ss((y0 - (mouthY - 0.025f * bh)) / (0.02f * bh)) *
                (1f - ss((y0 - (mouthY - 0.005f * bh)) / (0.017f * bh)))
            val wh = 1f - ss((y0 - 0.37f * bh) / (0.06f * bh))
            val faceRow = y0 > 0.17f * bh && y0 < 0.45f * bh
            val vy = y0 - pivotY
            for (i in 0..cols) {
                val x0 = bw * i / cols
                var dx = 0f
                var dy = 0f
                if (faceRow && abs(x0 - mouthX) < 0.25f * bw) {
                    val gx = (x0 - mouthX) / (0.075f * bw)
                    val wx = exp(-gx * gx)
                    dy += d * wy * wx - 0.2f * d * wu * wx
                    if (smileS > 0.01f) {
                        for (s in intArrayOf(-1, 1)) {
                            val cx = mouthX + s * mouthHalfW
                            val cy = mouthY - 0.002f * bh
                            val u = (x0 - cx) / (0.04f * bw)
                            val v = (y0 - cy) / (0.028f * bh)
                            val w = exp(-1.5f * (u * u + v * v))
                            dy -= smileS * 0.012f * bh * w
                            dx += s * smileS * 0.008f * bw * w
                        }
                    }
                    for (k in 0..1) {
                        val ex = eyeXs[k]
                        val ey = eyeYs[k]
                        val ddx = x0 - ex
                        val ddy = y0 - ey
                        if (abs(browS) > 0.01f) {
                            val u = ddx / (0.045f * bw)
                            val v = (y0 - (ey - 0.026f * bh)) / (0.02f * bh)
                            dy -= browS * 0.012f * bh * exp(-(u * u + v * v))
                        }
                        if (eyewS > 0.01f) {
                            val r = 0.05f * bw
                            val r2 = (ddx * ddx + ddy * ddy) / (r * r)
                            if (r2 < 1f) {
                                val w = (1f - r2) * (1f - r2)
                                val kk = eyewS * 0.18f
                                dx += ddx * kk * w
                                dy += ddy * kk * w
                            }
                        }
                        if (abs(gazeX) > 0.01f || abs(gazeY) > 0.01f) {
                            val u = ddx / eyeW
                            val v = ddy / (1.4f * eyeH)
                            val w = exp(-(u * u + v * v))
                            dx += gazeX * 0.007f * bw * w
                            dy += gazeY * 0.004f * bh * w
                        }
                    }
                }
                if (wh > 0f) {
                    val vx = x0 - pivotX
                    dx += ((cosT - 1f) * vx - sinT * vy) * wh
                    dy += (sinT * vx + (cosT - 1f) * vy) * wh
                }
                val idx = (j * (cols + 1) + i) * 2
                verts[idx] = x0 + dx
                verts[idx + 1] = y0 + dy
            }
        }

        val s = width / bw * 1.08f
        val left = (width - bw * s) / 2f
        val top = height - bh * s

        c.save()
        c.translate(left, top)
        c.scale(s, s)

        // breathing + gentle body sway + shake when poked / tickled
        c.scale(1f, 1f + 0.008f * sin(now / 650.0).toFloat(), bw * 0.5f, bh)
        c.rotate(sin(now / 1300.0).toFloat() * 0.4f, bw * 0.55f, bh)
        val shakeT = now - shakeStart
        if (shakeT in 0L..500L) {
            val decay = 1f - shakeT / 500f
            c.translate(sin(shakeT / 25.0).toFloat() * 10f * decay, 0f)
        }
        if (tickling) c.translate(sin(now / 40.0).toFloat() * 8f, 0f)

        c.drawBitmapMesh(bmp, cols, rows, verts, 0, null, 0, paint)

        // ---- overlays follow the head tilt ----
        c.save()
        c.rotate(headDeg, pivotX, pivotY)

        // blush when smiling
        val blush = ((smileS - 0.3f) / 0.7f).coerceIn(0f, 1f)
        if (blush > 0.02f) {
            blushPaint.alpha = (255 * blush).toInt()
            for (p in arrayOf(floatArrayOf(0.495f, 0.304f), floatArrayOf(0.650f, 0.309f))) {
                c.save()
                c.translate(p[0] * bw, p[1] * bh)
                c.drawCircle(0f, 0f, blushR, blushPaint)
                c.restore()
            }
        }

        // open mouth: round for "oo", wide for "ee"
        if (mouth > 0.06f) {
            val ry = (d * 0.6f + 1f) * (1.1f - 0.35f * wideS)
            val cy = mouthY + d * 0.35f
            val rx = mouthHalfW * (0.8f + 0.45f * wideS) * (1f - 0.1f * mouth)
            val oval = RectF(mouthX - rx, cy - ry, mouthX + rx, cy + ry)
            val path = Path().apply { addOval(oval, Path.Direction.CW) }
            c.save()
            c.clipPath(path)
            c.drawColor(cavityColor)
            fill.color = teethColor
            c.drawRect(oval.left, oval.top, oval.right, oval.top + ry * 0.5f, fill)
            fill.color = tongueColor
            c.drawOval(
                RectF(mouthX - rx * 0.55f, cy + ry * 0.2f, mouthX + rx * 0.55f, cy + ry * 1.2f),
                fill
            )
            c.restore()
            stroke.color = rimColor
            stroke.strokeWidth = bw * 0.004f
            c.drawOval(oval, stroke)
        }

        // blink: normal, sometimes a quick double blink; eyes shut while tickled
        if (now >= nextBlink) {
            blinkStart = now
            nextBlink = now + if (Math.random() < 0.2) 280L else 2500L + (Math.random() * 3000).toLong()
        }
        val bt = now - blinkStart
        var amt = if (bt in 0L..150L) 1f - abs(bt - 75) / 75f else 0f
        if (tickling) amt = 1f
        if (amt > 0.05f) {
            drawLid(c, 0, amt)
            drawLid(c, 1, amt)
        }
        c.restore()

        c.restore()

        // ---- floating hearts while tickled ----
        if (tickling && now >= nextHeart) {
            nextHeart = now + 140
            hearts.add(
                Heart(
                    width * (0.3f + 0.4f * Math.random().toFloat()),
                    top + bh * s * 0.28f,
                    (Math.random().toFloat() - 0.5f) * 2f,
                    -(3f + 3f * Math.random().toFloat()),
                    now,
                    width * (0.04f + 0.04f * Math.random().toFloat())
                )
            )
        }
        hearts.removeAll { now - it.born > 1600 }
        for (h in hearts) {
            h.x += h.vx
            h.y += h.vy
            textPaint.textSize = h.size
            textPaint.alpha = (255 * (1f - (now - h.born) / 1600f)).toInt().coerceIn(0, 255)
            c.drawText("\u2764\uFE0F", h.x, h.y, textPaint)
        }

        postInvalidateOnAnimation()
    }

    private fun drawLid(c: Canvas, k: Int, amt: Float) {
        val ex = eyeXs[k]
        val ey = eyeYs[k]
        fill.color = skins[k]
        val hh = eyeH * (1.5f + 0.3f * eyewS) * amt
        val ww = eyeW * (1.25f + 0.2f * eyewS)
        c.drawOval(RectF(ex - ww, ey - hh, ex + ww, ey + hh), fill)
        if (amt > 0.7f) {
            stroke.color = lashColor
            stroke.strokeWidth = bw * 0.0045f
            val p = Path()
            p.moveTo(ex - eyeW, ey)
            p.quadTo(ex, ey + eyeH * 0.9f, ex + eyeW, ey)
            c.drawPath(p, stroke)
        }
    }
}
