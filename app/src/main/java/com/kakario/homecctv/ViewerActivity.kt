package com.kakario.homecctv

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.webrtc.*
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 카메라 한 대 보기. 끊기면 화면을 닫을 때까지 자동으로 다시 붙는다. */
class ViewerActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var camId: String
    private lateinit var camName: String
    private lateinit var renderer: SurfaceViewRenderer
    private lateinit var statusView: TextView
    private lateinit var recView: TextView
    private lateinit var top: View
    private lateinit var bottom: View
    private lateinit var tools: View

    private class Ctl(val image: ImageView, val label: TextView)
    private lateinit var talkBtn: Ctl
    private lateinit var soundBtn: Ctl
    private lateinit var recBtn: Ctl
    private lateinit var toolsBtn: Ctl
    private lateinit var flashBtn: Ctl
    private lateinit var nightBtn: Ctl
    private lateinit var resBtn: Ctl
    private lateinit var fillBtn: Ctl
    private lateinit var sirenBtn: Ctl

    // 연결할 때마다 번호를 올려서, 지난 연결의 늦은 신호는 무시한다
    @Volatile private var gen = 0
    @Volatile private var closed = false
    @Volatile private var pc: PeerConnection? = null
    @Volatile private var ctl: DataChannel? = null
    private var sid: String? = null
    private var answerListener: Rtdb.Listener? = null
    private var micSource: AudioSource? = null
    private var micTrack: AudioTrack? = null
    private var remoteAudio: AudioTrack? = null
    private var talking = false
    private var fill = false
    private var zoom = 0
    private var remote = JSONObject()

    @Volatile private var turn = 0
    @Volatile private var recorder: Recorder? = null
    @Volatile private var wantShot = false
    private var recStart = 0L
    private var afterStorage: (() -> Unit)? = null

    /** 받은 영상을 화면, 녹화, 사진 찍기로 나눠 준다 */
    private val hub = VideoSink { f ->
        val v = if (turn == 0) f else VideoFrame(f.buffer, (f.rotation + turn) % 360, f.timestampNs)
        renderer.onFrame(v)
        recorder?.onFrame(v)
        if (wantShot) {
            wantShot = false
            try { val b = Thumb.jpeg(v, 4096, 92); Thread { saveShot(b) }.start() } catch (_: Throwable) { say("사진 저장 실패") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Auth.init(this)
        Rtc.init(this)
        camId = intent.getStringExtra("id") ?: run { finish(); return }
        camName = intent.getStringExtra("name") ?: "카메라"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        connect()
    }

    // ---------- 화면 ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        renderer = SurfaceViewRenderer(this)
        renderer.init(Rtc.egl.eglBaseContext, null)
        renderer.setEnableHardwareScaler(true)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        root.addView(renderer, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))

        // 두드리면 버튼 숨기기, 두 손가락으로 카메라 줌
        var lastSent = 0
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            var acc = 0f
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean { acc = zoom.toFloat(); return true }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                acc = (acc + (d.scaleFactor - 1f) * 90f).coerceIn(0f, 100f)
                zoom = acc.toInt()
                if (Math.abs(zoom - lastSent) >= 5 || (zoom == 0 && lastSent != 0)) { lastSent = zoom; send("zoom", zoom) }
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { showControls(top.visibility != View.VISIBLE); return true }
        })
        val touch = View(this)
        touch.setOnTouchListener { _, e -> pinch.onTouchEvent(e); if (!pinch.isInProgress) tap.onTouchEvent(e); true }
        root.addView(touch, FrameLayout.LayoutParams(MATCH, MATCH))

        val shade = Color.parseColor("#A6000000")
        val t = row(this).apply { setPadding(dp(4), dp(4), dp(16), dp(4)); setBackgroundColor(shade) }
        t.addView(icon(R.drawable.ic_back, Color.WHITE, "뒤로") { finish() }, lp(dp(48), dp(48)))
        t.addView(text(camName, 17f, Color.WHITE, true).oneLine(), lp(0, WRAP, 1f))
        recView = text("", 14f, Color.parseColor("#FF6B6B"), true)
        t.addView(recView)
        top = t
        root.addView(t, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        statusView = text("", 15f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            background = round(shade, 12)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        root.addView(statusView, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))

        val b = col(this).apply { setBackgroundColor(shade); setPadding(dp(4), dp(6), dp(4), dp(8)) }
        val r2 = row(this)
        ctl(r2, R.drawable.ic_flip, "전환") { send("flip") }
        flashBtn = ctl(r2, R.drawable.ic_flash, "플래시") { send("flash", if (remote.optBoolean("flash")) 0 else 1) }
        nightBtn = ctl(r2, R.drawable.ic_night, "야간") { send("night", if (remote.optBoolean("night")) 0 else 1) }
        resBtn = ctl(r2, R.drawable.ic_quality, "화질") { send("res", when (remote.optInt("res", 720)) { 480 -> 720; 720 -> 1080; else -> 480 }) }
        ctl(r2, R.drawable.ic_rotate, "회전") { if (recorder == null) turn = (turn + 90) % 360 else say("녹화 중에는 돌릴 수 없어요") }
        fillBtn = ctl(r2, R.drawable.ic_fill, "채우기") {
            fill = !fill
            renderer.setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            renderer.requestLayout()
            paint()
        }
        sirenBtn = ctl(r2, R.drawable.ic_siren, "경보") { send("siren", if (remote.optBoolean("siren")) 0 else 1) }
        tools = r2.apply { visibility = View.GONE }
        b.addView(r2, lp(MATCH, WRAP))
        val r1 = row(this)
        talkBtn = ctl(r1, R.drawable.ic_mic_off, "말하기") { setTalking(!talking) }
        soundBtn = ctl(r1, R.drawable.ic_sound, "소리") { Prefs.viewerMuted = !Prefs.viewerMuted; applyAudio() }
        ctl(r1, R.drawable.ic_photo, "사진") { storage { wantShot = true } }
        recBtn = ctl(r1, R.drawable.ic_record, "녹화") { if (recorder != null) stopRec() else storage { startRec() } }
        toolsBtn = ctl(r1, R.drawable.ic_tools, "조작") { tools.visibility = if (tools.visibility == View.VISIBLE) View.GONE else View.VISIBLE; paint() }
        b.addView(r1, lp(MATCH, WRAP))
        bottom = b
        root.addView(b, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        setContentView(root)
        paint()
        setStatus("연결 중")
    }

    private fun ctl(parent: LinearLayout, res: Int, name: String, onClick: () -> Unit): Ctl {
        val box = col(this).apply { gravity = Gravity.CENTER; isClickable = true; contentDescription = name; setOnClickListener { onClick() } }
        val img = ImageView(this).apply {
            setImageResource(res)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = round(Color.TRANSPARENT, 22)
        }
        val label = text(name, 11f, Color.WHITE).oneLine().apply { gravity = Gravity.CENTER }
        box.addView(img, lp(dp(44), dp(44)))
        box.addView(label, lp(MATCH, WRAP))
        parent.addView(box, lp(0, WRAP, 1f))
        return Ctl(img, label)
    }

    private fun Ctl.set(on: Boolean, res: Int? = null, color: Int = C.accent) {
        (image.background as GradientDrawable).setColor(if (on) color else Color.TRANSPARENT)
        if (res != null) image.setImageResource(res)
        image.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
    }

    private fun paint() {
        talkBtn.set(talking, if (talking) R.drawable.ic_mic else R.drawable.ic_mic_off)
        soundBtn.set(false, if (Prefs.viewerMuted) R.drawable.ic_sound_off else R.drawable.ic_sound)
        recBtn.set(recorder != null, if (recorder != null) R.drawable.ic_stop else R.drawable.ic_record, C.red)
        toolsBtn.set(tools.visibility == View.VISIBLE)
        flashBtn.set(remote.optBoolean("flash"))
        nightBtn.set(remote.optBoolean("night"))
        fillBtn.set(fill)
        sirenBtn.set(remote.optBoolean("siren"), color = C.red)
        resBtn.label.text = if (remote.has("res")) "${remote.optInt("res")}p" else "화질"
    }

    @Suppress("DEPRECATION")
    private fun showControls(on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        top.visibility = v; bottom.visibility = v
        window.decorView.systemUiVisibility = if (on) 0 else View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun setStatus(s: String?) = runOnUiThread {
        statusView.text = s ?: ""
        statusView.visibility = if (s == null) View.GONE else View.VISIBLE
    }

    private fun say(s: String) = runOnUiThread { if (!closed) Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }

    // ---------- 카메라 조작 ----------

    private fun send(c: String, v: Int = 0) {
        val d = ctl
        if (d == null || d.state() != DataChannel.State.OPEN) { if (c != "zoom" && c != "hi") say("아직 연결 중이에요"); return }
        val b = JSONObject().put("c", c).put("v", v).toString().toByteArray(Charsets.UTF_8)
        d.send(DataChannel.Buffer(ByteBuffer.wrap(b), false))
    }

    private fun onRemote(j: JSONObject) {
        remote = j
        zoom = j.optInt("zoom", zoom)
        val m = j.optString("msg", "")
        if (m.isNotEmpty()) say(m)
        paint()
    }

    // ---------- 연결 ----------

    private fun connect() {
        val my = ++gen
        Thread { connectInner(my) }.start()
    }

    private fun again(my: Int) {
        if (closed || gen != my) return
        setStatus("다시 연결 중")
        main.postDelayed({ if (!closed && gen == my) { teardown(); connect() } }, 1500)
    }

    private fun connectInner(my: Int) {
        try {
            val conn = Rtc.factory.createPeerConnection(Rtc.config(), object : Rtc.Observer() {
                override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
                    if (gen != my || closed) return
                    when (s) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> setStatus(null)
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            setStatus("연결이 불안정해요")
                            main.postDelayed({
                                if (gen == my && pc?.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED) again(my)
                            }, 4000)
                        }
                        PeerConnection.IceConnectionState.FAILED -> again(my)
                        else -> {}
                    }
                }
            }) ?: throw Exception("pc")
            if (closed || gen != my) { conn.dispose(); return }
            pc = conn
            val d = conn.createDataChannel("ctl", DataChannel.Init())
            ctl = d
            d.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(n: Long) {}
                override fun onStateChange() { if (gen == my && !closed) main.post { if (gen == my && ctl != null) send("hi") } }
                override fun onMessage(b: DataChannel.Buffer) {
                    val a = ByteArray(b.data.remaining()); b.data.get(a)
                    val j = try { JSONObject(String(a, Charsets.UTF_8)) } catch (_: Exception) { return }
                    main.post { if (gen == my && !closed) onRemote(j) }
                }
            })
            val video = conn.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
            (video.receiver.track() as? VideoTrack)?.addSink(hub)
            val ms = Rtc.factory.createAudioSource(MediaConstraints())
            val mic = Rtc.factory.createAudioTrack("view_mic", ms)
            micSource = ms; micTrack = mic
            mic.setEnabled(talking && hasMic())
            if (!Rtc.noAudio) {
                val audio = conn.addTransceiver(mic, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
                remoteAudio = audio.receiver.track() as? AudioTrack
            }
            runOnUiThread { if (!closed && gen == my) applyAudio() }

            Rtc.setLocal(conn, Rtc.createOffer(conn))
            val offer = Rtc.gatheredLocal(conn)
            if (closed || gen != my) return
            val s = UUID.randomUUID().toString().replace("-", "").take(12)
            sid = s
            val path = "calls/$camId/$s"
            var applied = false
            answerListener = Rtdb.Listener(path) {
                if (applied || closed || gen != my) return@Listener
                val node = Rtdb.get(path) as? JSONObject ?: return@Listener
                val ans = node.optJSONObject("answer") ?: return@Listener
                if (applied || closed || gen != my) return@Listener
                applied = true
                when {
                    ans.optBoolean("busy") -> setStatus("이미 두 명이 보고 있어요")
                    ans.optBoolean("off") -> setStatus("카메라가 꺼져 있어요")
                    else -> Rtc.setRemote(conn, Rtc.fromJson(ans))
                }
            }.start()
            Rtdb.put(path, JSONObject().put("offer", Rtc.toJson(offer)))
            Thread.sleep(15_000)
            if (!applied) again(my)
        } catch (e: Exception) {
            again(my)
        }
    }

    private fun teardown() {
        answerListener?.stop(); answerListener = null
        val p = pc; val mt = micTrack; val ms = micSource; val s = sid; val d = ctl
        pc = null; micTrack = null; micSource = null; remoteAudio = null; sid = null; ctl = null
        Thread {
            try { d?.unregisterObserver(); d?.close() } catch (_: Exception) {}
            try { p?.dispose() } catch (_: Exception) {}
            try { d?.dispose() } catch (_: Exception) {}
            try { mt?.dispose() } catch (_: Exception) {}
            try { ms?.dispose() } catch (_: Exception) {}
            if (s != null) try { Rtdb.delete("calls/$camId/$s") } catch (_: Exception) {}
        }.start()
    }

    // ---------- 소리와 말하기 ----------

    private fun setTalking(on: Boolean) {
        if (on && !hasMic()) {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        talking = on
        applyAudio()
    }

    private fun applyAudio() {
        remoteAudio?.setEnabled(!Prefs.viewerMuted)
        micTrack?.setEnabled(talking)
        speaker(!Prefs.viewerMuted || talking)
        paint()
    }

    private fun hasMic() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun speaker(on: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = if (on) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
        am.isSpeakerphoneOn = on
    }

    // ---------- 사진과 녹화 ----------

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun storage(f: () -> Unit) {
        if (Build.VERSION.SDK_INT in 23..28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            afterStorage = f
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 3)
        } else f()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        val ok = results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED
        if (code == 2 && ok) setTalking(true)
        if (code == 3) { if (ok) afterStorage?.invoke() else say("저장 권한이 필요해요"); afterStorage = null }
    }

    private fun saveShot(b: ByteArray) {
        try {
            val f = File(cacheDir, "shot.jpg"); f.writeBytes(b)
            Gallery.save(applicationContext, f, "CCTV_${stamp()}.jpg", false)
            say("사진을 저장했어요")
        } catch (_: Exception) { say("사진 저장 실패") }
    }

    private fun startRec() {
        val f = File(cacheDir, "rec_${System.currentTimeMillis()}.mp4")
        val name = "CCTV_${stamp()}.mp4"
        val app = applicationContext
        recorder = Recorder(f) { ok ->
            val saved = ok && try { Gallery.save(app, f, name, true); true } catch (_: Exception) { false }
            f.delete()
            main.post { Toast.makeText(app, if (saved) "녹화를 저장했어요" else "녹화 저장 실패", Toast.LENGTH_SHORT).show() }
        }
        recStart = SystemClock.elapsedRealtime()
        main.post(recTick)
        paint()
    }

    private val recTick: Runnable = object : Runnable {
        override fun run() {
            if (recorder == null) { recView.text = ""; return }
            val s = (SystemClock.elapsedRealtime() - recStart) / 1000
            recView.text = String.format(Locale.US, "REC %02d:%02d", s / 60, s % 60)
            main.postDelayed(this, 500)
        }
    }

    private fun stopRec() {
        val r = recorder ?: return
        recorder = null
        r.stop()
        recView.text = ""
        paint()
    }

    override fun onDestroy() {
        closed = true
        gen++
        main.removeCallbacksAndMessages(null)
        if (::renderer.isInitialized) {
            stopRec()
            teardown()
            renderer.release()
            speaker(false)
        }
        super.onDestroy()
    }
}
