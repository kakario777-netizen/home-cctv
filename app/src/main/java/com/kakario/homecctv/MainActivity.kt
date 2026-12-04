package com.kakario.homecctv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** 첫 화면 = 카메라 목록. 목록을 열면 카메라들에게 확인 신호를 보내고, 각 카메라가 최신 사진을 올려 준다. */
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var listener: Rtdb.Listener? = null
    private var listCol: LinearLayout? = null
    private var pingAt = 0L
    private val rows = HashMap<String, Row>()
    private var lastCams: JSONObject? = null

    private class Row(val image: ImageView, val title: TextView, val sub: TextView, var thumbAt: Long = 0)

    private val repinger = object : Runnable {
        override fun run() {
            sendPing()
            handler.postDelayed(this, 60_000)
        }
    }
    // 상태 글자만 시간에 맞춰 다시 계산 (서버에 다시 묻지 않음)
    private val statusTick = object : Runnable {
        override fun run() {
            render(lastCams)
            handler.postDelayed(this, 5_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Auth.init(this)
        Updater.check(this)
    }

    override fun onResume() {
        super.onResume()
        if (!Auth.loggedIn) { showLogin(); return }
        if (Prefs.cameraRunning && !CameraService.running) {
            // 이 폰은 카메라 폰 → 업데이트·종료 뒤 다시 켜기
            startActivity(Intent(this, CameraActivity::class.java))
        }
        showList()
        listener = Rtdb.Listener("cameras") { runOnUiThread { refreshFromServer() } }.start()
        handler.post(repinger)
        handler.postDelayed(statusTick, 5_000)
    }

    override fun onPause() {
        super.onPause()
        stopLive()
    }

    private fun stopLive() {
        listener?.stop(); listener = null
        handler.removeCallbacks(repinger)
        handler.removeCallbacks(statusTick)
    }

    // ---------- 로그인 ----------

    private fun showLogin() {
        val col = column()
        title(col, "홈 CCTV")
        label(col, "카메라 폰과 보는 폰에 같은 계정으로 로그인해 주세요.\n처음이면 이메일과 비밀번호(6자 이상)를 정하고 '계정 만들기'를 누르면 돼요.")
        val email = EditText(this).apply {
            hint = "이메일"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(Prefs.email ?: "")
        }
        col.addView(email)
        val pw = EditText(this).apply {
            hint = "비밀번호"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        col.addView(pw)
        fun go(create: Boolean) {
            val e = email.text.toString().trim()
            val p = pw.text.toString()
            if (e.isEmpty() || p.isEmpty()) { toast("이메일과 비밀번호를 넣어 주세요."); return }
            Thread {
                try {
                    Auth.signIn(e, p, create)
                    runOnUiThread { recreate() }
                } catch (ex: Exception) {
                    runOnUiThread { toast(Auth.friendlyError(ex)) }
                }
            }.start()
        }
        bigButton(col, "로그인") { go(false) }
        bigButton(col, "계정 만들기") { go(true) }
        label(col, "버전 ${BuildConfig.VERSION_NAME}", 12f)
        setScrollContent(col)
    }

    // ---------- 카메라 목록 ----------

    private fun showList() {
        rows.clear()
        val col = column()
        title(col, "카메라")
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCol = list
        col.addView(list)
        label(list, "불러오는 중...")
        bigButton(col, "새로고침") { sendPing() }
        bigButton(col, "이 폰을 카메라로 쓰기") { startActivity(Intent(this, CameraActivity::class.java)) }
        bigButton(col, "로그아웃") {
            CameraService.stop(this)
            Auth.signOut()
            stopLive(); showLogin()
        }
        label(col, "${Prefs.email ?: ""} · 버전 ${BuildConfig.VERSION_NAME}", 12f)
        setScrollContent(col)
    }

    private fun sendPing() {
        pingAt = System.currentTimeMillis()
        Thread {
            try { Rtdb.put("ping", JSONObject().put("t", pingAt)) } catch (_: Exception) {}
        }.start()
    }

    private fun refreshFromServer() {
        Thread {
            val cams = try { Rtdb.get("cameras") as? JSONObject } catch (_: Exception) { null }
            runOnUiThread { lastCams = cams; render(cams) }
        }.start()
    }

    private fun render(cams: JSONObject?) {
        val list = listCol ?: return
        if (cams == null || cams.length() == 0) {
            if (rows.isEmpty()) {
                list.removeAllViews()
                label(list, "등록된 카메라가 없어요.\n카메라로 쓸 폰에서 '이 폰을 카메라로 쓰기'를 켜 주세요.")
            }
            return
        }
        if (rows.isEmpty()) list.removeAllViews()
        val now = System.currentTimeMillis()
        for (id in cams.keys()) {
            val c = cams.optJSONObject(id) ?: continue
            val row = rows[id] ?: addRow(list, id).also { rows[id] = it }
            val name = c.optString("name", "카메라")
            val lastSeen = c.optLong("lastSeen", 0)
            val viewers = c.optInt("viewers", 0)
            val answered = lastSeen >= pingAt - 5_000
            val online = answered || now - lastSeen < 90_000
            row.title.text = name
            row.sub.text = when {
                answered && viewers > 0 -> "켜짐 · ${viewers}명 보는 중"
                answered -> "켜짐"
                online && now - pingAt < 8_000 -> "확인하는 중..."
                online -> "켜짐 (응답 늦음)"
                else -> "꺼짐 또는 응답 없음"
            }
            row.sub.setTextColor(if (answered) Color.parseColor("#2E7D32") else Color.GRAY)
            val thumbAt = c.optLong("thumbAt", 0)
            val b64 = c.optString("thumb", "")
            if (b64.isNotEmpty() && thumbAt != row.thumbAt) {
                row.thumbAt = thumbAt
                Thumb.decode(b64)?.let { row.image.setImageBitmap(it) }
            }
            row.image.alpha = if (online) 1f else 0.4f
            row.image.setOnClickListener { open(id, name) }
            row.title.setOnClickListener { open(id, name) }
        }
    }

    private fun addRow(list: LinearLayout, id: String): Row {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(12))
        }
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            adjustViewBounds = false
        }
        val w = resources.displayMetrics.widthPixels - dp(40)
        frame.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, w * 9 / 16))
        val title = TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, 0)
        }
        val sub = TextView(this).apply { textSize = 14f; gravity = Gravity.START }
        card.addView(frame)
        card.addView(title)
        card.addView(sub)
        list.addView(card)
        return Row(img, title, sub)
    }

    private fun open(id: String, name: String) {
        startActivity(Intent(this, ViewerActivity::class.java).putExtra("id", id).putExtra("name", name))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
