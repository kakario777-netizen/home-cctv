package com.kakario.homecctv

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 보고 있는 화면을 MP4로 녹화 (영상만). */
class Recorder(private val file: File, private val done: (Boolean) -> Unit) {
    private val thread = HandlerThread("recorder").apply { start() }
    private val h = Handler(thread.looper)
    private val queued = AtomicInteger()
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var egl: EglBase? = null
    private val drawer = GlRectDrawer()
    private val frames = VideoFrameDrawer()
    private var w = 0
    private var ht = 0
    private var track = -1
    private var firstUs = -1L
    private var written = 0
    private var failed = false
    @Volatile private var stopping = false

    private var got = 0
    private var drawn = 0
    private fun log(m: String, e: Throwable? = null) { if (BuildConfig.DEBUG) android.util.Log.w("cctv", m, e) }

    fun onFrame(f: VideoFrame) {
        got++
        if (stopping || queued.get() > 3) return
        f.retain()
        queued.incrementAndGet()
        if (!h.post { try { draw(f) } catch (e: Throwable) { failed = true; log("그리기 실패", e) } finally { f.release(); queued.decrementAndGet() } }) {
            f.release(); queued.decrementAndGet()
        }
    }

    private fun draw(f: VideoFrame) {
        if (failed) return
        if (codec == null) open(f.rotatedWidth, f.rotatedHeight)
        frames.drawFrame(f, drawer, null, 0, 0, w, ht)
        egl!!.swapBuffers()
        drawn++
        drain(false)
    }

    private fun open(fw: Int, fh: Int) {
        w = fw / 16 * 16; ht = fh / 16 * 16
        val fmt = MediaFormat.createVideoFormat("video/avc", w, ht).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * ht * 3).coerceIn(1_000_000, 6_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, 20)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val c = MediaCodec.createEncoderByType("video/avc")
        codec = c
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = c.createInputSurface()
        val e = EglBase.create(Rtc.egl.eglBaseContext, EglBase.CONFIG_RECORDABLE)
        egl = e
        e.createSurface(surface)
        e.makeCurrent()
        c.start()
        muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    @Suppress("DEPRECATION")
    private fun drain(end: Boolean) {
        val c = codec ?: return
        if (end) c.signalEndOfInputStream()
        val info = MediaCodec.BufferInfo()
        val until = System.currentTimeMillis() + 3000
        while (true) {
            val i = c.dequeueOutputBuffer(info, if (end) 10_000L else 0L)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer!!.addTrack(c.outputFormat); muxer!!.start()
            } else if (i >= 0) {
                // 4.4는 배열 방식만 되고, 이 방식은 최신 버전에서도 동작한다
                val buf = c.outputBuffers[i]
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                    if (firstUs < 0) firstUs = info.presentationTimeUs
                    info.presentationTimeUs -= firstUs
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    muxer!!.writeSampleData(track, buf, info)
                    written++
                }
                c.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end || System.currentTimeMillis() > until) return
            }
        }
    }

    fun stop() {
        if (stopping) return
        stopping = true
        h.post {
            var ok = false
            try { drain(true); if (track >= 0) muxer?.stop(); ok = written > 0 } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { frames.release(); if (egl != null) drawer.release() } catch (_: Throwable) {}
            try { egl?.release() } catch (_: Throwable) {}
            log("녹화 끝: 받음 $got, 그림 $drawn, 저장 $written, 크기 ${w}x$ht")
            done(ok)
            thread.quit()
        }
    }
}
