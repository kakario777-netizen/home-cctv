package com.kakario.homecctv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import org.webrtc.*
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 카메라 폰: 화면이 꺼져도 대기한다.
 * - 목록이 보내는 확인 신호(ping)에 사진 한 장으로 답한다.
 * - 보는 폰 두 대까지 영상과 소리를 직접 보낸다. 조작 명령은 같은 직접 연결의 데이터 통로로 받는다.
 * - 움직임 감시를 켜면 감지한 순간의 사진을 기록으로 남긴다.
 */
class CameraService : Service() {

    companion object {
        const val CHANNEL = "camera"
        const val MAX_VIEWERS = 2
        const val KEEP_EVENTS = 60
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

    private class Session(val pc: PeerConnection) { @Volatile var ctl: DataChannel? = null }

    private val worker = Executors.newSingleThreadExecutor()
    private val listeners = ArrayList<Rtdb.Listener>()
    private var heartbeat: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // 아래 값은 worker 스레드에서만 바꾼다
    private val sessions = HashMap<String, Session>()
    private var lastPing = 0L
    private var off = false
    private var motionLevel = 0
    private var motion: Motion? = null
    private var torch = false
    private var night = false
    private var zoom = 0
    private var siren: ToneGenerator? = null
    private var sirenRun = 0
    private var noCamera = false

    private var capturer: CameraVideoCapturer? = null
    private var texHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    private val id get() = Prefs.cameraId
    private val camPath get() = "cameras/$id"
    private val callPath get() = "calls/$id"
    private val setPath get() = "settings/$id"

    override fun onBind(intent: Intent?): IBinder? = null

    /** 서비스가 끝난 뒤 늦게 오는 신호는 버린다 */
    private fun post(f: () -> Unit) {
        try { worker.execute { try { f() } catch (e: Throwable) { if (BuildConfig.DEBUG) android.util.Log.w("cctv", "작업 실패", e) } } } catch (_: Exception) {}
    }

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
        updateStatus()

        post {
            if (Prefs.nameDirty) {
                Rtdb.patch(setPath, JSONObject().put("name", Prefs.cameraName ?: Build.MODEL))
                Prefs.nameDirty = false
            }
        }
        post { Rtdb.delete(callPath) } // 지난번에 남은 접속 요청 정리
        post {
            if (!running) return@post
            synchronized(listeners) {
                listeners += Rtdb.Listener(setPath) { post { loadSettings() } }.start()
                listeners += Rtdb.Listener(callPath) { post { checkCalls() } }.start()
                listeners += Rtdb.Listener("ping") { post { checkPing() } }.start()
            }
        }

        heartbeat = Thread({
            while (running) {
                try { Rtdb.patch(camPath, info()) } catch (_: Exception) {}
                try { Thread.sleep(60_000) } catch (_: InterruptedException) { break }
            }
        }, "heartbeat").apply { start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        synchronized(listeners) { listeners.forEach { it.stop() }; listeners.clear() }
        heartbeat?.interrupt()
        post {
            stopSiren()
            for (sid in sessions.keys.toList()) closeSession(sid, true)
            motion = null
            stopMedia()
        }
        worker.shutdown()
        Thread { try { Rtdb.patch(camPath, JSONObject().put("lastSeen", 0).put("viewers", 0)) } catch (_: Exception) {} }.start()
        try { wakeLock?.release() } catch (_: Exception) {}
        status = "꺼짐"
        super.onDestroy()
    }

    // ---------- 목록에 보여 줄 정보 ----------

    private fun info(): JSONObject {
        val j = JSONObject()
            .put("name", Prefs.cameraName ?: Build.MODEL)
            .put("lastSeen", JSONObject().put(".sv", "timestamp"))
            .put("viewers", sessions.size)
            .put("motion", motionLevel)
            .put("off", off)
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (b != null) {
            val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            j.put("batt", b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / maxOf(1, scale))
            j.put("charging", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
        }
        return j
    }

    private fun push() { try { Rtdb.patch(camPath, info()) } catch (_: Exception) {} }

    private fun loadSettings() {
        val s = Rtdb.get(setPath) as? JSONObject ?: JSONObject()
        val name = s.optString("name", "")
        if (name.isNotEmpty() && !Prefs.nameDirty) Prefs.cameraName = name
        off = s.optBoolean("off", false)
        motionLevel = s.optInt("motion", 0)
        if (off) for (sid in sessions.keys.toList()) closeSession(sid, true)
        push()
        try { setMotion() } finally { updateStatus() }
    }

    private fun checkPing() {
        val t = (Rtdb.get("ping") as? JSONObject)?.optLong("t", 0) ?: return
        if (t == lastPing) return
        lastPing = t
        val data = info().put("pong", t)
        if (!off) {
            val shot = try { capture() } catch (_: Throwable) { null }
            if (shot != null) data.put("thumb", Thumb.encode(shot)).put("thumbAt", System.currentTimeMillis())
        }
        Rtdb.patch(camPath, data)
    }

    private fun capture(): ByteArray? {
        val warm = capturer != null
        ensureVideo()
        val track = videoTrack ?: return null
        val latch = CountDownLatch(1)
        var result: ByteArray? = null
        var frames = 0
        val sink = VideoSink { frame ->
            if (latch.count > 0) {
                frames++
                // 막 켠 카메라는 처음 몇 장이 어두워서 건너뛴다
                if (warm || frames >= 8) {
                    try { result = Thumb.jpeg(frame, 480) } catch (_: Throwable) {}
                    latch.countDown()
                }
            }
        }
        track.addSink(sink)
        latch.await(5, TimeUnit.SECONDS)
        track.removeSink(sink)
        releaseIfIdle()
        return result
    }

    // ---------- 움직임 감시 ----------

    private fun setMotion() {
        motion?.let { videoTrack?.removeSink(it) }
        motion = null
        if (!off && motionLevel > 0) {
            ensureVideo()
            motion = Motion(motionLevel) { jpg -> post { saveEvent(jpg) } }.also { videoTrack?.addSink(it) }
        } else releaseIfIdle()
    }

    private fun saveEvent(jpg: ByteArray) {
        val now = System.currentTimeMillis()
        val key = "e$now"
        Rtdb.putText("eventImgs/$key", Thumb.encode(jpg))
        Rtdb.put("events/$key", JSONObject().put("cam", id).put("name", Prefs.cameraName ?: Build.MODEL).put("t", now))
        val old = Rtdb.keys("events").sorted().dropLast(KEEP_EVENTS)
        for (k in old) { Rtdb.delete("events/$k"); Rtdb.delete("eventImgs/$k") }
    }

    /** 플래시를 켜거나 카메라를 바꾸면 화면이 확 변하므로 잠깐 감지를 쉰다 */
    private fun calmMotion() { motion?.quietUntil = System.currentTimeMillis() + 5000 }

    // ---------- 영상 연결 ----------

    private fun checkCalls() {
        val node = Rtdb.get(callPath) as? JSONObject
        val present = HashSet<String>()
        if (node != null) for (sid in node.keys()) {
            present += sid
            val s = node.optJSONObject(sid) ?: continue
            if (sid in sessions || s.has("answer")) continue
            val offer = s.optJSONObject("offer") ?: continue
            if (off || sessions.size >= MAX_VIEWERS) {
                Rtdb.patch("$callPath/$sid", JSONObject().put("answer", JSONObject().put(if (off) "off" else "busy", true)))
                continue
            }
            try { answer(sid, offer) } catch (_: Throwable) { closeSession(sid, true) }
        }
        for (sid in sessions.keys.toList()) if (sid !in present) closeSession(sid, false)
        updateStatus()
    }

    private fun answer(sid: String, offer: JSONObject) {
        ensureVideo()
        ensureAudio()
        val conn = Rtc.factory.createPeerConnection(Rtc.config(), object : Rtc.Observer() {
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
                when (s) {
                    PeerConnection.IceConnectionState.FAILED -> post { closeSession(sid, true) }
                    PeerConnection.IceConnectionState.DISCONNECTED -> Thread {
                        Thread.sleep(10_000)
                        post {
                            val st = sessions[sid]?.pc?.iceConnectionState()
                            if (st != null && st != PeerConnection.IceConnectionState.CONNECTED &&
                                st != PeerConnection.IceConnectionState.COMPLETED) closeSession(sid, true)
                        }
                    }.start()
                    else -> {}
                }
            }

            override fun onDataChannel(d: DataChannel?) {
                if (d == null) return
                d.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(n: Long) {}
                    override fun onStateChange() {}
                    override fun onMessage(b: DataChannel.Buffer) {
                        val a = ByteArray(b.data.remaining()); b.data.get(a)
                        val j = try { JSONObject(String(a, Charsets.UTF_8)) } catch (_: Exception) { return }
                        post { sessions[sid]?.ctl = d; command(j.optString("c"), j.optInt("v")) }
                    }
                })
            }
        }) ?: throw Exception("pc")
        sessions[sid] = Session(conn)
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
        push()
    }

    private fun closeSession(sid: String, removeNode: Boolean) {
        val s = sessions.remove(sid) ?: return
        try { s.pc.dispose() } catch (_: Exception) {}
        if (removeNode) Thread { try { Rtdb.delete("$callPath/$sid") } catch (_: Exception) {} }.start()
        if (sessions.isEmpty()) {
            torch = false; zoom = 0; night = false
            applyHw()
            stopSiren()
            stopAudio()
            speaker(false)
            releaseIfIdle()
        }
        if (running) push()
        updateStatus()
    }

    // ---------- 원격 조작 ----------

    private fun command(c: String, v: Int) {
        var ok = true
        when (c) {
            "flip" -> { Prefs.frontCamera = !Prefs.frontCamera; torch = false; zoom = 0; calmMotion(); reopen() }
            "res" -> { Prefs.resolution = v; val (w, h) = size(); calmMotion(); capturer?.changeCaptureFormat(w, h, 20) }
            "flash" -> { torch = v == 1; calmMotion(); ok = applyHw(); if (!ok) torch = false }
            "night" -> { night = v == 1; calmMotion(); applyHw() }
            "zoom" -> { zoom = v.coerceIn(0, 100); calmMotion(); applyHw() }
            "siren" -> if (v == 1) startSiren() else stopSiren()
        }
        sendState(if (ok) null else "이 카메라는 플래시가 없어요")
    }

    private fun sendState(msg: String? = null) {
        val j = JSONObject().put("front", Prefs.frontCamera).put("res", Prefs.resolution).put("flash", torch)
            .put("night", night).put("zoom", zoom).put("siren", siren != null)
        if (msg != null) j.put("msg", msg)
        val bytes = j.toString().toByteArray(Charsets.UTF_8)
        for (s in sessions.values) try { s.ctl?.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false)) } catch (_: Exception) {}
    }

    private fun startSiren() {
        if (siren != null) return
        siren = ToneGenerator(AudioManager.STREAM_ALARM, 100).apply { startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK) }
        val run = ++sirenRun
        Thread { Thread.sleep(30_000); post { if (run == sirenRun && siren != null) { stopSiren(); sendState() } } }.start()
    }

    private fun stopSiren() {
        try { siren?.stopTone(); siren?.release() } catch (_: Exception) {}
        siren = null
    }

    // ---------- 카메라와 마이크 ----------

    private fun size(): Pair<Int, Int> = when (Prefs.resolution) { 480 -> 640 to 480; 1080 -> 1920 to 1080; else -> 1280 to 720 }

    private fun applyHw(): Boolean = capturer?.let { CamHw.apply(this, it, torch, zoom, night) } ?: false

    private fun openCapturer(): CameraVideoCapturer {
        val e: CameraEnumerator =
            if (Build.VERSION.SDK_INT >= 21 && Camera2Enumerator.isSupported(this)) Camera2Enumerator(this)
            else Camera1Enumerator(true)
        val names = e.deviceNames
        noCamera = names.isEmpty()
        val want = names.firstOrNull { if (Prefs.frontCamera) e.isFrontFacing(it) else e.isBackFacing(it) }
            ?: names.firstOrNull() ?: throw Exception("no camera")
        return e.createCapturer(want, object : CameraVideoCapturer.CameraEventsHandler {
            override fun onCameraError(s: String?) {}
            override fun onCameraDisconnected() {}
            override fun onCameraFreezed(s: String?) {}
            override fun onCameraOpening(s: String?) {}
            override fun onFirstFrameAvailable() { post { if (torch || night || zoom > 0) applyHw() } }
            override fun onCameraClosed() {}
        })
    }

    private fun ensureVideo() {
        if (capturer != null) return
        val cap = openCapturer()
        texHelper = SurfaceTextureHelper.create("cam", Rtc.egl.eglBaseContext)
        val src = Rtc.factory.createVideoSource(false)
        videoSource = src
        cap.initialize(texHelper, this, src.capturerObserver)
        val (w, h) = size()
        cap.startCapture(w, h, 20)
        capturer = cap
        videoTrack = Rtc.factory.createVideoTrack("cam_v", src)
    }

    /** 앞뒤 전환: 연결은 그대로 두고 카메라만 새로 연다 */
    private fun reopen() {
        val src = videoSource ?: return
        try { capturer?.stopCapture() } catch (_: Exception) {}
        try { capturer?.dispose() } catch (_: Exception) {}
        val cap = openCapturer()
        cap.initialize(texHelper, this, src.capturerObserver)
        val (w, h) = size()
        cap.startCapture(w, h, 20)
        capturer = cap
    }

    private fun ensureAudio() {
        if (audioTrack != null) return
        val src = Rtc.factory.createAudioSource(MediaConstraints())
        audioSource = src
        audioTrack = Rtc.factory.createAudioTrack("cam_a", src)
    }

    private fun releaseIfIdle() { if (sessions.isEmpty() && motion == null) stopMedia() }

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
        stopAudio()
    }

    private fun stopAudio() {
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

    // ---------- 상태 표시 ----------

    private fun updateStatus() {
        val s = when {
            off -> "원격으로 꺼 둠"
            noCamera -> "카메라를 찾을 수 없음"
            sessions.isNotEmpty() -> "${sessions.size}명이 보는 중"
            motionLevel > 0 -> "움직임 감시 중"
            else -> "대기 중"
        }
        if (!running) return
        status = s
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(1, notification(s))
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "카메라", NotificationManager.IMPORTANCE_LOW))
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(this, 0, Intent(this, CameraActivity::class.java), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cctv)
            .setContentTitle("홈 CCTV")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }
}
