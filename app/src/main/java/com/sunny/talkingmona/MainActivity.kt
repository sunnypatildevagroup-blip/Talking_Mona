package com.sunny.talkingmona

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

class MainActivity : Activity() {
    private lateinit var mona: MonaView
    private lateinit var status: TextView
    private lateinit var updateBtn: TextView
    private val effectButtons = ArrayList<TextView>()
    private var voice: Voice? = null
    private var asked = false
    private var effect = 0
    private var pendingApk: File? = null
    private val idleText = "Say something, Mona will repeat!"

    private val effectIcons = listOf("\uD83D\uDC3F\uFE0F", "\uD83D\uDC76", "\uD83D\uDC79", "\uD83E\uDD16", "\uD83C\uDF00")
    private val effectNames = listOf("Chipmunk", "Baby", "Monster", "Robot", "Echo")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun currentBuild(): Int = packageManager.getPackageInfo(packageName, 0).versionCode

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
        mona.onSound = { k -> voice?.playSound(k) }

        // ---- top-right: Update + Share ----
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        updateBtn = pill("\u2B06\uFE0F Update") { checkUpdate(true) }
        val shareBtn = pill("\uD83D\uDCE4 Share") { showShare() }
        topRow.addView(updateBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, 0, dp(8), 0)
        })
        topRow.addView(shareBtn)
        root.addView(
            topRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                topMargin = dp(40)
                rightMargin = dp(10)
            }
        )

        // ---- bottom: status + effects ----
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0x66000000)
            text = idleText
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
        checkUpdate(false)
    }

    private fun pill(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = chip(0x99000000.toInt(), Color.WHITE)
            setOnClickListener { onClick() }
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

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------------- Update ----------------
    private fun checkUpdate(manual: Boolean) {
        if (manual) toast("Checking for updates...")
        Thread {
            val info = Updater.fetchLatest()
            runOnUiThread {
                if (info == null) {
                    if (manual) toast("Couldn't check for updates. Please check your internet.")
                } else if (info.build > currentBuild()) {
                    updateBtn.text = "\u2B06\uFE0F New!"
                    if (manual) askUpdate(info)
                } else if (manual) {
                    toast("You already have the latest version (build ${currentBuild()}).")
                }
            }
        }.start()
    }

    private fun askUpdate(info: Updater.Info) {
        val mb = if (info.sizeBytes > 0) " (%.1f MB)".format(info.sizeBytes / 1048576.0) else ""
        AlertDialog.Builder(this)
            .setTitle("Update available")
            .setMessage("New build ${info.build}$mb is ready. Update now?")
            .setPositiveButton("Update") { _, _ -> startDownload(info) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun startDownload(info: Updater.Info) {
        status.text = "Downloading update... 0%"
        Thread {
            val f = File(cacheDir, "updates/update.apk")
            val ok = Updater.download(info.url, f) { p ->
                runOnUiThread { status.text = "Downloading update... $p%" }
            }
            runOnUiThread {
                status.text = idleText
                if (ok) installApk(f) else toast("Download failed. Please try again.")
            }
        }.start()
    }

    private fun installApk(f: File) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            pendingApk = f
            AlertDialog.Builder(this)
                .setTitle("Allow installing updates")
                .setMessage("Android needs your permission once. Turn on \"Allow from this source\", then come back.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                    )
                }
                .setNegativeButton("Cancel") { _, _ -> pendingApk = null }
                .show()
            return
        }
        launchInstall(f)
    }

    private fun launchInstall(f: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(i)
    }

    // ---------------- Share ----------------
    private fun showShare() {
        AlertDialog.Builder(this)
            .setTitle("Share Talking Mona")
            .setItems(arrayOf("Share APK file", "Share download link")) { _, which ->
                if (which == 0) shareApk() else shareLink()
            }
            .show()
    }

    private fun shareApk() {
        Thread {
            try {
                val dir = File(cacheDir, "share")
                dir.mkdirs()
                val out = File(dir, "TalkingMona.apk")
                File(applicationInfo.sourceDir).copyTo(out, overwrite = true)
                runOnUiThread {
                    val uri = FileProvider.getUriForFile(this, "$packageName.files", out)
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = "application/vnd.android.package-archive"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(i, "Share Talking Mona"))
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Couldn't share the file.") }
            }
        }.start()
    }

    private fun shareLink() {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Try Talking Mona! Download: ${Updater.LINK}")
        }
        startActivity(Intent.createChooser(i, "Share link"))
    }

    // ---------------- lifecycle ----------------
    override fun onResume() {
        super.onResume()
        val pending = pendingApk
        if (pending != null && Build.VERSION.SDK_INT >= 26 && packageManager.canRequestPackageInstalls()) {
            pendingApk = null
            launchInstall(pending)
        }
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
        mona.spread = 0f
        mona.pucker = 0f
        mona.listening = false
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
            onMouth = { o, sp, pk -> mona.level = o; mona.spread = sp; mona.pucker = pk },
            onStatus = { s ->
                mona.listening = (s == "Listening...")
                runOnUiThread { status.text = s }
            }
        )
        v.effect = effect
        voice = v
        v.start()
    }
}
