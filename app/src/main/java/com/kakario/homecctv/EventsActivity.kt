package com.kakario.homecctv

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** 움직임 기록: 감지한 순간의 사진과 시각 */
class EventsActivity : Activity() {
    private class Ev(val key: String, val name: String, val t: Long)

    private var items: List<Ev> = emptyList()
    private val images = HashMap<String, Bitmap>()
    private val asked = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(2)
    private val fmt = SimpleDateFormat("M월 d일 HH:mm:ss", Locale.KOREA)
    private lateinit var empty: TextView
    private var listener: Rtdb.Listener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Auth.init(this)
        val root = col(this)
        root.addView(header("움직임 기록", true, icon(R.drawable.ic_trash, desc = "모두 지우기") {
            if (items.isNotEmpty()) AlertDialog.Builder(this).setMessage("기록을 모두 지울까요?").setNegativeButton("취소", null)
                .setPositiveButton("지우기") { _, _ ->
                    Thread { try { Rtdb.delete("events"); Rtdb.delete("eventImgs") } catch (_: Exception) {} }.start()
                }.show()
        }))
        empty = text("불러오는 중", 15f, C.sub).apply { gravity = Gravity.CENTER; setPadding(0, dp(120), 0, 0) }
        root.addView(empty, lp(MATCH, WRAP))
        val lv = ListView(this).apply {
            divider = null
            clipToPadding = false
            setPadding(dp(16), dp(4), dp(16), dp(16))
            adapter = this@EventsActivity.adapter
            setOnItemClickListener { _, _, i, _ -> images[items[i].key]?.let { show(it) } }
        }
        root.addView(lv, lp(MATCH, 0, 1f))
        setContentView(root)
    }

    override fun onStart() { super.onStart(); if (Auth.loggedIn) listener = Rtdb.Listener("events") { load() }.start() }
    override fun onStop() { listener?.stop(); listener = null; super.onStop() }
    override fun onDestroy() { pool.shutdownNow(); super.onDestroy() }

    private fun load() {
        val o = Rtdb.get("events") as? JSONObject
        val l = o?.keys()?.asSequence()?.mapNotNull { k -> o.optJSONObject(k)?.let { Ev(k, it.optString("name"), it.optLong("t")) } }
            ?.sortedByDescending { it.t }?.toList() ?: emptyList()
        runOnUiThread {
            items = l
            empty.text = "기록이 없어요"
            empty.visibility = if (l.isEmpty()) TextView.VISIBLE else TextView.GONE
            adapter.notifyDataSetChanged()
        }
    }

    private fun show(b: Bitmap) {
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.setContentView(ImageView(this).apply { setImageBitmap(b); setBackgroundColor(Color.BLACK); setOnClickListener { d.dismiss() } })
        d.show()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: android.view.View?, parent: ViewGroup): android.view.View {
            val v = old as? LinearLayout ?: make()
            val e = items[i]
            val card = v.getChildAt(0) as LinearLayout
            val img = card.getChildAt(0) as ImageView
            val texts = card.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).text = e.name
            (texts.getChildAt(1) as TextView).text = fmt.format(Date(e.t))
            val b = images[e.key]
            if (b != null) img.setImageBitmap(b) else { img.setImageDrawable(null); fetch(e.key) }
            return v
        }
    }

    private fun make(): LinearLayout {
        val card = row(this).apply { background = round(Color.WHITE, 12, C.line); setPadding(dp(1), dp(1), dp(12), dp(1)) }
        card.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.parseColor("#20262F")) }, lp(dp(128), dp(72)))
        val t = col(this)
        t.addView(text("", 16f, bold = true).oneLine())
        t.addView(text("", 14f, C.sub).oneLine())
        card.addView(t, lp(0, WRAP, 1f, l = dp(14)))
        return col(this).apply { setPadding(0, 0, 0, dp(10)); addView(card, lp(MATCH, WRAP)) }
    }

    private fun fetch(key: String) {
        if (!asked.add(key)) return
        try {
            pool.execute {
                val b = try { (Rtdb.get("eventImgs/$key") as? String)?.let { Thumb.decode(it) } } catch (_: Exception) { null }
                runOnUiThread { if (b != null) { images[key] = b; adapter.notifyDataSetChanged() } }
            }
        } catch (_: Exception) {}
    }
}
