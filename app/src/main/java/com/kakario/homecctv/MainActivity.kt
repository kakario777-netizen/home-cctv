package com.kakario.homecctv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** 첫 화면 = 카메라 목록. 카드마다 지금 모습, 상태, 배터리를 보여 준다. */
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var listener: Rtdb.Listener? = null
    private var list: LinearLayout? = null
    private var pingAt = 0L
    private var lastCams: JSONObject? = null
    private var loaded = false
    private val cards = LinkedHashMap<String, Card>()

    private class Card(val root: View, val image: ImageView, val state: TextView, val batt: TextView,
                       val name: TextView, val sub: TextView, var thumbAt: Long = 0)

    private val repeatPing = object : Runnable {
        override fun run() { sendPing(); handler.postDelayed(this, 60_000) }
    }
    private val tick = object : Runnable {
        override fun run() { render(); handler.postDelayed(this, 3_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Auth.init(this)
        if (Rtdb.fake == null) Updater.check(this)
    }

    override fun onResume() {
        super.onResume()
        if (!Auth.loggedIn) { showLogin(); return }
        if (Prefs.cameraRunning && !CameraService.running) startActivity(Intent(this, CameraActivity::class.java))
        if (Prefs.alerts) try { AlertService.start(this) } catch (_: Exception) {}
        if (list == null) showList()
        listener = Rtdb.Listener("cameras") { load() }.start()
        handler.post(repeatPing)
        handler.postDelayed(tick, 3_000)
    }

    override fun onPause() {
        super.onPause()
        listener?.stop(); listener = null
        handler.removeCallbacks(repeatPing)
        handler.removeCallbacks(tick)
    }

    // ---------- 로그인 ----------

    private fun showLogin() {
        list = null
        val box = col(this).apply { setPadding(dp(28), dp(72), dp(28), dp(28)) }
        box.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }, lp(dp(72), dp(72)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(text("홈 CCTV", 24f, bold = true).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP, t = dp(12), b = dp(28)))
        val email = field("이메일", Prefs.email ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val pw = field("비밀번호 (6자 이상)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        box.addView(email, lp(MATCH, WRAP))
        box.addView(pw, lp(MATCH, WRAP, t = dp(10)))
        fun go(create: Boolean) {
            val e = email.text.toString().trim(); val p = pw.text.toString()
            if (e.isEmpty() || p.isEmpty()) { toast("이메일과 비밀번호를 넣어 주세요"); return }
            Thread {
                try { Auth.signIn(e, p, create); runOnUiThread { recreate() } }
                catch (ex: Exception) { runOnUiThread { toast(Auth.friendlyError(ex)) } }
            }.start()
        }
        box.addView(button("로그인") { go(false) }, lp(MATCH, dp(52), t = dp(20)))
        box.addView(button("계정 만들기", false) { go(true) }, lp(MATCH, dp(52), t = dp(10)))
        setContentView(ScrollView(this).apply { addView(box) })
    }

    // ---------- 목록 ----------

    private fun showList() {
        cards.clear()
        val root = col(this)
        root.addView(header("카메라", false,
            icon(R.drawable.ic_refresh, desc = "새로고침") { sendPing(); render() },
            icon(R.drawable.ic_bell, desc = "움직임 기록") { startActivity(Intent(this, EventsActivity::class.java)) },
            icon(R.drawable.ic_settings, desc = "설정") { startActivity(Intent(this, SettingsActivity::class.java)) }))
        val l = col(this).apply { setPadding(dp(16), dp(4), dp(16), dp(16)) }
        list = l
        root.addView(ScrollView(this).apply { addView(l) }, lp(MATCH, 0, 1f))
        root.addView(button("이 폰을 카메라로 쓰기", false) { startActivity(Intent(this, CameraActivity::class.java)) },
            lp(MATCH, dp(52), l = dp(16), t = dp(8), r = dp(16), b = dp(16)))
        setContentView(root)
        render()
    }

    private fun sendPing() {
        val t = System.currentTimeMillis()
        pingAt = t
        Thread { try { Rtdb.put("ping", JSONObject().put("t", t)) } catch (_: Exception) {} }.start()
    }

    private fun load() {
        val c = Rtdb.get("cameras") as? JSONObject
        runOnUiThread { lastCams = c; loaded = true; render() }
    }

    private fun render() {
        val l = list ?: return
        val cams = lastCams
        val ids = cams?.keys()?.asSequence()?.toList()?.sortedBy { cams.optJSONObject(it)?.optString("name") } ?: emptyList()
        for (gone in cards.keys.filter { it !in ids }) l.removeView(cards.remove(gone)!!.root)
        if (ids.isEmpty()) {
            l.removeAllViews()
            l.addView(ImageView(this).apply { setImageResource(R.drawable.ic_cctv); setColorFilter(C.off) }, lp(dp(56), dp(56), t = dp(120)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            l.addView(text(if (loaded) "등록된 카메라가 없어요" else "불러오는 중", 15f, C.sub).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP, t = dp(12)))
            return
        }
        if (cards.isEmpty()) l.removeAllViews()
        val now = System.currentTimeMillis()
        for (id in ids) {
            val c = cams!!.optJSONObject(id) ?: continue
            val k = cards.getOrPut(id) { addCard(l) }
            val name = c.optString("name", "카메라")
            val seen = c.optLong("lastSeen", 0)
            val off = c.optBoolean("off")
            val live = seen > 0 && (c.optLong("pong") == pingAt || Math.abs(now - seen) < 90_000)
            val motion = c.optInt("motion")
            val viewers = c.optInt("viewers")
            k.name.text = name
            k.state.text = if (!live) "연결 안 됨" else if (off) "꺼 둠" else "켜짐"
            (k.state.background as android.graphics.drawable.GradientDrawable).setColor(if (live && !off) C.on else Color.parseColor("#CC4A525E"))
            k.batt.visibility = if (live && c.has("batt")) View.VISIBLE else View.GONE
            k.batt.text = "${c.optInt("batt")}%" + if (c.optBoolean("charging")) " 충전" else ""
            val parts = ArrayList<String>()
            if (live && !off && viewers > 0) parts += "${viewers}명 보는 중"
            if (live && !off && motion > 0) parts += "움직임 감시 ${levels[motion]}"
            k.sub.text = parts.joinToString("  ")
            k.sub.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
            val at = c.optLong("thumbAt")
            if (at != 0L && at != k.thumbAt) Thumb.decode(c.optString("thumb"))?.let { k.thumbAt = at; k.image.setImageBitmap(it) }
            k.image.alpha = if (live && !off) 1f else .35f
            k.image.setOnClickListener {
                when {
                    !live -> toast("카메라 폰이 연결돼 있지 않아요")
                    off -> toggleOff(id, true)
                    else -> startActivity(Intent(this, ViewerActivity::class.java).putExtra("id", id).putExtra("name", name))
                }
            }
            k.name.tag = View.OnClickListener { menu(id, name, live, off, motion) }
        }
    }

    private val levels = arrayOf("끔", "낮음", "보통", "높음")

    private fun addCard(l: LinearLayout): Card {
        val card = col(this).apply { background = round(Color.WHITE, 14, C.line); setPadding(dp(1), dp(1), dp(1), dp(1)) }
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#20262F")) }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = "보기" }
        val width = minOf(resources.displayMetrics.widthPixels - dp(34), dp(560))
        frame.addView(img, FrameLayout.LayoutParams(MATCH, width * 9 / 16))
        fun pill(bg: Int) = text("", 12f, Color.WHITE, true).apply { background = round(bg, 10); setPadding(dp(9), dp(3), dp(9), dp(4)) }
        val state = pill(C.off)
        val batt = pill(Color.parseColor("#99000000"))
        frame.addView(state, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.LEFT).apply { setMargins(dp(10), dp(10), 0, 0) })
        frame.addView(batt, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.RIGHT).apply { setMargins(0, dp(10), dp(10), 0) })
        card.addView(frame)
        val bottom = row(this).apply { setPadding(dp(14), dp(4), dp(4), dp(4)); minimumHeight = dp(56) }
        val names = col(this)
        val name = text("", 17f, bold = true).oneLine()
        val sub = text("", 13f, C.sub).oneLine()
        names.addView(name); names.addView(sub)
        bottom.addView(names, lp(0, WRAP, 1f))
        bottom.addView(icon(R.drawable.ic_more, C.sub, "메뉴") { (name.tag as? View.OnClickListener)?.onClick(it) }, lp(dp(48), dp(48)))
        card.addView(bottom)
        l.addView(card, lp(MATCH, WRAP, b = dp(14)))
        return Card(card, img, state, batt, name, sub)
    }

    // ---------- 카드 메뉴 ----------

    private fun menu(id: String, name: String, live: Boolean, off: Boolean, motion: Int) {
        val items = arrayListOf<Pair<String, () -> Unit>>()
        items += "움직임 감시 (${levels[motion]})" to { pickMotion(id, motion) }
        items += (if (off) "카메라 켜기" else "카메라 끄기") to { toggleOff(id, off) }
        items += "이름 바꾸기" to { rename(id, name) }
        if (!live) items += "목록에서 삭제" to { bg { Rtdb.delete("cameras/$id"); Rtdb.delete("settings/$id") } }
        AlertDialog.Builder(this).setTitle(name)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    private fun pickMotion(id: String, cur: Int) {
        AlertDialog.Builder(this).setTitle("움직임 감시").setSingleChoiceItems(levels, cur) { d, i ->
            bg { Rtdb.patch("settings/$id", JSONObject().put("motion", i)) }
            d.dismiss()
        }.show()
    }

    private fun toggleOff(id: String, isOff: Boolean) {
        bg { Rtdb.patch("settings/$id", JSONObject().put("off", !isOff)); if (isOff) { Thread.sleep(1500); sendPing() } }
    }

    private fun rename(id: String, name: String) {
        val f = field("이름", name, InputType.TYPE_CLASS_TEXT).apply { setSelection(text.length) }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(12), dp(20), 0); addView(f) }
        AlertDialog.Builder(this).setTitle("이름 바꾸기").setView(box).setNegativeButton("취소", null)
            .setPositiveButton("저장") { _, _ ->
                val n = f.text.toString().trim()
                if (n.isNotEmpty()) bg {
                    Rtdb.patch("settings/$id", JSONObject().put("name", n))
                    Rtdb.patch("cameras/$id", JSONObject().put("name", n))
                }
            }.show()
    }

    private fun bg(f: () -> Unit) {
        Thread { try { f() } catch (_: Exception) { runOnUiThread { toast("인터넷 연결을 확인해 주세요") } } }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
