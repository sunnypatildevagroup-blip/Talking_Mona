package com.sunny.talkingmona

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var mona: MonaView
    private lateinit var status: TextView
    private val effectButtons = ArrayList<TextView>()
    private var voice: Voice? = null
    private var asked = false
    private var effect = 0

    private val effectIcons = listOf("\uD83D\uDC3F\uFE0F", "\uD83D\uDC76", "\uD83D\uDC79", "\uD83E\uDD16", "\uD83C\uDF00")
    private val effectNames = listOf("Chipmunk", "Baby", "Monster", "Robot", "Echo")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC

        val root = FrameLayout(this)
        mona = MonaView(this)
        root.addView(
            mona,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        mona.onPoke = { voice?.playSound(2) }
        mona.onTickle = { voice?.playSound(1) }

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0x66000000)
            text = "Say something, Mona will repeat!"
        }
        bottom.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(4), dp(8), dp(4), dp(20))
        }
        for (i in effectIcons.indices) {
            val b = TextView(this).apply {
                text = effectIcons[i] + "\n" + effectNames[i]
                textSize = 11f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), dp(6))
                setOnClickListener { selectEffect(i) }
            }
            effectButtons.add(b)
            bar.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        val bgBtn = TextView(this).apply {
            text = "\uD83D\uDDBC\uFE0F\nScene"
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = chip(0x55FFFFFF, 0)
            setOnClickListener { mona.nextBackground() }
        }
        bar.addView(bgBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(3), 0, dp(3), 0)
        })
        bottom.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(
            bottom,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )
        setContentView(root)
        selectEffect(0)
    }

    private fun chip(fillColor: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(fillColor)
            if (strokeColor != 0) setStroke(dp(2), strokeColor)
        }

    private fun selectEffect(i: Int) {
        effect = i
        voice?.effect = i
        for (k in effectButtons.indices) {
            effectButtons[k].background =
                if (k == i) chip(0x88FFFFFF.toInt(), Color.WHITE) else chip(0x33FFFFFF, 0)
        }
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startVoice()
        } else if (!asked) {
            asked = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
    }

    override fun onPause() {
        voice?.stop()
        voice = null
        mona.level = 0f
        mona.wide = 0f
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startVoice()
        } else {
            status.text = "Microphone permission is needed. Please allow it in Settings."
        }
    }

    private fun startVoice() {
        if (voice != null) return
        val v = Voice(
            onLevel = { lvl, w -> mona.level = lvl; mona.wide = w },
            onStatus = { s -> runOnUiThread { status.text = s } }
        )
        v.effect = effect
        voice = v
        v.start()
    }
}
