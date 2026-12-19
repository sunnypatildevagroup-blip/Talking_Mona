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
 * Mona cut-out over a scene. Expressions: talking (jaw + upper lip), smile, eyebrows up/down,
 * wide eyes, eye gaze, head tilt, blink / double blink, wink, kiss, yawn, sleeping (Zzz),
 * annoyed (when poked many times), laugh + hearts (tickle), surprise (poke), blush, breathing.
 */
class MonaView(ctx: Context) : View(ctx) {
    private val bmp: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.mona)
    private val bw = bmp.width.toFloat()
    private val bh = bmp.height.toFloat()
    private val u = bw / 900f   // pixel scale (positions below are fractions, so they scale automatically)

    private val bgIds = intArrayOf(
        R.drawable.bg_room, R.drawable.bg_night, R.drawable.bg_garden, R.drawable.bg_disco,
        R.drawable.bg_beach, R.drawable.bg_space, R.drawable.bg_snow, R.drawable.bg_candy
    )
    private var bgIndex = 0
    private var bgBmp: Bitmap = BitmapFactory.decodeResource(resources, bgIds[0])

    @Volatile var level = 0f
    @Volatile var spread = 0f   // lips stretched sideways (ee)
    @Volatile var pucker = 0f   // lips rounded (oo)
    @Volatile var listening = false
    /** sound kinds: 1 laugh, 2 ouch, 3 grumble, 5 kiss */
    var onSound: ((Int) -> Unit)? = null

    // animated state
    private var mouth = 0f
    private var spreadS = 0f
    private var puckerS = 0f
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
    private var winkEye = 0
    private var winkUntil = 0L
    private var pokeUntil = 0L
    private var tickleUntil = 0L
    private var annoyedUntil = 0L
    private var annoyedStart = 0L
    private var pokeStreak = 0
    private var lastPoke = 0L
    private var touchUntil = 0L
    private var touchX = 0f
    private var lastTouch = 0L
    private var lastTickleSound = 0L
    private var shakeStart = 0L
    private var moved = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var nextHeart = 0L
    private var lastActive = System.currentTimeMillis()
    private var yawnStart = 0L
    private var yawned = false
    private var sleeping = false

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
    private val lipPink = Color.parseColor("#B04A5A")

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
        val old = bgBmp
        bgIndex = (bgIndex + 1) % bgIds.size
        bgBmp = BitmapFactory.decodeResource(resources, bgIds[bgIndex])
        old.recycle()
        invalidate()
    }

    private fun avgColor(cx: Float, cy: Float): Int {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (dx in -4..4) for (dy in -4..4) {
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
        lastTouch = now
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
                        onSound?.invoke(1)
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (moved < 30f) {
                    pokeStreak = if (now - lastPoke < 1200) pokeStreak + 1 else 1
                    lastPoke = now
                    if (pokeStreak >= 3) {
                        pokeStreak = 0
                        annoyedStart = now
                        annoyedUntil = now + 2600
                        onSound?.invoke(3)
                    } else {
                        pokeUntil = now + 450
                        shakeStart = now
                        onSound?.invoke(2)
                    }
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

        // ---- mood: what is Mona feeling right now ----
        val lvl = level
        val active = lvl > 0.08f || listening || now - lastTouch < 300
        if (active) {
            lastActive = now
            if (sleeping) { sleeping = false; pokeUntil = now + 500 } // startled awake
            yawnStart = 0L
            yawned = false
        }
        val idleSecs = (now - lastActive) / 1000f
        if (!sleeping && !yawned && idleSecs > 35f) { yawnStart = now; yawned = true }
        val yawning = yawnStart > 0L && now - yawnStart < 2200
        if (yawnStart > 0L && now - yawnStart >= 2200) sleeping = true
        val drowsy = idleSecs > 28f && !sleeping

        val tickling = now < tickleUntil
        val annoyed = now < annoyedUntil
        val poking = now < pokeUntil && !annoyed

        if (now >= nextIdle && idleSecs < 25f) {
            idleKind = (Math.random() * 5).toInt()
            idleUntil = now + 1400
            nextIdle = now + 5000 + (Math.random() * 6000).toLong()
            if (idleKind == 3) { winkEye = if (Math.random() < 0.5) 0 else 1; winkUntil = now + 450 }
            if (idleKind == 4) onSound?.invoke(5)
        }
        val idling = now < idleUntil && idleSecs < 25f
        val kissing = idling && idleKind == 4

        if (now >= nextGaze) {
            gazeTX = if (Math.random() < 0.4) 0f else (Math.random() * 2 - 1).toFloat()
            gazeTY = ((Math.random() * 2 - 1) * 0.5).toFloat()
            nextGaze = now + 1200 + (Math.random() * 2500).toLong()
        }
        if (now < touchUntil && width > 0) {
            gazeTX = ((touchX - width / 2f) / (width / 2f)).coerceIn(-1f, 1f)
            gazeTY = 0.2f
        }
        if (sleeping) { gazeTX = 0f; gazeTY = 0f }

        // ---- targets ----
        var mouthT = max(lvl, if (poking) 0.8f else 0f)
        var spreadT = spread
        var puckerT = pucker
        var browT = 0f
        var eyewT = 0f
        var smileT = 0.2f
        if (listening) { browT = 0.5f; eyewT = 0.4f }
        if (lvl > 0.55f) { browT = max(browT, 0.35f); eyewT = max(eyewT, 0.25f) }
        if (lvl > 0.05f) smileT += 0.4f * spreadS
        if (idling) {
            if (idleKind == 0) smileT = 0.9f
            if (idleKind == 1) { browT = 0.6f; eyewT = 0.3f }
            if (idleKind == 3) smileT = 0.9f
            if (kissing) { mouthT = max(mouthT, 0.25f); spreadT = 0f; puckerT = 1f; smileT = 0.3f; browT = 0.3f }
        }
        if (yawning) {
            val p = (now - yawnStart) / 2200f
            mouthT = 0.95f * sin(Math.PI * p).toFloat()
            spreadT = 0f
            puckerT = 0.35f
            browT = 0.3f
            smileT = 0f
        }
        if (sleeping) { mouthT = 0.07f; smileT = 0.1f }
        if (tickling) { mouthT = 0.5f + 0.4f * sin(now / 55.0).toFloat(); smileT = 1f; browT = 0.3f }
        if (poking) { browT = 1f; eyewT = 1f; smileT = 0f }
        if (annoyed) { browT = -0.7f; eyewT = 0.2f; smileT = 0f; mouthT = 0f }

        var headT = 0.8f * sin(now / 1100.0).toFloat() + mouth * sin(now / 140.0).toFloat()
        if (listening) headT += 2.5f
        if (idling && idleKind == 2) headT += 2.5f
        if (idling && idleKind == 3) headT += 2f
        if (tickling) headT += sin(now / 45.0).toFloat() * 3f
        if (annoyed && now - annoyedStart < 700) headT += sin(now / 55.0).toFloat() * 2.5f
        if (yawning) headT -= 1.5f
        if (drowsy) headT += 1.2f
        if (sleeping) headT += 3f

        // quick attack, slower release: lips snap open and ease shut like real speech
        mouth += (mouthT - mouth) * (if (mouthT > mouth) 0.65f else 0.4f)
        spreadS += (spreadT - spreadS) * 0.35f
        puckerS += (puckerT - puckerS) * 0.35f
        browS += (browT - browS) * 0.15f
        eyewS += (eyewT - eyewS) * 0.2f
        smileS += (smileT - smileS) * 0.12f
        gazeX += (gazeTX - gazeX) * 0.25f
        gazeY += (gazeTY - gazeY) * 0.25f
        headDeg += (headT - headDeg) * 0.2f

        val d = mouth * bh * 0.022f
        val rxScale = 1f - 0.3f * puckerS + 0.22f * spreadS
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
            val rr = (y0 - (mouthY + 0.004f * bh)) / (0.022f * bh)
            val wRow = exp(-rr * rr)
            for (i in 0..cols) {
                val x0 = bw * i / cols
                var dx = 0f
                var dy = 0f
                if (faceRow && abs(x0 - mouthX) < 0.25f * bw) {
                    val gx = (x0 - mouthX) / (0.075f * bw)
                    val wx = exp(-gx * gx)
                    dy += d * wy * wx - 0.2f * d * wu * wx
                    dx += (x0 - mouthX) * (rxScale - 1f) * wx * wRow
                    if (smileS > 0.01f) {
                        for (s in intArrayOf(-1, 1)) {
                            val cx = mouthX + s * mouthHalfW
                            val cy = mouthY - 0.002f * bh
                            val uu = (x0 - cx) / (0.04f * bw)
                            val vv = (y0 - cy) / (0.028f * bh)
                            val w = exp(-1.5f * (uu * uu + vv * vv))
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
                            val uu = ddx / (0.045f * bw)
                            val vv = (y0 - (ey - 0.026f * bh)) / (0.02f * bh)
                            dy -= browS * 0.012f * bh * exp(-(uu * uu + vv * vv))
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
                            val uu = ddx / eyeW
                            val vv = ddy / (1.4f * eyeH)
                            val w = exp(-(uu * uu + vv * vv))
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

        // breathing (slower when sleeping) + gentle body sway + shakes
        val breathSpeed = if (sleeping) 1100.0 else 650.0
        c.scale(1f, 1f + 0.008f * sin(now / breathSpeed).toFloat(), bw * 0.5f, bh)
        c.rotate(sin(now / 1300.0).toFloat() * 0.4f, bw * 0.55f, bh)
        val shakeT = now - shakeStart
        if (shakeT in 0L..500L) {
            val decay = 1f - shakeT / 500f
            c.translate(sin(shakeT / 25.0).toFloat() * 10f * u * decay, 0f)
        }
        if (tickling) c.translate(sin(now / 40.0).toFloat() * 8f * u, 0f)

        c.drawBitmapMesh(bmp, cols, rows, verts, 0, null, 0, paint)

        // ---- overlays follow the head tilt ----
        c.save()
        c.rotate(headDeg, pivotX, pivotY)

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

        // mouth shape: A = tall, E/I = broad and thin (teeth), O/U = round and small
        val open = max(mouth, 0.1f * puckerS)
        if (open > 0.06f || puckerS > 0.35f) {
            val rxB = mouthHalfW * rxScale
            val round = puckerS
            val hu = (0.32f * d + (0.6f + 2.2f * round) * u) * (1f - 0.25f * spreadS)
            val hl = (0.85f * d + (0.6f + 2.2f * round) * u) * (1f - 0.3f * spreadS)
            val cy = mouthY + d * 0.32f
            val l = mouthX - rxB
            val r = mouthX + rxB
            val k = 2f * rxB * 0.28f * (1f - round)
            val path = Path()
            path.moveTo(l, cy)
            path.cubicTo(l + k, cy - hu * 1.35f, r - k, cy - hu * 1.35f, r, cy)
            path.cubicTo(r - k, cy + hl * 1.35f, l + k, cy + hl * 1.35f, l, cy)
            path.close()
            c.save()
            c.clipPath(path)
            c.drawColor(cavityColor)
            val teethU = hu * (0.25f + 0.65f * spreadS) * (1f - round)
            if (teethU > 0.5f) {
                fill.color = teethColor
                c.drawRect(l, cy - hu * 1.2f, r, cy - hu + teethU, fill)
            }
            val teethL = hl * 0.35f * ((spreadS - 0.45f) / 0.55f).coerceIn(0f, 1f)
            if (teethL > 0.5f) {
                fill.color = teethColor
                c.drawRect(l, cy + hl - teethL, r, cy + hl * 1.2f, fill)
            }
            if (hl > 6f * u) {
                fill.color = tongueColor
                c.drawOval(
                    RectF(mouthX - rxB * 0.55f, cy + hl * 0.15f, mouthX + rxB * 0.55f, cy + hl * 1.5f),
                    fill
                )
            }
            c.restore()
            if (round > 0.3f) {
                stroke.color = lipPink
                stroke.strokeWidth = bw * 0.011f * round
                c.drawPath(path, stroke)
            }
            stroke.color = rimColor
            stroke.strokeWidth = bw * 0.0045f
            c.drawPath(path, stroke)
        }

        // blink: normal or quick double blink
        if (now >= nextBlink) {
            blinkStart = now
            val gap = if (drowsy) 1500L else 2500L
            nextBlink = now + if (Math.random() < 0.2) 280L else gap + (Math.random() * 3000).toLong()
        }
        val bt = now - blinkStart
        var base = if (bt in 0L..150L) 1f - abs(bt - 75) / 75f else 0f
        if (drowsy) base = max(base, 0.35f)
        if (yawning) base = max(base, 0.6f)
        if (tickling || sleeping) base = 1f
        var amtL = base
        var amtR = base
        if (now < winkUntil) { if (winkEye == 0) amtL = 1f else amtR = 1f }
        if (amtL > 0.05f) drawLid(c, 0, amtL)
        if (amtR > 0.05f) drawLid(c, 1, amtR)
        c.restore()

        c.restore()

        // ---- floating hearts (tickle / kiss) ----
        if ((tickling || kissing) && now >= nextHeart) {
            nextHeart = now + (if (kissing) 220L else 140L)
            val hx = if (kissing) left + mouthX * s else width * (0.3f + 0.4f * Math.random().toFloat())
            val hy = if (kissing) top + mouthY * s else top + bh * s * 0.28f
            val hvx = if (kissing) 1.5f + Math.random().toFloat() else (Math.random().toFloat() - 0.5f) * 2f
            hearts.add(
                Heart(hx, hy, hvx, -(3f + 3f * Math.random().toFloat()), now,
                    width * (0.04f + 0.04f * Math.random().toFloat()))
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

        // ---- Zzz while sleeping ----
        if (sleeping) {
            textPaint.color = Color.WHITE
            for (k in 0..2) {
                val ph = ((now / 1400.0 + k * 0.33) % 1.0).toFloat()
                textPaint.textSize = width * (0.05f + 0.025f * k)
                textPaint.alpha = (255 * (1f - ph)).toInt().coerceIn(0, 255)
                c.drawText("Z", left + bw * s * 0.74f + ph * width * 0.1f, top + bh * s * 0.17f - ph * width * 0.18f, textPaint)
            }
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
