package com.kakario.homecctv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import org.webrtc.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 카메라 폰: 화면이 꺼져도 대기.
 * - 목록에서 확인 신호(ping)가 오면 사진 한 장을 찍어 썸네일로 올린다.
 * - 보는 폰이 접속하면 영상·소리를 보낸다. 동시에 두 명까지.
 */
class CameraService : Service() {

    companion object {
        const val CHANNEL = "camera"
        const val MAX_VIEWERS = 2
        @Volatile var status: String = "꺼짐"
        @Volatile var running = false

        fun start(ctx: Context) {
            val i = Intent(ctx, CameraService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            Prefs.init(ctx)
            Prefs.cameraRunning = false
            ctx.stopService(Intent(ctx, CameraService::class.java))
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private var callListener: Rtdb.Listener? = null
    private var pingListener: Rtdb.Listener? = null
    private var heartbeat: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // 모든 상태 변경은 worker 스레드에서만
    private val sessions = HashMap<String, PeerConnection>()
    private var lastPing = 0L
    private var capturer: CameraVideoCapturer? = null
    private var texHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    private val camPath get() = "cameras/${Prefs.cameraId}"
    private val callPath get() = "calls/${Prefs.cameraId}"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Auth.init(this)
        Rtc.init(this)
        val type = if (Build.VERSION.SDK_INT >= 30)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, 1, notification("대기 중"), type)
        running = true
        Prefs.cameraRunning = true
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homecctv:camera").apply { acquire() }
        setStatus("대기 중")

        heartbeat = Thread({
            while (running) {
                try {
                    Rtdb.patch(camPath, JSONObject()
                        .put("name", Prefs.cameraName ?: Build.MODEL)
                        .put("lastSeen", JSONObject().put(".sv", "timestamp")))
                } catch (_: Exception) {}
                try { Thread.sleep(60_000) } catch (_: InterruptedException) { break }
            }
        }, "heartbeat").apply { start() }

        callListener = Rtdb.Listener(callPath) { worker.execute { checkCalls() } }.start()
        pingListener = Rtdb.Listener("ping") { worker.execute { checkPing() } }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        callListener?.stop()
        pingListener?.stop()
        heartbeat?.interrupt()
        worker.execute { for (sid in sessions.keys.toList()) closeSession(sid, false); stopMedia() }
        worker.shutdown()
        Thread {
            try { Rtdb.patch(camPath, JSONObject().put("lastSeen", 0)) } catch (_: Exception) {}
        }.start()
        try { wakeLock?.release() } catch (_: Exception) {}
        setStatus("꺼짐")
        super.onDestroy()
    }

    // ---------- 목록 썸네일 ----------

    private fun checkPing() {
        val ping = try { Rtdb.get("ping") as? JSONObject } catch (_: Exception) { null } ?: return
        val t = ping.optLong("t", 0)
        if (t <= lastPing) return
        lastPing = t
        val thumb = try { captureThumb() } catch (_: Throwable) { null }
        val data = JSONObject()
            .put("name", Prefs.cameraName ?: Build.MODEL)
            .put("lastSeen", JSONObject().put(".sv", "timestamp"))
            .put("viewers", sessions.size)
        if (thumb != null) data.put("thumb", thumb).put("thumbAt", JSONObject().put(".sv", "timestamp"))
        try { Rtdb.patch(camPath, data) } catch (_: Exception) {}
    }

    private fun captureThumb(): String? {
        ensureMedia()
        val track = videoTrack ?: return null
        val latch = CountDownLatch(1)
        var result: String? = null
        var frames = 0
        val sink = object : VideoSink {
            override fun onFrame(frame: VideoFrame) {
                if (latch.count == 0L) return
                frames++
                // 처음 몇 장은 노출이 덜 맞으니 건너뜀 (이미 보는 중이면 바로)
                if (sessions.isEmpty() && frames < 8) return
                try { result = Thumb.toBase64Jpeg(frame) } catch (_: Throwable) {}
                latch.countDown()
            }
        }
        track.addSink(sink)
        latch.await(4, TimeUnit.SECONDS)
        track.removeSink(sink)
        if (sessions.isEmpty()) stopMedia()
        return result
    }

    // ---------- 영상 연결 (최대 두 명) ----------

    private fun checkCalls() {
        val node = try { Rtdb.get(callPath) as? JSONObject } catch (_: Exception) { return }
        val present = HashSet<String>()
        if (node != null) for (sid in node.keys()) {
            present += sid
            val s = node.optJSONObject(sid) ?: continue
            if (sid in sessions || s.has("answer")) continue
            val offer = s.optJSONObject("offer") ?: continue
            if (sessions.size >= MAX_VIEWERS) {
                try { Rtdb.patch("$callPath/$sid", JSONObject().put("answer", JSONObject().put("busy", true))) } catch (_: Exception) {}
                continue
            }
            try { answer(sid, offer) } catch (_: Throwable) { closeSession(sid, true) }
        }
        // 보는 폰이 나간 연결 정리
        for (sid in sessions.keys.toList()) if (sid !in present) closeSession(sid, false)
        updateStatus()
    }

    private fun answer(sid: String, offer: JSONObject) {
        ensureMedia()
        val conn = Rtc.factory.createPeerConnection(Rtc.config(), object : Rtc.Observer() {
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
                when (s) {
                    PeerConnection.IceConnectionState.CONNECTED -> worker.execute { updateStatus() }
                    PeerConnection.IceConnectionState.FAILED,
                    PeerConnection.IceConnectionState.CLOSED -> worker.execute { closeSession(sid, true) }
                    PeerConnection.IceConnectionState.DISCONNECTED -> Thread {
                        Thread.sleep(10_000)
                        worker.execute {
                            val p = sessions[sid]
                            if (p != null && p.iceConnectionState() != PeerConnection.IceConnectionState.CONNECTED &&
                                p.iceConnectionState() != PeerConnection.IceConnectionState.COMPLETED
                            ) closeSession(sid, true)
                        }
                    }.start()
                    else -> {}
                }
            }
        }) ?: throw Exception("pc")
        sessions[sid] = conn
        Rtc.setRemote(conn, Rtc.fromJson(offer))
        for (t in conn.transceivers) {
            when (t.mediaType) {
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO -> {
                    t.sender.setTrack(videoTrack, false)
                    t.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)
                }
                MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO -> {
                    t.sender.setTrack(audioTrack, false)
                    t.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_RECV)
                }
                else -> {}
            }
        }
        speaker(true)
        Rtc.setLocal(conn, Rtc.createAnswer(conn))
        val local = Rtc.gatheredLocal(conn)
        Rtdb.patch("$callPath/$sid", JSONObject().put("answer", Rtc.toJson(local)))
        setStatus("연결하는 중")
    }

    private fun closeSession(sid: String, removeNode: Boolean) {
        val p = sessions.remove(sid)
        try { p?.dispose() } catch (_: Exception) {}
        if (removeNode) Thread { try { Rtdb.delete("$callPath/$sid") } catch (_: Exception) {} }.start()
        if (sessions.isEmpty()) { stopMedia(); speaker(false) }
        updateStatus()
    }

    private fun updateStatus() {
        setStatus(if (sessions.isEmpty()) "대기 중" else "${sessions.size}명이 보는 중")
    }

    // ---------- 카메라·마이크 ----------

    private fun ensureMedia() {
        if (capturer == null) {
            val enumerator: CameraEnumerator =
                if (Build.VERSION.SDK_INT >= 21 && Camera2Enumerator.isSupported(this)) Camera2Enumerator(this)
                else Camera1Enumerator(true)
            val names = enumerator.deviceNames
            val name = names.firstOrNull { enumerator.isBackFacing(it) } ?: names.firstOrNull()
                ?: throw Exception("no camera")
            val cap = enumerator.createCapturer(name, null)
            texHelper = SurfaceTextureHelper.create("cam", Rtc.egl.eglBaseContext)
            videoSource = Rtc.factory.createVideoSource(false)
            cap.initialize(texHelper, this, videoSource!!.capturerObserver)
            cap.startCapture(1280, 720, 20)
            capturer = cap
            videoTrack = Rtc.factory.createVideoTrack("cam_v", videoSource)
        }
        if (audioTrack == null) {
            audioSource = Rtc.factory.createAudioSource(MediaConstraints())
            audioTrack = Rtc.factory.createAudioTrack("cam_a", audioSource)
        }
    }

    private fun stopMedia() {
        try { capturer?.stopCapture() } catch (_: Exception) {}
        try { capturer?.dispose() } catch (_: Exception) {}
        capturer = null
        try { videoTrack?.dispose() } catch (_: Exception) {}
        videoTrack = null
        try { videoSource?.dispose() } catch (_: Exception) {}
        videoSource = null
        try { texHelper?.dispose() } catch (_: Exception) {}
        texHelper = null
        try { audioTrack?.dispose() } catch (_: Exception) {}
        audioTrack = null
        try { audioSource?.dispose() } catch (_: Exception) {}
        audioSource = null
    }

    @Suppress("DEPRECATION")
    private fun speaker(on: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = if (on) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
        am.isSpeakerphoneOn = on
    }

    private fun setStatus(s: String) {
        status = s
        if (running) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(1, notification(s))
        }
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "카메라", NotificationManager.IMPORTANCE_LOW))
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(this, 0, Intent(this, CameraActivity::class.java), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("홈 CCTV 카메라")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }
}
