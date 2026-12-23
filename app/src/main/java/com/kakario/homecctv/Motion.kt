package com.kakario.homecctv

import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * 움직임 감지. 0.4초마다 화면을 32x18 칸의 밝기로 줄여 직전과 비교한다.
 * 전체 밝기가 같이 변한 만큼(조명, 자동 노출)은 빼고 센다.
 */
class Motion(private val level: Int, private val onMotion: (ByteArray) -> Unit) : VideoSink {
    private val gw = 32
    private val gh = 18
    private var prev: IntArray? = null
    private var lastCheck = 0L
    private var hits = 0
    private val started = System.currentTimeMillis()
    @Volatile var quietUntil = 0L

    // 민감도: 1 낮음, 2 보통, 3 높음
    private val cellDiff = when (level) { 1 -> 28; 3 -> 12; else -> 18 }
    private val minCells = when (level) { 1 -> 24; 3 -> 5; else -> 11 }

    override fun onFrame(frame: VideoFrame) {
        val now = System.currentTimeMillis()
        if (now - lastCheck < 400) return
        lastCheck = now
        val grid = try { grid(frame) } catch (_: Throwable) { return }
        val before = prev
        prev = grid
        if (before == null || now - started < 4000 || now < quietUntil) { hits = 0; return }
        if (changed(before, grid) >= minCells) hits++ else hits = 0
        if (hits >= 2) {
            hits = 0
            quietUntil = now + 20_000
            try { onMotion(Thumb.jpeg(frame, 640, 60)) } catch (_: Throwable) {}
        }
    }

    private fun changed(a: IntArray, b: IntArray): Int {
        var sum = 0
        for (i in a.indices) sum += b[i] - a[i]
        val mean = sum / a.size
        var n = 0
        for (i in a.indices) if (Math.abs(b[i] - a[i] - mean) > cellDiff) n++
        return if (n > a.size * 85 / 100) 0 else n
    }

    private fun grid(frame: VideoFrame): IntArray {
        val b = frame.buffer
        val small = b.cropAndScale(0, 0, b.width, b.height, gw * 6, gh * 6)
        try {
            val i = small.toI420()
            try {
                val y = i.dataY; val s = i.strideY
                val out = IntArray(gw * gh)
                for (r in 0 until gh) for (c in 0 until gw) {
                    var t = 0
                    for (dy in 0 until 6 step 2) for (dx in 0 until 6 step 2)
                        t += y.get((r * 6 + dy) * s + c * 6 + dx).toInt() and 0xff
                    out[r * gw + c] = t / 9
                }
                return out
            } finally { i.release() }
        } finally { small.release() }
    }
}
