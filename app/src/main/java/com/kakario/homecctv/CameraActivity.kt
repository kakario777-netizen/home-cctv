package com.kakario.homecctv

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast

/** 이 폰을 카메라로 쓰는 화면 */
class CameraActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var statusView: TextView
    private lateinit var iconView: ImageView
    private lateinit var name: EditText
    private lateinit var toggle: FrameLayout
    private lateinit var dim: View
    private lateinit var dimBtn: View
    private var shown: Boolean? = null

    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 700) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Auth.init(this)
        val root = col(this)
        root.addView(header("카메라 모드", true))
        val box = col(this).apply { setPadding(dp(24), 0, dp(24), dp(24)); gravity = Gravity.CENTER }
        iconView = ImageView(this).apply { setImageResource(R.drawable.ic_cctv); setPadding(dp(32), dp(32), dp(32), dp(32)) }
        box.addView(iconView, lp(dp(128), dp(128)))
        statusView = text("", 20f, bold = true).apply { gravity = Gravity.CENTER }
        box.addView(statusView, lp(MATCH, WRAP, t = dp(16), b = dp(24)))
        name = field("카메라 이름", Prefs.cameraName ?: Build.MODEL, InputType.TYPE_CLASS_TEXT)
        box.addView(name, lp(MATCH, WRAP))
        toggle = FrameLayout(this)
        box.addView(toggle, lp(MATCH, dp(52), t = dp(14)))
        dimBtn = button("화면 어둡게", false) { setDim(true) }
        box.addView(dimBtn, lp(MATCH, dp(52), t = dp(10)))
        root.addView(box, lp(MATCH, 0, 1f))

        dim = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; setOnClickListener { setDim(false) } }
        setContentView(FrameLayout(this).apply { addView(root); addView(dim) })
        refresh()
        if (Prefs.cameraRunning && !CameraService.running && hasPermissions()) CameraService.start(this)
    }

    private fun refresh() {
        val on = CameraService.running
        if (statusView.text.toString() != CameraService.status) statusView.text = CameraService.status
        if (shown == on) return
        shown = on
        iconView.background = round(if (on) C.on else C.off, 64)
        name.isEnabled = !on
        name.visibility = if (on) View.GONE else View.VISIBLE
        dimBtn.visibility = if (on) View.VISIBLE else View.GONE
        toggle.removeAllViews()
        toggle.addView(button(if (on) "카메라 끄기" else "카메라 켜기", !on) {
            if (on) CameraService.stop(this) else if (hasPermissions()) start() else ask()
        }, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** 화면은 켜 둔 채 새까맣게. 두드리면 돌아온다. */
    @Suppress("DEPRECATION")
    private fun setDim(on: Boolean) {
        dim.visibility = if (on) View.VISIBLE else View.GONE
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) .01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = if (on) View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun hasPermissions(): Boolean = Build.VERSION.SDK_INT < 23 ||
        listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun ask() {
        val l = arrayListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 23) requestPermissions(l.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (hasPermissions()) start() else Toast.makeText(this, "카메라와 마이크 권한이 필요해요", Toast.LENGTH_LONG).show()
    }

    private fun start() {
        val n = name.text.toString().trim().ifEmpty { Build.MODEL }
        if (n != Prefs.cameraName) { Prefs.cameraName = n; Prefs.nameDirty = true }
        CameraService.start(this)
        if (Build.VERSION.SDK_INT >= 23 && Rtdb.fake == null) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {}
        }
    }
}
