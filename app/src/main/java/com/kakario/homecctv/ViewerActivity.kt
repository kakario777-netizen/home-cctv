package com.kakario.homecctv

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.webrtc.*
import java.util.UUID

/** 카메라 한 대 보기. 연결이 끊기면 화면을 닫을 때까지 자동으로 다시 붙는다. */
class ViewerActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var camId: String
    private lateinit var camName: String
    private lateinit var renderer: SurfaceViewRenderer
    private lateinit var statusView: TextView
    private lateinit var muteBtn: Button
    private lateinit var talkBtn: Button

    // 연결 한 번마다 세대 번호를 올려서, 예전 연결의 늦은 콜백은 무시
    @Volatile private var gen = 0
    @Volatile private var closed = false
    private var pc: PeerConnection? = null
    private var sid: String? = null
    private var answerListener: Rtdb.Listener? = null
    private var micSource: AudioSource? = null
    private var micTrack: AudioTrack? = null
    private var remoteAudio: AudioTrack? = null
    private var talking = false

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

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        renderer = SurfaceViewRenderer(this)
        renderer.init(Rtc.egl.eglBaseContext, null)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        renderer.setEnableHardwareScaler(true)
        root.addView(renderer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        statusView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(statusView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(16))
        }
        muteBtn = Button(this).apply { setOnClickListener { setMuted(!Prefs.viewerMuted) } }
        talkBtn = Button(this).apply { setOnClickListener { setTalking(!talking) } }
        val hang = Button(this).apply { text = "끊기"; setOnClickListener { finish() } }
        bar.addView(muteBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(talkBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(hang, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        updateButtons()
        setStatus("$camName 연결하는 중...")
    }

    private fun setStatus(s: String) = runOnUiThread { statusView.text = s }

    // ---------- 연결 ----------

    private fun connect() {
        val my = ++gen
        Thread { connectInner(my) }.start()
    }

    private fun reconnectSoon(reason: String) {
        if (closed) return
        val my = gen
        setStatus("$camName $reason\n다시 연결하는 중...")
        main.postDelayed({ if (!closed && gen == my) { teardown(); connect() } }, 2500)
    }

    private fun connectInner(my: Int) {
        try {
            val conn = Rtc.factory.createPeerConnection(Rtc.config(), object : Rtc.Observer() {
                override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
                    if (gen != my || closed) return
                    when (s) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> setStatus(camName)
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            setStatus("$camName 연결이 불안정해요...")
                            main.postDelayed({
                                val p = pc
                                if (gen == my && p != null &&
                                    p.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED
                                ) reconnectSoon("연결이 끊겼어요.")
                            }, 4000)
                        }
                        PeerConnection.IceConnectionState.FAILED -> reconnectSoon("연결 실패.")
                        else -> {}
                    }
                }
            }) ?: throw Exception("pc")
            pc = conn
            val video = conn.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            )
            (video.receiver.track() as? VideoTrack)?.addSink(renderer)
            val ms = Rtc.factory.createAudioSource(MediaConstraints())
            val mic = Rtc.factory.createAudioTrack("view_mic", ms)
            micSource = ms; micTrack = mic
            mic.setEnabled(talking && hasMic())
            val audio = conn.addTransceiver(mic, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV))
            remoteAudio = audio.receiver.track() as? AudioTrack
            runOnUiThread { applyAudio() }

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
                applied = true
                if (ans.optBoolean("busy")) {
                    setStatus("$camName 지금 두 명이 보고 있어서 들어갈 수 없어요.")
                    return@Listener
                }
                Rtc.setRemote(conn, Rtc.fromJson(ans))
            }.start()
            Rtdb.put(path, JSONObject().put("offer", Rtc.toJson(offer)))

            Thread.sleep(15_000)
            if (!applied && !closed && gen == my) reconnectSoon("응답이 없어요. 카메라 폰이 켜져 있는지 확인해 주세요.")
        } catch (e: Exception) {
            if (!closed && gen == my) reconnectSoon("연결 실패.")
        }
    }

    /** 현재 연결만 정리 (화면은 그대로) */
    private fun teardown() {
        answerListener?.stop(); answerListener = null
        val p = pc; val mt = micTrack; val ms = micSource; val s = sid
        pc = null; micTrack = null; micSource = null; remoteAudio = null; sid = null
        Thread {
            try { p?.dispose() } catch (_: Exception) {}
            try { mt?.dispose() } catch (_: Exception) {}
            try { ms?.dispose() } catch (_: Exception) {}
            if (s != null) try { Rtdb.delete("calls/$camId/$s") } catch (_: Exception) {}
        }.start()
    }

    // ---------- 소리·말하기 ----------

    private fun setMuted(muted: Boolean) {
        Prefs.viewerMuted = muted
        applyAudio()
    }

    private fun setTalking(on: Boolean) {
        if (on && !hasMic()) {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        talking = on
        applyAudio()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        if (hasMic()) setTalking(true)
    }

    private fun applyAudio() {
        remoteAudio?.setEnabled(!Prefs.viewerMuted)
        micTrack?.setEnabled(talking)
        // 소리를 듣거나 말할 때만 통화 모드
        speaker(!Prefs.viewerMuted || talking)
        updateButtons()
    }

    private fun updateButtons() {
        muteBtn.text = if (Prefs.viewerMuted) "소리 켜기" else "소리 끄기"
        talkBtn.text = if (talking) "말하기 끄기" else "말하기 켜기"
    }

    private fun hasMic() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun speaker(on: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = if (on) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
        am.isSpeakerphoneOn = on
    }

    override fun onDestroy() {
        closed = true
        gen++
        main.removeCallbacksAndMessages(null)
        teardown()
        if (::renderer.isInitialized) try { renderer.release() } catch (_: Exception) {}
        speaker(false)
        super.onDestroy()
    }
}
