package com.kakario.homecctv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch

class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Auth.init(this)
        val root = col(this)
        root.addView(header("설정", true))
        val box = col(this).apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }

        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = Switch(this).apply {
            contentDescription = "움직임 알림"
            isChecked = Prefs.alerts
            setOnCheckedChangeListener { _, on ->
                Prefs.alerts = on
                if (on) {
                    Prefs.lastAlert = 0
                    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                    AlertService.start(this@SettingsActivity)
                } else AlertService.stop(this@SettingsActivity)
            }
        }
        box.addView(item("움직임 알림").apply { addView(sw) }, lp(MATCH, WRAP))
        box.addView(item("계정").apply { addView(text(Prefs.email ?: "", 14f, C.sub).oneLine()) }, lp(MATCH, WRAP, t = dp(10)))
        box.addView(item("버전").apply { addView(text(BuildConfig.VERSION_NAME, 14f, C.sub)) }, lp(MATCH, WRAP, t = dp(10)))
        box.addView(button("로그아웃", false) {
            AlertDialog.Builder(this).setMessage("로그아웃할까요?").setNegativeButton("취소", null)
                .setPositiveButton("로그아웃") { _, _ ->
                    CameraService.stop(this); AlertService.stop(this)
                    Prefs.alerts = false
                    Auth.signOut()
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                }.show()
        }, lp(MATCH, dp(52), t = dp(24)))
        root.addView(ScrollView(this).apply { addView(box) }, lp(MATCH, 0, 1f))
        setContentView(root)
    }

    private fun item(name: String): LinearLayout = row(this).apply {
        background = round(Color.WHITE, 12, C.line)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        minimumHeight = dp(56)
        addView(text(name, 16f), lp(0, WRAP, 1f))
    }
}
